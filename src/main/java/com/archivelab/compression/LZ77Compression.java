package com.archivelab.compression;

import java.io.*;
import java.util.*;

/**
 * LZ77 COMPRESSION — a dictionary-based sliding-window algorithm.
 *
 * Core idea: instead of encoding every byte individually, look backwards in
 * the data we've already seen (the "sliding window") for a matching sequence.
 * If a match is found, emit a (offset, length) back-reference instead of the
 * raw bytes. This exploits repeated patterns in the data.
 *
 * Data structures used:
 *   - Sliding window: the last MAX_OFFSET bytes of the input act as the dictionary.
 *   - Hash chains (hash table + circular linked lists stored in int arrays):
 *     head[h] is the most recent position whose next 3 bytes hash to h, and
 *     prev[p % WINDOW_SIZE] is the previous position with the same hash.
 *     Only positions that can possibly match are inspected.
 *   - BitOutputStream/BitInputStream: custom bit-level I/O for compact encoding.
 *
 * Token encoding (bit-level):
 *   - Literal:  flag=0 (1 bit) + byte value (8 bits)        = 9 bits
 *   - Match:    flag=1 (1 bit) + offset (12 bits) + length-3 (4 bits) = 17 bits
 *   A match uses 17 bits for 3-18 bytes, so matches >= 3 bytes always save space.
 *
 * Time complexity (n = input size, w = window size, L = max match length):
 *   - Compression:   O(n * w * L) worst case (every position shares one hash),
 *     close to O(n) on typical data because the chains are short.
 *   - Decompression: O(n), each output byte is produced exactly once.
 *
 * Space complexity:  O(w) working memory for the hash chains, plus O(n) output
 *
 * Best for: data with repeated patterns (text, logs, source code).
 * Worst case: random/incompressible data — every byte becomes a 9-bit literal
 * (12.5% size increase).
 */
public class LZ77Compression implements CompressionAlgorithm {

    // WINDOW_SIZE: size of the circular chain table (a power of two).
    private static final int WINDOW_SIZE = 4096;
    // MAX_OFFSET: farthest back-reference. The offset field is 12 bits wide, so the
    // largest value it can hold is 4095 (4096 would be written as 0).
    private static final int MAX_OFFSET = WINDOW_SIZE - 1;
    private static final int MIN_MATCH = 3;
    // MAX_MATCH: 18 bytes, stored as length-3 in 4 bits (0-15 -> 3-18)
    private static final int MAX_MATCH = 18;
    private static final int HASH_BITS = 13;

    @Override
    public String getName() {
        return "LZ77";
    }

