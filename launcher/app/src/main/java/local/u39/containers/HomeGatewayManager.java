package local.u39.containers;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * v11.0.0 Native Home Gateway Runtime Controller (EasyTier 2.6.4 --no-tun / Root TUN / SSH fallback).
 * - Encrypts EasyTier network_secret in SharedPreferences using AndroidKeyStore AES-256-GCM.
 * - Detects HOME_LAN vs AWAY automatically.
 * - Exposes active local HTTP/SOCKS5 proxy ports for 小 A, NativeSshManager failover, and UML injection.
 */
final class HomeGatewayManager {
    private static final String PREFS_NAME = "u39_home_gw_prefs";
    private static final String KEY_ENC_SECRET = "enc_net_secret";
    private static final String KEY_MACHINE_ID = "et_machine_id";
    private static final String KS_ALIAS = "u39_home_gw_key_v1";
    private static final int MAX_LOG_LINES = 200;

    enum Presence {
        UNKNOWN("检测中"),
        HOME_LAN("在家局域网"),
        AWAY("在外模式");

        final String label;
        Presence(String label) { this.label = label; }
    }

    private static final HomeGatewayManager INSTANCE = new HomeGatewayManager();
    static HomeGatewayManager shared() { return INSTANCE; }

    private Context appCtx;
    private HomeGatewayStore store;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Deque<String> logs = new ArrayDeque<>();

    private volatile boolean initialized = false;
    private volatile boolean running = false;
    private volatile boolean starting = false;
    private volatile HomeGatewayStore.Mode activeMode;
    private volatile Presence presence = Presence.UNKNOWN;
    private volatile String lastError = "";
    private volatile String activeRelayNodeId = "";
    private volatile Process notunProcess;
    private volatile long startedAtMs = 0L;
    private volatile Runnable pendingVpnStartCallback;
    private volatile List<HomeGatewayStore.MeshPeer> latestPeers = Collections.emptyList();
    private volatile HomeGatewayStore.MeshNode latestNode;

    private HomeGatewayManager() { }

