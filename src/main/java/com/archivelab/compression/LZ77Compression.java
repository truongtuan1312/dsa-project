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
 *   - Sliding window (implicit array region): the last WINDOW_SIZE bytes serve
 *     as a dictionary of previously seen content.
 *   - ArrayList of tokens: collects all literal/match tokens before bit-packing.
 *   - BitOutputStream/BitInputStream: custom bit-level I/O for compact encoding.
 *
 * Token encoding (bit-level):
 *   - Literal:  flag=0 (1 bit) + byte value (8 bits)        = 9 bits
 *   - Match:    flag=1 (1 bit) + offset (12 bits) + length-3 (4 bits) = 17 bits
 *   A match uses 17 bits for 3-18 bytes, so matches >= 3 bytes always save space.
 *
 * Time complexity:
 *   - Compression:   O(n * w)    where n = input size, w = WINDOW_SIZE
 *     For each position, we scan up to w bytes backwards looking for the longest match.
 *   - Decompression:  O(n)       single pass, each token is processed in O(1) or O(length)
 *
 * Space complexity:  O(n) for the token list and output buffer
 *
 * Best for: data with repeated patterns (text, logs, source code).
 * Worst case: random/incompressible data — every byte becomes a 9-bit literal
 * (12.5% size increase).
 */
public class LZ77Compression implements CompressionAlgorithm {

    // WINDOW_SIZE: how far back we search for matches (4096 bytes = 12 bits to encode offset)
    private static final int WINDOW_SIZE = 4096;
    // LOOKAHEAD_SIZE: max match length (18 bytes; stored as length-3 in 4 bits: 0-15 → 3-18)
    private static final int LOOKAHEAD_SIZE = 18;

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

            int pos = 0;
            List<int[]> tokens = new ArrayList<>();

            // --- MAIN COMPRESSION LOOP ---
            // For each position in the input, search the sliding window for the
            // longest match. If we find a match >= 3 bytes, emit a back-reference;
            // otherwise emit the byte as a literal.
            while (pos < data.length) {
                int bestOffset = 0;
                int bestLength = 0;

                // Search backwards through the sliding window for the best match.
                // searchStart ensures we don't look further back than WINDOW_SIZE.
                int searchStart = Math.max(0, pos - WINDOW_SIZE);
                for (int i = searchStart; i < pos; i++) {
                    // Try to extend the match starting at position i
                    int length = 0;
                    while (length < LOOKAHEAD_SIZE         // don't exceed max match length
                            && pos + length < data.length  // don't read past end of input
                            && data[i + length] == data[pos + length]) {  // bytes match
                        length++;
                    }
                    // Keep track of the longest match found
                    if (length > bestLength) {
                        bestLength = length;
                        bestOffset = pos - i;  // how far back the match starts
                    }
                }

                // Only use a back-reference if the match is >= 3 bytes.
                // A match token costs 17 bits; 3 literal bytes cost 27 bits.
                // So matches of 3+ bytes always save space.
                if (bestLength >= 3) {
                    // token format: [flag=1, offset, length]
                    tokens.add(new int[]{1, bestOffset, bestLength});
                    pos += bestLength;
                } else {
                    // No good match found — emit the byte as a literal
                    // token format: [flag=0, byteValue, unused]
                    tokens.add(new int[]{0, Byte.toUnsignedInt(data[pos]), 0});
                    pos++;
                }
            }

            // --- BIT-PACKING: write tokens to output at the bit level ---
            // Using individual bits lets us pack tokens more tightly than whole bytes.
            BitOutputStream bitOut = new BitOutputStream(dos);
            for (int[] token : tokens) {
                if (token[0] == 1) {
                    // Match token: 1 flag bit + 12 offset bits + 4 length bits = 17 bits
                    bitOut.writeBit(1);
                    bitOut.writeBits(token[1], 12);       // offset (0-4095)
                    bitOut.writeBits(token[2] - 3, 4);    // length minus 3 (0-15 → 3-18)
                } else {
                    // Literal token: 0 flag bit + 8 value bits = 9 bits
                    bitOut.writeBit(0);
                    bitOut.writeBits(token[1], 8);         // raw byte value
                }
            }
            bitOut.flush(); // write any remaining bits in the buffer

            return baos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException("LZ77 compression failed", e);
        }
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
