package local.u39.containers;

import java.nio.charset.StandardCharsets;

/**
 * v6.1 Incremental stateful UTF-8 byte-to-String decoder.
 * Safely buffers incomplete 2/3/4-byte UTF-8 sequences across arbitrary TCP/PTY read chunk
 * boundaries and recovers immediately from malformed bytes without dropping subsequent ASCII/ESC.
 */
final class Utf8StreamDecoder {
    private final byte[] buf = new byte[4];
    private int len = 0;
    private int expected = 0;

    synchronized String decode(byte[] data, int offset, int length) {
        if (data == null || length <= 0) return "";
        int end = Math.min(data.length, offset + length);
        StringBuilder out = new StringBuilder(length);
        for (int i = Math.max(0, offset); i < end; i++) {
            int b = data[i] & 0xff;
            if (expected > 0) {
                if ((b & 0xc0) == 0x80) {
                    buf[len++] = (byte) b;
                    if (len == expected) {
                        out.append(new String(buf, 0, len, StandardCharsets.UTF_8));
                        len = 0;
                        expected = 0;
                    }
                    continue;
                } else {
                    // Malformed/truncated lead sequence: emit replacement and re-process current byte b!
                    out.append('\ufffd');
                    len = 0;
                    expected = 0;
                }
            }
            if (b < 0x80) {
                out.append((char) b);
            } else if (b >= 0xc2 && b <= 0xdf) {
                buf[0] = (byte) b;
                len = 1;
                expected = 2;
            } else if (b >= 0xe0 && b <= 0xef) {
                buf[0] = (byte) b;
                len = 1;
                expected = 3;
            } else if (b >= 0xf0 && b <= 0xf4) {
                buf[0] = (byte) b;
                len = 1;
                expected = 4;
            } else {
                // Invalid standalone continuation byte or overlong/out-of-range lead byte
                out.append('\ufffd');
            }
        }
        return out.toString();
    }

    synchronized String flushIncomplete() {
        if (expected > 0) {
            len = 0;
            expected = 0;
            return "\ufffd";
        }
        return "";
    }

    synchronized void reset() {
        len = 0;
        expected = 0;
    }
}
