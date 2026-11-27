package com.archivelab.archive;

import com.archivelab.compression.*;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Archive binary format:
 * [MAGIC 4B "ALAB"] [VERSION 2B] [ENTRY_COUNT 4B]
 * [HEADER: for each entry -> fileNameLen(2B), fileName(UTF-8), originalSize(8B), compressedSize(8B), offset(8B), checksum(32B), methodLen(1B), method(UTF-8)]
 * [HEADER_END_MARKER 4B "HEND"]
 * [DATA BLOCKS: compressed bytes for each entry sequentially]
 */
public class ArchiveFormat {

    private static final byte[] MAGIC = {'A', 'L', 'A', 'B'};
    private static final short VERSION = 1;
    private static final byte[] HEADER_END = {'H', 'E', 'N', 'D'};

    public static CompressionAlgorithm getAlgorithm(String name) {
        return switch (name) {
            case "Huffman" -> new HuffmanCompression();
            case "RLE" -> new RLECompression();
            case "LZ77" -> new LZ77Compression();
            default -> new HuffmanCompression();
        };
    }

    public static ArchiveResult createArchive(List<File> files, File outputFile, String compressionMethod) throws IOException {
        CompressionAlgorithm algorithm = getAlgorithm(compressionMethod);
        List<ArchiveEntry> entries = new ArrayList<>();
        List<byte[]> compressedBlocks = new ArrayList<>();

        long dataOffset = 0;

        for (File file : files) {
            byte[] originalData = Files.readAllBytes(file.toPath());
            byte[] compressed = algorithm.compress(originalData);
            byte[] checksum = sha256(originalData);

            ArchiveEntry entry = new ArchiveEntry(
                    file.getName(),
                    originalData.length,
                    compressed.length,
                    dataOffset,
                    checksum,
                    compressionMethod
            );
            entries.add(entry);
            compressedBlocks.add(compressed);
            dataOffset += compressed.length;
        }

        long startTime = System.nanoTime();

        try (DataOutputStream dos = new DataOutputStream(
                new BufferedOutputStream(new FileOutputStream(outputFile)))) {

            dos.write(MAGIC);
            dos.writeShort(VERSION);
            dos.writeInt(entries.size());

            for (ArchiveEntry entry : entries) {
                byte[] nameBytes = entry.getFileName().getBytes("UTF-8");
                dos.writeShort(nameBytes.length);
                dos.write(nameBytes);
                dos.writeLong(entry.getOriginalSize());
                dos.writeLong(entry.getCompressedSize());
                dos.writeLong(entry.getOffset());
                dos.write(entry.getChecksum());
                byte[] methodBytes = entry.getCompressionMethod().getBytes("UTF-8");
                dos.writeByte(methodBytes.length);
                dos.write(methodBytes);
            }

            dos.write(HEADER_END);

            for (byte[] block : compressedBlocks) {
                dos.write(block);
            }
        }

        long elapsedNs = System.nanoTime() - startTime;
        long archiveSize = outputFile.length();
        long totalOriginal = entries.stream().mapToLong(ArchiveEntry::getOriginalSize).sum();

        return new ArchiveResult(entries, archiveSize, totalOriginal, elapsedNs);
    }

    public static List<ArchiveEntry> listArchive(File archiveFile) throws IOException {
        try (DataInputStream dis = new DataInputStream(
                new BufferedInputStream(new FileInputStream(archiveFile)))) {
            validateMagic(dis);
            dis.readShort(); // version
            int entryCount = dis.readInt();

            List<ArchiveEntry> entries = new ArrayList<>();
            for (int i = 0; i < entryCount; i++) {
                entries.add(readEntryHeader(dis));
            }

            byte[] endMarker = new byte[4];
            dis.readFully(endMarker);
            if (!Arrays.equals(endMarker, HEADER_END)) {
                throw new IOException("Malformed archive: missing header end marker");
            }

            return entries;
        }
    }

    public static ExtractResult extractAll(File archiveFile, File outputDir) throws IOException {
        return extract(archiveFile, outputDir, null);
    }

    public static ExtractResult extractSingle(File archiveFile, File outputDir, String fileName) throws IOException {
        return extract(archiveFile, outputDir, fileName);
    }

