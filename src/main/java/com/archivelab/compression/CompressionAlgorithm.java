package com.archivelab.compression;

public interface CompressionAlgorithm {

    String getName();

    byte[] compress(byte[] data);

    byte[] decompress(byte[] compressedData);
}
