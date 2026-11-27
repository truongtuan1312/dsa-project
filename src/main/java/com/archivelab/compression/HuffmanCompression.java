package com.archivelab.compression;

import java.io.*;
import java.util.*;

/**
 * HUFFMAN CODING — a greedy, optimal prefix-free compression algorithm.
 *
 * Core idea: assign shorter bit codes to frequently occurring bytes and longer
 * codes to rare bytes. Because the codes are prefix-free (no code is a prefix
 * of another), the encoded stream can be decoded unambiguously left-to-right.
 *
 * Data structure used: a MIN-HEAP (PriorityQueue) to always merge the two
 * lowest-frequency nodes first — this greedy choice produces a provably
 * optimal prefix code (Shannon's source coding theorem).
 *
 * Time complexity:
 *   - Building frequency table:  O(n)         where n = input bytes
 *   - Building Huffman tree:     O(k log k)   where k = unique symbols (<=256)
 *   - Encoding all bytes:        O(n)         one table lookup per byte
 *   - Overall:                   O(n + k log k) ≈ O(n) since k <= 256
 *
 * Space complexity: O(n) for the encoded output + O(k) for the tree and code table
 *
 * Compressed format layout:
 *   [originalLength: 4B] [uniqueSymbols: 2B]
 *   [for each symbol: byte(1B), codeLength(1B), codeValue(4B)]
 *   [paddingBits: 1B] [encoded payload bytes...]
 */
public class HuffmanCompression implements CompressionAlgorithm {

    @Override
    public String getName() {
        return "Huffman";
    }

    /**
     * Inner class representing a node in the Huffman binary tree.
     * - Leaf nodes store a byte value and its frequency.
     * - Internal nodes store the combined frequency of their children.
     * Implements Comparable so the PriorityQueue (min-heap) can order nodes
     * by ascending frequency — the greedy property of Huffman's algorithm.
     */
    private static class Node implements Comparable<Node> {
        int frequency;
        byte value;
        Node left, right;

        // Leaf node constructor — holds one symbol and its count
        Node(byte value, int frequency) {
            this.value = value;
            this.frequency = frequency;
        }

        // Internal node constructor — merges two subtrees; frequency = sum of children
        Node(Node left, Node right) {
            this.left = left;
            this.right = right;
            this.frequency = left.frequency + right.frequency;
        }

        boolean isLeaf() {
            return left == null && right == null;
        }

        @Override
        public int compareTo(Node other) {
            // Primary sort: lower frequency first (greedy: merge cheapest nodes)
            int cmp = Integer.compare(this.frequency, other.frequency);
            if (cmp != 0) return cmp;
            // Tie-breaker: by byte value, so the tree is deterministic
            return Integer.compare(Byte.toUnsignedInt(this.value), Byte.toUnsignedInt(other.value));
        }
    }