    private static ExtractResult extract(File archiveFile, File outputDir, String targetFileName) throws IOException {
        long startTime = System.nanoTime();
        outputDir.mkdirs();

        try (DataInputStream dis = new DataInputStream(
                new BufferedInputStream(new FileInputStream(archiveFile)))) {
            validateMagic(dis);
            dis.readShort();
            int entryCount = dis.readInt();

            List<ArchiveEntry> entries = new ArrayList<>();
            for (int i = 0; i < entryCount; i++) {
                entries.add(readEntryHeader(dis));
            }

            byte[] endMarker = new byte[4];
            dis.readFully(endMarker);
            if (!Arrays.equals(endMarker, HEADER_END)) {
                throw new IOException("Malformed archive: missing header end marker");
            }

            List<ExtractedFile> extracted = new ArrayList<>();
            long currentOffset = 0;

            for (ArchiveEntry entry : entries) {
                byte[] compressedData = new byte[(int) entry.getCompressedSize()];

                long toSkip = entry.getOffset() - currentOffset;
                if (toSkip > 0) {
                    dis.skipNBytes(toSkip);
                    currentOffset += toSkip;
                }

                dis.readFully(compressedData);
                currentOffset += compressedData.length;

                boolean shouldExtract = (targetFileName == null || entry.getFileName().equals(targetFileName));
                if (shouldExtract) {
                    CompressionAlgorithm algo = getAlgorithm(entry.getCompressionMethod());
                    byte[] decompressed = algo.decompress(compressedData);

                    byte[] checksum = sha256(decompressed);
                    boolean integrityOk = Arrays.equals(checksum, entry.getChecksum());

                    File outFile = new File(outputDir, entry.getFileName());
                    Files.write(outFile.toPath(), decompressed);

                    extracted.add(new ExtractedFile(entry.getFileName(), decompressed.length, integrityOk));

                    if (targetFileName != null) break;
                }
            }

            long elapsedNs = System.nanoTime() - startTime;
            return new ExtractResult(extracted, elapsedNs);
        }
    }

    private static void validateMagic(DataInputStream dis) throws IOException {
        byte[] magic = new byte[4];
        dis.readFully(magic);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new IOException("Not a valid ALAB archive");
        }
    }

    private static ArchiveEntry readEntryHeader(DataInputStream dis) throws IOException {
        int nameLen = dis.readUnsignedShort();
        byte[] nameBytes = new byte[nameLen];
        dis.readFully(nameBytes);
        String fileName = new String(nameBytes, "UTF-8");

        long originalSize = dis.readLong();
        long compressedSize = dis.readLong();
        long offset = dis.readLong();

        byte[] checksum = new byte[32];
        dis.readFully(checksum);

        int methodLen = dis.readUnsignedByte();
        byte[] methodBytes = new byte[methodLen];
        dis.readFully(methodBytes);
        String method = new String(methodBytes, "UTF-8");

        return new ArchiveEntry(fileName, originalSize, compressedSize, offset, checksum, method);
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }

    public static class ArchiveResult {
        public final List<ArchiveEntry> entries;
        public final long archiveSize;
        public final long totalOriginalSize;
        public final long elapsedNanos;

        public ArchiveResult(List<ArchiveEntry> entries, long archiveSize, long totalOriginalSize, long elapsedNanos) {
            this.entries = entries;
            this.archiveSize = archiveSize;
            this.totalOriginalSize = totalOriginalSize;
            this.elapsedNanos = elapsedNanos;
        }

        public double getOverallRatio() {
            if (totalOriginalSize == 0) return 1.0;
            return (double) archiveSize / totalOriginalSize;
        }
    }

    public static class ExtractedFile {
        public final String fileName;
        public final long size;
        public final boolean integrityOk;

        public ExtractedFile(String fileName, long size, boolean integrityOk) {
            this.fileName = fileName;
            this.size = size;
            this.integrityOk = integrityOk;
        }
    }

    public static class ExtractResult {
        public final List<ExtractedFile> files;
        public final long elapsedNanos;

        public ExtractResult(List<ExtractedFile> files, long elapsedNanos) {
            this.files = files;
            this.elapsedNanos = elapsedNanos;
        }
    }
}
