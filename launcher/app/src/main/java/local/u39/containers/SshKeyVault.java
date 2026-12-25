package local.u39.containers;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * v7.3.1 Pure-Java Password-First SSH Auth & Consent-Gated Keypair Vault.
 *
 * Core principles:
 * 1) Password login is the default (Step 1); SSH keypair is strictly optional.
 * 2) Opening/listing the vault or connecting to a host NEVER auto-generates keys.
 * 3) Persisting a new or imported keypair under /persist/.ssh/ requires explicit user consent.
 * 4) One reusable keypair can be authorized and bound across multiple remote Linux hosts (1:N).
 * 5) Zero Android dependencies so it runs directly inside host JVM unit tests.
 */
final class SshKeyVault {
    static final String SSH_DIR = "/persist/.ssh";
    static final int MAX_IMPORT_KEY_BYTES = 16384;

    private static final Pattern SAFE_ALIAS = Pattern.compile("^[A-Za-z0-9._-]{1,40}$");
    private static final Pattern SAFE_COMMENT = Pattern.compile("^[A-Za-z0-9._@-]{1,48}$");
    private static final Pattern SAFE_SSH_KEY_PATH = Pattern.compile("^[A-Za-z0-9._/~-]{1,160}$");
    private static final Set<String> RESERVED_NAMES;

    static {
        Set<String> s = new HashSet<>();
        s.add(".");
        s.add("..");
        s.add("known_hosts");
        s.add("known_hosts.old");
        s.add("authorized_keys");
        s.add("authorized_keys2");
        s.add("config");
        RESERVED_NAMES = Collections.unmodifiableSet(s);
    }

    private SshKeyVault() { }

    enum AuthMode { PASSWORD, KEYPAIR }

    static final class KeyInfo {
        final String alias;
        final String privatePath;
        final String publicPath;
        final String keyType;
        final String fingerprint;
        final String publicKey;
        final boolean hasPrivateKey;
        final boolean hasPublicKey;

        KeyInfo(String alias, String privatePath, String publicPath, String keyType,
                String fingerprint, String publicKey, boolean hasPrivateKey, boolean hasPublicKey) {
            this.alias = alias == null ? "" : alias;
            this.privatePath = privatePath == null ? "" : privatePath;
            this.publicPath = publicPath == null ? "" : publicPath;
            this.keyType = keyType == null ? "" : keyType;
            this.fingerprint = fingerprint == null ? "" : fingerprint;
            this.publicKey = publicKey == null ? "" : publicKey;
            this.hasPrivateKey = hasPrivateKey;
            this.hasPublicKey = hasPublicKey;
        }
    }

    static final class AuthEstablishResult {
        final boolean success;
        final boolean authRejected;
        final String friendlyMessage;

        AuthEstablishResult(boolean success, boolean authRejected, String friendlyMessage) {
            this.success = success;
            this.authRejected = authRejected;
            this.friendlyMessage = friendlyMessage == null ? "" : friendlyMessage;
        }
    }

