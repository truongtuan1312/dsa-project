import com.archivelab.compression.*;
import com.archivelab.archive.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Round-trip, edge-case and malformed-archive tests. Exit code 1 if any test fails. */
public class CorrectnessTest {
    private static int passed, failed;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + name);
        if (ok) passed++; else failed++;
    }

    public static void main(String[] args) throws Exception {
        Random random = new Random(1);
        Map<String, byte[]> inputs = new LinkedHashMap<>();
        inputs.put("empty file", new byte[0]);
        inputs.put("single byte", new byte[]{65});
        inputs.put("single symbol (1000 zero bytes)", new byte[1000]);
        byte[] rnd = new byte[20000];
        random.nextBytes(rnd);
        inputs.put("random 20,000 bytes", rnd);
        byte[] periodic = new byte[8192];
        System.arraycopy(rnd, 0, periodic, 0, 4096);
        System.arraycopy(rnd, 0, periodic, 4096, 4096);
        inputs.put("period equal to window size (4096)", periodic);
        byte[] all = new byte[256 * 40];
        for (int i = 0; i < all.length; i++) all[i] = (byte) i;
        inputs.put("all 256 byte values", all);
        inputs.put("text", "the quick brown fox jumps over the lazy dog. ".repeat(500).getBytes());

        for (CompressionAlgorithm a : List.of(new HuffmanCompression(), new LZ77Compression(), new RLECompression())) {
            for (Map.Entry<String, byte[]> in : inputs.entrySet()) {
                check(a.getName() + " round trip: " + in.getKey(),
                        Arrays.equals(in.getValue(), a.decompress(a.compress(in.getValue()))));
            }
        }

        Path dir = Files.createTempDirectory("alab-test");
        List<File> files = new ArrayList<>();
        files.add(write(dir, "note.txt", "AAAAAA".getBytes()));
        files.add(write(dir, "empty.bin", new byte[0]));
        files.add(write(dir, "image.dat", rnd));
        File archive = dir.resolve("t.alab").toFile();

        for (String method : List.of("Huffman", "LZ77", "RLE")) {
            ArchiveFormat.createArchive(files, archive, method);
            Path out = dir.resolve("out-" + method);
            ArchiveFormat.extractAll(archive, out.toFile());
            boolean same = true;
            for (File f : files) {
                same &= Arrays.equals(Files.readAllBytes(f.toPath()), Files.readAllBytes(out.resolve(f.getName())));
            }
            check(method + " archive: full extraction is byte-exact", same);

            Path one = dir.resolve("one-" + method);
            ArchiveFormat.extractSingle(archive, one.toFile(), "image.dat");
            check(method + " archive: selective extraction writes one file", one.toFile().list().length == 1);
        }

        byte[] good = Files.readAllBytes(archive.toPath());
        for (int cut : new int[]{3, 9, 40, good.length - 3}) {
            check("truncated to " + cut + " bytes is rejected", rejected(write(dir, "cut.alab", Arrays.copyOf(good, cut))));
        }
        byte[] count = good.clone();
        Arrays.fill(count, 6, 10, (byte) 0x7f);
        check("impossible entry count is rejected", rejected(write(dir, "count.alab", count)));

        byte[] flipped = good.clone();
        flipped[flipped.length - 1] ^= 1;
        ArchiveFormat.ExtractResult r = ArchiveFormat.extractAll(
                write(dir, "flip.alab", flipped), dir.resolve("flip").toFile());
        check("flipped data byte is detected by SHA-256", r.files.stream().anyMatch(f -> !f.integrityOk));

        File a = write(Files.createDirectory(dir.resolve("d1")), "same.txt", "first".getBytes());
        File b = write(Files.createDirectory(dir.resolve("d2")), "same.txt", "second".getBytes());
        ArchiveFormat.createArchive(List.of(a, b), archive, "LZ77");
        ArchiveFormat.extractAll(archive, dir.resolve("dup").toFile());
        check("two files with the same name both survive", dir.resolve("dup").toFile().list().length == 2);

        ArchiveFormat.createArchive(List.of(write(dir, "xx_evil.txt", "x".getBytes())), archive, "RLE");
        String patched = new String(Files.readAllBytes(archive.toPath()), "ISO-8859-1")
                .replace("xx_evil.txt", "../evil.txt");
        check("path traversal name is rejected",
                rejected(write(dir, "trav.alab", patched.getBytes("ISO-8859-1"))));

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static File write(Path dir, String name, byte[] data) throws IOException {
        return Files.write(dir.resolve(name), data).toFile();
    }

    private static boolean rejected(File archive) {
        try {
            ArchiveFormat.listArchive(archive);
            return false;
        } catch (IOException expected) {
            return true;
        }
    }
}
