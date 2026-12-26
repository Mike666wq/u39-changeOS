package local.u39.containers;

import android.content.Context;
import java.io.File;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * v11.4.0 Remote Wireless ADB Runtime Controller.
 * - Read-only poller monitors local adbd TCP port, service.adb.tcp.port prop, LAN IP,
 *   and loopback SSH reverse tunnel state (NEVER invokes su in background!).
 * - Explicit user actions start/stop encrypted loopback SSH reverse tunnel (-R 127.0.0.1:remoteBindPort -> 127.0.0.1:adbPort)
 *   and optionally toggle local adbd :5555 via detected PHH/Magisk/KSU su binary.
 */
final class RemoteAdbManager {
    static final String TUNNEL_RULE_ID = "u39-remote-adb";

    private static final RemoteAdbManager INSTANCE = new RemoteAdbManager();
    static RemoteAdbManager shared() { return INSTANCE; }

    private Context appCtx;
    private File homeDir;
    private RemoteAdbStore store;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private volatile boolean initialized = false;
    private volatile boolean adbdListening = false;
    private volatile int adbdPortProp = -1;
    private volatile boolean tunnelActive = false;
    private volatile boolean starting = false;
    private volatile Arm64BuildWorkflow.BuildNode activeRelayNode;
    private volatile String lastError = "";
    private volatile String lanIp = "";

    private RemoteAdbManager() { }

    synchronized void init(Context ctx, File homeDir) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (homeDir != null) {
            this.homeDir = homeDir;
            this.store = new RemoteAdbStore(homeDir);
        }
        if (initialized) return;
        initialized = true;
        poller.scheduleWithFixedDelay(this::pollReadOnly, 1L, 8L, TimeUnit.SECONDS);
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

    RemoteAdbStore.Config config() {
        return store != null ? store.load() : RemoteAdbStore.Config.defaults();
    }

    void saveConfig(RemoteAdbStore.Config cfg) throws Exception {
        if (store == null) throw new IllegalStateException("RemoteAdbManager 尚未初始化");
        store.save(cfg);
        notifyListeners();
    }

    boolean isAdbdListening() { return adbdListening; }
    int adbdPortProp() { return adbdPortProp; }
    boolean isTunnelActive() { return tunnelActive; }
    boolean isStarting() { return starting; }
    Arm64BuildWorkflow.BuildNode activeRelayNode() { return activeRelayNode; }
    String lastError() { return lastError; }
    String lanIp() { return lanIp; }

