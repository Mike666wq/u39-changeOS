package local.u39.containers;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Safe file reading, UTF-8 / size validation, conflict detection, and atomic write
 * command builders for the guest file editor (P0 #2: zero truncation risk).
 */
final class FileGuard {
    static final int MAX_EDIT_BYTES = 65536;
    private static final Pattern SAFE_VOLUME_DATA = Pattern.compile("^/persist/docker/volumes/[A-Za-z0-9._-]+/_data(/.*)?$");

    enum ReadStatus {
        OK,
        NOT_FOUND,
        PERMISSION_DENIED,
        TOO_LARGE,
        BINARY_OR_INVALID_UTF8,
        IO_ERROR
    }

    enum WriteStatus {
        OK,
        CONFLICT,
        TOO_LARGE,
        INVALID_PATH,
        INVALID_UTF8,
        IO_ERROR
    }

    static final class FileReadResult {
        final ReadStatus status;
        final String content;
        final long actualSize;
        final long mtimeSec;
        final String sha256;
        final String errorMessage;

        FileReadResult(ReadStatus status, String content, long actualSize, long mtimeSec, String sha256, String errorMessage) {
            this.status = status;
            this.content = content;
            this.actualSize = actualSize;
            this.mtimeSec = mtimeSec;
            this.sha256 = sha256;
            this.errorMessage = errorMessage;
        }

        boolean isEditable() {
            return status == ReadStatus.OK || status == ReadStatus.NOT_FOUND;
        }
    }

    static final class FileWriteResult {
        final WriteStatus status;
        final String message;
        final long currentSize;
        final long currentMtimeSec;

        FileWriteResult(WriteStatus status, String message, long currentSize, long currentMtimeSec) {
            this.status = status;
            this.message = message;
            this.currentSize = currentSize;
            this.currentMtimeSec = currentMtimeSec;
        }
    }

    static String shQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /**
     * Only allow business directories under /persist/ and verified Docker named volume _data roots.
     * Reject path traversal, NUL/newlines, device nodes, and Docker internal metadata.
     */
    static boolean isAllowedEditPath(String path) {
        if (path == null || path.isEmpty()) return false;
        if (path.indexOf('\0') >= 0 || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) return false;
        if (!path.startsWith("/persist/")) return false;
        if (path.endsWith("/")) return false;
        String[] parts = path.split("/");
        for (String p : parts) {
            if ("..".equals(p) || ".".equals(p)) return false;
        }
        if (path.equals("/persist/docker") || path.startsWith("/persist/docker/")) {
            return SAFE_VOLUME_DATA.matcher(path).matches();
        }
        return true;
    }

    static String decodeStrictUtf8(byte[] bytes) throws IllegalArgumentException {
        if (bytes == null) return "";
        for (byte b : bytes) {
            if (b == 0) throw new IllegalArgumentException("binary_nul");
        }
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return dec.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("invalid_utf8", e);
        }
    }

    static byte[] encodeCheckedUtf8(String text) throws IllegalArgumentException {
        if (text == null) text = "";
        if (text.indexOf('\0') >= 0) throw new IllegalArgumentException("binary_nul");
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_EDIT_BYTES) throw new IllegalArgumentException("too_large");
        return bytes;
    }

    static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] sum = md.digest(bytes);
            StringBuilder sb = new StringBuilder(64);
            for (byte b : sum) {
                int v = b & 255;
                sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static String buildSafeReadCommand(String filePath) {
        String q = shQuote(filePath);
        return "p=" + q + "; " +
                "if [ ! -e \"$p\" ] && [ ! -L \"$p\" ]; then echo 'U39F:NOT_FOUND'; exit 0; fi; " +
                "rp=$(realpath \"$p\" 2>/dev/null) || { echo 'U39F:PERM:realpath'; exit 0; }; " +
                "case \"$rp\" in /persist/docker/volumes/*/_data/*) ;; /persist/docker|/persist/docker/*) echo 'U39F:PERM:docker_meta'; exit 0 ;; /persist/*) ;; *) echo 'U39F:PERM:escape'; exit 0 ;; esac; " +
                "if [ ! -f \"$rp\" ]; then echo 'U39F:PERM:not_regular'; exit 0; fi; " +
                "if [ ! -r \"$rp\" ]; then echo 'U39F:PERM:unreadable'; exit 0; fi; " +
                "sz=$(stat -c '%s' \"$rp\" 2>/dev/null || wc -c < \"$rp\"); " +
                "mt=$(stat -c '%Y' \"$rp\" 2>/dev/null || echo 0); " +
                "sh=$(sha256sum \"$rp\" 2>/dev/null | cut -d' ' -f1); " +
                "echo \"U39F:META:$sz|$mt|$sh\"; " +
                "if [ \"$sz\" -gt " + MAX_EDIT_BYTES + " ]; then echo 'U39F:TOO_LARGE'; printf 'U39F:B64:'; head -c " + MAX_EDIT_BYTES + " \"$rp\" | base64 | tr -d '\\n'; echo; exit 0; fi; " +
                "printf 'U39F:B64:'; base64 < \"$rp\" | tr -d '\\n'; echo";
    }

    static FileReadResult parseReadOutput(int exitCode, String output) {
        if (exitCode != 0 || output == null) {
            return new FileReadResult(ReadStatus.IO_ERROR, "", -1, -1, "",
                    "读取文件失败（退出码 " + exitCode + "）" + (output != null && !output.isEmpty() ? "：" + output : ""));
        }
        long size = -1, mtime = -1;
        String sha = "";
        boolean tooLarge = false;
        String b64 = null;
        for (String line : output.split("\n")) {
            String t = line.trim();
            if ("U39F:NOT_FOUND".equals(t)) {
                return new FileReadResult(ReadStatus.NOT_FOUND, "", 0, 0, "", "文件不存在，保存将新建此文件");
            }
            if (t.startsWith("U39F:PERM:")) {
                return new FileReadResult(ReadStatus.PERMISSION_DENIED, "", -1, -1, "", "拒绝访问（" + t.substring(10) + "）");
            }
            if (t.startsWith("U39F:META:")) {
                String[] p = t.substring(10).split("\\|", -1);
                if (p.length >= 3) {
                    try { size = Long.parseLong(p[0].trim()); } catch (NumberFormatException ignored) {}
                    try { mtime = Long.parseLong(p[1].trim()); } catch (NumberFormatException ignored) {}
                    sha = p[2].trim();
                }
            } else if ("U39F:TOO_LARGE".equals(t)) {
                tooLarge = true;
            } else if (t.startsWith("U39F:B64:")) {
                b64 = t.substring(9).trim();
            }
        }
        if (b64 == null) {
            return new FileReadResult(ReadStatus.IO_ERROR, "", size, mtime, sha, "客体未返回完整文件内容");
        }
        byte[] raw;
        try {
            raw = b64.isEmpty() ? new byte[0] : Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException e) {
            return new FileReadResult(ReadStatus.IO_ERROR, "", size, mtime, sha, "文件内容解码失败");
        }
        if (tooLarge || size > MAX_EDIT_BYTES) {
            // Best-effort UTF-8 preview only; saving is strictly blocked by TOO_LARGE status.
            String preview = new String(raw, StandardCharsets.UTF_8);
            return new FileReadResult(ReadStatus.TOO_LARGE, preview, size, mtime, sha,
                    "文件大小 " + size + " 字节，超过 64 KiB 编辑上限，仅支持只读预览前 64 KiB");
        }
        if (size >= 0 && raw.length != size) {
            return new FileReadResult(ReadStatus.IO_ERROR, "", size, mtime, sha,
                    "文件传输长度不完整（预期 " + size + "，实际 " + raw.length + "）");
        }
        try {
            String text = decodeStrictUtf8(raw);
            return new FileReadResult(ReadStatus.OK, text, raw.length, mtime, sha, "");
        } catch (IllegalArgumentException e) {
            return new FileReadResult(ReadStatus.BINARY_OR_INVALID_UTF8, "", raw.length, mtime, sha,
                    "文件包含二进制或非法 UTF-8 字节，禁止文本编辑以防损坏");
        }
    }

    static String buildSafeWriteCommand(String filePath, byte[] utf8Bytes, long expectedSize, long expectedMtime, boolean forceOverwrite) {
        if (!isAllowedEditPath(filePath)) throw new IllegalArgumentException("invalid_path");
        if (utf8Bytes.length > MAX_EDIT_BYTES) throw new IllegalArgumentException("too_large");
        decodeStrictUtf8(utf8Bytes);
        String q = shQuote(filePath);
        String b64 = Base64.getEncoder().encodeToString(utf8Bytes);
        String expectedSha = sha256Hex(utf8Bytes);
        StringBuilder sb = new StringBuilder();
        sb.append("set -e; p=").append(q).append("; ");
        sb.append("d=$(dirname \"$p\"); mkdir -p \"$d\"; ");
        sb.append("rd=$(realpath \"$d\" 2>/dev/null) || { echo 'U39F:PERM:dir'; exit 1; }; ");
        sb.append("case \"$rd\" in /persist/docker/volumes/*/_data|/persist/docker/volumes/*/_data/*) ;; /persist/docker|/persist/docker/*) echo 'U39F:PERM:docker_meta'; exit 1 ;; /persist|/persist/*) ;; *) echo 'U39F:PERM:escape'; exit 1 ;; esac; ");
        if (!forceOverwrite && expectedSize >= 0) {
            sb.append("if [ -e \"$p\" ]; then ")
              .append("csz=$(stat -c '%s' \"$p\" 2>/dev/null || wc -c < \"$p\"); ")
              .append("cmt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); ")
              .append("if [ \"$csz\" != '").append(expectedSize).append("' ] || [ \"$cmt\" != '").append(expectedMtime).append("' ]; then ")
              .append("echo \"U39F:CONFLICT:$csz|$cmt\"; exit 42; fi; fi; ");
        }
        sb.append("tmp=\"$p.u39tmp.$$\"; trap 'rm -f \"$tmp\"' EXIT; ");
        sb.append("printf '%s' ").append(shQuote(b64)).append(" | base64 -d > \"$tmp\"; ");
        sb.append("got=$(sha256sum \"$tmp\" | cut -d' ' -f1); ");
        sb.append("if [ \"$got\" != '").append(expectedSha).append("' ]; then echo 'U39F:CHECKSUM_FAIL'; exit 1; fi; ");
        sb.append("if [ -f \"$p\" ]; then chmod --reference=\"$p\" \"$tmp\" 2>/dev/null || true; chown --reference=\"$p\" \"$tmp\" 2>/dev/null || true; fi; ");
        sb.append("mv -f \"$tmp\" \"$p\"; trap - EXIT; sync; ");
        sb.append("nsz=$(stat -c '%s' \"$p\" 2>/dev/null || echo 0); nmt=$(stat -c '%Y' \"$p\" 2>/dev/null || echo 0); ");
        sb.append("echo \"U39F:SAVED:$nsz|$nmt\"");
        return sb.toString();
    }

    static FileWriteResult parseWriteOutput(int exitCode, String output) {
        String out = output == null ? "" : output;
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.startsWith("U39F:CONFLICT:")) {
                String[] p = t.substring(14).split("\\|", -1);
                long sz = -1, mt = -1;
                if (p.length >= 2) {
                    try { sz = Long.parseLong(p[0].trim()); } catch (NumberFormatException ignored) {}
                    try { mt = Long.parseLong(p[1].trim()); } catch (NumberFormatException ignored) {}
                }
                return new FileWriteResult(WriteStatus.CONFLICT, "文件在编辑期间已被其他进程修改", sz, mt);
            }
            if (t.startsWith("U39F:SAVED:")) {
                String[] p = t.substring(11).split("\\|", -1);
                long sz = -1, mt = -1;
                if (p.length >= 2) {
                    try { sz = Long.parseLong(p[0].trim()); } catch (NumberFormatException ignored) {}
                    try { mt = Long.parseLong(p[1].trim()); } catch (NumberFormatException ignored) {}
                }
                return new FileWriteResult(WriteStatus.OK, "已安全保存并校验摘要", sz, mt);
            }
        }
        if (exitCode == 42) {
            return new FileWriteResult(WriteStatus.CONFLICT, "文件在编辑期间已被修改", -1, -1);
        }
        return new FileWriteResult(WriteStatus.IO_ERROR, "写入失败（退出码 " + exitCode + "）：" + out, -1, -1);
    }
}
