package local.u39.containers;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * v7.6.0 Regression Test Suite — ServerBox Full Server Ops Suite:
 * - NodeExtrasStore sidecar metadata & pure-Java Wake-on-LAN 102-byte magic packet
 * - SshTunnelStore persistent -L / -R / -D SOCKS5 rules & reserved port guards
 * - ClusterContext ProxyJump (-J) resolution & deterministic wrapExecWithJump
 * - ServerOpsToolbox: power allowlist, journalctl, enable/disable, kill PID>1 guard,
 *   crontab read/write, firewall parser & rule validation, package updates parser,
 *   deep hardware parser, chmod validation, 4 MiB upload/download protocol
 */
public final class V76ServerBoxSuiteRegressionTest {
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
        File tmp = Files.createTempDirectory("v76-serverbox-test-").toFile();
        try {
            Arm64BuildWorkflow.BuildNode local = Arm64BuildWorkflow.BuildNode.localUml();
            Arm64BuildWorkflow.BuildNode target = new Arm64BuildWorkflow.BuildNode(
                    "node-60", "Linux-60", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX, "192.168.31.60", 22, "root", "", "x86_64", true, "~/u39-builds", "#lab");
            Arm64BuildWorkflow.BuildNode jump = new Arm64BuildWorkflow.BuildNode(
                    "node-jmp", "Bastion", Arm64BuildWorkflow.NodeType.REMOTE_SSH_LINUX, "192.168.31.10", 2222, "ops", "", "arm64", false, "~/u39-builds", "#gw");

            // 1) NodeExtrasStore & Wake-on-LAN
            check("AA:BB:CC:DD:EE:FF".equals(NodeExtrasStore.normalizeMac("aa-bb-cc-dd-ee-ff")), "normalize dashed lower MAC");
            check("00:11:22:33:44:55".equals(NodeExtrasStore.normalizeMac("00:11:22:33:44:55")), "normalize colon MAC");
            checkThrows(() -> NodeExtrasStore.normalizeMac("zz:11:22:33:44:55"), "reject non-hex MAC");
            checkThrows(() -> NodeExtrasStore.normalizeMac("00:11:22"), "reject short MAC");

            byte[] pkt = NodeExtrasStore.buildMagicPacket("01:23:45:67:89:ab");
            check(pkt.length == 102, "WoL magic packet is 102 bytes");
            for (int i = 0; i < 6; i++) {
                check((pkt[i] & 0xFF) == 0xFF, "WoL header byte " + i + " is 0xFF");
            }
            byte[] expectedMac = new byte[]{0x01, 0x23, 0x45, 0x67, (byte) 0x89, (byte) 0xAB};
            for (int rep = 0; rep < 16; rep++) {
                for (int j = 0; j < 6; j++) {
                    check(pkt[6 + rep * 6 + j] == expectedMac[j], "WoL payload rep " + rep + " byte " + j);
                }
            }
            check("192.168.31.255".equals(NodeExtrasStore.deriveBroadcastIp("192.168.31.60")), "derive RFC1918 /24 broadcast");
            check("255.255.255.255".equals(NodeExtrasStore.deriveBroadcastIp("8.8.8.8")), "public IP falls back to limited broadcast");
            check("255.255.255.255".equals(NodeExtrasStore.deriveBroadcastIp("my-host.local")), "hostname falls back to limited broadcast");

            NodeExtrasStore extrasStore = new NodeExtrasStore(tmp);
            extrasStore.save("node-60", "aa-bb-cc-dd-ee-ff", "192.168.31.255", "node-jmp", "", 0);
            NodeExtrasStore.NodeExtras loaded = extrasStore.get("node-60");
            check("AA:BB:CC:DD:EE:FF".equals(loaded.wolMac), "extras MAC persisted normalized");
            check("192.168.31.255".equals(loaded.wolBroadcastIp), "extras broadcast persisted");
            check("node-jmp".equals(loaded.jumpNodeId), "extras jumpNodeId persisted");
            check(loaded.hasWol() && loaded.hasJump(), "hasWol/hasJump flags");

            checkThrows(() -> {
                try { extrasStore.save("node-60", "", "", "node-60", "", 0); }
                catch (RuntimeException re) { throw re; }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }, "reject self-jump");

            extrasStore.clearJumpReferencesTo("node-jmp");
            NodeExtrasStore.NodeExtras afterClear = extrasStore.get("node-60");
            check(!afterClear.hasJump() && afterClear.hasWol(), "clearJumpReferencesTo preserves WoL MAC");
            extrasStore.delete("node-60");
            check(!extrasStore.get("node-60").hasWol(), "extras delete removes row");

            // 2) ClusterContext ProxyJump (-J)
            check("".equals(ClusterContext.buildProxyJumpOption(null)), "null jump returns empty");
            check("".equals(ClusterContext.buildProxyJumpOption(local)), "local jump returns empty");
            String jopt = ClusterContext.buildProxyJumpOption(jump);
            check(jopt.contains("-J 'ops@192.168.31.10:2222'"), "proxy jump option formats -J user@host:port");
            String wrappedJ = ClusterContext.wrapExecWithJump(target, "uname -a", jump);
            check(wrappedJ.contains("-J 'ops@192.168.31.10:2222'"), "wrapExecWithJump injects -J");
            check(!ClusterContext.wrapExecWithJump(target, "uname -a", target).contains("-J "), "wrapExecWithJump prevents self-loop");

            // 3) SshTunnelStore (-L / -R / -D) + Jump resolver integration
            SshTunnelStore tunStore = new SshTunnelStore(tmp);
            SshTunnelStore.TunnelRule rLocal = tunStore.save(null, "node-60", "Web",
                    SshTunnelStore.TunnelType.LOCAL, 18095, "127.0.0.1", 3000, "grafana");
            SshTunnelStore.TunnelRule rRemote = tunStore.save(null, "node-60", "Hook",
                    SshTunnelStore.TunnelType.REMOTE, 9000, "127.0.0.1", 8080, "");
            SshTunnelStore.TunnelRule rDyn = tunStore.save(null, "node-60", "Proxy",
                    SshTunnelStore.TunnelType.DYNAMIC, 10808, "ignored.host", 9999, "socks");

            check(tunStore.listForNode("node-60").size() == 3, "saved 3 tunnel rules");
            check("".equals(rDyn.targetHost) && rDyn.targetPort == 0, "DYNAMIC clears target host/port");
            check(rLocal.summarySpec().contains("-L :18095"), "local summarySpec");
            check(rRemote.summarySpec().contains("-R :9000"), "remote summarySpec");
            check(rDyn.summarySpec().contains("-D SOCKS5 :10808"), "dynamic summarySpec");

            checkThrows(() -> {
                try { tunStore.save(null, "node-60", "Bad", SshTunnelStore.TunnelType.LOCAL, PortForwardStore.RESERVED_GUEST_PTY, "127.0.0.1", 80, ""); }
                catch (RuntimeException re) { throw re; }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }, "LOCAL blocks reserved guest PTY port 18089");
            checkThrows(() -> {
                try { tunStore.save(null, "node-60", "Bad", SshTunnelStore.TunnelType.DYNAMIC, PortForwardStore.RESERVED_GUEST_PTY, "", 0, ""); }
                catch (RuntimeException re) { throw re; }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }, "DYNAMIC blocks reserved guest PTY port 18089");

            try {
                ClusterContext.setJumpNodeResolver(id -> "node-60".equals(id) ? jump : null);
                String lc = SshTunnelStore.buildTunnelLaunchCommand(target, rLocal);
                String rc = SshTunnelStore.buildTunnelLaunchCommand(target, rRemote);
                String dc = SshTunnelStore.buildTunnelLaunchCommand(target, rDyn);
                check(lc.contains("-N ") && lc.contains("ExitOnForwardFailure=yes") && lc.contains("-L ") && lc.contains("-J 'ops@192.168.31.10:2222'"),
                        "LOCAL launch command includes -N, ExitOnForwardFailure, -L, and -J");
                check(rc.contains("-R ") && rc.contains("0.0.0.0:9000:127.0.0.1:8080"), "REMOTE launch command includes -R spec");
                check(dc.contains("-D ") && dc.contains("0.0.0.0:10808"), "DYNAMIC launch command includes -D spec");

                String askpass = SshKeyVault.buildEstablishPasswordSessionCommand(target, "secret!".toCharArray());
                check(askpass.contains("-J ops@192.168.31.10:2222 "), "askpass command uses safe unquoted -J inside single-quoted inner shell");
            } finally {
                ClusterContext.setJumpNodeResolver(null);
            }

            tunStore.delete(rLocal.id);
            check(tunStore.listForNode("node-60").size() == 2, "tunnel delete removes one rule");
            tunStore.deleteForNode("node-60");
            check(tunStore.listForNode("node-60").isEmpty(), "deleteForNode clears remaining rules");

            // 4) ServerOpsToolbox: Power Controls
            checkThrows(() -> ServerOpsToolbox.buildPowerCommand(local, ServerOpsToolbox.PowerAction.REBOOT), "power rejects local node");
            check(ServerOpsToolbox.buildPowerCommand(target, ServerOpsToolbox.PowerAction.REBOOT).contains("systemctl reboot"), "reboot cmd");
            check(ServerOpsToolbox.buildPowerCommand(target, ServerOpsToolbox.PowerAction.SHUTDOWN).contains("systemctl poweroff"), "shutdown cmd");
            check(ServerOpsToolbox.buildPowerCommand(target, ServerOpsToolbox.PowerAction.SUSPEND).contains("systemctl suspend"), "suspend cmd");

            // 5) ServerOpsToolbox: Systemd logs & enable/disable
            String jcmd = ServerOpsToolbox.buildServiceLogsCommand(target, "docker.service", 999);
            check(jcmd.contains("journalctl -u") && jcmd.contains("-n 300"), "journalctl clamps max lines to 300");
            checkThrows(() -> ServerOpsToolbox.buildServiceLogsCommand(target, "nginx;rm -rf /", 50), "reject systemd injection");
            check(ServerOpsToolbox.buildServiceEnableCommand(target, "nginx.service", true).contains("systemctl enable"), "systemctl enable");
            check(ServerOpsToolbox.buildServiceEnableCommand(target, "nginx.service", false).contains("systemctl disable"), "systemctl disable");

            // 6) ServerOpsToolbox: Process safe kill
            checkThrows(() -> ServerOpsToolbox.buildKillProcessCommand(target, 0, false), "reject PID 0");
            checkThrows(() -> ServerOpsToolbox.buildKillProcessCommand(target, 1, true), "reject PID 1");
            checkThrows(() -> ServerOpsToolbox.buildKillProcessCommand(target, -5, false), "reject negative PID");
            check(ServerOpsToolbox.buildKillProcessCommand(target, 4321, false).contains("kill -TERM 4321"), "TERM valid PID");
            check(ServerOpsToolbox.buildKillProcessCommand(target, 4321, true).contains("kill -KILL 4321"), "KILL valid PID");

            // 7) ServerOpsToolbox: Crontab read/parse & write
            String cronOut = "U39_CRON_USER_BEGIN\n0 3 * * * /usr/local/bin/backup.sh\nU39_CRON_USER_END\n"
                    + "U39_CRON_SYS_BEGIN\n*/5 * * * * root /usr/bin/check\nU39_CRON_SYS_END\n";
            ServerOpsToolbox.CrontabSnapshot csnap = ServerOpsToolbox.parseCrontabOutput(cronOut);
            check(csnap.userCrontab.contains("backup.sh"), "parsed user crontab");
            check(csnap.systemEntries.size() == 1 && csnap.systemEntries.get(0).contains("check"), "parsed system cron entry");
            check(ServerOpsToolbox.buildWriteCrontabCommand(target, "0 1 * * * echo hi").contains("base64 -d | crontab -"), "crontab atomic base64 write");
            check(ServerOpsToolbox.buildWriteCrontabCommand(target, "   ").contains("crontab -r"), "empty crontab clears via -r");
            checkThrows(() -> ServerOpsToolbox.buildWriteCrontabCommand(target, "bad\0entry"), "crontab rejects NUL");

            // 8) ServerOpsToolbox: Firewall parser & rule validation
            ServerOpsToolbox.FirewallStatus fw = ServerOpsToolbox.parseFirewallStatus(
                    "U39_FW_BACKEND=ufw\nU39_FW_ACTIVE=1\nStatus: active\n[ 1] 22/tcp ALLOW IN Anywhere\n");
            check("ufw".equals(fw.backend) && fw.active && fw.rawText.contains("22/tcp"), "parse active ufw");
            check(ServerOpsToolbox.buildFirewallPortRuleCommand(target, "ufw", true, 8080, "tcp").contains("ufw allow 8080/tcp"), "ufw allow rule");
            check(ServerOpsToolbox.buildFirewallPortRuleCommand(target, "firewalld", false, 53, "udp").contains("--remove-port=53/udp"), "firewalld remove rule");
            checkThrows(() -> ServerOpsToolbox.buildFirewallPortRuleCommand(target, "ufw", true, 0, "tcp"), "fw rejects port 0");
            checkThrows(() -> ServerOpsToolbox.buildFirewallPortRuleCommand(target, "ufw", true, 70000, "tcp"), "fw rejects port 70000");
            checkThrows(() -> ServerOpsToolbox.buildFirewallPortRuleCommand(target, "ufw", true, 80, "icmp"), "fw rejects bad proto");
            checkThrows(() -> ServerOpsToolbox.buildFirewallPortRuleCommand(target, "iptables", true, 80, "tcp"), "fw rejects unsupported backend");

            // 9) ServerOpsToolbox: Package updates parser & upgrade command
            ServerOpsToolbox.PackageUpdates pu = ServerOpsToolbox.parseCheckUpdates(
                    "U39_PKG_MGR=apt\nU39_PKG_COUNT=2\nU39_PKG_ITEM|curl/noble 8.5.0\nU39_PKG_ITEM|openssl/noble 3.0.13\n");
            check("apt".equals(pu.manager) && pu.upgradableCount == 2 && pu.items.size() == 2, "parse apt updates");
            check(ServerOpsToolbox.buildInteractiveUpgradeCommand(target, "apt").contains("apt upgrade"), "interactive apt upgrade");
            check(ServerOpsToolbox.buildInteractiveUpgradeCommand(target, "apk").contains("apk upgrade"), "interactive apk upgrade");
            checkThrows(() -> ServerOpsToolbox.buildInteractiveUpgradeCommand(target, "unknownpkg"), "reject unknown pkg manager");

            // 10) ServerOpsToolbox: Deep hardware parser
            String hwRaw = "U39_HW_OK=1\n"
                    + "U39_HW_TEMP|cpu-thermal|46200\n"
                    + "U39_HW_TEMP|nvme|41.5\n"
                    + "U39_HW_DISK|/|/dev/sda2|20G|100G|75G|21%\n"
                    + "U39_HW_DISK|/data|/dev/sdb1|50G|500G|450G|10%\n"
                    + "U39_HW_IFACE|eth0|UP|192.168.31.60/24\n"
                    + "U39_HW_TCP|14|6|3|1\n";
            ServerOpsToolbox.DeepHardwareSnapshot hw = ServerOpsToolbox.parseDeepHardware(hwRaw);
            check(hw != null, "deep hardware snapshot parsed");
            check(hw.temps.size() == 2 && Math.abs(hw.temps.get(0).celsius - 46.2) < 0.01 && Math.abs(hw.temps.get(1).celsius - 41.5) < 0.01,
                    "temps normalize milliC to C");
            check(hw.disks.size() == 2 && "/data".equals(hw.disks.get(1).mountPoint) && hw.disks.get(1).pct == 10, "disk mounts parsed");
            check(hw.ifaces.size() == 1 && "eth0".equals(hw.ifaces.get(0).name) && hw.ifaces.get(0).addrs.contains("192.168.31.60"), "iface parsed");
            check(hw.tcp.estab == 14 && hw.tcp.listen == 6 && hw.tcp.timeWait == 3 && hw.tcp.other == 1, "TCP states parsed");

            // 11) ServerOpsToolbox: chmod & 4 MiB upload/download protocol
            check("644".equals(ServerOpsToolbox.validateChmodMode("644")), "chmod 644 valid");
            check("0755".equals(ServerOpsToolbox.validateChmodMode("0755")), "chmod 0755 valid");
            checkThrows(() -> ServerOpsToolbox.validateChmodMode("999"), "chmod rejects non-octal");
            checkThrows(() -> ServerOpsToolbox.validateChmodMode("777;rm"), "chmod rejects injection");
            check(ServerOpsToolbox.buildChmodCommand(target, "/opt/app.sh", "755").contains("chmod 755"), "remote chmod cmd");
            checkThrows(() -> ServerOpsToolbox.buildChmodCommand(target, "/proc/version", "644"), "remote chmod blocks /proc");
            checkThrows(() -> ServerOpsToolbox.buildChmodCommand(local, "/etc/passwd", "644"), "local chmod blocks /etc");

            byte[] sampleBytes = "hello-u39-transfer".getBytes(StandardCharsets.UTF_8);
            String sampleSha = FileGuard.sha256Hex(sampleBytes);
            check(ServerOpsToolbox.buildTransferUploadInitCommand(target, "/tmp/u.tmp").contains("U39_XFER_INIT_OK"), "upload init");
            check(ServerOpsToolbox.buildTransferUploadChunkCommand(target, "/tmp/u.tmp", sampleBytes).contains("base64 -d >>"), "upload chunk");
            check(ServerOpsToolbox.buildTransferUploadCommitCommand(target, "/tmp/u.tmp", "/tmp/u.txt", sampleSha).contains("U39_XFER_OK"), "upload commit");
            checkThrows(() -> ServerOpsToolbox.buildTransferUploadCommitCommand(target, "/tmp/u.tmp", "/tmp/u.txt", "not-a-sha"), "upload commit rejects bad sha");
            check(ServerOpsToolbox.buildTransferDownloadCommand(target, "/tmp/u.txt").contains("U39_DL_BEGIN"), "download command emits marker");
            ServerOpsToolbox.TransferDownloadMeta meta = ServerOpsToolbox.parseTransferDownloadMeta("U39_DL_META|18|" + sampleSha);
            check(meta != null && meta.size == 18 && sampleSha.equals(meta.sha256), "parseTransferDownloadMeta valid");

            System.out.println("V76ServerBoxSuiteRegressionTest: PASS (" + checks + " checks)");
        } finally {
            ClusterContext.setJumpNodeResolver(null);
            deleteRec(tmp);
        }
    }
}
