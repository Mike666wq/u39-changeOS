package local.u39.containers;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

/**
 * v7.3.1 Regression Tests for Password-First SSH Auth & Consent-Gated SSH Keypair Vault:
 * - Password mode is default; keypair mode requires explicit sshKeyPath.
 * - ControlMaster multiplexing enabled on BOTH u39_ssh and u39_ssh_tty (ControlPersist=600).
 * - Key vault list command is strictly read-only (never calls ssh-keygen -t).
 * - Generate & import strictly require explicit userConsent == true.
 * - Alias validation rejects reserved names, traversal, hidden files, and .pub.
 * - Delete removes both private & public keys and NodeStore.unbindKeyPath reverts nodes to PASSWORD.
 * - Authorize command never auto-generates keys and forces password auth without piping stdin.
 */
final class V74SshKeyVaultRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean ok) {
        if (!ok) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    private static void checkThrows(String name, Class<? extends Throwable> expected, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            if (expected.isInstance(t)) {
                passed++;
                return;
            }
            throw new AssertionError("FAIL (" + name + "): expected " + expected.getSimpleName() + " got " + t);
        }
        throw new AssertionError("FAIL (expected " + expected.getSimpleName() + "): " + name);
    }

    public static void main(String[] args) throws Exception {
        Arm64BuildWorkflow.BuildNode pwdNode = new Arm64BuildWorkflow.BuildNode(
                "n_pwd", "MintPwd", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.60", 22, "dev", "", "x86_64", true, "~/u39-builds", "");
        Arm64BuildWorkflow.BuildNode keyNode = new Arm64BuildWorkflow.BuildNode(
                "n_key", "NasKey", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                "192.168.31.200", 2222, "root", "/persist/.ssh/u39-cluster", "arm64", true, "/opt/u39", "");

        // 1. AuthMode & KEYOPT
        check("empty keyPath -> PASSWORD", SshKeyVault.resolveAuthMode(pwdNode) == SshKeyVault.AuthMode.PASSWORD);
        check("explicit keyPath -> KEYPAIR", SshKeyVault.resolveAuthMode(keyNode) == SshKeyVault.AuthMode.KEYPAIR);
        check("resolveEffectiveKeyPath returns empty for password mode",
                LanClusterManager.resolveEffectiveKeyPath(pwdNode).isEmpty());
        check("resolveEffectiveKeyPath returns explicit key",
                "/persist/.ssh/u39-cluster".equals(LanClusterManager.resolveEffectiveKeyPath(keyNode)));

        String pwdInter = SshKeyVault.buildKeyArgSnippet(pwdNode, true);
        check("PASSWORD interactive forces password auth & no -i",
                pwdInter.contains("PubkeyAuthentication=no") && !pwdInter.contains(" -i "));
        String pwdBatch = SshKeyVault.buildKeyArgSnippet(pwdNode, false);
        check("PASSWORD non-interactive does not inject default key",
                "KEYOPT=''; ".equals(pwdBatch));
        String keyOpt = SshKeyVault.buildKeyArgSnippet(keyNode, true);
        check("KEYPAIR binds explicit -i and IdentitiesOnly=yes",
                keyOpt.contains("-i /persist/.ssh/u39-cluster") && keyOpt.contains("IdentitiesOnly=yes"));

        // 2. Interactive ControlMaster enabled on u39_ssh_tty
        String mux = ClusterContext.buildMultiplexedSshSnippet();
        int idxTty = mux.indexOf("u39_ssh_tty()");
        check("ControlMaster enabled on u39_ssh_tty",
                idxTty > 0 && mux.substring(idxTty).contains("ControlMaster=auto")
                        && mux.substring(idxTty).contains("ControlPersist=600"));

        // 3. Alias validation
        check("valid alias accepted", "u39-cluster_1".equals(SshKeyVault.validateAlias("u39-cluster_1")));
        checkThrows("reject empty alias", IllegalArgumentException.class, () -> SshKeyVault.validateAlias(""));
        checkThrows("reject hidden alias", IllegalArgumentException.class, () -> SshKeyVault.validateAlias(".secret"));
        checkThrows("reject .pub alias", IllegalArgumentException.class, () -> SshKeyVault.validateAlias("id_ed25519.pub"));
        checkThrows("reject known_hosts", IllegalArgumentException.class, () -> SshKeyVault.validateAlias("known_hosts"));
        checkThrows("reject authorized_keys", IllegalArgumentException.class, () -> SshKeyVault.validateAlias("authorized_keys"));
        checkThrows("reject config", IllegalArgumentException.class, () -> SshKeyVault.validateAlias("config"));
        checkThrows("reject traversal", IllegalArgumentException.class, () -> SshKeyVault.validateAlias("../x"));
        checkThrows("reject shell chars", IllegalArgumentException.class, () -> SshKeyVault.validateAlias("a;id"));

        // 4. Read-only list command & parser
        String listCmd = SshKeyVault.buildListKeysCommand();
        check("list command never generates keys", !listCmd.contains("ssh-keygen -t"));
        check("list command checks /persist/.ssh", listCmd.contains("/persist/.ssh"));
        List<SshKeyVault.KeyInfo> empty = SshKeyVault.parseListKeysOutput("U39_KEYS_EMPTY\n");
        check("parseListKeysOutput empty", empty.isEmpty());
        List<SshKeyVault.KeyInfo> parsed = SshKeyVault.parseListKeysOutput(
                "U39_KEY|u39-cluster|1|1|ssh-ed25519|SHA256:abc123|ssh-ed25519 AAAAC3 u39-tablet\n"
                        + "U39_KEY|known_hosts|1|0|unknown||\n"
                        + "U39_KEY|nas-rsa|1|1|ssh-rsa|SHA256:def456|ssh-rsa AAAAB3 nas\n");
        check("parseListKeysOutput parses 2 valid & filters reserved", parsed.size() == 2);
        check("parsed key alias & fingerprint",
                "u39-cluster".equals(parsed.get(0).alias) && "SHA256:abc123".equals(parsed.get(0).fingerprint));

        // 5. Consent-gated generate
        checkThrows("generate blocks without consent", IllegalStateException.class,
                () -> SshKeyVault.buildGenerateKeypairCommand("u39-cluster", "ed25519", "u39-tablet", false));
        String genCmd = SshKeyVault.buildGenerateKeypairCommand("u39-cluster", "ed25519", "u39-tablet", true);
        check("generate refuses overwrite", genCmd.contains("U39_KEY_EXISTS"));
        check("generate chmod 600 & created marker", genCmd.contains("chmod 600") && genCmd.contains("U39_KEY_CREATED|u39-cluster"));
        String genRsa = SshKeyVault.buildGenerateKeypairCommand("rsa-key", "rsa", "u39", true);
        check("generate supports rsa 4096", genRsa.contains("-t rsa -b 4096"));
        checkThrows("generate rejects unknown algo", IllegalArgumentException.class,
                () -> SshKeyVault.buildGenerateKeypairCommand("bad", "dsa", "u39", true));

        // 6. Consent-gated import
        String fakePem = "-----BEGIN OPENSSH PRIVATE KEY-----\nabcdef123456\n-----END OPENSSH PRIVATE KEY-----\n";
        checkThrows("import blocks without consent", IllegalStateException.class,
                () -> SshKeyVault.buildImportKeypairCommand("imp-key", fakePem, false));
        checkThrows("import rejects non-PEM", IllegalArgumentException.class,
                () -> SshKeyVault.buildImportKeypairCommand("imp-key", "hello world", true));
        String impCmd = SshKeyVault.buildImportKeypairCommand("imp-key", fakePem, true);
        check("import derives pubkey & deletes invalid priv",
                impCmd.contains("ssh-keygen -y -f") && impCmd.contains("U39_KEY_INVALID") && impCmd.contains("U39_KEY_IMPORTED|imp-key"));

        // 7. Delete removes both private & public key
        String delCmd = SshKeyVault.buildDeleteKeypairCommand("u39-cluster");
        check("delete removes priv and pub",
                delCmd.contains("'/persist/.ssh/u39-cluster'") && delCmd.contains("'/persist/.ssh/u39-cluster.pub'")
                        && delCmd.contains("U39_KEY_DELETED|u39-cluster"));

        // 8. Authorize existing keypair (never auto-generates, non-piped tty, password auth)
        String authCmd = SshKeyVault.buildAuthorizeExistingKeyCommand(pwdNode, "u39-cluster");
        check("authorize existing never calls ssh-keygen", !authCmd.contains("ssh-keygen"));
        check("authorize existing checks pub exists", authCmd.contains("/persist/.ssh/u39-cluster.pub"));
        check("authorize existing forces password auth & no pipe into u39_ssh_tty",
                authCmd.contains("PubkeyAuthentication=no") && !authCmd.contains("| u39_ssh_tty"));

        // 9. ControlMaster close command
        String closeCmd = SshKeyVault.buildCloseControlMasterCommand(pwdNode);
        check("close ControlMaster uses -O exit", closeCmd.contains("-O exit") && closeCmd.contains("U39_CTL_CLOSED"));

        // 10. NodeStore.unbindKeyPath
        File tmpDir = Files.createTempDirectory("u39-kvtest-").toFile();
        try {
            Arm64BuildWorkflow.NodeStore store = new Arm64BuildWorkflow.NodeStore(tmpDir);
            Arm64BuildWorkflow.BuildNode a = store.saveRemoteNode(null, "A", "192.168.1.10", 22, "u",
                    "/persist/.ssh/shared-key", "x86_64", true, "~/w", "");
            Arm64BuildWorkflow.BuildNode b = store.saveRemoteNode(null, "B", "192.168.1.11", 22, "u",
                    "/persist/.ssh/other-key", "arm64", true, "~/w", "");
            int changed = store.unbindKeyPath("/persist/.ssh/shared-key");
            check("unbindKeyPath updated 1 node", changed == 1);
            check("node A reverted to PASSWORD", store.findById(a.id).sshKeyPath.isEmpty());
            check("node B kept other-key", "/persist/.ssh/other-key".equals(store.findById(b.id).sshKeyPath));
        } finally {
            File[] fs = tmpDir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            tmpDir.delete();
        }

        // 11. v7.4.0 SshCredentialVault AES-256-GCM core
        javax.crypto.KeyGenerator kg = javax.crypto.KeyGenerator.getInstance("AES");
        kg.init(256);
        javax.crypto.SecretKey testKey = kg.generateKey();
        String secret = "P@ss'w0rd\"$`\\中文!";
        byte[] plain = SshCredentialVault.charsToUtf8(secret.toCharArray());
        byte[] blob1 = SshCredentialVault.encryptWithKey(testKey, plain);
        byte[] blob2 = SshCredentialVault.encryptWithKey(testKey, plain);
        check("AES-GCM uses random IV", !java.util.Arrays.equals(blob1, blob2));
        String b64 = SshCredentialVault.encodeBlob(blob1);
        char[] recovered = SshCredentialVault.utf8ToChars(
                SshCredentialVault.decryptWithKey(testKey, SshCredentialVault.decodeBlob(b64)));
        check("AES-GCM round-trip matches exact secret", secret.equals(new String(recovered)));
        byte[] tampered = java.util.Arrays.copyOf(blob1, blob1.length);
        tampered[tampered.length - 1] ^= 0x01;
        boolean tamperCaught = false;
        try {
            SshCredentialVault.decryptWithKey(testKey, tampered);
        } catch (javax.crypto.AEADBadTagException expected) {
            tamperCaught = true;
        }
        check("AES-GCM detects ciphertext tampering", tamperCaught);

        // 12. v7.4.0 ControlMaster check, ephemeral SSH_ASKPASS & parseEstablishResult
        String chkCmd = SshKeyVault.buildCheckControlMasterCommand(pwdNode);
        check("check ControlMaster uses -O check & U39_CTL_ALIVE",
                chkCmd.contains("-O check") && chkCmd.contains("U39_CTL_ALIVE"));

        String estCmd = SshKeyVault.buildEstablishPasswordSessionCommand(pwdNode, secret.toCharArray());
        check("establish uses SSH_ASKPASS_REQUIRE=force", estCmd.contains("SSH_ASKPASS_REQUIRE=force"));
        check("establish self-destructs askpass script", estCmd.contains("rm -f \"$0\"") && estCmd.contains("trap "));
        check("establish uses ControlMaster=auto & ControlPersist=600",
                estCmd.contains("ControlMaster=auto") && estCmd.contains("ControlPersist=600"));
        check("establish redirects stdin away from ControlPersist daemon", estCmd.contains("</dev/null"));
        check("establish does not leak raw plaintext password", !estCmd.contains(secret));
        checkThrows("establish rejects empty password", IllegalArgumentException.class,
                () -> SshKeyVault.buildEstablishPasswordSessionCommand(pwdNode, new char[0]));

        SshKeyVault.AuthEstablishResult okRes = SshKeyVault.parseEstablishResult(0, "U39_SSH_AUTH_OK\n");
        check("parseEstablishResult ok", okRes.success && !okRes.authRejected);
        SshKeyVault.AuthEstablishResult badPwd = SshKeyVault.parseEstablishResult(255, "dev@192.168.31.60: Permission denied (password).");
        check("parseEstablishResult authRejected", !badPwd.success && badPwd.authRejected);
        SshKeyVault.AuthEstablishResult refRes = SshKeyVault.parseEstablishResult(255, "Connection refused");
        check("parseEstablishResult refused", !refRes.success && !refRes.authRejected && refRes.friendlyMessage.contains("拒绝"));
        SshKeyVault.AuthEstablishResult toRes = SshKeyVault.parseEstablishResult(255, "Connection timed out");
        check("parseEstablishResult timeout", !toRes.success && toRes.friendlyMessage.contains("超时"));

        // 13. v7.4.0 Install existing public key over authenticated ControlMaster session
        String instCmd = SshKeyVault.buildInstallPublicKeyOverSessionCommand(pwdNode, "u39-cluster");
        check("installOverSession never calls ssh-keygen", !instCmd.contains("ssh-keygen"));
        check("installOverSession uses BatchMode=yes & checks .pub",
                instCmd.contains("BatchMode=yes") && instCmd.contains("/persist/.ssh/u39-cluster.pub")
                        && instCmd.contains("U39_PUBKEY_INSTALLED|u39-cluster"));

        System.out.println("PASS: V74SshKeyVaultRegressionTest (" + passed + " checks)");
    }
}