    @Override
    public byte[] compress(byte[] data) {
        if (data.length == 0) {
            return new byte[0];
        }

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             DataOutputStream dos = new DataOutputStream(baos)) {

            // Store original length so decompressor knows the expected output size
            dos.writeInt(data.length);

            // head[h]  = latest position with hash h (-1 = none)
            // prev[i]  = position before (i) that had the same hash, stored circularly
            int[] head = new int[1 << HASH_BITS];
            int[] prev = new int[WINDOW_SIZE];
            Arrays.fill(head, -1);

            BitOutputStream bitOut = new BitOutputStream(dos);
            int pos = 0;

            // --- MAIN COMPRESSION LOOP ---
            // For each position, walk the chain of earlier positions that start with
            // the same hash, newest first, and keep the longest match.
            while (pos < data.length) {
                int bestOffset = 0;
                int bestLength = 0;
                int maxLength = Math.min(MAX_MATCH, data.length - pos);

                if (maxLength >= MIN_MATCH) {
                    int candidate = head[hash(data, pos)];
                    while (candidate >= 0 && pos - candidate <= MAX_OFFSET) {
                        int length = 0;
                        while (length < maxLength && data[candidate + length] == data[pos + length]) {
                            length++;
                        }
                        if (length > bestLength) {
                            bestLength = length;
                            bestOffset = pos - candidate;
                            if (length == maxLength) break; // cannot do better
                        }
                        candidate = prev[candidate % WINDOW_SIZE];
                    }
                }

                // A match token costs 17 bits; 3 literal bytes cost 27 bits.
                // So matches of 3+ bytes always save space.
                int step;
                if (bestLength >= MIN_MATCH) {
                    bitOut.writeBit(1);
                    bitOut.writeBits(bestOffset, 12);
                    bitOut.writeBits(bestLength - MIN_MATCH, 4);
                    step = bestLength;
                } else {
                    bitOut.writeBit(0);
                    bitOut.writeBits(Byte.toUnsignedInt(data[pos]), 8);
                    step = 1;
                }

                // Register every position we pass over so later data can match it.
                for (int end = pos + step; pos < end; pos++) {
                    if (pos + MIN_MATCH <= data.length) {
                        int h = hash(data, pos);
                        prev[pos % WINDOW_SIZE] = head[h];
                        head[h] = pos;
                    }
                }
            }
            bitOut.flush(); // write any remaining bits in the buffer

            return baos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException("LZ77 compression failed", e);
        }
    }

    // Multiplicative hash of the 3 bytes starting at position p.
    private static int hash(byte[] d, int p) {
        int key = (Byte.toUnsignedInt(d[p]) << 16)
                | (Byte.toUnsignedInt(d[p + 1]) << 8)
                | Byte.toUnsignedInt(d[p + 2]);
        return (key * 0x9E3779B1) >>> (32 - HASH_BITS);
    }

    /**
     * Decompression: reads the bit stream token-by-token and reconstructs
     * the original data. For each token:
     *   - Literal (flag=0): read 8 bits and write that byte.
     *   - Match (flag=1): read offset and length, then copy bytes from the
     *     already-reconstructed output (the implicit sliding window).
     *
     * This is O(n) because each output byte is produced exactly once.
     */
    @Override
    public byte[] decompress(byte[] compressedData) {
        if (compressedData.length == 0) {
            return new byte[0];
        }

        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(compressedData))) {

            int originalLength = dis.readInt();
            byte[] result = new byte[originalLength];
            int pos = 0;

            BitInputStream bitIn = new BitInputStream(dis);

            while (pos < originalLength) {
                // Read the 1-bit flag to determine token type
                int flag = bitIn.readBit();
                if (flag == -1) break; // end of stream

                if (flag == 1) {
                    // Match token: copy 'length' bytes from 'offset' positions back
                    int offset = bitIn.readBits(12);
                    int length = bitIn.readBits(4) + 3; // add back the 3 we subtracted
                    int start = pos - offset;
                    // Copy byte-by-byte (not System.arraycopy) because source and
                    // destination can overlap — this is how LZ77 handles run-length
                    // patterns like "ABCABCABC" with a single back-reference
                    for (int i = 0; i < length && pos < originalLength; i++) {
                        result[pos++] = result[start + i];
                    }
                } else {
                    // Literal token: read one raw byte
                    int literal = bitIn.readBits(8);
                    result[pos++] = (byte) literal;
                }
            }

            return result;
        } catch (IOException e) {
            throw new RuntimeException("LZ77 decompression failed", e);
        }
    }

    /**
     * BitOutputStream — writes individual bits into a byte stream.
     *
     * Accumulates bits in an 8-bit buffer. When the buffer is full (8 bits),
     * it flushes one byte to the underlying stream. On flush(), any remaining
     * bits are left-aligned and padded with zeros.
     *
     * This is essential because our token sizes (9 bits, 17 bits) don't align
     * to byte boundaries — without bit-level I/O we'd waste significant space.
     */
    private static class BitOutputStream {
        private final DataOutputStream out;
        private int buffer;      // holds up to 8 bits waiting to be written
        private int bitsInBuffer; // how many bits are currently in the buffer

        BitOutputStream(DataOutputStream out) {
            this.out = out;
        }

        // Write a single bit (0 or 1) into the buffer
        void writeBit(int bit) throws IOException {
            buffer = (buffer << 1) | (bit & 1); // shift left and insert new bit
            bitsInBuffer++;
            if (bitsInBuffer == 8) {
                out.writeByte(buffer); // buffer full — flush one byte
                buffer = 0;
                bitsInBuffer = 0;
            }
        }

        // Write multiple bits from an integer, most-significant bit first
        void writeBits(int value, int numBits) throws IOException {
            for (int i = numBits - 1; i >= 0; i--) {
                writeBit((value >> i) & 1);
            }
        }

        // Flush remaining bits (pad with zeros to complete the last byte)
        void flush() throws IOException {
            if (bitsInBuffer > 0) {
                buffer <<= (8 - bitsInBuffer); // left-align remaining bits
                out.writeByte(buffer);
                buffer = 0;
                bitsInBuffer = 0;
            }
        }
    }

    /**
     * BitInputStream — reads individual bits from a byte stream.
     *
     * Reads one byte at a time into a buffer and dispenses bits from the
     * most-significant end. This mirrors BitOutputStream so the same bit
     * order is preserved during compression and decompression.
     */
    private static class BitInputStream {
        private final DataInputStream in;
        private int buffer;   // current byte being read from
        private int bitsLeft; // how many unread bits remain in the buffer

        BitInputStream(DataInputStream in) {
            this.in = in;
        }

        // Read a single bit; returns -1 at end of stream
        int readBit() throws IOException {
            if (bitsLeft == 0) {
                try {
                    buffer = in.readUnsignedByte(); // load next byte
                } catch (EOFException e) {
                    return -1;
                }
                bitsLeft = 8;
            }
            bitsLeft--;
            return (buffer >> bitsLeft) & 1; // extract the next most-significant bit
        }

        // Read multiple bits and assemble them into an integer
        int readBits(int numBits) throws IOException {
            int value = 0;
            for (int i = 0; i < numBits; i++) {
                int bit = readBit();
                if (bit == -1) return -1;
                value = (value << 1) | bit;
            }
            return value;
        }
    }
}
