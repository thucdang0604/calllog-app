package com.example.call_log_manager;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Pure-Java ISO/IEC 18004 QR Code matrix encoder (Byte mode, ECC Level M, Versions 1–10).
 * Zero external dependencies — generates standard scannable QR matrices for offline VietQR payloads.
 */
final class QrCodeMatrixEncoder {
    static final int MIN_VERSION = 1;
    static final int MAX_VERSION = 10;

    // ECC Level M format indicator bits per ISO/IEC 18004 Table 25: L=01, M=00, Q=11, H=10
    private static final int ECC_FORMAT_BITS_M = 0;
    private static final int FORMAT_BCH_POLY = 0x537;
    private static final int FORMAT_MASK = 0x5412;
    private static final int VERSION_BCH_POLY = 0x1F25;
    private static final int GF_POLY = 0x11D;

    // ISO/IEC 18004 Table 9 for ECC Level M, indexed by version [1..10]
    // {totalCodewords, dataCodewords, eccPerBlock, group1Blocks, group1DataLen, group2Blocks, group2DataLen}
    private static final int[][] VERSION_ECC_M = {
        null, // index 0 unused
        { 26,  16, 10, 1, 16, 0,  0}, // V1  (21x21) - up to 14 bytes
        { 44,  28, 16, 1, 28, 0,  0}, // V2  (25x25) - up to 26 bytes
        { 70,  44, 26, 1, 44, 0,  0}, // V3  (29x29) - up to 42 bytes
        {100,  64, 18, 2, 32, 0,  0}, // V4  (33x33) - up to 62 bytes
        {134,  86, 24, 2, 43, 0,  0}, // V5  (37x37) - up to 84 bytes
        {172, 108, 16, 4, 27, 0,  0}, // V6  (41x41) - up to 106 bytes
        {196, 124, 18, 4, 31, 0,  0}, // V7  (45x45) - up to 122 bytes
        {242, 154, 22, 2, 38, 2, 39}, // V8  (49x49) - up to 152 bytes
        {292, 182, 22, 3, 36, 2, 37}, // V9  (53x53) - up to 180 bytes
        {346, 216, 26, 4, 43, 1, 44}, // V10 (57x57) - up to 213 bytes
    };

    // ISO/IEC 18004 Annex E Table E.1 alignment pattern center coordinates [1..10]
    private static final int[][] ALIGNMENT_POSITIONS = {
        null,
        {},               // V1
        {6, 18},          // V2
        {6, 22},          // V3
        {6, 26},          // V4
        {6, 30},          // V5
        {6, 34},          // V6
        {6, 22, 38},      // V7
        {6, 24, 42},      // V8
        {6, 26, 46},      // V9
        {6, 28, 50},      // V10
    };

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int value = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = value;
            GF_LOG[value] = i;
            value <<= 1;
            if ((value & 0x100) != 0) {
                value ^= GF_POLY;
            }
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    private QrCodeMatrixEncoder() {}

    /**
     * Encodes a UTF-8 string into a square QR module matrix ({@code true} = dark module).
     */
    static boolean[][] encode(String payload) {
        if (payload == null) {
            throw new IllegalArgumentException("QR payload cannot be null");
        }
        return encode(payload.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Encodes raw bytes in ISO/IEC 18004 Byte Mode at ECC Level M (Versions 1–10).
     */
    static boolean[][] encode(byte[] payloadBytes) {
        if (payloadBytes == null) {
            throw new IllegalArgumentException("QR payload bytes cannot be null");
        }
        int version = selectVersionForByteCount(payloadBytes.length);
        int size = 17 + 4 * version;

        byte[] dataCodewords = buildByteModeDataCodewords(payloadBytes, version);
        byte[] interleavedCodewords = addReedSolomonAndInterleave(dataCodewords, version);

        boolean[][] baseModules = new boolean[size][size];
        boolean[][] isFunction = new boolean[size][size];

        drawFunctionPatterns(baseModules, isFunction, version);
        drawCodewords(baseModules, isFunction, interleavedCodewords);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMatrix = null;

        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = copyMatrix(baseModules);
            applyMask(candidate, isFunction, mask);
            drawFormatBits(candidate, isFunction, mask);
            int penalty = computePenaltyScore(candidate);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
                bestMatrix = candidate;
            }
        }

        // bestMatrix is guaranteed non-null because the loop runs 8 times.
        if (bestMatrix == null) {
            bestMatrix = copyMatrix(baseModules);
            applyMask(bestMatrix, isFunction, bestMask);
            drawFormatBits(bestMatrix, isFunction, bestMask);
        }
        return bestMatrix;
    }

