import com.archivelab.compression.*;
import com.archivelab.archive.*;
import java.io.*;
import java.lang.management.*;
import java.nio.file.*;
import java.util.*;

/** Prints CSV measurements. Each time is the median of several runs after a warm-up. */
public class Benchmark {
    private static final String[] METHODS = {"Huffman", "LZ77", "RLE"};
    private static final Random RANDOM = new Random(42);

    interface Task { void run() throws Exception; }

    private static double medianMs(int runs, Task task) throws Exception {
        long[] t = new long[runs];
        for (int i = 0; i < runs; i++) {
            long start = System.nanoTime();
            task.run();
            t[i] = System.nanoTime() - start;
        }
        Arrays.sort(t);
        return t[runs / 2] / 1e6;
    }

    static byte[] data(String kind, int n) {
        byte[] d = new byte[n];
        switch (kind) {
            case "log" -> {
                StringBuilder sb = new StringBuilder();
                while (sb.length() < n) {
                    sb.append("2026-03-").append(10 + RANDOM.nextInt(20)).append(" INFO user=")
                      .append(RANDOM.nextInt(500)).append(" action=")
                      .append(new String[]{"login", "upload", "logout", "download"}[RANDOM.nextInt(4)])
                      .append(" status=OK\n");
                }
                System.arraycopy(sb.toString().getBytes(), 0, d, 0, n);
            }
            case "skewed" -> { // uneven byte frequencies, no long repeats
                String s = "eeeeeeeeeeeetttttttttaaaaaaaaoooooooiiiiiiinnnnnnsssssshhhhhhrrrrrrddddlllluuucccmmwfgypbvkjxqz    ";
                for (int i = 0; i < n; i++) d[i] = (byte) s.charAt(RANDOM.nextInt(s.length()));
            }
            case "runs" -> {
                for (int i = 0; i < n; ) {
                    byte value = (byte) RANDOM.nextInt(4);
                    for (int len = 20 + RANDOM.nextInt(200); len > 0 && i < n; len--) d[i++] = value;
                }
            }
            case "random" -> RANDOM.nextBytes(d);
            case "two-symbol" -> {
                for (int i = 0; i < n; i++) d[i] = (byte) (RANDOM.nextBoolean() ? 'a' : 'b');
            }
            default -> throw new IllegalArgumentException(kind);
        }
        return d;
    }

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < 40; i++) { // JIT warm-up
            for (String kind : List.of("log", "random", "runs")) {
                byte[] d = data(kind, 20000);
                for (String m : METHODS) {
                    CompressionAlgorithm a = ArchiveFormat.getAlgorithm(m);
                    a.decompress(a.compress(d));
                }
            }
        }

        System.out.println("#types,kind,method,original,compressed,compressMs,decompressMs");
        for (String kind : List.of("log", "skewed", "runs", "random")) {
            byte[] d = data(kind, 256 * 1024);
            for (String m : METHODS) {
                CompressionAlgorithm a = ArchiveFormat.getAlgorithm(m);
                byte[] c = a.compress(d);
                System.out.printf("types,%s,%s,%d,%d,%.2f,%.2f%n", kind, m, d.length, c.length,
                        medianMs(7, () -> a.compress(d)), medianMs(7, () -> a.decompress(c)));
            }
        }

        System.out.println("#lz77,kind,size,bruteMs,chainMs,bruteBytes,chainBytes");
        CompressionAlgorithm brute = new BaselineLZ77(), chain = new LZ77Compression();
        for (String kind : List.of("log", "random", "two-symbol")) {
            for (int kb : new int[]{64, 256, 1024, 4096}) {
                byte[] d = data(kind, kb * 1024);
                int runs = kb >= 1024 ? 1 : 3;
                int a = brute.compress(d).length, b = chain.compress(d).length;
                System.out.printf("lz77,%s,%d,%.2f,%.2f,%d,%d%n", kind, kb,
                        medianMs(runs, () -> brute.compress(d)), medianMs(runs, () -> chain.compress(d)), a, b);
            }
        }

        System.out.println("#huffman,size,oldCompressMs,newCompressMs,oldDecompressMs,newDecompressMs,oldBytes,newBytes");
        CompressionAlgorithm before = new BaselineHuffman(), after = new HuffmanCompression();
        for (int kb : new int[]{64, 256, 1024, 4096}) {
            byte[] d = data("log", kb * 1024);
            byte[] c1 = before.compress(d), c2 = after.compress(d);
            System.out.printf("huffman,%d,%.2f,%.2f,%.2f,%.2f,%d,%d%n", kb,
                    medianMs(5, () -> before.compress(d)), medianMs(5, () -> after.compress(d)),
                    medianMs(5, () -> before.decompress(c1)), medianMs(5, () -> after.decompress(c2)),
                    c1.length, c2.length);
        }

        System.out.println("#archive,files,method,original,archive,createMs,extractAllMs,oneFirstMs,oneLastMs,peakHeapBytes");
        Path dir = Files.createTempDirectory("alab-bench");
        String[] kinds = {"log", "skewed", "runs", "random"};
        for (int count : new int[]{3, 30, 300}) {
            List<File> files = new ArrayList<>();
            long original = 0;
            for (int i = 0; i < count; i++) {
                byte[] d = data(kinds[i % kinds.length], 16 * 1024);
                original += d.length;
                files.add(Files.write(dir.resolve("f" + count + "_" + i + ".bin"), d).toFile());
            }
            for (String m : METHODS) {
                File archive = dir.resolve(count + m + ".alab").toFile();
                File out = dir.resolve("out" + count + m).toFile();
                System.gc();
                List<MemoryPoolMXBean> pools = ManagementFactory.getMemoryPoolMXBeans().stream()
                        .filter(p -> p.getType() == MemoryType.HEAP).toList();
                pools.forEach(MemoryPoolMXBean::resetPeakUsage);
                ArchiveFormat.createArchive(files, archive, m);
                long peak = pools.stream().mapToLong(p -> p.getPeakUsage().getUsed()).sum();
                double create = medianMs(5, () -> ArchiveFormat.createArchive(files, archive, m));
                double all = medianMs(5, () -> ArchiveFormat.extractAll(archive, out));
                String first = files.get(0).getName(), last = files.get(count - 1).getName();
                double one = medianMs(9, () -> ArchiveFormat.extractSingle(archive, out, first));
                double end = medianMs(9, () -> ArchiveFormat.extractSingle(archive, out, last));
                System.out.printf("archive,%d,%s,%d,%d,%.2f,%.2f,%.2f,%.2f,%d%n",
                        count, m, original, archive.length(), create, all, one, end, peak);
            }
        }
    }
}
