package local.u39.containers;

import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.ChannelDirectTCPIP;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.KeyPair;
import com.jcraft.jsch.ProxySOCKS5;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.UIKeyboardInteractive;
import com.jcraft.jsch.UserInfo;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.Base64;
import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator;
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v8.0.0 ServerBox-Class In-Process Native SSH2 Engine & Persistent Session Pool.
 * Uses mwiede/jsch + BouncyCastle lightweight crypto (bcprov-jdk15to18) directly on the
 * Android host JVM so remote SSH NEVER routes through the UML guest VM:
 * - Direct LAN handshake ~80–150ms (vs 5–20s through UML + apk + SSH_ASKPASS).
 * - Works even when the tablet UML Linux VM is stopped.
 * - Persistent multiplexed sessions with in-flight dial deduplication (awaitServerClient pattern).
 * - Supports Password, Keyboard-Interactive, Optional reusable Keypairs (1:N), ProxyJump (-J),
 *   interactive xterm-256color PTY, live Local (-L) / Remote (-R) / Dynamic SOCKS5 (-D) tunnels,
 *   and native binary SFTP up to 16 MiB.
 * - Zero android.* imports so it runs directly inside host JVM unit tests.
 */
final class NativeSshManager {
    static final int MAX_SFTP_BYTES = 16 * 1024 * 1024;
    static final int CONNECT_TIMEOUT_MS = 5000;
    static final int KEEPALIVE_INTERVAL_MS = 20_000;
    static final int KEEPALIVE_COUNT_MAX = 3;
    private static final int MAX_JUMP_DEPTH = 3;

    interface PasswordProvider {
        char[] getPassword(String nodeId);
    }

    interface ShellListener {
        void onData(byte[] data, int length);
        void onClose();
    }

    static final class ConnectResult {
        final boolean ok;
        final boolean authRequired;
        final boolean authFailed;
        final String message;
        final long handshakeMs;
        final String activeEndpoint;

        ConnectResult(boolean ok, boolean authRequired, boolean authFailed, String message, long handshakeMs) {
            this(ok, authRequired, authFailed, message, handshakeMs, "");
        }

        ConnectResult(boolean ok, boolean authRequired, boolean authFailed, String message,
                      long handshakeMs, String activeEndpoint) {
            this.ok = ok;
            this.authRequired = authRequired;
            this.authFailed = authFailed;
            this.message = message == null ? "" : message;
            this.handshakeMs = handshakeMs;
            this.activeEndpoint = activeEndpoint == null ? "" : activeEndpoint;
        }
    }

    static final class ManagedSession {
        final String nodeId;
        final Session session;
        final List<String> jumpCleanupNodeIds;
        final int jumpLocalPort;
        final String jumpHostNodeId;
        final String activeEndpoint;
        final long connectedAtMs;

        ManagedSession(String nodeId, Session session, String jumpHostNodeId, int jumpLocalPort) {
            this(nodeId, session, jumpHostNodeId, jumpLocalPort, "");
        }

        ManagedSession(String nodeId, Session session, String jumpHostNodeId, int jumpLocalPort, String activeEndpoint) {
            this.nodeId = nodeId;
            this.session = session;
            this.jumpCleanupNodeIds = Collections.emptyList();
            this.jumpHostNodeId = jumpHostNodeId == null ? "" : jumpHostNodeId;
            this.jumpLocalPort = jumpLocalPort;
            this.activeEndpoint = activeEndpoint == null ? "" : activeEndpoint;
            this.connectedAtMs = System.currentTimeMillis();
        }

        boolean isAlive() {
            return session != null && session.isConnected();
        }
    }

    static final class ActiveTunnel {
        final SshTunnelStore.TunnelRule rule;
        final String nodeId;
        final Socks5Forwarder socks5;
        final String bindHost;

        ActiveTunnel(SshTunnelStore.TunnelRule rule, String nodeId, Socks5Forwarder socks5) {
            this(rule, nodeId, socks5, "0.0.0.0");
        }

        ActiveTunnel(SshTunnelStore.TunnelRule rule, String nodeId, Socks5Forwarder socks5, String bindHost) {
            this.rule = rule;
            this.nodeId = nodeId;
            this.socks5 = socks5;
            this.bindHost = (bindHost == null || bindHost.trim().isEmpty()) ? "0.0.0.0" : bindHost.trim();
        }
    }

    static final class NativeSshShellSession implements TerminalWriteQueue.ByteSink {
        private final ChannelShell channel;
        private final OutputStream out;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        NativeSshShellSession(ChannelShell channel, OutputStream out, ShellListener listener) {
            this.channel = channel;
            this.out = out;
            Thread reader = new Thread(() -> {
                byte[] buf = new byte[4096];
                try {
                    InputStream in = channel.getInputStream();
                    int n;
                    while (!closed.get() && (n = in.read(buf)) != -1) {
                        if (listener != null && n > 0) listener.onData(buf, n);
                    }
                } catch (IOException ignored) {
                } finally {
                    close();
                    if (listener != null) listener.onClose();
                }
            }, "u39-ssh-shell");
            reader.setDaemon(true);
            reader.start();
        }

        @Override
        public synchronized void writeAll(byte[] bytes) throws IOException {
            if (bytes == null || bytes.length == 0) return;
            if (closed.get() || !channel.isConnected()) throw new IOException("SSH 会话已关闭");
            out.write(bytes);
            out.flush();
        }

        synchronized void resize(int cols, int rows) {
            if (closed.get() || !channel.isConnected()) return;
            try {
                channel.setPtySize(Math.max(20, cols), Math.max(5, rows), 0, 0);
            } catch (Exception ignored) { }
        }

        @Override
        public boolean isClosed() {
            return closed.get() || !channel.isConnected();
        }