    static int selectVersionForByteCount(int byteCount) {
        if (byteCount < 0) {
            throw new IllegalArgumentException("Negative payload size");
        }
        for (int version = MIN_VERSION; version <= MAX_VERSION; version++) {
            int dataBits = VERSION_ECC_M[version][1] * 8;
            int headerBits = 4 + (version <= 9 ? 8 : 16);
            int maxBytes = (dataBits - headerBits) / 8;
            if (byteCount <= maxBytes) {
                return version;
            }
        }
        throw new IllegalArgumentException(
            "Dữ liệu QR quá dài (" + byteCount + " bytes, tối đa 213 bytes cho Version 10 ECC-M)."
        );
    }

    static int computeFormatBits(int maskPattern) {
        int data = (ECC_FORMAT_BITS_M << 3) | (maskPattern & 0x07);
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >>> 9) & 1) * FORMAT_BCH_POLY);
        }
        return ((data << 10) | rem) ^ FORMAT_MASK;
    }

    static int computeVersionBits(int version) {
        if (version < 7 || version > MAX_VERSION) {
            throw new IllegalArgumentException("Version info applies only to versions 7..10");
        }
        int rem = version;
        for (int i = 0; i < 12; i++) {
            rem = (rem << 1) ^ (((rem >>> 11) & 1) * VERSION_BCH_POLY);
        }
        return (version << 12) | rem;
    }

    static int[] alignmentPositionsForVersion(int version) {
        return Arrays.copyOf(ALIGNMENT_POSITIONS[version], ALIGNMENT_POSITIONS[version].length);
    }

    private static byte[] buildByteModeDataCodewords(byte[] payloadBytes, int version) {
        int dataCodewords = VERSION_ECC_M[version][1];
        int dataBitCapacity = dataCodewords * 8;
        int countBits = version <= 9 ? 8 : 16;

        BitBuffer bits = new BitBuffer(dataBitCapacity);
        // Mode indicator: Byte mode = 0100
        bits.appendBits(0x4, 4);
        // Character count indicator
        bits.appendBits(payloadBytes.length, countBits);
        // Payload bytes
        for (byte b : payloadBytes) {
            bits.appendBits(b & 0xFF, 8);
        }
        // Terminator: up to 4 zero bits
        int terminatorLen = Math.min(4, dataBitCapacity - bits.length);
        bits.appendBits(0, terminatorLen);
        // Pad to byte boundary
        int padToByte = (8 - (bits.length % 8)) % 8;
        bits.appendBits(0, padToByte);
        // Alternating pad codewords 0xEC, 0x11
        int padIndex = 0;
        while (bits.length < dataBitCapacity) {
            bits.appendBits((padIndex++ & 1) == 0 ? 0xEC : 0x11, 8);
        }
        return bits.toByteArray(dataCodewords);
    }

    private static byte[] addReedSolomonAndInterleave(byte[] dataCodewords, int version) {
        int[] spec = VERSION_ECC_M[version];
        int totalCodewords = spec[0];
        int eccPerBlock = spec[2];
        int g1Blocks = spec[3];
        int g1DataLen = spec[4];
        int g2Blocks = spec[5];
        int g2DataLen = spec[6];
        int numBlocks = g1Blocks + g2Blocks;

        byte[] generator = reedSolomonGenerator(eccPerBlock);
        byte[][] dataBlocks = new byte[numBlocks][];
        byte[][] eccBlocks = new byte[numBlocks][];

        int offset = 0;
        for (int b = 0; b < numBlocks; b++) {
            int blockDataLen = b < g1Blocks ? g1DataLen : g2DataLen;
            byte[] blockData = new byte[blockDataLen];
            System.arraycopy(dataCodewords, offset, blockData, 0, blockDataLen);
            offset += blockDataLen;
            dataBlocks[b] = blockData;
            eccBlocks[b] = reedSolomonRemainder(blockData, generator);
        }

        byte[] result = new byte[totalCodewords];
        int out = 0;
        int maxDataLen = Math.max(g1DataLen, g2DataLen);
        for (int i = 0; i < maxDataLen; i++) {
            for (int b = 0; b < numBlocks; b++) {
                if (i < dataBlocks[b].length) {
                    result[out++] = dataBlocks[b][i];
                }
            }
        }
        for (int i = 0; i < eccPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) {
                result[out++] = eccBlocks[b][i];
            }
        }
        return result;
    }

    private static byte[] reedSolomonGenerator(int degree) {
        byte[] poly = new byte[degree];
        poly[degree - 1] = 1; // Leading x^degree term is implicit (=1)
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                int prod = gfMultiply(poly[j] & 0xFF, root);
                if (j + 1 < degree) {
                    prod ^= (poly[j + 1] & 0xFF);
                }
                poly[j] = (byte) prod;
            }
            root = gfMultiply(root, 2);
        }
        return poly;
    }

    private static byte[] reedSolomonRemainder(byte[] data, byte[] generator) {
        int degree = generator.length;
        byte[] rem = new byte[degree];
        for (byte b : data) {
            int factor = (b ^ rem[0]) & 0xFF;
            System.arraycopy(rem, 1, rem, 0, degree - 1);
            rem[degree - 1] = 0;
            if (factor != 0) {
                for (int i = 0; i < degree; i++) {
                    rem[i] = (byte) ((rem[i] & 0xFF) ^ gfMultiply(generator[i] & 0xFF, factor));
                }
            }
        }
        return rem;
    }

    static int gfMultiply(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static void drawFunctionPatterns(
        boolean[][] modules,
        boolean[][] isFunction,
        int version
    ) {
        int size = modules.length;

        // 1. Timing patterns (row 6 and col 6)
        for (int i = 0; i < size; i++) {
            boolean dark = (i % 2 == 0);
            setFunctionModule(modules, isFunction, 6, i, dark);
            setFunctionModule(modules, isFunction, i, 6, dark);
        }

        // 2. Finder patterns + white separators (3 corners)
        drawFinderPattern(modules, isFunction, 3, 3);
        drawFinderPattern(modules, isFunction, 3, size - 4);
        drawFinderPattern(modules, isFunction, size - 4, 3);

        // 3. Alignment patterns
        int[] positions = ALIGNMENT_POSITIONS[version];
        for (int i = 0; i < positions.length; i++) {
            for (int j = 0; j < positions.length; j++) {
                boolean isTopLeft = (i == 0 && j == 0);
                boolean isTopRight = (i == 0 && j == positions.length - 1);
                boolean isBottomLeft = (i == positions.length - 1 && j == 0);
                if (isTopLeft || isTopRight || isBottomLeft) {
                    continue;
                }
                drawAlignmentPattern(modules, isFunction, positions[i], positions[j]);
            }
        }

        // 4. Reserve format information modules + fixed dark module (written properly per mask)
        drawFormatBits(modules, isFunction, 0);

        // 5. Version information blocks for Version 7+
        if (version >= 7) {
            drawVersionBits(modules, isFunction, version);
        }
    }

    private static void drawFinderPattern(
        boolean[][] modules,
        boolean[][] isFunction,
        int centerRow,
        int centerCol
    ) {
        int size = modules.length;
        for (int dr = -4; dr <= 4; dr++) {
            for (int dc = -4; dc <= 4; dc++) {
                int r = centerRow + dr;
                int c = centerCol + dc;
                if (r < 0 || r >= size || c < 0 || c >= size) continue;
                int dist = Math.max(Math.abs(dr), Math.abs(dc));
                boolean dark = (dist != 2 && dist != 4);
                setFunctionModule(modules, isFunction, r, c, dark);
            }
        }
    }

    private static void drawAlignmentPattern(
        boolean[][] modules,
        boolean[][] isFunction,
        int centerRow,
        int centerCol
    ) {
        for (int dr = -2; dr <= 2; dr++) {
            for (int dc = -2; dc <= 2; dc++) {
                int dist = Math.max(Math.abs(dr), Math.abs(dc));
                setFunctionModule(modules, isFunction, centerRow + dr, centerCol + dc, dist != 1);
            }
        }
    }

    private static void drawFormatBits(
        boolean[][] modules,
        boolean[][] isFunction,
        int maskPattern
    ) {
        int size = modules.length;
        int bits = computeFormatBits(maskPattern);

        // First copy around top-left finder:
        // col 8, rows 0..5 -> bits 0..5; (7,8)->bit 6; (8,8)->bit 7; (8,7)->bit 8; row 8, cols 5..0 -> bits 9..14
        for (int i = 0; i <= 5; i++) {
            setFunctionModule(modules, isFunction, i, 8, getBit(bits, i));
        }
        setFunctionModule(modules, isFunction, 7, 8, getBit(bits, 6));
        setFunctionModule(modules, isFunction, 8, 8, getBit(bits, 7));
        setFunctionModule(modules, isFunction, 8, 7, getBit(bits, 8));
        for (int i = 9; i < 15; i++) {
            setFunctionModule(modules, isFunction, 8, 14 - i, getBit(bits, i));
        }

        // Second copy split across top-right and bottom-left finders:
        // row 8, cols size-1..size-8 -> bits 0..7; col 8, rows size-7..size-1 -> bits 8..14
        for (int i = 0; i < 8; i++) {
            setFunctionModule(modules, isFunction, 8, size - 1 - i, getBit(bits, i));
        }
        for (int i = 8; i < 15; i++) {
            setFunctionModule(modules, isFunction, size - 15 + i, 8, getBit(bits, i));
        }
        // Fixed dark module at (4 * version + 9, 8) == (size - 8, 8)
        setFunctionModule(modules, isFunction, size - 8, 8, true);
    }

    private static void drawVersionBits(
        boolean[][] modules,
        boolean[][] isFunction,
        int version
    ) {
        int size = modules.length;
        int bits = computeVersionBits(version);
        for (int i = 0; i < 18; i++) {
            boolean bit = getBit(bits, i);
            int a = size - 11 + (i % 3);
            int b = i / 3;
            // Top-right 6x3 block: row=b (0..5), col=a (size-11..size-9)
            setFunctionModule(modules, isFunction, b, a, bit);
            // Bottom-left 3x6 block: row=a (size-11..size-9), col=b (0..5)
            setFunctionModule(modules, isFunction, a, b, bit);
        }
    }

    private static void drawCodewords(
        boolean[][] modules,
        boolean[][] isFunction,
        byte[] codewords
    ) {
        int size = modules.length;
        int bitIndex = 0;
        int totalBits = codewords.length * 8;
        boolean upward = true;

        for (int rightCol = size - 1; rightCol >= 1; rightCol -= 2) {
            if (rightCol == 6) {
                rightCol = 5; // Skip vertical timing column
            }
            for (int step = 0; step < size; step++) {
                int row = upward ? (size - 1 - step) : step;
                for (int offset = 0; offset < 2; offset++) {
                    int col = rightCol - offset;
                    if (!isFunction[row][col]) {
                        boolean dark = false;
                        if (bitIndex < totalBits) {
                            dark = ((codewords[bitIndex >>> 3] >>> (7 - (bitIndex & 7))) & 1) != 0;
                        }
                        modules[row][col] = dark;
                        bitIndex++;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static void applyMask(boolean[][] modules, boolean[][] isFunction, int mask) {
        int size = modules.length;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (isFunction[r][c]) continue;
                if (shouldInvert(mask, r, c)) {
                    modules[r][c] = !modules[r][c];
                }
            }
        }
    }

    static boolean shouldInvert(int mask, int r, int c) {
        switch (mask) {
            case 0: return (r + c) % 2 == 0;
            case 1: return r % 2 == 0;
            case 2: return c % 3 == 0;
            case 3: return (r + c) % 3 == 0;
            case 4: return ((r / 2) + (c / 3)) % 2 == 0;
            case 5: return ((r * c) % 2) + ((r * c) % 3) == 0;
            case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 == 0;
            case 7: return (((r + c) % 2) + ((r * c) % 3)) % 2 == 0;
            default: throw new IllegalArgumentException("Invalid QR mask pattern: " + mask);
        }
    }

    private static int computePenaltyScore(boolean[][] modules) {
        int size = modules.length;
        int score = 0;
        int[] runHistory = new int[7];

        // Rules 1 & 3 along rows
        for (int r = 0; r < size; r++) {
            boolean runColor = false;
            int runLen = 0;
            Arrays.fill(runHistory, 0);
            for (int c = 0; c < size; c++) {
                if (modules[r][c] == runColor) {
                    runLen++;
                    if (runLen == 5) score += 3;
                    else if (runLen > 5) score += 1;
                } else {
                    addRunHistory(runLen, runHistory, size);
                    if (!runColor) {
                        score += finderPatternCount(runHistory) * 40;
                    }
                    runColor = modules[r][c];
                    runLen = 1;
                }
            }
            score += terminateAndCountFinder(runColor, runLen, runHistory, size) * 40;
        }

        // Rules 1 & 3 along columns
        for (int c = 0; c < size; c++) {
            boolean runColor = false;
            int runLen = 0;
            Arrays.fill(runHistory, 0);
            for (int r = 0; r < size; r++) {
                if (modules[r][c] == runColor) {
                    runLen++;
                    if (runLen == 5) score += 3;
                    else if (runLen > 5) score += 1;
                } else {
                    addRunHistory(runLen, runHistory, size);
                    if (!runColor) {
                        score += finderPatternCount(runHistory) * 40;
                    }
                    runColor = modules[r][c];
                    runLen = 1;
                }
            }
            score += terminateAndCountFinder(runColor, runLen, runHistory, size) * 40;
        }

        // Rule 2: 2x2 blocks of same color
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                boolean color = modules[r][c];
                if (color == modules[r][c + 1]
                    && color == modules[r + 1][c]
                    && color == modules[r + 1][c + 1]) {
                    score += 3;
                }
            }
        }

        // Rule 4: balance of dark and light modules
        int darkCount = 0;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (modules[r][c]) darkCount++;
            }
        }
        int total = size * size;
        int k = Math.abs(darkCount * 20 - total * 10) / total;
        score += k * 10;
        return score;
    }

    private static int terminateAndCountFinder(
        boolean currentRunColor,
        int currentRunLen,
        int[] runHistory,
        int size
    ) {
        if (currentRunColor) {
            addRunHistory(currentRunLen, runHistory, size);
            currentRunLen = 0;
        }
        currentRunLen += size; // White border outside matrix
        addRunHistory(currentRunLen, runHistory, size);
        return finderPatternCount(runHistory);
    }

    private static int finderPatternCount(int[] h) {
        int n = h[1];
        if (n <= 0) return 0;
        boolean core = h[2] == n && h[3] == 3 * n && h[4] == n && h[5] == n;
        if (!core) return 0;
        int count = 0;
        if (h[0] >= 4 * n && h[6] >= n) count++;
        if (h[6] >= 4 * n && h[0] >= n) count++;
        return count;
    }

    private static void addRunHistory(int runLen, int[] history, int size) {
        if (history[0] == 0) {
            runLen += size; // White quiet-zone border preceding row/column
        }
        System.arraycopy(history, 0, history, 1, history.length - 1);
        history[0] = runLen;
    }

    private static void setFunctionModule(
        boolean[][] modules,
        boolean[][] isFunction,
        int row,
        int col,
        boolean dark
    ) {
        modules[row][col] = dark;
        isFunction[row][col] = true;
    }

    private static boolean getBit(int value, int bitIndex) {
        return ((value >>> bitIndex) & 1) != 0;
    }

    private static boolean[][] copyMatrix(boolean[][] source) {
        boolean[][] copy = new boolean[source.length][];
        for (int i = 0; i < source.length; i++) {
            copy[i] = Arrays.copyOf(source[i], source[i].length);
        }
        return copy;
    }

    private static final class BitBuffer {
        private final byte[] bytes;
        private int length;

        BitBuffer(int bitCapacity) {
            this.bytes = new byte[(bitCapacity + 7) / 8];
            this.length = 0;
        }

        void appendBits(int value, int bitCount) {
            for (int i = bitCount - 1; i >= 0; i--) {
                boolean bit = ((value >>> i) & 1) != 0;
                if (bit) {
                    bytes[length >>> 3] |= (byte) (1 << (7 - (length & 7)));
                }
                length++;
            }
        }

        byte[] toByteArray(int expectedLen) {
            return Arrays.copyOf(bytes, expectedLen);
        }
    }
}
