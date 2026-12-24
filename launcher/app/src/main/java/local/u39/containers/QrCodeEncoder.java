package local.u39.containers;

import java.nio.charset.StandardCharsets;

/**
 * Pure-Java zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..4).
 * Supports UTF-8 payloads up to 78 bytes (sufficient for LAN service endpoints).
 */
final class QrCodeEncoder {
    private QrCodeEncoder() {}

    // Version 1..4 parameters for Error Correction Level L (single block each):
    // size, totalDataCodewords, ecCodewords, alignmentCenter (-1 if none)
    private static final int[] V_SIZE = {0, 21, 25, 29, 33};
    private static final int[] V_DATA_CW = {0, 19, 34, 55, 80};
    private static final int[] V_EC_CW = {0, 7, 10, 15, 20};
    private static final int[] V_ALIGN = {0, -1, 18, 22, 26};
    // Format info bits for ECC Level L (01) and Mask 0 (000): 01000 -> BCH(15,5) ^ 0x5412 = 0x77C4
    private static final int FORMAT_L_MASK0 = 0x77C4;

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    /** Encodes text into a square boolean matrix (true = dark module). */
    static boolean[][] encode(String text) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("QR payload must not be empty");
        }
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        int ver = chooseVersion(payload.length);
        if (ver < 0) {
            throw new IllegalArgumentException("QR payload too long (" + payload.length + " bytes, max 78)");
        }
        int size = V_SIZE[ver];
        int dataCwCount = V_DATA_CW[ver];
        int ecCwCount = V_EC_CW[ver];

        byte[] dataCw = buildDataCodewords(payload, dataCwCount);
        byte[] ecCw = computeReedSolomon(dataCw, ecCwCount);
        byte[] allCw = new byte[dataCwCount + ecCwCount];
        System.arraycopy(dataCw, 0, allCw, 0, dataCwCount);
        System.arraycopy(ecCw, 0, allCw, dataCwCount, ecCwCount);

        boolean[][] modules = new boolean[size][size];
        boolean[][] isFunction = new boolean[size][size];

        drawFinderPattern(modules, isFunction, 0, 0);
        drawFinderPattern(modules, isFunction, size - 7, 0);
        drawFinderPattern(modules, isFunction, 0, size - 7);
        drawTimingPatterns(modules, isFunction, size);
        if (V_ALIGN[ver] > 0) {
            drawAlignmentPattern(modules, isFunction, V_ALIGN[ver], V_ALIGN[ver]);
        }
        // Dark module
        setFunction(modules, isFunction, 4 * ver + 9, 8, true);
        // Reserve format info areas before placing data bits
        reserveFormatAreas(isFunction, size);
        // Place data + ECC bits in upward/downward 2-column zigzag
        placeDataBits(modules, isFunction, size, allCw);
        // Apply Mask 0: (r + c) % 2 == 0 on non-function modules
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (!isFunction[r][c] && ((r + c) & 1) == 0) {
                    modules[r][c] = !modules[r][c];
                }
            }
        }
        // Draw format info for Level L, Mask 0
        drawFormatBits(modules, size, FORMAT_L_MASK0);
        return modules;
    }

    private static int chooseVersion(int byteLen) {
        for (int v = 1; v <= 4; v++) {
            if (byteLen + 2 <= V_DATA_CW[v]) return v;
        }
        return -1;
    }

    private static byte[] buildDataCodewords(byte[] payload, int dataCwCount) {
        int totalBits = dataCwCount * 8;
        int[] bits = new int[totalBits];
        int pos = 0;
        pos = appendBits(bits, pos, 0b0100, 4);
        pos = appendBits(bits, pos, payload.length, 8);
        for (byte b : payload) {
            pos = appendBits(bits, pos, b & 0xFF, 8);
        }
        int term = Math.min(4, totalBits - pos);
        pos += term;
        while ((pos & 7) != 0) pos++;

        byte[] cw = new byte[dataCwCount];
        int cwIdx = 0;
        for (int i = 0; i < pos; i += 8) {
            int val = 0;
            for (int b = 0; b < 8; b++) val = (val << 1) | bits[i + b];
            cw[cwIdx++] = (byte) val;
        }
        int pad = 0;
        while (cwIdx < dataCwCount) {
            cw[cwIdx++] = (byte) ((pad++ & 1) == 0 ? 0xEC : 0x11);
        }
        return cw;
    }

    private static int appendBits(int[] bits, int pos, int val, int len) {
        for (int i = len - 1; i >= 0; i--) {
            bits[pos++] = (val >>> i) & 1;
        }
        return pos;
    }

    private static byte[] computeReedSolomon(byte[] data, int ecLen) {
        int[] gen = new int[]{1};
        for (int i = 0; i < ecLen; i++) {
            gen = polyMul(gen, new int[]{1, GF_EXP[i]});
        }
        int[] rem = new int[ecLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < ecLen; j++) {
                    rem[j] ^= gfMul(gen[j + 1], factor);
                }
            }
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int[] polyMul(int[] a, int[] b) {
        int[] res = new int[a.length + b.length - 1];
        for (int i = 0; i < a.length; i++) {
            for (int j = 0; j < b.length; j++) {
                res[i + j] ^= gfMul(a[i], b[j]);
            }
        }
        return res;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static void setFunction(boolean[][] m, boolean[][] fn, int r, int c, boolean dark) {
        if (r < 0 || c < 0 || r >= m.length || c >= m.length) return;
        m[r][c] = dark;
        fn[r][c] = true;
    }

    private static void drawFinderPattern(boolean[][] m, boolean[][] fn, int top, int left) {
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                int r = top + dr;
                int c = left + dc;
                if (r < 0 || c < 0 || r >= m.length || c >= m.length) continue;
                boolean dark = (dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6)
                        && (dr == 0 || dr == 6 || dc == 0 || dc == 6
                        || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
                setFunction(m, fn, r, c, dark);
            }
        }
    }

    private static void drawAlignmentPattern(boolean[][] m, boolean[][] fn, int centerR, int centerC) {
        for (int dr = -2; dr <= 2; dr++) {
            for (int dc = -2; dc <= 2; dc++) {
                boolean dark = Math.max(Math.abs(dr), Math.abs(dc)) != 1;
                setFunction(m, fn, centerR + dr, centerC + dc, dark);
            }
        }
    }

    private static void drawTimingPatterns(boolean[][] m, boolean[][] fn, int size) {
        for (int i = 8; i < size - 8; i++) {
            boolean dark = (i & 1) == 0;
            setFunction(m, fn, 6, i, dark);
            setFunction(m, fn, i, 6, dark);
        }
    }

    private static void reserveFormatAreas(boolean[][] fn, int size) {
        for (int i = 0; i <= 8; i++) {
            fn[8][i] = true;
            fn[i][8] = true;
        }
        for (int i = 0; i < 8; i++) {
            fn[8][size - 1 - i] = true;
            fn[size - 1 - i][8] = true;
        }
    }

    private static void placeDataBits(boolean[][] m, boolean[][] fn, int size, byte[] data) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        boolean upward = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int step = 0; step < size; step++) {
                int r = upward ? (size - 1 - step) : step;
                for (int colOffset = 0; colOffset < 2; colOffset++) {
                    int c = right - colOffset;
                    if (!fn[r][c]) {
                        boolean dark = false;
                        if (bitIdx < totalBits) {
                            dark = (((data[bitIdx >>> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        m[r][c] = dark;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static void drawFormatBits(boolean[][] m, int size, int fmt) {
        for (int i = 0; i <= 5; i++) m[8][i] = ((fmt >>> (14 - i)) & 1) != 0;
        m[8][7] = ((fmt >>> 8) & 1) != 0;
        m[8][8] = ((fmt >>> 7) & 1) != 0;
        m[7][8] = ((fmt >>> 6) & 1) != 0;
        for (int i = 0; i <= 5; i++) m[5 - i][8] = ((fmt >>> (5 - i)) & 1) != 0;

        for (int i = 0; i <= 6; i++) m[size - 1 - i][8] = ((fmt >>> (14 - i)) & 1) != 0;
        for (int i = 0; i <= 7; i++) m[8][size - 8 + i] = ((fmt >>> (7 - i)) & 1) != 0;
    }
}
