package local.u39.containers;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Optional Authenticated Backup Encryption (.u39enc).
 * v1 (in-memory small packet): [4B magic "U39E"][1B version=1][16B salt][12B GCM IV][ciphertext + 16B GCM tag].
 * v2 (streaming chunked AEAD, zero-OOM for multi-GiB backups):
 *   Header: [4B magic "U39E"][1B version=2][16B salt][12B baseIV][4B chunkSize=65536]
 *   Each chunk (index = 0, 1, ...):
 *     [4B plainLen][1B flags (bit0=isFinal)][(plainLen + 16B GCM tag) ciphertext]
 *   Per-chunk nonce = baseIV with last 8 bytes XORed with chunkIndex (big-endian).
 *   Per-chunk AAD = MAGIC(4) || version(1) || chunkIndex(8) || flags(1).
 */
final class BackupEncryption {
    static final byte[] MAGIC = new byte[]{'U', '3', '9', 'E'};
    static final byte VERSION = 1;
    static final byte VERSION_STREAM = 2;
    static final int SALT_LEN = 16;
    static final int IV_LEN = 12;
    static final int TAG_BITS = 128;
    static final int TAG_BYTES = 16;
    static final int PBKDF2_ITERS = 100_000;
    static final int HEADER_LEN = MAGIC.length + 1 + SALT_LEN + IV_LEN;
    static final int STREAM_HEADER_LEN = HEADER_LEN + 4;
    static final int STREAM_CHUNK_SIZE = 65536;
    static final int MIN_PASSPHRASE_LEN = 6;

