package local.u39.containers;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * v11.0.0 Regression Tests for Native Home Gateway (EasyTier 2.6.4 + Mint Mihomo),
 * mesh telemetry parsing, command builders, secret redaction, and smart proxy routing.
 */
public final class V110HomeGatewayRegressionTest {
    private static int passed = 0;

    private static void check(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        // 1. Config persistence (never stores secret in TSV)
        File tmpDir = Files.createTempDirectory("test-v110-hg").toFile();
        try {
            HomeGatewayStore store = new HomeGatewayStore(tmpDir);
            HomeGatewayStore.Config def = store.load();
            check("defaults loaded", def.mode == HomeGatewayStore.Mode.EASYTIER_VPN
                    && "bbben.xyz-62444".equals(def.networkName)
                    && def.mihomoPort == 7897 && def.pacPort == 8080 && def.localSocksPort == 10808);

            HomeGatewayStore.Config custom = new HomeGatewayStore.Config(
                    HomeGatewayStore.Mode.EASYTIER_NOTUN,
                    "my-net", "tcp://bbben.xyz:11010, udp://bbben.xyz:11010",
                    "10.144.144.22/24", "u39-pro",
                    "192.168.31.60", "10.144.144.13",
                    7898, 8081, 10809, true, "relay-1", true, false);
            store.save(custom);
            HomeGatewayStore.Config loaded = store.load();
            check("config round-trip",
                    loaded.mode == HomeGatewayStore.Mode.EASYTIER_NOTUN
                            && "my-net".equals(loaded.networkName)
                            && "10.144.144.22/24".equals(loaded.localVirtualIp)
                            && loaded.mihomoPort == 7898 && loaded.pacPort == 8081 && loaded.localSocksPort == 10809
                            && loaded.enableExitNode && "relay-1".equals(loaded.relayNodeId)
                            && loaded.autoProxyXiaoA && !loaded.autoProxyUml);

            check("3 clean modes and legacy EASYTIER_ROOT_TUN migrates to EASYTIER_VPN",
                    HomeGatewayStore.Mode.values().length == 3
                            && HomeGatewayStore.Mode.fromName("EASYTIER_ROOT_TUN") == HomeGatewayStore.Mode.EASYTIER_VPN
                            && HomeGatewayStore.Mode.fromName("SSH_TUNNEL") == HomeGatewayStore.Mode.SSH_TUNNEL);

            // 2. --no-tun command builder
            List<String> notun = HomeGatewayStore.buildNotunArgs("/lib/libeasytier.so", def, "topSecret123", HomeGatewayStore.DEFAULT_RPC_BIND);
            check("notun args contain --no-tun, --bind-device false, wildcard forwards, socks5, rpc whitelist, secret",
                    notun.contains("--no-tun")
                            && notun.contains("--bind-device")
                            && notun.contains("false")
                            && notun.contains("--socks5")
                            && notun.contains("tcp://0.0.0.0:7897/10.144.144.13:7897")
                            && notun.contains("tcp://0.0.0.0:8080/10.144.144.13:8080")
                            && notun.contains("0.0.0.0:15889")
                            && notun.contains("--rpc-portal-whitelist")
                            && notun.contains("127.0.0.1,::1")
                            && notun.contains("topSecret123"));

            // 3. Secret redaction
            String red = HomeGatewayStore.redactSecrets("cmd --network-secret myPass99 --ipv4 10.144.144.14");
            check("redact --network-secret", !red.contains("myPass99") && red.contains("<REDACTED>"));
            String red2 = HomeGatewayStore.redactSecrets("network_secret = \"abcDEF123\"");
            check("redact network_secret=", !red2.contains("abcDEF123") && red2.contains("<REDACTED>"));
            String red3 = HomeGatewayStore.redactSecrets("network_secret: Some(\"abc999\")");
            check("redact Rust network_secret: Some()", !red3.contains("abc999") && red3.contains("<REDACTED>"));

            // 4. EasyTier CLI table parsers
            String peerTbl = "| ipv4 | hostname | cost | lat(ms) | loss | rx | tx | tunnel | NAT | version |\n"
                    + "|---|---|---|---|---|---|---|---|---|---|\n"
                    + "| 10.144.144.13/24 | mint | Local | - | - | - | - | - | Symmetric | 2.6.4 |\n"
                    + "| 10.144.144.1/24 | relay-shouer | p2p | 67.88 | 0.0% | 5.00 kB | 5.73 kB | udp,tcp | PortRestricted | 2.6.4 |\n";
            List<HomeGatewayStore.MeshPeer> peers = HomeGatewayStore.parseEasyTierPeerTable(peerTbl);
            check("parseEasyTierPeerTable 2 rows",
                    peers.size() == 2 && peers.get(0).isLocal()
                            && peers.get(1).isP2p() && "relay-shouer".equals(peers.get(1).hostname)
                            && "67.88".equals(peers.get(1).latencyMs));

            String nodeTbl = "| Virtual IP | 10.144.144.13/24 |\n"
                    + "|---|---|\n"
                    + "| Hostname | mint |\n"
                    + "| Proxy CIDRs | 192.168.31.0/24 |\n"
                    + "| UDP Stun Type | PortRestricted |\n";
            HomeGatewayStore.MeshNode node = HomeGatewayStore.parseEasyTierNodeTable(nodeTbl);
            check("parseEasyTierNodeTable",
                    node != null && "192.168.31.0/24".equals(node.proxyCidrs)
                            && "mint".equals(node.hostname));

            // 5. shouldProxyUrl smart routing (v11.2.1: route ALL non-loopback endpoints when away)
            check("proxy LAN AI gateway when away & active",
                    HomeGatewayStore.shouldProxyUrl("http://192.168.31.60:8088/v1/chat/completions", "192.168.31.60", true, true));
            check("proxy mint:3425 when away & active",
                    HomeGatewayStore.shouldProxyUrl("http://mint:3425/v1/chat/completions", "192.168.31.60", true, true));
            check("proxy public OpenAI API when away & active (app excluded from tun0)",
                    HomeGatewayStore.shouldProxyUrl("https://api.openai.com/v1/chat/completions", "192.168.31.60", true, true));
            check("do not proxy loopback or emulator host when away",
                    !HomeGatewayStore.shouldProxyUrl("http://127.0.0.1:11434/v1/models", "192.168.31.60", true, true)
                            && !HomeGatewayStore.shouldProxyUrl("http://localhost:8080/v1", "192.168.31.60", true, true)
                            && !HomeGatewayStore.shouldProxyUrl("http://10.0.2.2:11434/v1", "192.168.31.60", true, true));
            check("do not proxy when at home",
                    !HomeGatewayStore.shouldProxyUrl("http://192.168.31.60:8088/v1/chat/completions", "192.168.31.60", false, true)
                            && !HomeGatewayStore.shouldProxyUrl("https://api.openai.com/v1/chat/completions", "192.168.31.60", false, true));
            check("do not proxy when inactive",
                    !HomeGatewayStore.shouldProxyUrl("http://192.168.31.60:8088/v1/chat/completions", "192.168.31.60", true, false));

            // 6. ClusterNodeState EasyTier telemetry parsing & script check
            String script = ClusterNodeState.buildRawRichTelemetryScript(true);
            check("telemetry script emits U39_RT_ETPEER and U39_RT_ETCIDRS",
                    script.contains("U39_RT_ETPEER|") && script.contains("U39_RT_ETCIDRS="));

            String sample = "U39_RT_OK=1\n"
                    + "U39_RT_HOST=mint\n"
                    + "U39_RT_ETCIDRS=192.168.31.0/24\n"
                    + "U39_RT_ETPEER|10.144.144.13/24|mint|Local|-|-|-|Symmetric\n"
                    + "U39_RT_ETPEER|10.144.144.1/24|relay-shouer|p2p|67.88|0.0%|udp,tcp|PortRestricted\n";
            ClusterNodeState.RichTelemetry rt = ClusterNodeState.parseRichTelemetry(sample, null, 1000L);
            check("ClusterNodeState parsed EasyTier mesh",
                    rt != null && "192.168.31.0/24".equals(rt.extra.easyTierProxyCidrs)
                            && rt.extra.easyTierPeers.size() == 2
                            && rt.extra.easyTierPeers.get(1).isP2p()
                            && "relay-shouer".equals(rt.extra.easyTierPeers.get(1).hostname));

            // 7. Approval gate L0_READ check for home_gateway_status
            OpsApprovalGate.Assessment ass = OpsApprovalGate.classifyTool("home_gateway_status", "active", false, "", "", "");
            check("home_gateway_status is L0_READ",
                    ass.level == OpsApprovalGate.RiskLevel.L0_READ && !ass.hardBlocked);

            // 8. DNS pre-resolution & HOME_LAN peer injection
            check("replaceUriHost resolves domain while keeping scheme/port",
                    "tcp://210.126.238.37:11010".equals(
                            HomeGatewayStore.replaceUriHost("tcp://bbben.xyz:11010", "210.126.238.37")));
            Map<String, String> dnsMap = Collections.singletonMap("bbben.xyz", "210.126.238.37");
            List<String> homePeers = HomeGatewayStore.buildEffectivePeers(def, true, dnsMap);
            check("HOME_LAN effective peers start with Mint LAN 11010 and include resolved relay",
                    homePeers.size() == 4
                            && "tcp://192.168.31.60:11010".equals(homePeers.get(0))
                            && "udp://192.168.31.60:11010".equals(homePeers.get(1))
                            && homePeers.contains("tcp://210.126.238.37:11010")
                            && homePeers.contains("udp://210.126.238.37:11010"));
            List<String> awayPeers = HomeGatewayStore.buildEffectivePeers(def, false, dnsMap);
            check("AWAY effective peers exclude LAN 192.168.31.60 and resolve relay IP",
                    awayPeers.size() == 2
                            && awayPeers.contains("tcp://210.126.238.37:11010")
                            && awayPeers.contains("udp://210.126.238.37:11010"));
            List<String> stunArgs = HomeGatewayStore.buildNotunArgs(
                    "/lib/libeasytier.so", def, "sec", HomeGatewayStore.DEFAULT_RPC_BIND,
                    homePeers, Arrays.asList("1.2.3.4:3478", "5.6.7.8:3478"));
            check("6-arg buildNotunArgs emits --stun-servers with resolved IP entries",
                    stunArgs.contains("--stun-servers")
                            && stunArgs.contains("1.2.3.4:3478")
                            && stunArgs.contains("5.6.7.8:3478"));

            // 9. hev-socks5-tunnel YAML config builder (v11.1.0 Scheme A)
            String yaml = HomeGatewayStore.buildHevTunnelConfig(1360, 7897);
            check("buildHevTunnelConfig emits mtu, socks5 127.0.0.1:7897, mapdns",
                    yaml.contains("mtu: 1360")
                            && yaml.contains("port: 7897")
                            && yaml.contains("address: '127.0.0.1'")
                            && yaml.contains("mapdns:")
                            && yaml.contains("198.19.0.1")
                            && yaml.contains("198.19.64.0"));

            // 10. v11.2.1 /24 subnet check & --machine-id emission
            check("isSameIpv4Slash24 matches same /24 with or without CIDR",
                    HomeGatewayStore.isSameIpv4Slash24("10.144.144.14/24", "10.144.144.13")
                            && HomeGatewayStore.isSameIpv4Slash24("10.144.144.14", "10.144.144.20/24")
                            && !HomeGatewayStore.isSameIpv4Slash24("10.100.0.20/24", "10.144.144.13")
                            && !HomeGatewayStore.isSameIpv4Slash24("invalid", "10.144.144.13")
                            && !HomeGatewayStore.isSameIpv4Slash24("10.144.144.999", "10.144.144.13"));
            List<String> midArgs = HomeGatewayStore.buildNotunArgs(
                    "/lib/libeasytier.so", def, "sec", HomeGatewayStore.DEFAULT_RPC_BIND,
                    homePeers, Arrays.asList("1.2.3.4:3478"), "test-uuid-1234");
            int midIdx = midArgs.indexOf("--machine-id");
            check("7-arg buildNotunArgs emits --machine-id",
                    midIdx >= 0 && midIdx + 1 < midArgs.size() && "test-uuid-1234".equals(midArgs.get(midIdx + 1)));

            System.out.println("PASS: V110HomeGatewayRegressionTest (" + passed + " checks)");
        } finally {
            deleteRec(tmpDir);
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        File[] ch = f.listFiles();
        if (ch != null) for (File c : ch) deleteRec(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