    List<Arm64BuildWorkflow.BuildNode> listRemoteNodes() {
        if (homeDir == null) return Collections.emptyList();
        try {
            List<Arm64BuildWorkflow.BuildNode> all = new Arm64BuildWorkflow.NodeStore(homeDir).listNodes();
            List<Arm64BuildWorkflow.BuildNode> out = new ArrayList<>();
            for (Arm64BuildWorkflow.BuildNode n : all) {
                if (ClusterContext.isRemote(n)) out.add(n);
            }
            return out;
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
    }

    Arm64BuildWorkflow.BuildNode resolvedRelayNode() {
        return resolveRelayNode(config());
    }

    Arm64BuildWorkflow.BuildNode resolveRelayNode(RemoteAdbStore.Config cfg) {
        List<Arm64BuildWorkflow.BuildNode> remotes = listRemoteNodes();
        if (remotes.isEmpty()) return null;
        if (cfg != null && !cfg.relayNodeId.isEmpty()) {
            for (Arm64BuildWorkflow.BuildNode n : remotes) {
                if (cfg.relayNodeId.equals(n.id)) return n;
            }
        }
        for (Arm64BuildWorkflow.BuildNode n : remotes) {
            if (ClusterStateStore.classifyHost(n.host) == ClusterStateStore.NetworkScope.PUBLIC) {
                return n;
            }
        }
        return remotes.get(0);
    }

    void refreshStatusAsync() {
        worker.execute(this::pollReadOnly);
    }

    private void pollReadOnly() {
        try {
            RemoteAdbStore.Config cfg = config();
            boolean listening = isLoopbackPortOpen(cfg.adbPort);
            int prop = readAdbTcpPortProp();
            String ip = NetworkDiagnostics.detectLanIpv4();
            boolean active = NativeSshManager.shared().isTunnelActive(TUNNEL_RULE_ID);

            boolean changed = (listening != adbdListening)
                    || (prop != adbdPortProp)
                    || (!ip.equals(lanIp))
                    || (active != tunnelActive);
            adbdListening = listening;
            adbdPortProp = prop;
            lanIp = ip == null ? "" : ip;
            tunnelActive = active;
            if (!active && !starting) {
                activeRelayNode = null;
            }
            if (changed) notifyListeners();
        } catch (Throwable ignored) { }
    }

    void startRemoteAdbAsync(Runnable onDone) {
        if (starting) {
            if (onDone != null) onDone.run();
            return;
        }
        starting = true;
        lastError = "";
        notifyListeners();
        worker.execute(() -> {
            try {
                RemoteAdbStore.Config cfg = config();
                boolean listening = isLoopbackPortOpen(cfg.adbPort);
                if (!listening && cfg.autoEnableAdbd) {
                    enableAdbdViaRootInternal(cfg.adbPort);
                    for (int i = 0; i < 15; i++) {
                        if (isLoopbackPortOpen(cfg.adbPort)) {
                            listening = true;
                            break;
                        }
                        Thread.sleep(200L);
                    }
                }
                adbdListening = listening;
                adbdPortProp = readAdbTcpPortProp();
                if (!listening) {
                    throw new IllegalStateException("本机 ADB TCP :" + cfg.adbPort + " 尚未监听，请先开启 :" + cfg.adbPort);
                }

                Arm64BuildWorkflow.BuildNode relay = resolveRelayNode(cfg);
                if (relay == null) {
                    throw new IllegalStateException("请先在「集群」中添加公网或内网 SSH 节点");
                }
                SshTunnelStore.TunnelRule rule = new SshTunnelStore.TunnelRule(
                        TUNNEL_RULE_ID, relay.id, "远程无线 ADB",
                        SshTunnelStore.TunnelType.REMOTE,
                        cfg.remoteBindPort, "127.0.0.1", cfg.adbPort, "remote-adb");
                NativeSshManager.shared().startLoopbackRemoteTunnel(relay, rule);
                tunnelActive = true;
                activeRelayNode = relay;
                lanIp = NetworkDiagnostics.detectLanIpv4();
                lastError = "";
            } catch (Exception e) {
                tunnelActive = NativeSshManager.shared().isTunnelActive(TUNNEL_RULE_ID);
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                lastError = msg;
            } finally {
                starting = false;
                notifyListeners();
                if (onDone != null) onDone.run();
            }
        });
    }

    void stopRemoteAdbAsync(boolean alsoDisableAdbd, Runnable onDone) {
        worker.execute(() -> {
            try {
                NativeSshManager.shared().stopTunnel(TUNNEL_RULE_ID);
                tunnelActive = false;
                activeRelayNode = null;
                if (alsoDisableAdbd) {
                    disableAdbdViaRootInternal();
                }
                lastError = "";
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            } finally {
                pollReadOnly();
                notifyListeners();
                if (onDone != null) onDone.run();
            }
        });
    }

    void toggleAdbdViaRootAsync(boolean enable, Runnable onDone) {
        worker.execute(() -> {
            try {
                RemoteAdbStore.Config cfg = config();
                if (enable) {
                    enableAdbdViaRootInternal(cfg.adbPort);
                    for (int i = 0; i < 15; i++) {
                        if (isLoopbackPortOpen(cfg.adbPort)) break;
                        Thread.sleep(200L);
                    }
                } else {
                    if (tunnelActive) {
                        NativeSshManager.shared().stopTunnel(TUNNEL_RULE_ID);
                        tunnelActive = false;
                        activeRelayNode = null;
                    }
                    disableAdbdViaRootInternal();
                }
                lastError = "";
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            } finally {
                pollReadOnly();
                notifyListeners();
                if (onDone != null) onDone.run();
            }
        });
    }

    void restartTunnelIfActiveAsync(Runnable onDone) {
        if (!tunnelActive) {
            pollReadOnly();
            if (onDone != null) onDone.run();
            return;
        }
        worker.execute(() -> {
            try {
                NativeSshManager.shared().stopTunnel(TUNNEL_RULE_ID);
                tunnelActive = false;
                activeRelayNode = null;
            } catch (Exception ignored) { }
            startRemoteAdbAsync(onDone);
        });
    }

    private void enableAdbdViaRootInternal(int adbPort) throws Exception {
        String suBin = detectSuBinary();
        if (suBin == null || suBin.isEmpty()) {
            throw new IllegalStateException("未检测到可用的宿主 Root (su) 二进制");
        }
        String cmd = RemoteAdbStore.buildEnableAdbdShellCmd(adbPort);
        EnvironmentHub.CmdResult res = EnvironmentHub.DEFAULT_RUNNER.run(
                Arrays.asList(suBin, "-c", cmd), RootManager.INTERACTIVE_AUTH_TIMEOUT_MS);
        if (res.exitCode != 0) {
            String err = (res.output == null || res.output.trim().isEmpty())
                    ? ("exit=" + res.exitCode) : res.output.trim();
            throw new IllegalStateException("开启 :" + adbPort + " 失败: " + err);
        }
    }

    private void disableAdbdViaRootInternal() throws Exception {
        String suBin = detectSuBinary();
        if (suBin == null || suBin.isEmpty()) {
            throw new IllegalStateException("未检测到可用的宿主 Root (su) 二进制");
        }
        String cmd = RemoteAdbStore.buildDisableAdbdShellCmd();
        EnvironmentHub.CmdResult res = EnvironmentHub.DEFAULT_RUNNER.run(
                Arrays.asList(suBin, "-c", cmd), RootManager.INTERACTIVE_AUTH_TIMEOUT_MS);
        if (res.exitCode != 0) {
            String err = (res.output == null || res.output.trim().isEmpty())
                    ? ("exit=" + res.exitCode) : res.output.trim();
            throw new IllegalStateException("关闭 ADB TCP 失败: " + err);
        }
    }

    private String detectSuBinary() {
        RootManager.RootSnapshot snap = RootManager.inspectReadOnly(
                null, null, null, null,
                pkg -> RootManager.ManagerState.UNKNOWN,
                System.currentTimeMillis());
        return snap != null ? snap.suBinary : "";
    }

    private static int readAdbTcpPortProp() {
        try {
            EnvironmentHub.CmdResult r = EnvironmentHub.DEFAULT_RUNNER.run(
                    Arrays.asList("/system/bin/sh", "-c", "getprop service.adb.tcp.port"),
                    RootManager.READONLY_PROP_TIMEOUT_MS);
            return RemoteAdbStore.parseAdbTcpPortProp(r.output);
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static boolean isLoopbackPortOpen(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 250);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }
}
