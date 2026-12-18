package com.archivelab.archive;

import com.archivelab.compression.*;

import java.io.*;
import java.nio.ByteBuffer;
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
        long startTime = System.nanoTime(); // covers reading, compressing and writing
        Set<String> usedNames = new HashSet<>(); // O(1) duplicate detection

        for (File file : files) {
            byte[] originalData = Files.readAllBytes(file.toPath());
            byte[] compressed = algorithm.compress(originalData);
            byte[] checksum = sha256(originalData);

            ArchiveEntry entry = new ArchiveEntry(
                    uniqueName(file.getName(), usedNames),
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
        try (RandomAccessFile raf = new RandomAccessFile(archiveFile, "r")) {
            return readIndex(raf);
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

        try (RandomAccessFile raf = new RandomAccessFile(archiveFile, "r")) {
            List<ArchiveEntry> entries = readIndex(raf);
            long dataStart = raf.getFilePointer();
            List<ExtractedFile> extracted = new ArrayList<>();

            for (ArchiveEntry entry : entries) {
                if (targetFileName != null && !entry.getFileName().equals(targetFileName)) {
                    continue;
                }

                // Jump straight to this member's block; other blocks are never read.
                byte[] compressedData = new byte[(int) entry.getCompressedSize()];
                raf.seek(dataStart + entry.getOffset());
                raf.readFully(compressedData);

                byte[] decompressed = null;
                try {
                    // Huffman and LZ77 blocks start with the original length. Check it before
                    // decompressing so a damaged value cannot request a huge buffer.
                    boolean lengthOk = entry.getCompressionMethod().equals("RLE")
                            || compressedData.length < 4
                            || ByteBuffer.wrap(compressedData).getInt() == entry.getOriginalSize();
                    if (lengthOk) {
                        decompressed = getAlgorithm(entry.getCompressionMethod()).decompress(compressedData);
                    }
                } catch (RuntimeException corrupt) {
                    // damaged block: reported below as a failed integrity check
                }
                boolean integrityOk = decompressed != null
                        && Arrays.equals(sha256(decompressed), entry.getChecksum());

                // Only verified data is written to disk.
                if (integrityOk) {
                    Files.write(new File(outputDir, entry.getFileName()).toPath(), decompressed);
                }
                extracted.add(new ExtractedFile(entry.getFileName(),
                        integrityOk ? decompressed.length : 0, integrityOk));

                if (targetFileName != null) break;
            }

            long elapsedNs = System.nanoTime() - startTime;
            return new ExtractResult(extracted, elapsedNs);
        }
    }

    /**
     * Reads and validates magic, version, entry headers and end marker.
     * On return the file pointer is at the first data block.
     */
    private static List<ArchiveEntry> readIndex(RandomAccessFile raf) throws IOException {
        try {
            byte[] magic = new byte[4];
            raf.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) {
                throw new IOException("Not a valid ALAB archive");
            }
            if (raf.readShort() != VERSION) {
                throw new IOException("Unsupported archive version");
            }
            int entryCount = raf.readInt();
            // every entry header needs at least 59 bytes, so larger counts are impossible
            if (entryCount < 0 || entryCount > raf.length() / 59) {
                throw new IOException("Truncated or malformed archive: " + entryCount + " entries cannot fit in this file");
            }

            List<ArchiveEntry> entries = new ArrayList<>(entryCount);
            for (int i = 0; i < entryCount; i++) {
                entries.add(readEntryHeader(raf));
            }

            byte[] endMarker = new byte[4];
            raf.readFully(endMarker);
            if (!Arrays.equals(endMarker, HEADER_END)) {
                throw new IOException("Malformed archive: missing header end marker");
            }

            // Data blocks must be contiguous and fill the rest of the file exactly.
            long dataLength = raf.length() - raf.getFilePointer();
            long expected = 0;
            for (ArchiveEntry e : entries) {
                long size = e.getCompressedSize();
                if (e.getOffset() != expected || size < 0 || size > dataLength - expected) {
                    throw new IOException("Truncated or malformed archive at entry " + e.getFileName());
                }
                // no supported method expands one byte into more than 128 bytes
                if (e.getOriginalSize() < 0 || e.getOriginalSize() > size * 128) {
                    throw new IOException("Malformed archive: impossible size for " + e.getFileName());
                }
                expected += size;
            }
            if (expected != dataLength) {
                throw new IOException("Malformed archive: unexpected trailing data");
            }
            return entries;
        } catch (EOFException e) {
            throw new IOException("Truncated archive: the header is incomplete", e);
        }
    }

    private static ArchiveEntry readEntryHeader(RandomAccessFile in) throws IOException {
        int nameLen = in.readUnsignedShort();
        byte[] nameBytes = new byte[nameLen];
        in.readFully(nameBytes);
        String fileName = new String(nameBytes, "UTF-8");
        validateName(fileName);

        long originalSize = in.readLong();
        long compressedSize = in.readLong();
        long offset = in.readLong();

        byte[] checksum = new byte[32];
        in.readFully(checksum);

        int methodLen = in.readUnsignedByte();
        byte[] methodBytes = new byte[methodLen];
        in.readFully(methodBytes);
        String method = new String(methodBytes, "UTF-8");
        if (!List.of("Huffman", "LZ77", "RLE").contains(method)) {
            throw new IOException("Unknown compression method: " + method);
        }

        return new ArchiveEntry(fileName, originalSize, compressedSize, offset, checksum, method);
    }

    // A stored name must be a plain file name, so extraction stays inside the target folder.
    private static void validateName(String name) throws IOException {
        if (name.isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf(':') >= 0 || name.indexOf('\0') >= 0) {
            throw new IOException("Unsafe file name in archive: " + name);
        }
    }

    // report.txt, report (2).txt, ... Compared case-insensitively for Windows and macOS.
    private static String uniqueName(String name, Set<String> used) {
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        String candidate = name;
        for (int i = 2; !used.add(candidate.toLowerCase(Locale.ROOT)); i++) {
            candidate = stem + " (" + i + ")" + ext;
        }
        return candidate;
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