    static boolean isEncryptedHeader(byte[] data) {
        if (data == null || data.length < HEADER_LEN + TAG_BYTES) return false;
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[i] != MAGIC[i]) return false;
        }
        return data[4] == VERSION || data[4] == VERSION_STREAM;
    }

    static boolean isEncryptedFile(File file) {
        if (file == null || !file.isFile() || file.length() < HEADER_LEN + TAG_BYTES) return false;
        byte[] head = new byte[HEADER_LEN + TAG_BYTES];
        try (InputStream in = new FileInputStream(file)) {
            int n = readFully(in, head, 0, head.length);
            return n == head.length && isEncryptedHeader(head);
        } catch (IOException e) {
            return false;
        }
    }

    static byte[] encrypt(byte[] plain, char[] passphrase) throws GeneralSecurityException, IOException {
        if (plain == null) throw new IOException("待加密数据为空");
        validatePassphrase(passphrase);
        SecureRandom rng = new SecureRandom();
        byte[] salt = new byte[SALT_LEN];
        byte[] iv = new byte[IV_LEN];
        rng.nextBytes(salt);
        rng.nextBytes(iv);

        SecretKeySpec key = deriveKey(passphrase, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD(MAGIC);
        byte[] ct = cipher.doFinal(plain);

        byte[] out = new byte[HEADER_LEN + ct.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        out[4] = VERSION;
        System.arraycopy(salt, 0, out, 5, SALT_LEN);
        System.arraycopy(iv, 0, out, 5 + SALT_LEN, IV_LEN);
        System.arraycopy(ct, 0, out, HEADER_LEN, ct.length);
        return out;
    }

    static byte[] decrypt(byte[] packet, char[] passphrase) throws GeneralSecurityException, IOException {
        if (!isEncryptedHeader(packet) || packet[4] != VERSION) {
            throw new IOException("非有效的 U39 加密备份格式（魔数或版本不匹配）");
        }
        validatePassphrase(passphrase);
        byte[] salt = Arrays.copyOfRange(packet, 5, 5 + SALT_LEN);
        byte[] iv = Arrays.copyOfRange(packet, 5 + SALT_LEN, HEADER_LEN);
        byte[] ct = Arrays.copyOfRange(packet, HEADER_LEN, packet.length);

        SecretKeySpec key = deriveKey(passphrase, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
        cipher.updateAAD(MAGIC);
        return cipher.doFinal(ct);
    }

    /** Stream-encrypt a file of arbitrary size (supports multi-GiB data.img with O(64KB) heap). */
    static void encryptFile(File plainFile, File encFile, char[] passphrase) throws GeneralSecurityException, IOException {
        if (plainFile == null || !plainFile.isFile()) throw new IOException("待加密备份文件不存在");
        validatePassphrase(passphrase);
        SecureRandom rng = new SecureRandom();
        byte[] salt = new byte[SALT_LEN];
        byte[] baseIv = new byte[IV_LEN];
        rng.nextBytes(salt);
        rng.nextBytes(baseIv);
        SecretKeySpec key = deriveKey(passphrase, salt);

        try (InputStream in = new BufferedInputStream(new FileInputStream(plainFile), 131072);
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(encFile), 131072))) {
            out.write(MAGIC);
            out.writeByte(VERSION_STREAM);
            out.write(salt);
            out.write(baseIv);
            out.writeInt(STREAM_CHUNK_SIZE);

            byte[] buf = new byte[STREAM_CHUNK_SIZE];
            long chunkIdx = 0;
            boolean wroteFinal = false;
            while (true) {
                int n = readFully(in, buf, 0, buf.length);
                boolean isFinal = (n < buf.length);
                byte flags = isFinal ? (byte) 1 : (byte) 0;
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, chunkIv(baseIv, chunkIdx)));
                cipher.updateAAD(chunkAad(chunkIdx, flags));
                byte[] ct = cipher.doFinal(buf, 0, Math.max(0, n));
                out.writeInt(Math.max(0, n));
                out.writeByte(flags);
                out.write(ct);
                chunkIdx++;
                if (isFinal) {
                    wroteFinal = true;
                    break;
                }
            }
            if (!wroteFinal) throw new IOException("流式加密未正常结束");
            out.flush();
        }
    }

    /** Stream-decrypt a v2 .u39enc (or fallback v1) file into plainFile with strict AEAD & truncation verification. */
    static void decryptFile(File encFile, File plainFile, char[] passphrase) throws GeneralSecurityException, IOException {
        if (encFile == null || !encFile.isFile()) throw new IOException("加密备份文件不存在");
        validatePassphrase(passphrase);
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(encFile), 131072))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) throw new IOException("非有效的 U39 加密备份格式");
            byte ver = in.readByte();
            if (ver == VERSION) {
                byte[] all = new byte[(int) encFile.length()];
                try (FileInputStream fis = new FileInputStream(encFile)) {
                    int r = readFully(fis, all, 0, all.length);
                    if (r != all.length) throw new IOException("读取 v1 加密备份不完整");
                }
                byte[] dec = decrypt(all, passphrase);
                try (FileOutputStream fos = new FileOutputStream(plainFile)) {
                    fos.write(dec);
                }
                return;
            }
            if (ver != VERSION_STREAM) throw new IOException("不支持的加密备份版本：" + ver);

            byte[] salt = new byte[SALT_LEN];
            byte[] baseIv = new byte[IV_LEN];
            in.readFully(salt);
            in.readFully(baseIv);
            int chunkSize = in.readInt();
            if (chunkSize <= 0 || chunkSize > 4 * 1024 * 1024) {
                throw new IOException("加密分块大小异常：" + chunkSize);
            }
            SecretKeySpec key = deriveKey(passphrase, salt);
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(plainFile), 131072)) {
                long chunkIdx = 0;
                boolean sawFinal = false;
                while (true) {
                    int plainLen;
                    try {
                        plainLen = in.readInt();
                    } catch (EOFException eof) {
                        break;
                    }
                    if (plainLen < 0 || plainLen > chunkSize) {
                        throw new IOException("加密块长度非法：" + plainLen);
                    }
                    byte flags = in.readByte();
                    byte[] ct = new byte[plainLen + TAG_BYTES];
                    in.readFully(ct);

                    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                    cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, chunkIv(baseIv, chunkIdx)));
                    cipher.updateAAD(chunkAad(chunkIdx, flags));
                    byte[] plain = cipher.doFinal(ct);
                    if (plain.length != plainLen) throw new IOException("解密长度校验失败");
                    if (plainLen > 0) out.write(plain);
                    chunkIdx++;
                    if ((flags & 1) != 0) {
                        sawFinal = true;
                        break;
                    }
                }
                if (!sawFinal || in.read() != -1) {
                    throw new IOException("加密备份已截断或尾部被篡改");
                }
                out.flush();
            }
        } catch (GeneralSecurityException | IOException e) {
            plainFile.delete();
            throw e;
        }
    }

    /** Fast non-sensitive JCA self-check for readiness audit (tests both v1 packet & v2 streaming AEAD). */
    static boolean selfCheck() {
        File tmpIn = null, tmpEnc = null, tmpOut = null;
        try {
            byte[] sample = "u39-aes256-gcm-check-streaming".getBytes(StandardCharsets.UTF_8);
            char[] pwd = "u39-selfcheck".toCharArray();
            byte[] enc = encrypt(sample, pwd);
            byte[] dec = decrypt(enc, pwd);
            if (!isEncryptedHeader(enc) || !Arrays.equals(sample, dec)) return false;

            tmpIn = File.createTempFile("u39e-in-", ".tmp");
            tmpEnc = File.createTempFile("u39e-enc-", ".u39enc");
            tmpOut = File.createTempFile("u39e-out-", ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmpIn)) { fos.write(sample); }
            encryptFile(tmpIn, tmpEnc, pwd);
            decryptFile(tmpEnc, tmpOut, pwd);
            byte[] got = new byte[sample.length];
            try (FileInputStream fis = new FileInputStream(tmpOut)) {
                int r = readFully(fis, got, 0, got.length);
                return r == sample.length && Arrays.equals(sample, got);
            }
        } catch (Exception e) {
            return false;
        } finally {
            if (tmpIn != null) tmpIn.delete();
            if (tmpEnc != null) tmpEnc.delete();
            if (tmpOut != null) tmpOut.delete();
        }
    }

    private static byte[] chunkIv(byte[] baseIv, long chunkIdx) {
        byte[] iv = Arrays.copyOf(baseIv, IV_LEN);
        for (int i = 0; i < 8; i++) {
            iv[IV_LEN - 1 - i] ^= (byte) ((chunkIdx >>> (i * 8)) & 0xFF);
        }
        return iv;
    }

    private static byte[] chunkAad(long chunkIdx, byte flags) {
        ByteBuffer bb = ByteBuffer.allocate(4 + 1 + 8 + 1);
        bb.put(MAGIC);
        bb.put(VERSION_STREAM);
        bb.putLong(chunkIdx);
        bb.put(flags);
        return bb.array();
    }

    private static int readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int r = in.read(buf, off + total, len - total);
            if (r < 0) break;
            total += r;
        }
        return total;
    }

    private static void validatePassphrase(char[] passphrase) throws IOException {
        if (passphrase == null || passphrase.length < MIN_PASSPHRASE_LEN) {
            throw new IOException("备份口令至少需要 " + MIN_PASSPHRASE_LEN + " 个字符");
        }
    }

    private static SecretKeySpec deriveKey(char[] passphrase, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, PBKDF2_ITERS, 256);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] keyBytes = skf.generateSecret(spec).getEncoded();
            return new SecretKeySpec(keyBytes, "AES");
        } finally {
            spec.clearPassword();
        }
    }
}