        void close() {
            if (!closed.compareAndSet(false, true)) return;
            try { channel.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static volatile NativeSshManager SHARED;

    static void initShared(File homeDir, PasswordProvider passwordProvider) {
        SHARED = new NativeSshManager(homeDir, passwordProvider);
    }

    static NativeSshManager shared() {
        NativeSshManager s = SHARED;
        if (s == null) {
            throw new IllegalStateException("NativeSshManager not initialized");
        }
        return s;
    }

    private final File homeDir;
    private final File keysDir;
    private final File knownHostsFile;
    private final PasswordProvider passwordProvider;
    private final Map<String, ManagedSession> pool = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<ConnectResult>> inFlight = new ConcurrentHashMap<>();
    private final Map<String, ActiveTunnel> tunnels = new ConcurrentHashMap<>();
    private final Map<String, Semaphore> execPermits = new ConcurrentHashMap<>();

    private Semaphore permitFor(String nodeId) {
        return execPermits.computeIfAbsent(nodeId, k -> new Semaphore(3, true));
    }

    static boolean isRecoverableChannelError(Throwable e, boolean sessionAlive) {
        if (!sessionAlive) return true;
        if (e == null) return false;
        String msg = e.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(Locale.ROOT);
        return lower.contains("channel is not opened")
                || lower.contains("session is down")
                || lower.contains("connection reset")
                || lower.contains("broken pipe")
                || lower.contains("pipe closed")
                || lower.contains("socket closed")
                || lower.contains("end of io stream")
                || lower.contains("packet corrupt");
    }

    private void evictPoisonedSession(String nodeId, ManagedSession ms) {
        if (nodeId == null || ms == null) return;
        if (pool.remove(nodeId, ms)) {
            try { ms.session.disconnect(); } catch (Exception ignored) { }
            if (!ms.jumpHostNodeId.isEmpty() && ms.jumpLocalPort > 0) {
                ManagedSession jms = pool.get(ms.jumpHostNodeId);
                if (jms != null && jms.isAlive()) {
                    try { jms.session.delPortForwardingL("127.0.0.1", ms.jumpLocalPort); } catch (Exception ignored) { }
                }
            }
        }
    }

    NativeSshManager(File homeDir, PasswordProvider passwordProvider) {
        this.homeDir = homeDir;
        this.keysDir = new File(homeDir, "ssh_keys");
        this.knownHostsFile = new File(homeDir, "known_hosts");
        this.passwordProvider = passwordProvider;
    }

    File keysDir() {
        return keysDir;
    }

    // =========================================================================
    // HOST-SIDE CONSENT-GATED SSH KEYPAIR VAULT (<home>/ssh_keys/)
    // =========================================================================

    File resolveKeyFile(String sshKeyPath) {
        if (sshKeyPath == null || sshKeyPath.trim().isEmpty()) return null;
        String alias = SshKeyVault.keyAliasFromPath(sshKeyPath);
        if (alias.isEmpty()) return null;
        try {
            alias = SshKeyVault.validateAlias(alias);
        } catch (IllegalArgumentException e) {
            return null;
        }
        File direct = new File(keysDir, alias);
        if (direct.isFile()) return direct;
        File raw = new File(sshKeyPath.trim());
        if (raw.isFile()) return raw;
        return direct;
    }

    /** Strictly read-only: lists persisted keypairs under <home>/ssh_keys without ever creating any key. */
    List<SshKeyVault.KeyInfo> listManagedKeys() {
        if (!keysDir.isDirectory()) return Collections.emptyList();
        File[] files = keysDir.listFiles();
        if (files == null || files.length == 0) return Collections.emptyList();
        Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        List<SshKeyVault.KeyInfo> out = new ArrayList<>();
        JSch jsch = new JSch();
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            if (name.endsWith(".pub") || name.startsWith(".")) continue;
            String alias;
            try {
                alias = SshKeyVault.validateAlias(name);
            } catch (IllegalArgumentException e) {
                continue;
            }
            File pubFile = new File(keysDir, alias + ".pub");
            boolean hasPub = pubFile.isFile();
            String pubLine = "";
            String keyType = "unknown";
            String fingerprint = "";
            if (hasPub) {
                try {
                    pubLine = readFirstLine(pubFile).trim();
                    String[] sp = pubLine.split("[ \\t]+");
                    if (sp.length >= 1 && !sp[0].isEmpty()) keyType = sp[0];
                } catch (IOException ignored) { }
            }
            try {
                KeyPair kp = KeyPair.load(jsch, f.getAbsolutePath(), hasPub ? pubFile.getAbsolutePath() : null);
                try {
                    String fp = kp.getFingerPrint();
                    if (fp != null) fingerprint = fp;
                } finally {
                    kp.dispose();
                }
            } catch (Exception ignored) { }
            out.add(new SshKeyVault.KeyInfo(alias, f.getAbsolutePath(), pubFile.getAbsolutePath(),
                    keyType, fingerprint, pubLine, true, hasPub));
        }
        return out;
    }

    /** Generates a new reusable keypair under <home>/ssh_keys/ ONLY after explicit user consent. */
    SshKeyVault.KeyInfo generateManagedKeypair(String alias, String algorithm, String comment, boolean userConsented)
            throws Exception {
        if (!userConsented) throw new IllegalStateException("user_consent_required");
        String safeAlias = SshKeyVault.validateAlias(alias);
        String algo = algorithm == null ? "ed25519" : algorithm.trim().toLowerCase(Locale.ROOT);
        if (!"ed25519".equals(algo) && !"rsa".equals(algo)) {
            throw new IllegalArgumentException("仅支持 ed25519 或 rsa 算法");
        }
        if (!keysDir.exists() && !keysDir.mkdirs()) {
            throw new IOException("无法创建密钥目录: " + keysDir);
        }
        File privFile = new File(keysDir, safeAlias);
        File pubFile = new File(keysDir, safeAlias + ".pub");
        if (privFile.exists()) {
            throw new IllegalArgumentException("同名密钥已存在，请换一个别名");
        }
        String cmt = (comment == null || comment.trim().isEmpty()) ? "u39-cluster" : comment.trim();
        JSch jsch = new JSch();
        if ("ed25519".equals(algo)) {
            writeOpenSshEd25519Keypair(privFile, pubFile, cmt);
            setPosixPermsBestEffort(privFile, true);
            setPosixPermsBestEffort(pubFile, false);
            String pubLine = readFirstLine(pubFile).trim();
            String fp = "";
            KeyPair loaded = KeyPair.load(jsch, privFile.getAbsolutePath(), pubFile.getAbsolutePath());
            try {
                String f = loaded.getFingerPrint();
                if (f != null) fp = f;
            } finally {
                loaded.dispose();
            }
            return new SshKeyVault.KeyInfo(safeAlias, privFile.getAbsolutePath(), pubFile.getAbsolutePath(),
                    "ssh-ed25519", fp, pubLine, true, true);
        }
        KeyPair kp = KeyPair.genKeyPair(jsch, KeyPair.RSA, 4096);
        try {
            kp.writePrivateKey(privFile.getAbsolutePath());
            kp.writePublicKey(pubFile.getAbsolutePath(), cmt);
            setPosixPermsBestEffort(privFile, true);
            setPosixPermsBestEffort(pubFile, false);
            String pubLine = readFirstLine(pubFile).trim();
            String keyType = pubLine.contains(" ") ? pubLine.substring(0, pubLine.indexOf(' ')) : "ssh-rsa";
            String fp = kp.getFingerPrint();
            return new SshKeyVault.KeyInfo(safeAlias, privFile.getAbsolutePath(), pubFile.getAbsolutePath(),
                    keyType, fp == null ? "" : fp, pubLine, true, true);
        } finally {
            kp.dispose();
        }
    }

    /** Encodes a fresh Ed25519 keypair into standard OpenSSH v1 private key + .pub format via BouncyCastle. */
    private static void writeOpenSshEd25519Keypair(File privFile, File pubFile, String comment) throws IOException {
        SecureRandom rng = new SecureRandom();
        Ed25519KeyPairGenerator gen = new Ed25519KeyPairGenerator();
        gen.init(new Ed25519KeyGenerationParameters(rng));
        AsymmetricCipherKeyPair pair = gen.generateKeyPair();
        byte[] seed = ((Ed25519PrivateKeyParameters) pair.getPrivate()).getEncoded();
        byte[] pub = ((Ed25519PublicKeyParameters) pair.getPublic()).getEncoded();
        byte[] priv64 = new byte[64];
        System.arraycopy(seed, 0, priv64, 0, 32);
        System.arraycopy(pub, 0, priv64, 32, 32);
        try {
            byte[] keyType = "ssh-ed25519".getBytes(StandardCharsets.US_ASCII);
            byte[] commentBytes = comment.getBytes(StandardCharsets.UTF_8);

            // Public key blob: string("ssh-ed25519") + string(pub32)
            ByteArrayOutputStream pubBlob = new ByteArrayOutputStream();
            DataOutputStream pubDos = new DataOutputStream(pubBlob);
            writeSshString(pubDos, keyType);
            writeSshString(pubDos, pub);
            byte[] pubBlobBytes = pubBlob.toByteArray();

            // Private section: checkint + checkint + keytype + pub32 + priv64 + comment + padding
            ByteArrayOutputStream privSec = new ByteArrayOutputStream();
            DataOutputStream privDos = new DataOutputStream(privSec);
            int checkInt = rng.nextInt();
            privDos.writeInt(checkInt);
            privDos.writeInt(checkInt);
            writeSshString(privDos, keyType);
            writeSshString(privDos, pub);
            writeSshString(privDos, priv64);
            writeSshString(privDos, commentBytes);
            int pad = 1;
            while ((privSec.size() % 8) != 0) {
                privDos.writeByte(pad++ & 0xFF);
            }
            byte[] privSecBytes = privSec.toByteArray();

            // Full OpenSSH v1 container
            ByteArrayOutputStream full = new ByteArrayOutputStream();
            full.write("openssh-key-v1\0".getBytes(StandardCharsets.US_ASCII));
            DataOutputStream fullDos = new DataOutputStream(full);
            writeSshString(fullDos, "none".getBytes(StandardCharsets.US_ASCII)); // ciphername
            writeSshString(fullDos, "none".getBytes(StandardCharsets.US_ASCII)); // kdfname
            writeSshString(fullDos, new byte[0]); // kdfoptions
            fullDos.writeInt(1); // number of keys
            writeSshString(fullDos, pubBlobBytes);
            writeSshString(fullDos, privSecBytes);

            String b64 = Base64.getEncoder().encodeToString(full.toByteArray());
            StringBuilder pem = new StringBuilder();
            pem.append("-----BEGIN OPENSSH PRIVATE KEY-----\n");
            for (int i = 0; i < b64.length(); i += 70) {
                pem.append(b64, i, Math.min(b64.length(), i + 70)).append('\n');
            }
            pem.append("-----END OPENSSH PRIVATE KEY-----\n");
            try (FileOutputStream fos = new FileOutputStream(privFile)) {
                fos.write(pem.toString().getBytes(StandardCharsets.US_ASCII));
            }

            String pubLine = "ssh-ed25519 " + Base64.getEncoder().encodeToString(pubBlobBytes) + " " + comment + "\n";
            try (FileOutputStream fos = new FileOutputStream(pubFile)) {
                fos.write(pubLine.getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            Arrays.fill(seed, (byte) 0);
            Arrays.fill(priv64, (byte) 0);
        }
    }

    private static void writeSshString(DataOutputStream dos, byte[] data) throws IOException {
        dos.writeInt(data.length);
        dos.write(data);
    }

    /** Imports an existing PEM private key into <home>/ssh_keys/ ONLY after explicit user consent. */
    SshKeyVault.KeyInfo importManagedKeypair(String alias, String privateKeyPem, boolean userConsented)
            throws Exception {
        if (!userConsented) throw new IllegalStateException("user_consent_required");
        String safeAlias = SshKeyVault.validateAlias(alias);
        if (privateKeyPem == null || privateKeyPem.trim().isEmpty()) {
            throw new IllegalArgumentException("私钥内容不能为空");
        }
        if (privateKeyPem.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("私钥内容包含非法 NUL 字节");
        }
        String normPem = privateKeyPem.replace("\r\n", "\n").replace('\r', '\n').trim() + "\n";
        if (!normPem.contains("BEGIN") || !normPem.contains("PRIVATE KEY")) {
            throw new IllegalArgumentException("未检测到有效的 PEM 私钥头（需包含 BEGIN ... PRIVATE KEY）");
        }
        byte[] bytes = normPem.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > SshKeyVault.MAX_IMPORT_KEY_BYTES) {
            throw new IllegalArgumentException("私钥内容超过 16 KiB 上限");
        }
        if (!keysDir.exists() && !keysDir.mkdirs()) {
            throw new IOException("无法创建密钥目录: " + keysDir);
        }
        File privFile = new File(keysDir, safeAlias);
        File pubFile = new File(keysDir, safeAlias + ".pub");
        if (privFile.exists()) {
            throw new IllegalArgumentException("同名密钥已存在，请换一个别名");
        }
        JSch jsch = new JSch();
        KeyPair kp = KeyPair.load(jsch, bytes, null);
        try {
            try (FileOutputStream fos = new FileOutputStream(privFile)) {
                fos.write(bytes);
            }
            kp.writePublicKey(pubFile.getAbsolutePath(), safeAlias);
            setPosixPermsBestEffort(privFile, true);
            setPosixPermsBestEffort(pubFile, false);
            String pubLine = readFirstLine(pubFile).trim();
            String keyType = pubLine.contains(" ") ? pubLine.substring(0, pubLine.indexOf(' ')) : "key";
            String fp = kp.getFingerPrint();
            return new SshKeyVault.KeyInfo(safeAlias, privFile.getAbsolutePath(), pubFile.getAbsolutePath(),
                    keyType, fp == null ? "" : fp, pubLine, true, true);
        } catch (Exception e) {
            privFile.delete();
            pubFile.delete();
            throw e;
        } finally {
            kp.dispose();
            Arrays.fill(bytes, (byte) 0);
        }
    }

    boolean deleteManagedKeypair(String alias) {
        String safeAlias = SshKeyVault.validateAlias(alias);
        File priv = new File(keysDir, safeAlias);
        File pub = new File(keysDir, safeAlias + ".pub");
        boolean ok1 = !priv.exists() || priv.delete();
        boolean ok2 = !pub.exists() || pub.delete();
        return ok1 && ok2;
    }

    /** Installs an existing managed keypair's .pub onto the remote host over the live SSH session. */
    PtyClient.ExecResult installManagedPublicKey(Arm64BuildWorkflow.BuildNode node, String alias) {
        String safeAlias = SshKeyVault.validateAlias(alias);
        File pub = new File(keysDir, safeAlias + ".pub");
        if (!pub.isFile()) {
            return new PtyClient.ExecResult(-1, "指定公钥 " + safeAlias + " 不存在");
        }
        String pubKey;
        try {
            pubKey = readFirstLine(pub).trim();
        } catch (IOException e) {
            return new PtyClient.ExecResult(-1, "读取公钥失败: " + e.getMessage());
        }
        if (pubKey.isEmpty()) {
            return new PtyClient.ExecResult(-1, "公钥文件内容为空");
        }
        String qpk = FileGuard.shQuote(pubKey);
        String remote = "mkdir -p ~/.ssh && chmod 700 ~/.ssh && "
                + "(grep -qxF " + qpk + " ~/.ssh/authorized_keys 2>/dev/null || printf '%s\\n' " + qpk + " >> ~/.ssh/authorized_keys) "
                + "&& chmod 600 ~/.ssh/authorized_keys && echo " + FileGuard.shQuote("U39_PUBKEY_INSTALLED|" + safeAlias);
        return exec(node, remote, 12000, null);
    }

    // =========================================================================
    // PERSISTENT CONNECTION POOL & IN-FLIGHT DEDUPLICATION
    // =========================================================================

    boolean isConnected(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return false;
        ManagedSession ms = pool.get(nodeId);
        if (ms != null && ms.isAlive()) return true;
        if (ms != null) pool.remove(nodeId, ms);
        return false;
    }

    ConnectResult connect(Arm64BuildWorkflow.BuildNode node, char[] explicitPassword) {
        if (node == null || node.isLocal()) {
            return new ConnectResult(false, false, false, "仅支持连接远端 SSH 节点", 0L);
        }
        boolean hasExplicit = explicitPassword != null && explicitPassword.length > 0;
        if (!hasExplicit && isConnected(node.id)) {
            return new ConnectResult(true, false, false, "已复用活跃 SSH 会话", 0L);
        }
        if (hasExplicit) {
            disconnect(node.id);
            return connectInternal(node, explicitPassword, new HashSet<String>());
        }
        CompletableFuture<ConnectResult> created = new CompletableFuture<>();
        CompletableFuture<ConnectResult> existing = inFlight.putIfAbsent(node.id, created);
        if (existing != null) {
            try {
                return existing.get();
            } catch (Exception e) {
                return new ConnectResult(false, false, false, "等待并发连接失败: " + e.getMessage(), 0L);
            }
        }
        try {
            ConnectResult res = connectInternal(node, null, new HashSet<String>());
            created.complete(res);
            return res;
        } catch (Throwable t) {
            ConnectResult fail = new ConnectResult(false, false, false,
                    t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(), 0L);
            created.complete(fail);
            return fail;
        } finally {
            inFlight.remove(node.id, created);
        }
    }

    String activeEndpoint(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return "";
        ManagedSession ms = pool.get(nodeId);
        return (ms != null && ms.isAlive()) ? ms.activeEndpoint : "";
    }

    private ConnectResult dialEndpoint(Arm64BuildWorkflow.BuildNode node,
                                       String targetHost,
                                       int targetPort,
                                       String hostKeyAlias,
                                       SshKeyVault.AuthMode authMode,
                                       File keyFile,
                                       char[] pwdChars,
                                       String jumpHostNodeId,
                                       int jumpLocalPort,
                                       String activeEndpointLabel,
                                       ClusterStateStore.NetworkScope scope) {
        return dialEndpoint(node, targetHost, targetPort, hostKeyAlias, authMode, keyFile, pwdChars,
                jumpHostNodeId, jumpLocalPort, activeEndpointLabel, scope, 0);
    }

    private ConnectResult dialEndpoint(Arm64BuildWorkflow.BuildNode node,
                                       String targetHost,
                                       int targetPort,
                                       String hostKeyAlias,
                                       SshKeyVault.AuthMode authMode,
                                       File keyFile,
                                       char[] pwdChars,
                                       String jumpHostNodeId,
                                       int jumpLocalPort,
                                       String activeEndpointLabel,
                                       ClusterStateStore.NetworkScope scope,
                                       int socks5Port) {
        int dialTimeoutMs = ClusterStateStore.connectTimeoutMs(scope);
        long startMs = System.currentTimeMillis();
        Session session = null;
        try {
            JSch jsch = createConfiguredJSch();
            if (authMode == SshKeyVault.AuthMode.KEYPAIR && keyFile != null) {
                jsch.addIdentity(keyFile.getAbsolutePath());
            }
            session = jsch.getSession(node.sshUser, targetHost, targetPort);
            if (socks5Port > 0) {
                session.setProxy(new ProxySOCKS5("127.0.0.1", socks5Port));
            }
            Properties cfg = new Properties();
            cfg.put("StrictHostKeyChecking", "accept-new");
            cfg.put("GSSAPIAuthentication", "no");
            cfg.put("Compression", "none");
            cfg.put("HashKnownHosts", "no");
            if (authMode == SshKeyVault.AuthMode.KEYPAIR) {
                cfg.put("PreferredAuthentications", "publickey");
            } else {
                cfg.put("PreferredAuthentications", "password,keyboard-interactive");
                final String pwdStr = new String(pwdChars);
                session.setPassword(pwdStr);
                session.setUserInfo(new PasswordUserInfo(pwdStr));
            }
            if (hostKeyAlias != null && !hostKeyAlias.isEmpty()) {
                session.setHostKeyAlias(hostKeyAlias);
            }
            session.setConfig(cfg);
            session.setServerAliveInterval(KEEPALIVE_INTERVAL_MS);
            session.setServerAliveCountMax(KEEPALIVE_COUNT_MAX);
            session.setDaemonThread(true);
            session.connect(dialTimeoutMs);

            ManagedSession ms = new ManagedSession(node.id, session, jumpHostNodeId, jumpLocalPort, activeEndpointLabel);
            ManagedSession prev = pool.put(node.id, ms);
            if (prev != null && prev.session != null && prev.session != session) {
                try { prev.session.disconnect(); } catch (Exception ignored) { }
            }
            long elapsed = Math.max(1L, System.currentTimeMillis() - startMs);
            return new ConnectResult(true, false, false, "SSH 会话已建立 (" + elapsed + "ms)", elapsed, activeEndpointLabel);
        } catch (JSchException e) {
            if (session != null) {
                try { session.disconnect(); } catch (Exception ignored) { }
            }
            String msg = e.getMessage() == null ? e.toString() : e.getMessage();
            String lower = msg.toLowerCase(Locale.ROOT);
            if (lower.contains("auth fail") || lower.contains("auth cancel")
                    || lower.contains("permission denied")
                    || lower.contains("too many authentication failures")) {
                return new ConnectResult(false, true, true,
                        authMode == SshKeyVault.AuthMode.KEYPAIR
                                ? "公钥认证被拒绝，请确认远端 authorized_keys 或改用密码"
                                : "密码错误或服务器拒绝密码登录，请检查用户名与密码",
                        System.currentTimeMillis() - startMs, activeEndpointLabel);
            }
            if (lower.contains("hostkey has been changed") || lower.contains("reject hostkey")) {
                return new ConnectResult(false, false, false,
                        "服务器主机指纹发生变化（疑似重装或中间人），请核对后再清除 known_hosts",
                        System.currentTimeMillis() - startMs, activeEndpointLabel);
            }
            if (lower.contains("connection refused")) {
                return new ConnectResult(false, false, false,
                        "连接被拒绝，请检查目标主机 sshd 服务与端口",
                        System.currentTimeMillis() - startMs, activeEndpointLabel);
            }
            if (lower.contains("timeout") || lower.contains("timed out")) {
                return new ConnectResult(false, false, false,
                        ClusterStateStore.timeoutMessage(scope, dialTimeoutMs / 1000),
                        System.currentTimeMillis() - startMs, activeEndpointLabel);
            }
            return new ConnectResult(false, false, false, "SSH 连接失败: " + msg,
                    System.currentTimeMillis() - startMs, activeEndpointLabel);
        }
    }

    private ConnectResult connectInternal(Arm64BuildWorkflow.BuildNode node,
                                          char[] explicitPassword,
                                          Set<String> visited) {
        if (!visited.add(node.id)) {
            return new ConnectResult(false, false, false, "检测到跳板机循环引用: " + node.name, 0L);
        }
        if (visited.size() > MAX_JUMP_DEPTH + 1) {
            return new ConnectResult(false, false, false, "跳板机层级超过上限 (" + MAX_JUMP_DEPTH + ")", 0L);
        }

        SshKeyVault.AuthMode authMode = SshKeyVault.resolveAuthMode(node);
        char[] pwdChars = null;
        boolean ownsPwd = false;
        File keyFile = null;
        if (authMode == SshKeyVault.AuthMode.KEYPAIR) {
            keyFile = resolveKeyFile(node.sshKeyPath);
            if (keyFile == null || !keyFile.isFile()) {
                return new ConnectResult(false, true, false,
                        "未找到绑定私钥文件：" + node.sshKeyPath + "，请前往 SSH 密钥库确认或切回密码登录", 0L);
            }
        } else {
            if (explicitPassword != null && explicitPassword.length > 0) {
                pwdChars = explicitPassword;
            } else if (passwordProvider != null) {
                pwdChars = passwordProvider.getPassword(node.id);
                ownsPwd = true;
            }
            if (pwdChars == null || pwdChars.length == 0) {
                return new ConnectResult(false, true, false, "需要输入 SSH 密码", 0L);
            }
        }

        // Optional ProxyJump resolution
        String targetHost = node.host;
        int targetPort = node.sshPort;
        String jumpHostNodeId = "";
        int jumpLocalPort = 0;
        Session jumpSession = null;

        NodeExtrasStore.NodeExtras extras = new NodeExtrasStore(homeDir).get(node.id);
        Arm64BuildWorkflow.BuildNode jumpNode = null;
        if (extras.hasJump()) {
            jumpNode = findRemoteNode(extras.jumpNodeId);
        } else {
            jumpNode = ClusterContext.resolveJumpNode(node);
            if (jumpNode == null && node.id != null && node.id.startsWith(LabStore.LAB_ID_PREFIX) && homeDir != null) {
                LabStore.LabHost lh = new LabStore(homeDir).getHost(node.id);
                if (lh != null && !lh.jumpNodeId.isEmpty()) {
                    jumpNode = findRemoteNode(lh.jumpNodeId);
                }
            }
        }
        boolean hasJump = jumpNode != null && !jumpNode.id.equals(node.id);
        if (hasJump) {
            ConnectResult jRes = isConnected(jumpNode.id)
                    ? new ConnectResult(true, false, false, "", 0L)
                    : connectInternal(jumpNode, null, visited);
            if (!jRes.ok) {
                if (ownsPwd && pwdChars != null) Arrays.fill(pwdChars, '\0');
                return new ConnectResult(false, jRes.authRequired, jRes.authFailed,
                        "跳板机 [" + jumpNode.name + "] 连接失败: " + jRes.message, 0L);
            }
            ManagedSession jms = pool.get(jumpNode.id);
            if (jms == null || !jms.isAlive()) {
                if (ownsPwd && pwdChars != null) Arrays.fill(pwdChars, '\0');
                return new ConnectResult(false, false, false, "跳板机会话不可用", 0L);
            }
            try {
                jumpSession = jms.session;
                jumpLocalPort = jumpSession.setPortForwardingL("127.0.0.1", 0, node.host, node.sshPort);
                jumpHostNodeId = jumpNode.id;
                targetHost = "127.0.0.1";
                targetPort = jumpLocalPort;
            } catch (JSchException je) {
                if (ownsPwd && pwdChars != null) Arrays.fill(pwdChars, '\0');
                return new ConnectResult(false, false, false, "跳板机端口转发失败: " + je.getMessage(), 0L);
            }
        }

        try {
            ClusterStateStore.NetworkScope primaryScope = ClusterStateStore.classifyHost(node.host);
            String primaryLabel = node.host + ":" + node.sshPort;
            String hostKeyAlias = jumpLocalPort > 0 ? primaryLabel : "";

            // When away on 5G/external Wi-Fi with Home Gateway running, try EasyTier SOCKS5 first
            // for LAN nodes to avoid waiting for a long direct LAN connect timeout.
            boolean triedHomeGwFirst = false;
            if (!hasJump && primaryScope == ClusterStateStore.NetworkScope.LAN) {
                try {
                    HomeGatewayManager hgm = HomeGatewayManager.shared();
                    int socksPort = hgm.activeSocks5Port();
                    if (hgm.presence() == HomeGatewayManager.Presence.AWAY && socksPort > 0) {
                        triedHomeGwFirst = true;
                        HomeGatewayStore.Config gwCfg = hgm.config();
                        String etHost = node.host.equals(gwCfg.gatewayLanIp) ? gwCfg.gatewayEtIp : node.host;
                        String gwLabel = etHost + ":" + node.sshPort + " (经回家网关)";
                        ConnectResult gwRes = dialEndpoint(node, etHost, node.sshPort, primaryLabel,
                                authMode, keyFile, pwdChars, "", 0, gwLabel,
                                ClusterStateStore.NetworkScope.PUBLIC, socksPort);
                        if (gwRes.ok) {
                            return new ConnectResult(true, false, false,
                                    "已自动经回家网关连入 " + gwLabel + " (" + gwRes.handshakeMs + "ms)",
                                    gwRes.handshakeMs, gwLabel);
                        }
                        if (gwRes.authRequired || gwRes.authFailed || gwRes.message.contains("主机指纹")) {
                            return gwRes;
                        }
                    }
                } catch (Throwable ignored) { }
            }

            ConnectResult primaryRes = dialEndpoint(node, targetHost, targetPort, hostKeyAlias,
                    authMode, keyFile, pwdChars, jumpHostNodeId, jumpLocalPort, primaryLabel, primaryScope);
            if (primaryRes.ok) return primaryRes;

            if (jumpSession != null && jumpLocalPort > 0) {
                try { jumpSession.delPortForwardingL("127.0.0.1", jumpLocalPort); } catch (Exception ignored) { }
            }

            // Automatic alterHost failover (ServerBox alterUrl parity) for non-auth/non-hostkey failures
            if (!hasJump && extras.hasAlter()
                    && !primaryRes.authRequired && !primaryRes.authFailed
                    && !primaryRes.message.contains("主机指纹")) {
                String altHost = extras.alterHost;
                int altPort = extras.effectiveAlterPort(node.sshPort);
                ClusterStateStore.NetworkScope altScope = ClusterStateStore.classifyHost(altHost);
                String altLabel = altHost + ":" + altPort;
                ConnectResult altRes = dialEndpoint(node, altHost, altPort, primaryLabel,
                        authMode, keyFile, pwdChars, "", 0, altLabel, altScope);
                if (altRes.ok) {
                    return new ConnectResult(true, false, false,
                            "已自动切换至备用地址 " + altLabel + " (" + altRes.handshakeMs + "ms)",
                            altRes.handshakeMs, altLabel);
                }
            }

            // Automatic Home Gateway EasyTier SOCKS5 failover for LAN nodes when away
            if (!triedHomeGwFirst && !primaryRes.authRequired && !primaryRes.authFailed
                    && !primaryRes.message.contains("主机指纹")
                    && primaryScope == ClusterStateStore.NetworkScope.LAN) {
                try {
                    HomeGatewayManager hgm = HomeGatewayManager.shared();
                    int socksPort = hgm.activeSocks5Port();
                    if (socksPort > 0) {
                        HomeGatewayStore.Config gwCfg = hgm.config();
                        String etHost = node.host.equals(gwCfg.gatewayLanIp) ? gwCfg.gatewayEtIp : node.host;
                        String gwLabel = etHost + ":" + node.sshPort + " (经回家网关)";
                        ConnectResult gwRes = dialEndpoint(node, etHost, node.sshPort, primaryLabel,
                                authMode, keyFile, pwdChars, "", 0, gwLabel,
                                ClusterStateStore.NetworkScope.PUBLIC, socksPort);
                        if (gwRes.ok) {
                            return new ConnectResult(true, false, false,
                                    "已自动经回家网关连入 " + gwLabel + " (" + gwRes.handshakeMs + "ms)",
                                    gwRes.handshakeMs, gwLabel);
                        }
                    }
                } catch (Throwable ignored) { }
            }
            return primaryRes;
        } finally {
            if (ownsPwd && pwdChars != null) Arrays.fill(pwdChars, '\0');
        }
    }

    void disconnect(String nodeId) {
        if (nodeId == null || nodeId.isEmpty()) return;
        for (Map.Entry<String, ActiveTunnel> en : new ArrayList<>(tunnels.entrySet())) {
            if (nodeId.equals(en.getValue().nodeId)) {
                stopTunnel(en.getKey());
            }
        }
        ManagedSession ms = pool.remove(nodeId);
        if (ms != null) {
            try { ms.session.disconnect(); } catch (Exception ignored) { }
            if (!ms.jumpHostNodeId.isEmpty() && ms.jumpLocalPort > 0) {
                ManagedSession jms = pool.get(ms.jumpHostNodeId);
                if (jms != null && jms.isAlive()) {
                    try { jms.session.delPortForwardingL("127.0.0.1", ms.jumpLocalPort); } catch (Exception ignored) { }
                }
            }
        }
    }

    void disconnectAll() {
        for (String tid : new ArrayList<>(tunnels.keySet())) {
            stopTunnel(tid);
        }
        for (String nid : new ArrayList<>(pool.keySet())) {
            ManagedSession ms = pool.remove(nid);
            if (ms != null && ms.session != null) {
                try { ms.session.disconnect(); } catch (Exception ignored) { }
            }
        }
    }

    // =========================================================================
    // MULTIPLEXED EXEC
    // =========================================================================

    PtyClient.ExecResult exec(Arm64BuildWorkflow.BuildNode node,
                              String rawRemoteCmd,
                              int timeoutMs,
                              PtyClient.LineConsumer onLine) {
        if (node == null || node.isLocal()) {
            return new PtyClient.ExecResult(-1, "请选择远端 SSH 节点");
        }
        int safeTimeout = Math.max(2000, Math.min(180_000, timeoutMs));
        Semaphore sem = permitFor(node.id);
        boolean acquired = false;
        try {
            acquired = sem.tryAcquire(Math.min(CONNECT_TIMEOUT_MS, safeTimeout), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return new PtyClient.ExecResult(-1, "等待 SSH 执行通道被中断");
        }
        if (!acquired) {
            return new PtyClient.ExecResult(-1, "SSH 并发通道繁忙，请稍后重试");
        }
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                ConnectResult cr = connect(node, null);
                if (!cr.ok) {
                    String prefix = (cr.authRequired || cr.authFailed) ? "Permission denied (password): " : "";
                    return new PtyClient.ExecResult(-1, prefix + cr.message);
                }
                ManagedSession ms = pool.get(node.id);
                if (ms == null || !ms.isAlive()) {
                    if (attempt == 0) {
                        if (ms != null) evictPoisonedSession(node.id, ms);
                        continue;
                    }
                    return new PtyClient.ExecResult(-1, "SSH 会话已断开");
                }
                ChannelExec ch = null;
                try {
                    ch = (ChannelExec) ms.session.openChannel("exec");
                    ch.setCommand(rawRemoteCmd == null ? "" : rawRemoteCmd);
                    ch.setInputStream(null);
                    ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
                    ch.setErrStream(errBuf);
                    InputStream in = ch.getInputStream();
                    ch.connect(CONNECT_TIMEOUT_MS);

                    long deadline = System.currentTimeMillis() + safeTimeout;
                    StringBuilder out = new StringBuilder();
                    BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (onLine != null) onLine.accept(line);
                        if (out.length() < 131072) {
                            if (out.length() > 0) out.append('\n');
                            out.append(line);
                        }
                        if (System.currentTimeMillis() > deadline) {
                            ch.disconnect();
                            return new PtyClient.ExecResult(-1,
                                    out.length() > 0 ? out.toString() : "远程命令执行超时 (" + (safeTimeout / 1000) + "s)");
                        }
                    }
                    while (!ch.isClosed() && System.currentTimeMillis() < deadline) {
                        try { Thread.sleep(15); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                    }
                    String errText = errBuf.toString("UTF-8").trim();
                    if (!errText.isEmpty() && out.length() < 131072) {
                        if (out.length() > 0) out.append('\n');
                        out.append(errText);
                    }
                    int rc = ch.isClosed() ? ch.getExitStatus() : -1;
                    return new PtyClient.ExecResult(rc, out.toString());
                } catch (Exception e) {
                    if (attempt == 0 && isRecoverableChannelError(e, ms.isAlive())) {
                        evictPoisonedSession(node.id, ms);
                        continue;
                    }
                    return new PtyClient.ExecResult(-1, "SSH 执行失败: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                } finally {
                    if (ch != null) {
                        try { ch.disconnect(); } catch (Exception ignored) { }
                    }
                }
            }
            return new PtyClient.ExecResult(-1, "SSH 执行失败");
        } finally {
            sem.release();
        }
    }

    // =========================================================================
    // INTERACTIVE XTERM-256COLOR SHELL PTY
    // =========================================================================

    NativeSshShellSession openShell(Arm64BuildWorkflow.BuildNode node,
                                    int cols,
                                    int rows,
                                    String initialCmd,
                                    ShellListener listener) throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            ConnectResult cr = connect(node, null);
            if (!cr.ok) {
                throw new IOException(cr.message);
            }
            ManagedSession ms = pool.get(node.id);
            if (ms == null || !ms.isAlive()) {
                if (attempt == 0) {
                    if (ms != null) evictPoisonedSession(node.id, ms);
                    continue;
                }
                throw new IOException("SSH 会话已断开");
            }
            ChannelShell ch = null;
            try {
                ch = (ChannelShell) ms.session.openChannel("shell");
                ch.setPty(true);
                ch.setPtyType("xterm-256color", Math.max(20, cols), Math.max(5, rows), 0, 0);
                OutputStream out = ch.getOutputStream();
                ch.connect(CONNECT_TIMEOUT_MS);
                NativeSshShellSession shellSession = new NativeSshShellSession(ch, out, listener);
                if (initialCmd != null && !initialCmd.trim().isEmpty()) {
                    shellSession.writeAll((initialCmd.trim() + "\n").getBytes(StandardCharsets.UTF_8));
                }
                return shellSession;
            } catch (Exception e) {
                if (ch != null) {
                    try { ch.disconnect(); } catch (Exception ignored) { }
                }
                if (attempt == 0 && isRecoverableChannelError(e, ms.isAlive())) {
                    evictPoisonedSession(node.id, ms);
                    continue;
                }
                throw e;
            }
        }
        throw new IOException("SSH 终端打开失败");
    }

