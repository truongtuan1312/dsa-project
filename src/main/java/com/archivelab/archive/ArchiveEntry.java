package com.archivelab.archive;

public class ArchiveEntry {
    private String fileName;
    private long originalSize;
    private long compressedSize;
    private long offset;
    private byte[] checksum;
    private String compressionMethod;

    public ArchiveEntry() {}

    public ArchiveEntry(String fileName, long originalSize, long compressedSize,
                        long offset, byte[] checksum, String compressionMethod) {
        this.fileName = fileName;
        this.originalSize = originalSize;
        this.compressedSize = compressedSize;
        this.offset = offset;
        this.checksum = checksum;
        this.compressionMethod = compressionMethod;
    }

    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }

    public long getOriginalSize() { return originalSize; }
    public void setOriginalSize(long originalSize) { this.originalSize = originalSize; }

    public long getCompressedSize() { return compressedSize; }
    public void setCompressedSize(long compressedSize) { this.compressedSize = compressedSize; }

    public long getOffset() { return offset; }
    public void setOffset(long offset) { this.offset = offset; }

    public byte[] getChecksum() { return checksum; }
    public void setChecksum(byte[] checksum) { this.checksum = checksum; }

    public String getCompressionMethod() { return compressionMethod; }
    public void setCompressionMethod(String compressionMethod) { this.compressionMethod = compressionMethod; }

    public double getCompressionRatio() {
        if (originalSize == 0) return 1.0;
        return (double) compressedSize / originalSize;
    }

    public String getCompressionPercentage() {
        if (originalSize == 0) return "N/A";
        double savings = (1.0 - getCompressionRatio()) * 100;
        return String.format("%.1f%%", savings);
    }
}
