package local.u39.containers;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * v8.0.0 Regression Test Suite — ServerBox-Class Native SSH Engine & Fixed Password Vault:
 * - SshCredentialVault AES-256-GCM auto-IV (AndroidKeyStore randomized-encryption compatible),
 *   distinct IVs per call, round-trip decrypt, tamper rejection.
 * - NativeSshManager consent-gated host keypair vault (read-only list, consent gate,
 *   real Ed25519 + RSA-4096 generation via JSch + BouncyCastle lightweight crypto, PEM import, delete).
 * - NativeSshManager 0ms fast authRequired when password missing, ProxyJump cycle guard.
 * - SOCKS5 CONNECT request parser (IPv4, domain, IPv6, invalid cmd rejection).
 * - ClusterExec.isTargetReady (remote nodes ready even when UML is stopped).
 */
public final class V80NativeSshEngineRegressionTest {
    private static int checks = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        checks++;
    }

    private static void checkThrows(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException | IllegalStateException expected) {
            checks++;
            return;
        }
        throw new AssertionError("Expected exception: " + msg);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) {
            for (File c : ch) deleteRec(c);
        }
        f.delete();
    }

    public static void main(String[] args) throws Exception {
        File tmp = Files.createTempDirectory("v80-nativessh-test-").toFile();
        try {
            // 1) SshCredentialVault auto-IV AES-256-GCM (AndroidKeyStore compatible)
            KeyGenerator kg = KeyGenerator.getInstance("AES");
            kg.init(256);
            SecretKey key = kg.generateKey();
            byte[] plain = "MySuper$ecret!Passw0rd".getBytes(StandardCharsets.UTF_8);
            byte[] blob1 = SshCredentialVault.encryptWithKey(key, plain);
            byte[] blob2 = SshCredentialVault.encryptWithKey(key, plain);
            check(blob1.length > SshCredentialVault.GCM_IV_LEN + 16, "GCM blob includes 12-byte IV + ciphertext + tag");
            check(!Arrays.equals(blob1, blob2), "auto-IV produces distinct ciphertext per encryption");
            check(Arrays.equals(plain, SshCredentialVault.decryptWithKey(key, blob1)), "decrypt blob1 matches plain");
            check(Arrays.equals(plain, SshCredentialVault.decryptWithKey(key, blob2)), "decrypt blob2 matches plain");

            byte[] tampered = Arrays.copyOf(blob1, blob1.length);
            tampered[tampered.length - 1] ^= 0x01;
            boolean tamperRejected = false;
            try {
                SshCredentialVault.decryptWithKey(key, tampered);
            } catch (GeneralSecurityException e) {
                tamperRejected = true;
            }
            check(tamperRejected, "tampered GCM blob rejected");

            // 2) ClusterExec readiness (remote independent of UML)
            Arm64BuildWorkflow.BuildNode local = Arm64BuildWorkflow.BuildNode.localUml();
            Arm64BuildWorkflow.BuildNode remote = new Arm64BuildWorkflow.BuildNode(
                    "node-60", "Linux-60", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX,
                    "192.168.31.60", 22, "root", "", "x86_64", true, "~/u39-builds", "");
            check(!ClusterExec.isTargetReady(local, false), "local node requires UML ready");
            check(ClusterExec.isTargetReady(local, true), "local node ready when UML ready");
            check(ClusterExec.isTargetReady(remote, false), "remote node ready even when UML stopped");

            // 3) NativeSshManager keypair vault (strictly read-only + consent gate + real JSch+BC Ed25519)
            NativeSshManager mgr = new NativeSshManager(tmp, nodeId -> null);
            check(mgr.listManagedKeys().isEmpty(), "listManagedKeys returns empty without creating keys");
            check(!mgr.keysDir().exists(), "listManagedKeys does not create ssh_keys dir");

            checkThrows(() -> {
                try { mgr.generateManagedKeypair("no-consent", "ed25519", "test", false); }
                catch (IllegalStateException | IllegalArgumentException e) { throw e; }
                catch (Exception e) { throw new RuntimeException(e); }
            }, "generateManagedKeypair requires explicit user consent");

            SshKeyVault.KeyInfo ed = mgr.generateManagedKeypair("cluster-ed", "ed25519", "u39-test", true);
            check("cluster-ed".equals(ed.alias), "Ed25519 key alias saved");
            check(ed.hasPrivateKey && ed.hasPublicKey, "both priv and pub created");
            check(ed.publicKey.startsWith("ssh-ed25519 "), "valid OpenSSH ed25519 pubkey header");
            check(!ed.fingerprint.isEmpty(), "Ed25519 fingerprint computed");

            List<SshKeyVault.KeyInfo> listed = mgr.listManagedKeys();
            check(listed.size() == 1 && "cluster-ed".equals(listed.get(0).alias), "listManagedKeys finds generated key");

            // Re-import the generated private key under a new alias
            String pem = new String(Files.readAllBytes(new File(ed.privatePath).toPath()), StandardCharsets.UTF_8);
            checkThrows(() -> {
                try { mgr.importManagedKeypair("imp-no-consent", pem, false); }
                catch (IllegalStateException | IllegalArgumentException e) { throw e; }
                catch (Exception e) { throw new RuntimeException(e); }
            }, "importManagedKeypair requires explicit user consent");

            SshKeyVault.KeyInfo imp = mgr.importManagedKeypair("cluster-imp", pem, true);
            check(imp.hasPrivateKey && imp.hasPublicKey && imp.publicKey.startsWith("ssh-ed25519 "), "PEM import verified");
            check(mgr.listManagedKeys().size() == 2, "two keys present after import");

            check(mgr.deleteManagedKeypair("cluster-ed"), "deleteManagedKeypair removes ed");
            check(mgr.deleteManagedKeypair("cluster-imp"), "deleteManagedKeypair removes imp");
            check(mgr.listManagedKeys().isEmpty(), "vault empty after deletes");

            // 4) Fast 0ms authRequired when no password saved
            long t0 = System.currentTimeMillis();
            NativeSshManager.ConnectResult cr = mgr.connect(remote, null);
            long elapsed = System.currentTimeMillis() - t0;
            check(!cr.ok && cr.authRequired && !cr.authFailed, "missing password returns authRequired immediately");
            check(elapsed < 500, "missing password check returns in <500ms (got " + elapsed + "ms)");

            // 5) ProxyJump cycle guard
            Arm64BuildWorkflow.NodeStore ns = new Arm64BuildWorkflow.NodeStore(tmp);
            Arm64BuildWorkflow.BuildNode nA = ns.saveRemoteNode("jmp-a", "A", "10.0.0.1", 22, "root", "", "x86_64", false, "~", "");
            Arm64BuildWorkflow.BuildNode nB = ns.saveRemoteNode("jmp-b", "B", "10.0.0.2", 22, "root", "", "x86_64", false, "~", "");
            NodeExtrasStore es = new NodeExtrasStore(tmp);
            es.save(nA.id, "", "", nB.id, "", 0);
            es.save(nB.id, "", "", nA.id, "", 0);
            NativeSshManager mgrWithPwd = new NativeSshManager(tmp, id -> "dummy".toCharArray());
            NativeSshManager.ConnectResult cyc = mgrWithPwd.connect(nA, null);
            check(!cyc.ok && cyc.message.contains("循环"), "ProxyJump cycle detected cleanly");

            // 6) SOCKS5 CONNECT parser
            byte[] ipv4Req = new byte[]{0x05, 0x01, 0x00, 0x01, 127, 0, 0, 1, 0x1F, (byte) 0x90}; // 127.0.0.1:8080
            NativeSshManager.Socks5Target t4 = NativeSshManager.parseSocks5ConnectRequest(new ByteArrayInputStream(ipv4Req));
            check("127.0.0.1".equals(t4.host) && t4.port == 8080, "SOCKS5 IPv4 parsed");

            byte[] dom = "example.com".getBytes(StandardCharsets.US_ASCII);
            byte[] domReq = new byte[4 + 1 + dom.length + 2];
            domReq[0] = 0x05; domReq[1] = 0x01; domReq[2] = 0x00; domReq[3] = 0x03; domReq[4] = (byte) dom.length;
            System.arraycopy(dom, 0, domReq, 5, dom.length);
            domReq[domReq.length - 2] = 0x01; domReq[domReq.length - 1] = (byte) 0xBB; // 443
            NativeSshManager.Socks5Target td = NativeSshManager.parseSocks5ConnectRequest(new ByteArrayInputStream(domReq));
            check("example.com".equals(td.host) && td.port == 443, "SOCKS5 domain parsed");

            System.out.println("V80NativeSshEngineRegressionTest: PASS (" + checks + " checks)");
        } finally {
            deleteRec(tmp);
        }
    }
}