    // =========================================================================
    // LIVE NATIVE PORT FORWARDING (-L / -R / -D SOCKS5)
    // =========================================================================

    boolean isTunnelActive(String ruleId) {
        if (ruleId == null || ruleId.isEmpty()) return false;
        ActiveTunnel at = tunnels.get(ruleId);
        if (at == null) return false;
        if (!isConnected(at.nodeId)) {
            stopTunnel(ruleId);
            return false;
        }
        if (at.socks5 != null && !at.socks5.isRunning()) {
            stopTunnel(ruleId);
            return false;
        }
        return true;
    }

    void startTunnel(Arm64BuildWorkflow.BuildNode node, SshTunnelStore.TunnelRule rule) throws Exception {
        if (rule == null) throw new IllegalArgumentException("规则不能为空");
        stopTunnel(rule.id);
        ConnectResult cr = connect(node, null);
        if (!cr.ok) throw new IOException(cr.message);
        ManagedSession ms = pool.get(node.id);
        if (ms == null || !ms.isAlive()) throw new IOException("SSH 会话不可用");

        if (rule.type == SshTunnelStore.TunnelType.LOCAL) {
            ms.session.setPortForwardingL("0.0.0.0", rule.bindPort, rule.targetHost, rule.targetPort);
            tunnels.put(rule.id, new ActiveTunnel(rule, node.id, null, "0.0.0.0"));
        } else if (rule.type == SshTunnelStore.TunnelType.REMOTE) {
            ms.session.setPortForwardingR("0.0.0.0", rule.bindPort, rule.targetHost, rule.targetPort);
            tunnels.put(rule.id, new ActiveTunnel(rule, node.id, null, "0.0.0.0"));
        } else {
            Socks5Forwarder fwd = new Socks5Forwarder(ms.session, rule.bindPort);
            fwd.start();
            tunnels.put(rule.id, new ActiveTunnel(rule, node.id, fwd, "0.0.0.0"));
        }
    }