    synchronized void init(Context ctx, File homeDir) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (homeDir != null) store = new HomeGatewayStore(homeDir);
        if (initialized) return;
        initialized = true;
        poller.scheduleWithFixedDelay(this::pollTick, 2L, 8L, TimeUnit.SECONDS);
    }

    void addListener(Runnable r) {
        if (r != null && !listeners.contains(r)) listeners.add(r);
    }

    void removeListener(Runnable r) {
        listeners.remove(r);
    }

    private void notifyListeners() {
        for (Runnable r : listeners) {
            try { r.run(); } catch (Throwable ignored) { }
        }
    }

    HomeGatewayStore.Config config() {
        return store != null ? store.load() : HomeGatewayStore.Config.defaults();
    }

    void saveConfig(HomeGatewayStore.Config cfg) throws Exception {
        if (store == null) throw new IllegalStateException("HomeGatewayManager 尚未初始化");
        store.save(cfg);
        notifyListeners();
    }

    boolean hasSecret() {
        return !loadSecret().isEmpty();
    }

    synchronized String getOrCreateMachineId() {
        if (appCtx == null) return "";
        SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String existing = sp.getString(KEY_MACHINE_ID, "");
        if (existing != null && !existing.trim().isEmpty()) {
            return existing.trim();
        }
        String created = UUID.randomUUID().toString();
        sp.edit().putString(KEY_MACHINE_ID, created).apply();
        return created;
    }

    void saveSecret(String secret) {
        if (appCtx == null) return;
        SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (secret == null || secret.trim().isEmpty()) {
            sp.edit().remove(KEY_ENC_SECRET).apply();
            return;
        }
        try {
            SecretKey key = getOrCreateKey();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(secret.trim().getBytes(StandardCharsets.UTF_8));
            String enc = Base64.encodeToString(iv, Base64.NO_WRAP) + ":"
                    + Base64.encodeToString(ct, Base64.NO_WRAP);
            sp.edit().putString(KEY_ENC_SECRET, enc).apply();
        } catch (Exception e) {
            appendLog("加密保存 network_secret 失败: " + e.getMessage());
        }
    }

    String loadSecret() {
        if (appCtx == null) return "";
        String enc = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ENC_SECRET, "");
        if (enc == null || !enc.contains(":")) return "";
        try {
            String[] parts = enc.split(":", 2);
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] ct = Base64.decode(parts[1], Base64.NO_WRAP);
            SecretKey key = getOrCreateKey();
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KS_ALIAS)) {
            KeyStore.SecretKeyEntry e = (KeyStore.SecretKeyEntry) ks.getEntry(KS_ALIAS, null);
            if (e != null) return e.getSecretKey();
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(
                KS_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    boolean isRunning() { return running; }
    boolean isStarting() { return starting; }
    HomeGatewayStore.Mode activeMode() { return activeMode; }
    Presence presence() { return presence; }
    String lastError() { return lastError; }
    List<HomeGatewayStore.MeshPeer> latestPeers() { return latestPeers; }
    HomeGatewayStore.MeshNode latestNode() { return latestNode; }

    int activeHttpProxyPort() {
        if (!running) return -1;
        return config().mihomoPort;
    }

    int activeSocks5Port() {
        if (!running) return -1;
        if (activeMode == HomeGatewayStore.Mode.SSH_TUNNEL) return -1;
        return config().localSocksPort;
    }

    boolean shouldProxyXiaoA(String url) {
        HomeGatewayStore.Config cfg = config();
        if (!cfg.autoProxyXiaoA || !running) return false;
        return HomeGatewayStore.shouldProxyUrl(url, cfg.gatewayLanIp, presence == Presence.AWAY, true);
    }

    boolean hasEasyTierBin() {
        File bin = easyTierCoreBin();
        return bin != null && bin.exists();
    }

    boolean hasVpnTunnelLib() {
        if (appCtx == null) return false;
        return new File(appCtx.getApplicationInfo().nativeLibraryDir, "libhev-socks5-tunnel.so").exists();
    }

    boolean isVpnActive() {
        return HomeGatewayVpnService.isActive();
    }

    long[] vpnStats() {
        return HomeGatewayVpnService.latestStats();
    }

    void startWithActivity(Activity act, Runnable onDone) {
        HomeGatewayStore.Config cfg = config();
        if (cfg.mode == HomeGatewayStore.Mode.EASYTIER_VPN && act != null) {
            if (!hasVpnTunnelLib()) {
                lastError = "当前为空包 APK，缺少 libhev-socks5-tunnel.so";
                notifyListeners();
                if (onDone != null) onDone.run();
                return;
            }
            Intent prep = VpnService.prepare(act);
            if (prep != null) {
                pendingVpnStartCallback = onDone;
                act.startActivityForResult(prep, MainActivity.REQ_HOME_GATEWAY_VPN);
                return;
            }
        }
        startAsync(onDone);
    }

    void onVpnPermissionGranted() {
        Runnable cb = pendingVpnStartCallback;
        pendingVpnStartCallback = null;
        startAsync(cb);
    }

    void onVpnPermissionDenied() {
        Runnable cb = pendingVpnStartCallback;
        pendingVpnStartCallback = null;
        lastError = "未授予系统 VPN 权限，无法开启整机透明模式";
        appendLog(lastError);
        notifyListeners();
        if (cb != null) cb.run();
    }

    void onVpnStarted() {
        appendLog("Android VpnService 已接管整机流量 (tun0)");
        notifyListeners();
    }

    void onVpnStopped(String reason) {
        if (reason != null && !reason.isEmpty()) {
            lastError = reason;
            appendLog("VPN 已停止: " + reason);
        }
        if (activeMode == HomeGatewayStore.Mode.EASYTIER_VPN && running) {
            running = false;
            activeMode = null;
            latestPeers = Collections.emptyList();
            latestNode = null;
            worker.execute(this::stopInternal);
        }
        notifyListeners();
    }

    private File easyTierCoreBin() {
        if (appCtx == null) return null;
        return new File(appCtx.getApplicationInfo().nativeLibraryDir, "libeasytier.so");
    }

    private File easyTierCliBin() {
        if (appCtx == null) return null;
        return new File(appCtx.getApplicationInfo().nativeLibraryDir, "libeasytiercli.so");
    }

    String logsSnapshot() {
        synchronized (logs) {
            if (logs.isEmpty()) return "（暂无回家网关日志）";
            StringBuilder sb = new StringBuilder();
            for (String ln : logs) sb.append(ln).append('\n');
            return sb.toString();
        }
    }

    private void appendLog(String raw) {
        String clean = HomeGatewayStore.redactSecrets(raw);
        synchronized (logs) {
            if (logs.size() >= MAX_LOG_LINES) logs.removeFirst();
            logs.addLast(clean);
        }
    }

    Presence detectPresenceNow() {
        HomeGatewayStore.Config cfg = config();
        boolean sameSubnet = false;
        try {
            String lanPrefix = subnetPrefix(cfg.gatewayLanIp);
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address) {
                        String ip = a.getHostAddress();
                        if (ip != null && !lanPrefix.isEmpty() && ip.startsWith(lanPrefix)) {
                            sameSubnet = true;
                            break;
                        }
                    }
                }
                if (sameSubnet) break;
            }
        } catch (Exception ignored) { }

        boolean reachable = false;
        if (sameSubnet) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(cfg.gatewayLanIp, cfg.mihomoPort), 350);
                reachable = true;
            } catch (Exception ignored) { }
        }
        Presence next = (sameSubnet && reachable) ? Presence.HOME_LAN : Presence.AWAY;
        if (next != presence) {
            presence = next;
            notifyListeners();
        }
        return next;
    }

    private static String subnetPrefix(String ip) {
        if (ip == null) return "";
        int last = ip.lastIndexOf('.');
        return last > 0 ? ip.substring(0, last + 1) : "";
    }

    void startAsync(Runnable onDone) {
        if (starting || running) {
            if (onDone != null) onDone.run();
            return;
        }
        starting = true;
        lastError = "";
        notifyListeners();
        worker.execute(() -> {
            try {
                HomeGatewayStore.Config cfg = config();
                if (cfg.mode == HomeGatewayStore.Mode.SSH_TUNNEL) {
                    startSshTunnel(cfg);
                } else if (cfg.mode == HomeGatewayStore.Mode.EASYTIER_VPN) {
                    startVpnGateway(cfg);
                } else {
                    startNotun(cfg);
                }
                activeMode = cfg.mode;
                startedAtMs = System.currentTimeMillis();
                running = true;
                appendLog("已启动回家网关模式: " + cfg.mode.label);
                poller.execute(this::pollTick);
            } catch (Exception e) {
                running = false;
                activeMode = null;
                lastError = HomeGatewayStore.redactSecrets(e.getMessage() == null ? e.toString() : e.getMessage());
                appendLog("启动失败: " + lastError);
            } finally {
                starting = false;
                notifyListeners();
                if (onDone != null) onDone.run();
            }
        });
    }

    void stopAsync(Runnable onDone) {
        worker.execute(() -> {
            try {
                stopInternal();
                appendLog("已停止回家网关");
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.toString() : e.getMessage();
                appendLog("停止异常: " + lastError);
            } finally {
                running = false;
                activeMode = null;
                latestPeers = Collections.emptyList();
                latestNode = null;
                notifyListeners();
                if (onDone != null) onDone.run();
            }
        });
    }

    void restartWithActivity(Activity act, Runnable onDone) {
        worker.execute(() -> {
            try {
                stopInternal();
                appendLog("配置已变更，正在重启回家网关…");
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.toString() : e.getMessage();
                appendLog("重启停止阶段异常: " + lastError);
            } finally {
                running = false;
                activeMode = null;
                latestPeers = Collections.emptyList();
                latestNode = null;
                notifyListeners();
            }
            if (act != null && !act.isFinishing()) {
                act.runOnUiThread(() -> startWithActivity(act, onDone));
            } else {
                startAsync(onDone);
            }
        });
    }

    private static String resolveIpv4(String host) {
        if (host == null || host.trim().isEmpty()) return "";
        String h = host.trim();
        if (HomeGatewayStore.isIpLiteral(h)) return h;
        try {
            InetAddress[] addrs = InetAddress.getAllByName(h);
            for (InetAddress a : addrs) {
                if (a instanceof Inet4Address) {
                    String ip = a.getHostAddress();
                    if (ip != null && !ip.isEmpty()) return ip;
                }
            }
        } catch (Exception ignored) { }
        return "";
    }

    private Map<String, String> resolvePeerHosts(HomeGatewayStore.Config cfg) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String peer : cfg.peerList()) {
            String host = HomeGatewayStore.extractUriHost(peer);
            if (host.isEmpty() || map.containsKey(host)) continue;
            String ip = resolveIpv4(host);
            if (!ip.isEmpty()) map.put(host, ip);
        }
        return map;
    }

    private List<String> resolveDefaultStunServers() {
        List<String> out = new ArrayList<>();
        for (String h : new String[]{"stun.miwifi.com", "stun.hitv.com"}) {
            String ip = resolveIpv4(h);
            if (!ip.isEmpty()) out.add(ip + ":3478");
        }
        return out;
    }

    private void startNotun(HomeGatewayStore.Config cfg) throws Exception {
        File bin = easyTierCoreBin();
        if (bin == null || !bin.exists()) {
            throw new IllegalStateException("未找到内置 libeasytier.so（请使用完整版 APK）");
        }
        String secret = loadSecret();
        if (secret.isEmpty()) {
            throw new IllegalStateException("请先在「回家网关 → 配置」中填写 EasyTier 网络密钥");
        }
        stopInternal();
        boolean isHome = detectPresenceNow() == Presence.HOME_LAN;
        List<String> effPeers = HomeGatewayStore.buildEffectivePeers(cfg, isHome, resolvePeerHosts(cfg));
        List<String> stunIps = resolveDefaultStunServers();
        String machineId = getOrCreateMachineId();
        List<String> cmd = HomeGatewayStore.buildNotunArgs(
                bin.getAbsolutePath(), cfg, secret, HomeGatewayStore.DEFAULT_RPC_BIND, effPeers, stunIps, machineId);
        appendLog("启动 EasyTier --no-tun → " + String.join(",", effPeers)
                + (isHome ? " [在家直连 Mint]" : " [在外经公网中转]")
                + " (虚拟 IP " + cfg.localVirtualIp + ")");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        notunProcess = proc;
        final String[] lastLineRef = new String[]{""};
        Thread logThread = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String ln;
                while ((ln = br.readLine()) != null) {
                    String clean = HomeGatewayStore.redactSecrets(ln);
                    appendLog(clean);
                    String tr = clean.trim();
                    if (!tr.isEmpty()) lastLineRef[0] = tr;
                }
            } catch (Exception ignored) { }
            if (notunProcess == proc) {
                notunProcess = null;
                boolean wasRunning = running;
                running = false;
                activeMode = null;
                latestPeers = Collections.emptyList();
                latestNode = null;
                if (wasRunning) {
                    String detail = lastLineRef[0];
                    lastError = detail.isEmpty() ? "EasyTier 进程已退出，请查看日志" : ("EasyTier 进程已退出: " + detail);
                }
                notifyListeners();
            }
        }, "u39-easytier-log");
        logThread.setDaemon(true);
        logThread.start();
        for (int i = 0; i < 10; i++) {
            if (!proc.isAlive() || isLoopbackPortOpen(15889)) break;
            Thread.sleep(150L);
        }
        if (!proc.isAlive()) {
            String detail = lastLineRef[0];
            String msg = "EasyTier 启动后立即退出（code=" + proc.exitValue() + "）";
            if (!detail.isEmpty()) msg += ": " + detail;
            throw new IllegalStateException(msg);
        }
    }

    private void startSshTunnel(HomeGatewayStore.Config cfg) throws Exception {
        if (appCtx == null) throw new IllegalStateException("上下文不可用");
        Arm64BuildWorkflow.BuildNode relay = findRelayNode(cfg);
        if (relay == null) {
            throw new IllegalStateException("未找到可用的公网/SSH 中转节点，请先在「集群」中添加 cloud-shouer 或在配置中选择中转节点");
        }
        activeRelayNodeId = relay.id;
        SshTunnelStore.TunnelRule rMihomo = new SshTunnelStore.TunnelRule(
                "u39-hg-mihomo", relay.id, "回家 Mihomo",
                SshTunnelStore.TunnelType.LOCAL, cfg.mihomoPort, cfg.gatewayEtIp, cfg.mihomoPort, "home-gw");
        SshTunnelStore.TunnelRule rPac = new SshTunnelStore.TunnelRule(
                "u39-hg-pac", relay.id, "回家 PAC",
                SshTunnelStore.TunnelType.LOCAL, cfg.pacPort, cfg.gatewayEtIp, cfg.pacPort, "home-gw");
        NativeSshManager.shared().startTunnel(relay, rMihomo);
        NativeSshManager.shared().startTunnel(relay, rPac);
        appendLog("SSH 跳板已建立: " + relay.name + " → " + cfg.gatewayEtIp + ":" + cfg.mihomoPort + "/:" + cfg.pacPort);
    }

    private Arm64BuildWorkflow.BuildNode findRelayNode(HomeGatewayStore.Config cfg) {
        if (store == null) return null;
        File home = appCtx.getFilesDir();
        try {
            List<Arm64BuildWorkflow.BuildNode> nodes = new Arm64BuildWorkflow.NodeStore(home).listNodes();
            if (!cfg.relayNodeId.isEmpty()) {
                for (Arm64BuildWorkflow.BuildNode n : nodes) {
                    if (cfg.relayNodeId.equals(n.id) && ClusterContext.isRemote(n)) return n;
                }
            }
            for (Arm64BuildWorkflow.BuildNode n : nodes) {
                if (ClusterContext.isRemote(n)
                        && ClusterStateStore.classifyHost(n.host) == ClusterStateStore.NetworkScope.PUBLIC) {
                    return n;
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void startVpnGateway(HomeGatewayStore.Config cfg) throws Exception {
        if (appCtx == null) throw new IllegalStateException("上下文不可用");
        if (!hasVpnTunnelLib()) {
            throw new IllegalStateException("当前为空包 APK，缺少 libhev-socks5-tunnel.so");
        }
        startNotun(cfg);
        for (int i = 0; i < 10; i++) {
            if (isLoopbackPortOpen(cfg.mihomoPort)) break;
            Thread.sleep(150L);
        }
        Intent svc = new Intent(appCtx, HomeGatewayVpnService.class);
        svc.setAction(HomeGatewayVpnService.ACTION_START);
        svc.putExtra(HomeGatewayVpnService.EXTRA_SOCKS_PORT, cfg.mihomoPort);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appCtx.startForegroundService(svc);
        } else {
            appCtx.startService(svc);
        }
        for (int i = 0; i < 20; i++) {
            if (HomeGatewayVpnService.isActive()) break;
            if (!lastError.isEmpty()) break;
            Thread.sleep(150L);
        }
        if (!HomeGatewayVpnService.isActive()) {
            stopInternal();
            throw new IllegalStateException(lastError.isEmpty() ? "系统 VPN 隧道未能拉起" : lastError);
        }
        appendLog("整机透明 VPN 已启动: tun0 → 127.0.0.1:" + cfg.mihomoPort + " → EasyTier → Mint");
    }

    private void stopInternal() {
        if (appCtx != null && (HomeGatewayVpnService.isActive() || activeMode == HomeGatewayStore.Mode.EASYTIER_VPN)) {
            try {
                Intent stop = new Intent(appCtx, HomeGatewayVpnService.class);
                stop.setAction(HomeGatewayVpnService.ACTION_STOP);
                appCtx.startService(stop);
            } catch (Exception ignored) { }
        }
        Process p = notunProcess;
        notunProcess = null;
        if (p != null) {
            try { p.destroy(); } catch (Exception ignored) { }
        }
        if (!activeRelayNodeId.isEmpty()) {
            try {
                NativeSshManager.shared().stopTunnel("u39-hg-mihomo");
                NativeSshManager.shared().stopTunnel("u39-hg-pac");
            } catch (Exception ignored) { }
            activeRelayNodeId = "";
        }
    }

    private void pollTick() {
        try {
            detectPresenceNow();
            if (!running) return;
            if (activeMode == HomeGatewayStore.Mode.EASYTIER_NOTUN
                    || activeMode == HomeGatewayStore.Mode.EASYTIER_VPN) {
                Process p = notunProcess;
                if (p == null || !p.isAlive()) {
                    running = false;
                    activeMode = null;
                    latestPeers = Collections.emptyList();
                    latestNode = null;
                    if (lastError.isEmpty()) lastError = "EasyTier 进程已退出，请查看日志";
                    notifyListeners();
                    return;
                }
                if (activeMode == HomeGatewayStore.Mode.EASYTIER_VPN
                        && System.currentTimeMillis() - startedAtMs > 3000L
                        && !HomeGatewayVpnService.isActive()) {
                    running = false;
                    activeMode = null;
                    latestPeers = Collections.emptyList();
                    latestNode = null;
                    if (lastError.isEmpty()) lastError = "系统 VPN 已断开";
                    notifyListeners();
                    return;
                }
            }
            if (activeMode == HomeGatewayStore.Mode.EASYTIER_NOTUN
                    || activeMode == HomeGatewayStore.Mode.EASYTIER_VPN) {
                File cli = easyTierCliBin();
                if (cli != null && cli.exists()) {
                    String peerOut = runCli(cli.getAbsolutePath(), "-p", HomeGatewayStore.DEFAULT_RPC_PORTAL, "peer");
                    String nodeOut = runCli(cli.getAbsolutePath(), "-p", HomeGatewayStore.DEFAULT_RPC_PORTAL, "node");
                    List<HomeGatewayStore.MeshPeer> peers = HomeGatewayStore.parseEasyTierPeerTable(peerOut);
                    HomeGatewayStore.MeshNode node = HomeGatewayStore.parseEasyTierNodeTable(nodeOut);
                    latestPeers = peers;
                    latestNode = node;
                    notifyListeners();
                }
            }
        } catch (Throwable ignored) { }
    }

    private static boolean isLoopbackPortOpen(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 200);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String runCli(String... args) {
        try {
            Process proc = new ProcessBuilder(args).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String ln;
                while ((ln = br.readLine()) != null) sb.append(ln).append('\n');
            }
            proc.waitFor(4L, TimeUnit.SECONDS);
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
