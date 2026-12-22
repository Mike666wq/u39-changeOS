package local.u39.containers;

import java.io.IOException;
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
 * 3.0 Optional Authenticated Backup Encryption (.u39enc).
 * Format: [4B magic "U39E"][1B version=1][16B salt][12B GCM IV][ciphertext + 16B GCM tag].
 * Uses PBKDF2WithHmacSHA256 (100,000 iterations) + AES-256-GCM via standard JCA.
 */
final class BackupEncryption {
    static final byte[] MAGIC = new byte[]{'U', '3', '9', 'E'};
    static final byte VERSION = 1;
    static final int SALT_LEN = 16;
    static final int IV_LEN = 12;
    static final int TAG_BITS = 128;
    static final int PBKDF2_ITERS = 100_000;
    static final int HEADER_LEN = MAGIC.length + 1 + SALT_LEN + IV_LEN;
    static final int MIN_PASSPHRASE_LEN = 6;

    static boolean isEncryptedHeader(byte[] data) {
        if (data == null || data.length < HEADER_LEN + 16) return false;
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[i] != MAGIC[i]) return false;
        }
        return data[4] == VERSION;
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
        if (!isEncryptedHeader(packet)) {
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

    /** Fast non-sensitive JCA self-check for 3.0 readiness audit. */
    static boolean selfCheck() {
        try {
            byte[] sample = "u39-aes256-gcm-check".getBytes(StandardCharsets.UTF_8);
            char[] pwd = "u39-selfcheck".toCharArray();
            byte[] enc = encrypt(sample, pwd);
            byte[] dec = decrypt(enc, pwd);
            return isEncryptedHeader(enc) && Arrays.equals(sample, dec);
        } catch (Exception e) {
            return false;
        }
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