    /** Starts a loopback-only SSH reverse tunnel (-R 127.0.0.1:bindPort:targetHost:targetPort). */
    void startLoopbackRemoteTunnel(Arm64BuildWorkflow.BuildNode node, SshTunnelStore.TunnelRule rule) throws Exception {
        if (rule == null) throw new IllegalArgumentException("规则不能为空");
        stopTunnel(rule.id);
        ConnectResult cr = connect(node, null);
        if (!cr.ok) throw new IOException(cr.message);
        ManagedSession ms = pool.get(node.id);
        if (ms == null || !ms.isAlive()) throw new IOException("SSH 会话不可用");
        ms.session.setPortForwardingR("127.0.0.1", rule.bindPort, rule.targetHost, rule.targetPort);
        tunnels.put(rule.id, new ActiveTunnel(rule, node.id, null, "127.0.0.1"));
    }

    void stopTunnel(String ruleId) {
        ActiveTunnel at = tunnels.remove(ruleId);
        if (at == null) return;
        if (at.socks5 != null) {
            at.socks5.stop();
        } else {
            ManagedSession ms = pool.get(at.nodeId);
            if (ms != null && ms.isAlive()) {
                try {
                    if (at.rule.type == SshTunnelStore.TunnelType.LOCAL) {
                        ms.session.delPortForwardingL(at.bindHost, at.rule.bindPort);
                    } else if (at.rule.type == SshTunnelStore.TunnelType.REMOTE) {
                        ms.session.delPortForwardingR(at.bindHost, at.rule.bindPort);
                    }
                } catch (Exception ignored) { }
            }
        }
    }