    @Override
    public byte[] compress(byte[] data) {
        // Edge case: empty input produces a 4-byte header with originalLength = 0
        if (data.length == 0) {
            return new byte[]{0, 0, 0, 0};
        }

        // --- STEP 1: Build frequency table ---
        // Count how many times each byte value (0-255) appears in the input.
        // This is O(n) — one pass over the entire input.
        int[] freq = new int[256];
        for (byte b : data) {
            freq[Byte.toUnsignedInt(b)]++;
        }

        // --- STEP 2: Build the Huffman tree using a min-heap (PriorityQueue) ---
        // Insert one leaf node per unique symbol. The PriorityQueue keeps them
        // sorted by frequency so we always merge the two rarest symbols first.
        PriorityQueue<Node> pq = new PriorityQueue<>();
        for (int i = 0; i < 256; i++) {
            if (freq[i] > 0) {
                pq.add(new Node((byte) i, freq[i]));
            }
        }

        // Special case: if only one unique symbol exists (e.g., "AAAA"), we need
        // at least two nodes to form a valid binary tree with a 1-bit code.
        if (pq.size() == 1) {
            Node single = pq.poll();
            pq.add(new Node(single, new Node((byte) 0, 0)));
        }

        // Greedy merge loop: repeatedly take the two lowest-frequency nodes,
        // combine them into a parent, and re-insert. This runs O(k log k) times.
        // When only one node remains, it is the root of the Huffman tree.
        while (pq.size() > 1) {
            Node left = pq.poll();   // smallest frequency
            Node right = pq.poll();  // second smallest
            pq.add(new Node(left, right)); // parent frequency = left + right
        }

        // --- STEP 3: Generate prefix codes by traversing the tree ---
        // Left edge = '0', right edge = '1'. Each leaf's path from root = its code.
        // Stored in a HashMap for O(1) lookup during encoding.
        Node root = pq.poll();
        Map<Byte, String> codeTable = new HashMap<>();
        buildCodes(root, "", codeTable);

        // --- STEP 4: Write the compressed output ---
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             DataOutputStream dos = new DataOutputStream(baos)) {

            // Write original length so decompressor knows when to stop
            dos.writeInt(data.length);

            // Write the code table (needed for decompression to rebuild the mapping)
            // Format: [symbol(1B)] [codeLength(1B)] [codeValue(4B)] per symbol
            int uniqueSymbols = codeTable.size();
            dos.writeShort(uniqueSymbols);
            for (Map.Entry<Byte, String> entry : codeTable.entrySet()) {
                dos.writeByte(entry.getKey());
                String code = entry.getValue();
                dos.writeByte(code.length());
                // Store the code bits as an integer for compact representation
                int codeInt = Integer.parseInt(code, 2);
                dos.writeInt(codeInt);
            }

            // --- STEP 5: Encode the input data ---
            // Replace each byte with its variable-length Huffman code.
            // Frequent bytes get short codes, rare bytes get long codes.
            StringBuilder bitString = new StringBuilder();
            for (byte b : data) {
                bitString.append(codeTable.get(b));
            }

            // Pad to a full byte boundary — bits must be byte-aligned for storage.
            // We record how many padding bits were added so decompressor can ignore them.
            int totalBits = bitString.length();
            int paddingBits = (8 - (totalBits % 8)) % 8;
            dos.writeByte(paddingBits);

            for (int i = 0; i < paddingBits; i++) {
                bitString.append('0');
            }

            // Convert the bit string to actual bytes and write to output
            byte[] encodedBytes = new byte[bitString.length() / 8];
            for (int i = 0; i < encodedBytes.length; i++) {
                String byteStr = bitString.substring(i * 8, i * 8 + 8);
                encodedBytes[i] = (byte) Integer.parseInt(byteStr, 2);
            }
            dos.write(encodedBytes);

            dos.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            throw new RuntimeException("Compression failed", e);
        }
    }

    /**
     * Recursively traverse the Huffman tree to build the code table.
     * - Going left appends '0' to the current code.
     * - Going right appends '1' to the current code.
     * - At a leaf, the accumulated string is that symbol's prefix code.
     *
     * This guarantees the prefix-free property: no code is a prefix of another,
     * because codes are only assigned at leaves (never at internal nodes).
     */
    private void buildCodes(Node node, String code, Map<Byte, String> table) {
        if (node.isLeaf()) {
            table.put(node.value, code.isEmpty() ? "0" : code);
            return;
        }
        buildCodes(node.left, code + "0", table);
        buildCodes(node.right, code + "1", table);
    }

    /**
     * Decompression: reads the code table from the header, then decodes the
     * bit stream by matching accumulated bits against known codes.
     *
     * Time complexity: O(n * maxCodeLength) in the worst case, but typically
     * close to O(n) because frequent symbols have short codes.
     */
    @Override
    public byte[] decompress(byte[] compressedData) {
        if (compressedData.length <= 4) {
            return new byte[0];
        }

        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(compressedData))) {

            // Read original length to know how many bytes to reconstruct
            int originalLength = dis.readInt();
            if (originalLength == 0) {
                return new byte[0];
            }

            // Rebuild the decode table: maps bit-string -> original byte
            // This is the reverse of the code table used during compression
            int uniqueSymbols = dis.readUnsignedShort();
            Map<String, Byte> decodeTable = new HashMap<>();
            for (int i = 0; i < uniqueSymbols; i++) {
                byte symbol = dis.readByte();
                int codeLength = dis.readUnsignedByte();
                int codeInt = dis.readInt();
                // Convert integer back to a binary string with leading zeros preserved
                String code = Integer.toBinaryString(codeInt);
                while (code.length() < codeLength) {
                    code = "0" + code;
                }
                decodeTable.put(code, symbol);
            }

            int paddingBits = dis.readUnsignedByte();

            // Read all remaining bytes as the encoded payload
            byte[] encodedBytes = dis.readAllBytes();

            // Convert bytes back to a bit string for decoding
            StringBuilder bitString = new StringBuilder();
            for (byte b : encodedBytes) {
                String bits = Integer.toBinaryString(Byte.toUnsignedInt(b));
                while (bits.length() < 8) {
                    bits = "0" + bits;
                }
                bitString.append(bits);
            }

            // Exclude the padding bits that were added during compression
            int usefulBits = bitString.length() - paddingBits;

            // Decode: read bits one-by-one, accumulate into a code, and when
            // the accumulated bits match a code in the table, emit that symbol.
            // The prefix-free property guarantees exactly one match at each point.
            byte[] result = new byte[originalLength];
            int resultIndex = 0;
            StringBuilder currentCode = new StringBuilder();
            for (int i = 0; i < usefulBits && resultIndex < originalLength; i++) {
                currentCode.append(bitString.charAt(i));
                Byte symbol = decodeTable.get(currentCode.toString());
                if (symbol != null) {
                    result[resultIndex++] = symbol;
                    currentCode.setLength(0); // reset for next symbol
                }
            }

            return result;
        } catch (IOException e) {
            throw new RuntimeException("Decompression failed", e);
        }
    }

    /**
     * Utility: returns the Huffman code table for a given input.
     * Useful for the GUI to display each symbol's assigned code.
     */
    public Map<Byte, String> getCodeTable(byte[] data) {
        if (data.length == 0) return Collections.emptyMap();

        int[] freq = new int[256];
        for (byte b : data) {
            freq[Byte.toUnsignedInt(b)]++;
        }

        PriorityQueue<Node> pq = new PriorityQueue<>();
        for (int i = 0; i < 256; i++) {
            if (freq[i] > 0) {
                pq.add(new Node((byte) i, freq[i]));
            }
        }

        if (pq.size() == 1) {
            Node single = pq.poll();
            pq.add(new Node(single, new Node((byte) 0, 0)));
        }

        while (pq.size() > 1) {
            pq.add(new Node(pq.poll(), pq.poll()));
        }

        Map<Byte, String> codeTable = new HashMap<>();
        buildCodes(pq.poll(), "", codeTable);
        return codeTable;
    }

    /**
     * Utility: returns the frequency of each byte value (0-255) in the input.
     * Useful for the GUI to display the frequency distribution.
     */
    public int[] getFrequencyTable(byte[] data) {
        int[] freq = new int[256];
        for (byte b : data) {
            freq[Byte.toUnsignedInt(b)]++;
        }
        return freq;
    }
}
