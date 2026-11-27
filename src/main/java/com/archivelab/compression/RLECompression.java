package com.archivelab.compression;

import java.io.*;

/**
 * RUN-LENGTH ENCODING (RLE) — the simplest lossless compression algorithm.
 *
 * Core idea: replace consecutive runs of the same byte with a (count, value)
 * pair. For example, "AAAAAABBB" → (6,A)(3,B) = 4 bytes instead of 9.
 *
 * Data structure: none beyond sequential byte arrays — RLE is a pure streaming
 * algorithm that processes input left-to-right in a single pass.
 *
 * Encoded format: pairs of [runLength(1B), value(1B)] written sequentially.
 *   - runLength is 1-255 (unsigned byte), so long runs are split into chunks of 255.
 *   - Each pair costs 2 bytes, so a run must be >= 3 bytes to actually save space.
 *
 * Time complexity:
 *   - Compression:   O(n)   single pass over input
 *   - Decompression: O(n)   single pass over compressed data
 *
 * Space complexity: O(n) for the output buffer
 *
 * Best case:  highly repetitive data (e.g., "AAAAAA...") → approaches 256:1 ratio.
 * Worst case: alternating bytes with no runs (e.g., "ABABABAB...") → output is
 *             2x the input size (each byte becomes a (1, value) pair).
 *
 * RLE is included in this project to contrast with Huffman and LZ77:
 *   - Huffman exploits frequency skew (some bytes appear more than others)
 *   - LZ77 exploits repeated patterns (substrings that appear multiple times)
 *   - RLE exploits consecutive repetition (the same byte repeated in a row)
 * Comparing all three on the same input shows which type of redundancy dominates.
 */
public class RLECompression implements CompressionAlgorithm {

    @Override
    public String getName() {
        return "RLE";
    }

    @Override
    public byte[] compress(byte[] data) {
        if (data.length == 0) {
            return new byte[0];
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            int i = 0;
            while (i < data.length) {
                byte current = data[i];
                int runLength = 1;

                // Count how many consecutive bytes are the same as 'current'.
                // Cap at 255 because runLength must fit in one unsigned byte.
                while (i + runLength < data.length
                        && data[i + runLength] == current
                        && runLength < 255) {
                    runLength++;
                }

                // Write the (count, value) pair
                baos.write(runLength);  // how many times this byte repeats (1-255)
                baos.write(current);    // the byte value itself

                i += runLength; // advance past the entire run
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException("RLE compression failed", e);
        }
    }

    /**
     * Decompression: read (count, value) pairs and expand each into 'count'
     * copies of 'value'. This perfectly reverses the compression.
     */
    @Override
    public byte[] decompress(byte[] compressedData) {
        if (compressedData.length == 0) {
            return new byte[0];
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             DataInputStream dis = new DataInputStream(new ByteArrayInputStream(compressedData))) {

            // Read pairs until fewer than 2 bytes remain
            while (dis.available() >= 2) {
                int runLength = dis.readUnsignedByte();  // count (1-255)
                byte value = dis.readByte();             // the byte to repeat

                // Write 'runLength' copies of 'value' to reconstruct the original run
                for (int j = 0; j < runLength; j++) {
                    baos.write(value);
                }
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException("RLE decompression failed", e);
        }
    }
}