    // =========================================================================
    // NATIVE BINARY SFTP TRANSFER (UP TO 16 MiB)
    // =========================================================================

    void sftpUpload(Arm64BuildWorkflow.BuildNode node, String remotePath, byte[] data) throws Exception {
        if (data == null || data.length == 0) throw new IllegalArgumentException("上传内容为空");
        if (data.length > MAX_SFTP_BYTES) throw new IllegalArgumentException("超过 16 MiB SFTP 安全上限");
        if (!LanClusterManager.isWritableRemotePath(remotePath)) {
            throw new IllegalArgumentException("不允许写入系统虚拟目录或非法路径: " + remotePath);
        }
        ConnectResult cr = connect(node, null);
        if (!cr.ok) throw new IOException(cr.message);
        ManagedSession ms = pool.get(node.id);
        if (ms == null || !ms.isAlive()) throw new IOException("SSH 会话已断开");

        ChannelSftp sftp = (ChannelSftp) ms.session.openChannel("sftp");
        sftp.connect(CONNECT_TIMEOUT_MS);
        try {
            String tmp = remotePath + ".u39tmp." + (System.currentTimeMillis() % 100000);
            try (OutputStream os = sftp.put(tmp, ChannelSftp.OVERWRITE)) {
                os.write(data);
                os.flush();
            }
            try { sftp.rm(remotePath); } catch (Exception ignored) { }
            sftp.rename(tmp, remotePath);
        } finally {
            sftp.disconnect();
        }
    }

