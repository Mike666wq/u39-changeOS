package local.u39.containers;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * v7.4.0 Xshell-Style Hardware-Backed SSH Credential Vault.
 * - Session passwords live strictly in RAM (char[] arrays, wiped on clear/destroy).
 * - Persistent passwords (ONLY when user explicitly checks "记住密码") are encrypted with
 *   Android Keystore AES-256-GCM (hardware-backed where supported) and stored as Base64 blobs
 *   in private SharedPreferences("u39_ssh_creds").
 * - Zero plaintext passwords are ever written to disk, TSV, logs, or diagnostics.
 */
final class SshCredentialVault {
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "u39_ssh_cred_aes256_v1";
    private static final String PREFS_NAME = "u39_ssh_creds";
    private static final String KEY_PREFIX = "pwd_";
    static final int GCM_IV_LEN = 12;
    static final int GCM_TAG_BITS = 128;

    private final SharedPreferences credsPrefs;
    private final Map<String, char[]> sessionCache = new ConcurrentHashMap<>();
    private volatile String lastError = "";

    SshCredentialVault(Context context) {
        this.credsPrefs = context != null ? context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) : null;
    }

    String lastError() {
        return lastError;
    }

    // =========================================================================
    // PURE-JAVA AES-256-GCM CORE (Host-JVM unit-testable)
    // =========================================================================

    static byte[] encryptWithKey(SecretKey key, byte[] plain) throws GeneralSecurityException {
        if (key == null || plain == null) throw new IllegalArgumentException("key and plain required");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        // Do NOT supply a caller IV: AndroidKeyStore with setRandomizedEncryptionRequired(true)
        // rejects caller-provided IVs with InvalidAlgorithmParameterException. Both AndroidKeyStore
        // and OpenJDK SunJCE generate a fresh cryptographically random 12-byte IV automatically.
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != GCM_IV_LEN) {
            throw new GeneralSecurityException("unexpected_gcm_iv_len:" + (iv == null ? 0 : iv.length));
        }
        byte[] ct = cipher.doFinal(plain);
        byte[] out = new byte[GCM_IV_LEN + ct.length];
        System.arraycopy(iv, 0, out, 0, GCM_IV_LEN);
        System.arraycopy(ct, 0, out, GCM_IV_LEN, ct.length);
        return out;
    }

    static byte[] decryptWithKey(SecretKey key, byte[] blob) throws GeneralSecurityException {
        if (key == null || blob == null || blob.length <= GCM_IV_LEN + (GCM_TAG_BITS / 8)) {
            throw new GeneralSecurityException("invalid_encrypted_blob");
        }
        byte[] iv = Arrays.copyOfRange(blob, 0, GCM_IV_LEN);
        byte[] ct = Arrays.copyOfRange(blob, GCM_IV_LEN, blob.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ct);
    }

    static String encodeBlob(byte[] blob) {
        return Base64.getEncoder().encodeToString(blob);
    }

    static byte[] decodeBlob(String b64) {
        return Base64.getDecoder().decode(b64);
    }

    static byte[] charsToUtf8(char[] chars) {
        if (chars == null || chars.length == 0) return new byte[0];
        ByteBuffer bb = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars));
        byte[] out = new byte[bb.remaining()];
        bb.get(out);
        if (bb.hasArray()) Arrays.fill(bb.array(), (byte) 0);
        return out;
    }

    static char[] utf8ToChars(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return new char[0];
        CharBuffer cb = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(bytes));
        char[] out = new char[cb.remaining()];
        cb.get(out);
        if (cb.hasArray()) Arrays.fill(cb.array(), '\0');
        return out;
    }

    // =========================================================================
    // ANDROID KEYSTORE & SESSION CACHE API
    // =========================================================================

    private SecretKey getOrCreateAndroidKey(boolean forceRecreate) throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        if (forceRecreate) {
            try {
                if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS);
            } catch (Exception ignored) { }
        } else {
            KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
            if (entry instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();
        kg.init(spec);
        return kg.generateKey();
    }

    private SecretKey getOrCreateAndroidKey() throws Exception {
        return getOrCreateAndroidKey(false);
    }

    void putSessionPassword(String nodeId, char[] password) {
        if (nodeId == null || nodeId.trim().isEmpty()) return;
        String id = nodeId.trim();
        if (password == null || password.length == 0) {
            char[] old = sessionCache.remove(id);
            if (old != null) Arrays.fill(old, '\0');
            return;
        }
        char[] copy = Arrays.copyOf(password, password.length);
        char[] old = sessionCache.put(id, copy);
        if (old != null) Arrays.fill(old, '\0');
    }

    boolean savePersistentPassword(String nodeId, char[] password) {
        if (nodeId == null || nodeId.trim().isEmpty() || password == null || password.length == 0) {
            lastError = "节点 ID 或密码为空";
            return false;
        }
        String id = nodeId.trim();
        putSessionPassword(id, password);
        if (credsPrefs == null) {
            lastError = "SharedPreferences 不可用";
            return false;
        }
        byte[] plain = charsToUtf8(password);
        try {
            Exception lastEx = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                byte[] check = null;
                try {
                    SecretKey key = getOrCreateAndroidKey(attempt == 1);
                    byte[] blob = encryptWithKey(key, plain);
                    check = decryptWithKey(key, blob);
                    if (!Arrays.equals(plain, check)) {
                        throw new GeneralSecurityException("roundtrip_mismatch");
                    }
                    boolean committed = credsPrefs.edit().putString(KEY_PREFIX + id, encodeBlob(blob)).commit();
                    if (!committed) {
                        throw new IllegalStateException("prefs_commit_failed");
                    }
                    lastError = "";
                    return true;
                } catch (Exception e) {
                    lastEx = e;
                    Log.w("U39-SshCred", "savePersistentPassword attempt " + attempt + " failed: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage());
                } finally {
                    if (check != null) Arrays.fill(check, (byte) 0);
                }
            }
            lastError = lastEx != null ? (lastEx.getClass().getSimpleName() + ": " + lastEx.getMessage()) : "加密保存失败";
            return false;
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    char[] getPassword(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return null;
        String id = nodeId.trim();
        char[] cached = sessionCache.get(id);
        if (cached != null && cached.length > 0) {
            return Arrays.copyOf(cached, cached.length);
        }
        if (credsPrefs == null) return null;
        String b64 = credsPrefs.getString(KEY_PREFIX + id, "");
        if (b64 == null || b64.isEmpty()) return null;
        byte[] plain = null;
        try {
            SecretKey key = getOrCreateAndroidKey();
            plain = decryptWithKey(key, decodeBlob(b64));
            char[] chars = utf8ToChars(plain);
            putSessionPassword(id, chars);
            return chars;
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            Log.w("U39-SshCred", "getPassword decrypt failed: " + lastError);
            return null;
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    boolean hasSavedPassword(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty() || credsPrefs == null) return false;
        String b64 = credsPrefs.getString(KEY_PREFIX + nodeId.trim(), "");
        return b64 != null && !b64.isEmpty();
    }

    boolean hasAnyPassword(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return false;
        char[] c = sessionCache.get(nodeId.trim());
        return (c != null && c.length > 0) || hasSavedPassword(nodeId);
    }

    void clearPassword(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) return;
        String id = nodeId.trim();
        char[] old = sessionCache.remove(id);
        if (old != null) Arrays.fill(old, '\0');
        if (credsPrefs != null) {
            credsPrefs.edit().remove(KEY_PREFIX + id).commit();
        }
    }

    void clearSessionPasswords() {
        for (Map.Entry<String, char[]> e : sessionCache.entrySet()) {
            char[] v = e.getValue();
            if (v != null) Arrays.fill(v, '\0');
        }
        sessionCache.clear();
    }
}