    static AuthMode resolveAuthMode(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) return AuthMode.PASSWORD;
        String k = node.sshKeyPath == null ? "" : node.sshKeyPath.trim();
        if (!k.isEmpty() && SAFE_SSH_KEY_PATH.matcher(k).matches()) {
            return AuthMode.KEYPAIR;
        }
        return AuthMode.PASSWORD;
    }

    static String keyAliasFromPath(String keyPath) {
        if (keyPath == null) return "";
        String k = keyPath.trim();
        if (k.isEmpty()) return "";
        int idx = k.lastIndexOf('/');
        String base = idx >= 0 ? k.substring(idx + 1) : k;
        return base.endsWith(".pub") ? base.substring(0, base.length() - 4) : base;
    }

    static String validateAlias(String raw) {
        if (raw == null) throw new IllegalArgumentException("密钥名称不能为空");
        String a = raw.trim();
        if (a.isEmpty() || !SAFE_ALIAS.matcher(a).matches()) {
            throw new IllegalArgumentException("密钥名称仅允许字母、数字、. _ -（1-40 字符）");
        }
        if (a.startsWith(".") || a.endsWith(".pub") || RESERVED_NAMES.contains(a.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("密钥名称不能为隐藏文件、.pub 后缀或 SSH 保留文件名");
        }
        return a;
    }

    static String privateKeyPath(String alias) {
        return SSH_DIR + "/" + validateAlias(alias);
    }

    static String publicKeyPath(String alias) {
        return SSH_DIR + "/" + validateAlias(alias) + ".pub";
    }

    /**
     * Generates the POSIX sh KEYOPT assignment respecting AuthMode.
     * - KEYPAIR mode: explicitly binds `-i <key> -o IdentitiesOnly=yes`.
     * - PASSWORD mode (interactive): forces password/keyboard-interactive and disables pubkey auth.
     * - PASSWORD mode (non-interactive): never injects a default keypair; reuses an active ControlMaster socket if present.
     */
    static String buildKeyArgSnippet(Arm64BuildWorkflow.BuildNode node, boolean interactive) {
        if (resolveAuthMode(node) == AuthMode.KEYPAIR) {
            String key = node.sshKeyPath.trim();
            return "KEYOPT=''; if [ -f " + FileGuard.shQuote(key) + " ]; then KEYOPT='-i " + key + " -o IdentitiesOnly=yes'; fi; ";
        }
        if (interactive) {
            return "KEYOPT='-o PubkeyAuthentication=no -o PreferredAuthentications=password,keyboard-interactive'; ";
        }
        return "KEYOPT=''; ";
    }

    /** Strictly read-only: lists persisted keypairs under /persist/.ssh without ever creating any key. */
    static String buildListKeysCommand() {
        return "if [ ! -d " + SSH_DIR + " ]; then echo 'U39_KEYS_EMPTY'; exit 0; fi; "
                + "KG=''; "
                + "if command -v ssh-keygen >/dev/null 2>&1; then KG='ssh-keygen'; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh-keygen >/dev/null 2>&1' 2>/dev/null; then "
                + "KG='docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " ssh-keygen'; fi; "
                + "FOUND=0; "
                + "for f in " + SSH_DIR + "/*; do "
                + "[ -f \"$f\" ] || continue; "
                + "base=$(basename \"$f\"); "
                + "case \"$base\" in *.pub|known_hosts*|authorized_keys*|config*|.*) continue ;; esac; "
                + "FOUND=1; "
                + "hp=1; hb=0; kt='unknown'; fp=''; pk=''; "
                + "if [ -f \"$f.pub\" ]; then hb=1; pk=$(head -n 1 \"$f.pub\" 2>/dev/null | tr -d '\\r\\n'); "
                + "kt=$(printf '%s' \"$pk\" | awk '{print $1}'); fi; "
                + "if [ -n \"$KG\" ]; then "
                + "if [ \"$hb\" = 1 ]; then fp=$($KG -lf \"$f.pub\" 2>/dev/null | awk '{print $2}') || true; "
                + "else fp=$($KG -lf \"$f\" 2>/dev/null | awk '{print $2}') || true; fi; "
                + "fi; "
                + "printf 'U39_KEY|%s|%s|%s|%s|%s|%s\\n' \"$base\" \"$hp\" \"$hb\" \"$kt\" \"$fp\" \"$pk\"; "
                + "done; "
                + "if [ \"$FOUND\" = 0 ]; then echo 'U39_KEYS_EMPTY'; fi";
    }

    static List<KeyInfo> parseListKeysOutput(String output) {
        List<KeyInfo> out = new ArrayList<>();
        if (output == null || output.trim().isEmpty()) return out;
        for (String raw : output.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String ln = raw.trim();
            if (!ln.startsWith("U39_KEY|")) continue;
            String[] p = ln.split("\\|", 7);
            if (p.length < 7) continue;
            String alias;
            try {
                alias = validateAlias(p[1].trim());
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            boolean hasPriv = "1".equals(p[2].trim());
            boolean hasPub = "1".equals(p[3].trim());
            String type = p[4].trim();
            String fp = p[5].trim();
            String pub = p[6].trim();
            out.add(new KeyInfo(alias, SSH_DIR + "/" + alias, SSH_DIR + "/" + alias + ".pub",
                    type, fp, pub, hasPriv, hasPub));
        }
        return out;
    }

    /** Generates a new reusable keypair under /persist/.ssh/ ONLY after explicit user consent. */
    static String buildGenerateKeypairCommand(String alias, String algorithm, String comment, boolean userConsented) {
        if (!userConsented) {
            throw new IllegalStateException("user_consent_required");
        }
        String safeAlias = validateAlias(alias);
        String algo = algorithm == null ? "ed25519" : algorithm.trim().toLowerCase(Locale.ROOT);
        String algoArgs;
        if ("ed25519".equals(algo)) {
            algoArgs = "-t ed25519";
        } else if ("rsa".equals(algo)) {
            algoArgs = "-t rsa -b 4096";
        } else {
            throw new IllegalArgumentException("仅支持 ed25519 或 rsa 算法");
        }
        String cmt = (comment == null || comment.trim().isEmpty()) ? "u39-cluster" : comment.trim();
        if (!SAFE_COMMENT.matcher(cmt).matches()) {
            throw new IllegalArgumentException("密钥注释仅允许字母、数字、. _ @ -");
        }
        String priv = SSH_DIR + "/" + safeAlias;
        String pub = priv + ".pub";
        return "set -e; mkdir -p " + SSH_DIR + "; chmod 700 " + SSH_DIR + "; "
                + "if [ -e " + FileGuard.shQuote(priv) + " ]; then echo 'U39_KEY_EXISTS'; exit 1; fi; "
                + "if command -v ssh-keygen >/dev/null 2>&1; then "
                + "ssh-keygen " + algoArgs + " -N '' -C " + FileGuard.shQuote(cmt) + " -f " + FileGuard.shQuote(priv) + " >/dev/null; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh-keygen >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " ssh-keygen " + algoArgs + " -N '' -C " + FileGuard.shQuote(cmt)
                + " -f " + FileGuard.shQuote("/root/.ssh/" + safeAlias) + " >/dev/null; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1; "
                + "ssh-keygen " + algoArgs + " -N '' -C " + FileGuard.shQuote(cmt) + " -f " + FileGuard.shQuote(priv) + " >/dev/null; fi; "
                + "chmod 600 " + FileGuard.shQuote(priv) + " 2>/dev/null || true; "
                + "chmod 644 " + FileGuard.shQuote(pub) + " 2>/dev/null || true; "
                + "echo " + FileGuard.shQuote("U39_KEY_CREATED|" + safeAlias);
    }

    /** Imports an existing private key PEM into /persist/.ssh/ ONLY after explicit user consent. */
    static String buildImportKeypairCommand(String alias, String privateKeyPem, boolean userConsented) {
        if (!userConsented) {
            throw new IllegalStateException("user_consent_required");
        }
        String safeAlias = validateAlias(alias);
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
        if (bytes.length > MAX_IMPORT_KEY_BYTES) {
            throw new IllegalArgumentException("私钥内容超过 16 KiB 上限");
        }
        String b64 = Base64.getEncoder().encodeToString(bytes);
        String priv = SSH_DIR + "/" + safeAlias;
        String pub = priv + ".pub";
        return "set -e; mkdir -p " + SSH_DIR + "; chmod 700 " + SSH_DIR + "; "
                + "if [ -e " + FileGuard.shQuote(priv) + " ]; then echo 'U39_KEY_EXISTS'; exit 1; fi; "
                + "printf '%s' " + FileGuard.shQuote(b64) + " | base64 -d > " + FileGuard.shQuote(priv) + "; "
                + "chmod 600 " + FileGuard.shQuote(priv) + "; "
                + "if command -v ssh-keygen >/dev/null 2>&1; then "
                + "ssh-keygen -y -f " + FileGuard.shQuote(priv) + " > " + FileGuard.shQuote(pub) + " || { rm -f " + FileGuard.shQuote(priv) + " " + FileGuard.shQuote(pub) + "; echo 'U39_KEY_INVALID'; exit 1; }; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh-keygen >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " ssh-keygen -y -f " + FileGuard.shQuote("/root/.ssh/" + safeAlias) + " > " + FileGuard.shQuote(pub) + " || { rm -f " + FileGuard.shQuote(priv) + " " + FileGuard.shQuote(pub) + "; echo 'U39_KEY_INVALID'; exit 1; }; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1; "
                + "ssh-keygen -y -f " + FileGuard.shQuote(priv) + " > " + FileGuard.shQuote(pub) + " || { rm -f " + FileGuard.shQuote(priv) + " " + FileGuard.shQuote(pub) + "; echo 'U39_KEY_INVALID'; exit 1; }; fi; "
                + "chmod 644 " + FileGuard.shQuote(pub) + " 2>/dev/null || true; "
                + "echo " + FileGuard.shQuote("U39_KEY_IMPORTED|" + safeAlias);
    }

    /** Permanently deletes BOTH private and public key files of a managed keypair. */
    static String buildDeleteKeypairCommand(String alias) {
        String safeAlias = validateAlias(alias);
        String priv = SSH_DIR + "/" + safeAlias;
        String pub = priv + ".pub";
        return "set -e; rm -f " + FileGuard.shQuote(priv) + " " + FileGuard.shQuote(pub) + "; "
                + "echo " + FileGuard.shQuote("U39_KEY_DELETED|" + safeAlias);
    }

    /**
     * Authorizes an EXISTING managed keypair onto a remote device via interactive password SSH.
     * NEVER auto-generates a keypair; fails clearly if the requested alias does not exist.
     */
    static String buildAuthorizeExistingKeyCommand(Arm64BuildWorkflow.BuildNode node, String keyAlias) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String safeAlias = validateAlias(keyAlias);
        String pub = SSH_DIR + "/" + safeAlias + ".pub";
        return "if [ ! -f " + FileGuard.shQuote(pub) + " ]; then "
                + "echo " + FileGuard.shQuote("[U39] 指定公钥 " + safeAlias + " 不存在，请先在「SSH 密钥库」中经确认创建或导入密钥。") + "; exit 1; fi; "
                + ClusterContext.buildMultiplexedSshSnippet()
                + "PK=\"$(cat " + FileGuard.shQuote(pub) + ")\"; "
                + "if [ -z \"$PK\" ]; then echo '[U39] 未读取到公钥内容'; exit 1; fi; "
                + "echo " + FileGuard.shQuote("[U39] 正在将已有密钥「" + safeAlias + "」授权到 " + node.sshUser + "@" + node.host + ":" + node.sshPort + "（请按提示输入一次远端密码）…") + "; "
                + "u39_ssh_tty -o PubkeyAuthentication=no -o PreferredAuthentications=password,keyboard-interactive "
                + "-o StrictHostKeyChecking=accept-new " + ClusterContext.resolveJumpOpt(node) + "-p " + node.sshPort + " "
                + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " \"mkdir -p ~/.ssh && chmod 700 ~/.ssh && (grep -qxF '$PK' ~/.ssh/authorized_keys 2>/dev/null || printf '%s\\n' '$PK' >> ~/.ssh/authorized_keys) && chmod 600 ~/.ssh/authorized_keys && echo "
                + "[U39] 免密公钥授权成功（复用密钥: " + safeAlias + "）！\"";
    }

    /** Checks whether a live ControlMaster session socket exists for a remote node. */
    static String buildCheckControlMasterCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.buildMultiplexedSshSnippet()
                + "u39_ssh -O check " + ClusterContext.resolveJumpOpt(node) + "-p " + node.sshPort + " "
                + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " >/dev/null 2>&1 && echo 'U39_CTL_ALIVE' || echo 'U39_CTL_DEAD'";
    }

    /**
     * Establishes a ControlMaster session using an ephemeral self-destructing SSH_ASKPASS script.
     * - Password bytes are base64-encoded (zero shell metacharacter exposure, zero raw plaintext in command).
     * - Askpass script deletes itself immediately on first execution and via EXIT trap.
     * - Redirects stdin/stdout/stderr away from the backgrounded ControlPersist daemon so PtyClient.exec returns immediately.
     */
    static String buildEstablishPasswordSessionCommand(Arm64BuildWorkflow.BuildNode node, char[] password) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        if (password == null || password.length == 0) throw new IllegalArgumentException("SSH 密码不能为空");
        byte[] utf8 = new String(password).getBytes(StandardCharsets.UTF_8);
        String b64 = Base64.getEncoder().encodeToString(utf8);
        java.util.Arrays.fill(utf8, (byte) 0);

        String ctlDir = ClusterContext.SSH_CTL_DIR;
        String target = FileGuard.shQuote(node.sshUser + "@" + node.host);
        String inner = "mkdir -p " + ctlDir + " && chmod 700 " + ctlDir + " 2>/dev/null || true; "
                + "ap=\"/tmp/u39-ap-$$\"; out=\"/tmp/u39-so-$$\"; "
                + "trap 'rm -f \"$ap\" \"$out\"' EXIT; "
                + "umask 077; "
                + "printf '#!/bin/sh\\nrm -f \"$0\"\\nprintf '\\''%%s'\\'' '\\''" + b64 + "'\\'' | base64 -d\\n' > \"$ap\"; "
                + "chmod 700 \"$ap\"; "
                + "SSH_ASKPASS=\"$ap\" SSH_ASKPASS_REQUIRE=force DISPLAY=:0 "
                + "ssh -o ControlMaster=auto -o ControlPath=" + ctlDir + "/%r@%h-%p -o ControlPersist=600 "
                + "-o PubkeyAuthentication=no -o PreferredAuthentications=password,keyboard-interactive "
                + "-o NumberOfPasswordPrompts=1 -o ConnectTimeout=8 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOptUnquoted(node) + "-p " + node.sshPort + " " + target + " 'echo U39_SSH_AUTH_OK' </dev/null >\"$out\" 2>&1; "
                + "rc=$?; cat \"$out\"; rm -f \"$ap\" \"$out\"; exit $rc";

        return "if command -v ssh >/dev/null 2>&1; then "
                + "sh -c " + FileGuard.shQuote(inner) + "; "
                + "elif docker exec " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c 'command -v ssh >/dev/null 2>&1' 2>/dev/null; then "
                + "docker exec -i " + Arm64BuildWorkflow.BUILDER_CONTAINER + " sh -c " + FileGuard.shQuote(inner) + "; "
                + "else apk add --no-cache openssh-client >/dev/null 2>&1 || true; "
                + "sh -c " + FileGuard.shQuote(inner) + "; fi";
    }

    static AuthEstablishResult parseEstablishResult(int exitCode, String output) {
        String out = output == null ? "" : output;
        if (exitCode == 0 && out.contains("U39_SSH_AUTH_OK")) {
            return new AuthEstablishResult(true, false, "SSH 会话已建立");
        }
        String lower = out.toLowerCase(Locale.ROOT);
        if (lower.contains("permission denied") || lower.contains("authentication failed")) {
            return new AuthEstablishResult(false, true, "密码错误或服务器禁止密码登录，请检查用户名与密码");
        }
        if (lower.contains("connection refused")) {
            return new AuthEstablishResult(false, false, "连接被拒绝，请检查目标主机 sshd 服务与端口");
        }
        if (lower.contains("timed out") || lower.contains("no route")) {
            return new AuthEstablishResult(false, false, "连接超时或网络不可达，请确认与平板处于同一局域网");
        }
        String trimmed = out.trim();
        if (trimmed.length() > 140) trimmed = trimmed.substring(0, 140);
        return new AuthEstablishResult(false, false, trimmed.isEmpty() ? "SSH 认证失败" : trimmed);
    }

    /** Installs an EXISTING managed keypair's .pub over an already-authenticated ControlMaster session. */
    static String buildInstallPublicKeyOverSessionCommand(Arm64BuildWorkflow.BuildNode node, String keyAlias) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        String safeAlias = validateAlias(keyAlias);
        String pub = SSH_DIR + "/" + safeAlias + ".pub";
        String remote = "mkdir -p ~/.ssh && chmod 700 ~/.ssh && "
                + "if [ -n \"$PK\" ]; then "
                + "(grep -qxF \"$PK\" ~/.ssh/authorized_keys 2>/dev/null || printf '%s\\n' \"$PK\" >> ~/.ssh/authorized_keys) "
                + "&& chmod 600 ~/.ssh/authorized_keys && echo " + FileGuard.shQuote("U39_PUBKEY_INSTALLED|" + safeAlias) + "; "
                + "else echo 'U39_PUBKEY_EMPTY'; exit 1; fi";
        return "if [ ! -f " + FileGuard.shQuote(pub) + " ]; then echo 'U39_PUBKEY_MISSING'; exit 1; fi; "
                + ClusterContext.buildMultiplexedSshSnippet()
                + "PK=\"$(cat " + FileGuard.shQuote(pub) + ")\"; "
                + "u39_ssh -o BatchMode=yes -o ConnectTimeout=6 -o StrictHostKeyChecking=accept-new "
                + ClusterContext.resolveJumpOpt(node) + "-p "
                + node.sshPort + " " + FileGuard.shQuote(node.sshUser + "@" + node.host)
                + " \"PK='$PK'; " + remote.replace("\"", "\\\"") + "\" 2>&1";
    }

    /** Explicitly terminates a live ControlMaster session socket for a remote node. */
    static String buildCloseControlMasterCommand(Arm64BuildWorkflow.BuildNode node) {
        if (node == null || node.isLocal()) throw new IllegalArgumentException("请选择远端局域网 Linux 节点");
        return ClusterContext.buildMultiplexedSshSnippet()
                + "u39_ssh -O exit " + ClusterContext.resolveJumpOpt(node) + "-p " + node.sshPort + " "
                + FileGuard.shQuote(node.sshUser + "@" + node.host) + " 2>/dev/null || true; "
                + "echo 'U39_CTL_CLOSED'";
    }
}