    byte[] sftpDownload(Arm64BuildWorkflow.BuildNode node, String remotePath, int maxBytes) throws Exception {
        if (!LanClusterManager.isSafeRemotePath(remotePath)) {
            throw new IllegalArgumentException("非法远端路径: " + remotePath);
        }
        int limit = maxBytes > 0 ? Math.min(maxBytes, MAX_SFTP_BYTES) : MAX_SFTP_BYTES;
        ConnectResult cr = connect(node, null);
        if (!cr.ok) throw new IOException(cr.message);
        ManagedSession ms = pool.get(node.id);
        if (ms == null || !ms.isAlive()) throw new IOException("SSH 会话已断开");

        ChannelSftp sftp = (ChannelSftp) ms.session.openChannel("sftp");
        sftp.connect(CONNECT_TIMEOUT_MS);
        try {
            SftpATTRS attrs = sftp.lstat(remotePath);
            if (attrs.isDir()) throw new IOException("不能直接下载目录");
            if (attrs.getSize() > limit) {
                throw new IOException("文件超过 " + (limit / (1024 * 1024)) + " MiB 下载上限");
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(attrs.getSize(), 65536));
            try (InputStream is = sftp.get(remotePath)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) {
                    if (bos.size() + n > limit) throw new IOException("文件超出大小上限");
                    bos.write(buf, 0, n);
                }
            }
            return bos.toByteArray();
        } finally {
            sftp.disconnect();
        }
    }

    // =========================================================================
    // INTERNAL HELPERS: KNOWN HOSTS, USERINFO, SOCKS5
    // =========================================================================

    synchronized boolean clearHostKey(String host, int port) {
        String h = host == null ? "" : host.trim();
        if (h.isEmpty() || !knownHostsFile.isFile()) return false;
        Set<String> targets = new HashSet<>();
        targets.add(h.toLowerCase(Locale.ROOT));
        targets.add(("[" + h + "]:" + port).toLowerCase(Locale.ROOT));
        targets.add((h + ":" + port).toLowerCase(Locale.ROOT));
        try {
            List<String> lines = Files.readAllLines(knownHostsFile.toPath(), StandardCharsets.UTF_8);
            List<String> kept = new ArrayList<>(lines.size());
            boolean removedAny = false;
            for (String ln : lines) {
                String t = ln.trim();
                if (t.isEmpty() || t.startsWith("#")) {
                    kept.add(ln);
                    continue;
                }
                int sp = t.indexOf(' ');
                int tb = t.indexOf('\t');
                int end = (sp < 0) ? tb : (tb < 0 ? sp : Math.min(sp, tb));
                String hostField = end > 0 ? t.substring(0, end) : t;
                boolean matched = false;
                for (String tok : hostField.split(",")) {
                    if (targets.contains(tok.trim().toLowerCase(Locale.ROOT))) {
                        matched = true;
                        break;
                    }
                }
                if (matched) removedAny = true;
                else kept.add(ln);
            }
            if (!removedAny) return false;
            File tmp = new File(homeDir, "known_hosts.u39tmp." + (System.currentTimeMillis() % 100000));
            StringBuilder sb = new StringBuilder();
            for (String k : kept) {
                sb.append(k).append('\n');
            }
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(knownHostsFile)) {
                try (FileOutputStream fos = new FileOutputStream(knownHostsFile)) {
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private JSch createConfiguredJSch() {
        JSch jsch = new JSch();
        try {
            if (homeDir != null && (homeDir.exists() || homeDir.mkdirs())) {
                if (!knownHostsFile.exists()) {
                    try { knownHostsFile.createNewFile(); } catch (IOException ignored) { }
                }
                jsch.setKnownHosts(knownHostsFile.getAbsolutePath());
                final HostKeyRepository baseRepo = jsch.getHostKeyRepository();
                jsch.setHostKeyRepository(new TofuAcceptNewHostKeyRepo(baseRepo, knownHostsFile));
            }
        } catch (JSchException ignored) { }
        return jsch;
    }

    private Arm64BuildWorkflow.BuildNode findRemoteNode(String id) {
        if (homeDir == null || id == null || id.isEmpty()) return null;
        if (id.startsWith(LabStore.LAB_ID_PREFIX)) {
            LabStore.LabHost lh = new LabStore(homeDir).getHost(id);
            return lh != null ? lh.toBuildNode() : null;
        }
        for (Arm64BuildWorkflow.BuildNode n : new Arm64BuildWorkflow.NodeStore(homeDir).listNodes()) {
            if (n != null && !n.isLocal() && id.equals(n.id)) return n;
        }
        return null;
    }

    private static String readFirstLine(File f) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String ln = r.readLine();
            return ln == null ? "" : ln;
        }
    }

    private static void setPosixPermsBestEffort(File f, boolean privateOnly) {
        f.setReadable(false, false);
        f.setWritable(false, false);
        f.setExecutable(false, false);
        f.setReadable(true, privateOnly);
        f.setWritable(true, true);
    }

    private static final class PasswordUserInfo implements UserInfo, UIKeyboardInteractive {
        private final String password;

        PasswordUserInfo(String password) {
            this.password = password;
        }

        @Override public String getPassphrase() { return null; }
        @Override public String getPassword() { return password; }
        @Override public boolean promptPassword(String message) { return true; }
        @Override public boolean promptPassphrase(String message) { return false; }
        @Override public boolean promptYesNo(String message) { return true; }
        @Override public void showMessage(String message) { }

        @Override
        public String[] promptKeyboardInteractive(String destination, String name, String instruction,
                                                  String[] prompt, boolean[] echo) {
            if (prompt == null || prompt.length == 0) return new String[0];
            String[] answers = new String[prompt.length];
            Arrays.fill(answers, password);
            return answers;
        }
    }

    private static final class TofuAcceptNewHostKeyRepo implements HostKeyRepository {
        private final HostKeyRepository delegate;
        private final File knownHostsFile;

        TofuAcceptNewHostKeyRepo(HostKeyRepository delegate, File knownHostsFile) {
            this.delegate = delegate;
            this.knownHostsFile = knownHostsFile;
        }

        @Override
        public int check(String host, byte[] key) {
            int res = delegate.check(host, key);
            if (res == NOT_INCLUDED) {
                try {
                    HostKey hk = new HostKey(host, key);
                    delegate.add(hk, null);
                } catch (Exception ignored) { }
                return OK;
            }
            return res;
        }

        @Override public void add(HostKey hostkey, UserInfo ui) { delegate.add(hostkey, ui); }
        @Override public void remove(String host, String type) { delegate.remove(host, type); }
        @Override public void remove(String host, String type, byte[] key) { delegate.remove(host, type, key); }
        @Override public String getKnownHostsRepositoryID() { return knownHostsFile.getAbsolutePath(); }
        @Override public HostKey[] getHostKey() { return delegate.getHostKey(); }
        @Override public HostKey[] getHostKey(String host, String type) { return delegate.getHostKey(host, type); }
    }

    /** Minimal pure-Java SOCKS5 CONNECT target parser (unit-testable). */
    static final class Socks5Target {
        final String host;
        final int port;
        Socks5Target(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    static Socks5Target parseSocks5ConnectRequest(InputStream in) throws IOException {
        DataInputStream dis = new DataInputStream(in);
        int ver = dis.readUnsignedByte();
        int cmd = dis.readUnsignedByte();
        dis.readUnsignedByte(); // RSV
        int atyp = dis.readUnsignedByte();
        if (ver != 0x05 || cmd != 0x01) {
            throw new IOException("unsupported_socks5_cmd:" + cmd);
        }
        String host;
        if (atyp == 0x01) {
            byte[] ip4 = new byte[4];
            dis.readFully(ip4);
            host = InetAddress.getByAddress(ip4).getHostAddress();
        } else if (atyp == 0x03) {
            int len = dis.readUnsignedByte();
            byte[] dom = new byte[len];
            dis.readFully(dom);
            host = new String(dom, StandardCharsets.US_ASCII);
        } else if (atyp == 0x04) {
            byte[] ip6 = new byte[16];
            dis.readFully(ip6);
            host = InetAddress.getByAddress(ip6).getHostAddress();
        } else {
            throw new IOException("unsupported_socks5_atyp:" + atyp);
        }
        int port = dis.readUnsignedShort();
        return new Socks5Target(host, port);
    }

    static final class Socks5Forwarder {
        private final Session session;
        private final int bindPort;
        private ServerSocket serverSocket;
        private final AtomicBoolean running = new AtomicBoolean(false);

        Socks5Forwarder(Session session, int bindPort) {
            this.session = session;
            this.bindPort = bindPort;
        }

        boolean isRunning() {
            return running.get() && serverSocket != null && !serverSocket.isClosed();
        }

        void start() throws IOException {
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress("0.0.0.0", bindPort));
            running.set(true);
            Thread acceptThread = new Thread(() -> {
                while (running.get()) {
                    try {
                        final Socket client = serverSocket.accept();
                        Thread worker = new Thread(() -> handleClient(client), "u39-socks5-conn");
                        worker.setDaemon(true);
                        worker.start();
                    } catch (IOException e) {
                        if (!running.get()) break;
                    }
                }
            }, "u39-socks5-" + bindPort);
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        void stop() {
            running.set(false);
            if (serverSocket != null) {
                try { serverSocket.close(); } catch (IOException ignored) { }
            }
        }

        private void handleClient(Socket client) {
            ChannelDirectTCPIP ch = null;
            try {
                InputStream cin = client.getInputStream();
                OutputStream cout = client.getOutputStream();
                DataInputStream dis = new DataInputStream(cin);
                int ver = dis.readUnsignedByte();
                if (ver != 0x05) return;
                int nMethods = dis.readUnsignedByte();
                byte[] methods = new byte[nMethods];
                dis.readFully(methods);
                cout.write(new byte[]{0x05, 0x00}); // no-auth
                cout.flush();

                Socks5Target target = parseSocks5ConnectRequest(cin);
                ch = (ChannelDirectTCPIP) session.openChannel("direct-tcpip");
                ch.setHost(target.host);
                ch.setPort(target.port);
                ch.setOrgIPAddress("127.0.0.1");
                ch.setOrgPort(0);
                InputStream sshIn = ch.getInputStream();
                OutputStream sshOut = ch.getOutputStream();
                ch.connect(CONNECT_TIMEOUT_MS);

                cout.write(new byte[]{0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
                cout.flush();

                Thread up = new Thread(() -> pump(cin, sshOut), "u39-s5-up");
                up.setDaemon(true);
                up.start();
                pump(sshIn, cout);
            } catch (Exception ignored) {
                try {
                    client.getOutputStream().write(new byte[]{0x05, 0x01, 0x00, 0x01, 0, 0, 0, 0, 0, 0});
                } catch (Exception ignored2) { }
            } finally {
                if (ch != null) try { ch.disconnect(); } catch (Exception ignored) { }
                try { client.close(); } catch (Exception ignored) { }
            }
        }

        private static void pump(InputStream in, OutputStream out) {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    out.flush();
                }
            } catch (IOException ignored) { }
        }
    }
}
