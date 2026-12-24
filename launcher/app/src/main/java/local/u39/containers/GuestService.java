package local.u39.containers;

import android.app.*;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.ProxyInfo;
import android.os.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.*;

public final class GuestService extends Service {
    static final Handler main = new Handler(Looper.getMainLooper());
    static final ExecutorService io = Executors.newSingleThreadExecutor();
    static final ArrayDeque<String> events = new ArrayDeque<>();
    static volatile boolean busy, starting, running, stopping, ready;
    static boolean idle() { return !busy && !starting && !running; }
    static boolean canSend() { return running && ready && !stopping; }
    static volatile String status = "已停机";
    static volatile Runnable refresh;
    private static volatile java.lang.Process guest;
    private static volatile String sessionProxy;
    static volatile String sessionToken;
    static volatile boolean ptyReady;
    static final HealthState health = new HealthState();
    static volatile long activeSessionId = 0;
    static final String CHANNEL = "guest";

    static volatile boolean foreground, sessionOnline, sessionHasProxy;
    static volatile long lastBootDurationMs = 0;
    static volatile String activeInstanceName = "默认实例";
    static volatile int activeWebPort = InstanceStore.DEFAULT_WEB_PORT;
    static volatile int activeContainerCount = 0;
    private static volatile long bootStartMs = 0;
    private static volatile String lastNotificationStatus = "正在运行";
    private static volatile PowerManager.WakeLock wakeLock;
    private static volatile boolean userRequestedStop;
    private static volatile int sessionCpus = 2, sessionMemMb = 512;
    private static volatile Runnable pendingAutoRecover;
    private static volatile RecoveryManager activeRecovery;
    private static volatile GuestService activeService;
    static final UnattendedWatchdog.HeartbeatTracker watchdog = new UnattendedWatchdog.HeartbeatTracker();
    private static volatile Runnable heartbeatTask;

    static synchronized boolean isWakeLockHeld() {
        return wakeLock != null && wakeLock.isHeld();
    }

    static synchronized void syncWakeLock(android.content.Context ctx, boolean enable) {
        if (enable && running) {
            try {
                if (wakeLock == null && ctx != null) {
                    PowerManager pm = ctx.getSystemService(PowerManager.class);
                    if (pm != null) {
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "u39:linux_bg");
                        wakeLock.setReferenceCounted(false);
                    }
                }
                if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire();
            } catch (RuntimeException ignored) { }
        } else {
            releaseWakeLock();
        }
    }

    static synchronized void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (RuntimeException ignored) { }
    }

    static void cancelPendingAutoRecover() {
        Runnable r = pendingAutoRecover;
        if (r != null) {
            main.removeCallbacks(r);
            pendingAutoRecover = null;
        }
    }
    private static String generateToken() {
        byte[] b = new byte[16];
        new java.security.SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) { int v = x & 255; sb.append(Character.forDigit(v >>> 4, 16)).append(Character.forDigit(v & 15, 16)); }
        return sb.toString();
    }
    static boolean routerAlive() {
        java.lang.Process p = guest;
        return p != null && p.isAlive();
    }

    static String sessionMirror;
    private String proxyForGuest() {
        android.content.SharedPreferences s = getSharedPreferences("settings", MODE_PRIVATE);
        String mode = s.getString("proxy_mode", "auto");
        if ("none".equals(mode)) return null;
        if ("manual".equals(mode)) {
            String host = s.getString("proxy_host", "").trim();
            int port = s.getInt("proxy_port", 0);
            return GuestProtocol.proxy(host, port);
        }
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        ProxyInfo info = manager == null ? null : manager.getDefaultProxy();
        if (info == null || !android.net.Uri.EMPTY.equals(info.getPacFileUrl())) return null;
        return GuestProtocol.proxy(info.getHost(), info.getPort());
    }

    static void log(String text) {
        synchronized (events) {
            if (events.size() >= 60) events.removeFirst();
            events.addLast(android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()) + "  " + text);
        }
        Runnable r = refresh;
        if (r != null) r.run();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? null : intent.getAction();
        if ("local.u39.containers.STOP".equals(action)) {
            cancelPendingAutoRecover();
            userRequestedStop = true;
            if (running) send("poweroff", true);
            else stopSelf(id);
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        if (intent == null || action != null || busy) {
            stopSelf(id);
            return START_NOT_STICKY;
        }
        cancelPendingAutoRecover();
        boolean isAutoRetry = "auto_recover".equals(intent.getStringExtra("trigger"));
        userRequestedStop = false;
        starting = false;
        activeService = this;
        bootStartMs = System.currentTimeMillis();
        android.content.SharedPreferences bootSp = getSharedPreferences("settings", MODE_PRIVATE);
        int bootCpus = GuestFiles.sanitizeCpus(bootSp.getInt("vm_cpus", 2));
        int bootMem = GuestFiles.sanitizeMemMb(bootSp.getInt("vm_mem_mb", 512));
        activeRecovery = RecoveryManager.forActiveInstance(getFilesDir(), bootCpus, bootMem);
        activeRecovery.recordStart(bootStartMs, isAutoRetry);
        try {
            enterForeground("正在启动 Linux 虚拟机…");
            foreground = true;
        } catch (RuntimeException e) {
            activeRecovery.recordStop(RecoveryManager.REASON_LAUNCH_FAILED, -1, true, System.currentTimeMillis());
            status = "前台服务启动失败";
            log("请检查应用详情、通知设置和安装包");
            stopSelf(id);
            return START_NOT_STICKY;
        }
        running = busy = true;
        stopping = ready = false;
        status = "启动中";
        boolean keepAlive = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("keep_alive_wakelock", false);
        syncWakeLock(this, keepAlive);
        log(isAutoRetry ? "正在执行异常自动恢复启动" : "检查运行文件");
        io.execute(this::launch);
        return START_NOT_STICKY;
    }

    static String formatNotificationSummary(String statusText, int runningContainers, int webPort, long startMs, long nowMs) {
        String st = (statusText == null || statusText.isEmpty()) ? "运行中" : statusText;
        StringBuilder sb = new StringBuilder(st);
        if (runningContainers >= 0) sb.append(" · 容器 ").append(runningContainers).append(" 运行");
        if (webPort > 0) sb.append(" · :").append(webPort);
        if (startMs > 0 && nowMs >= startMs) {
            sb.append(" · 已运行 ").append(ServerPolicy.formatUptimeBrief(nowMs - startMs));
        }
        return sb.toString();
    }

    static void updateActiveContainers(int count) {
        int safe = Math.max(0, count);
        if (activeContainerCount == safe) return;
        activeContainerCount = safe;
        if (running && foreground) updateNotification(lastNotificationStatus);
    }

    private Notification buildForegroundNotification(String text) {
        lastNotificationStatus = text;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Intent termIntent = new Intent(this, MainActivity.class).putExtra("nav_tab", "terminal");
        PendingIntent termPi = PendingIntent.getActivity(this, 3, termIntent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stopIntent = new Intent(this, GuestService.class).setAction("local.u39.containers.STOP");
        PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE);
        String title = "U39 Linux · " + (activeInstanceName == null ? "默认实例" : activeInstanceName);
        String summary = formatNotificationSummary(text, activeContainerCount, activeWebPort, bootStartMs, System.currentTimeMillis());
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(summary)
            .setStyle(new Notification.BigTextStyle().bigText(summary))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(new Notification.Action.Builder(null, "打开终端", termPi).build())
            .addAction(new Notification.Action.Builder(null, "停止 Linux", stopPi).build())
            .build();
    }

    private void enterForeground(String text) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "容器运行", NotificationManager.IMPORTANCE_LOW));
        startForeground(39, buildForegroundNotification(text));
    }

    private static void updateNotification(String text) {
        GuestService svc = activeService;
        if (svc == null || !foreground) return;
        try {
            NotificationManager nm = svc.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(39, svc.buildForegroundNotification(text));
        } catch (RuntimeException ignored) { }
    }

    private void notifyRecoveryAlert(String title, String text) {
        try {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm == null) return;
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "容器运行", NotificationManager.IMPORTANCE_LOW));
            PendingIntent open = PendingIntent.getActivity(this, 2, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            nm.notify(40, new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(open)
                .build());
        } catch (RuntimeException ignored) { }
    }

    private void launch() {
        String error = "运行库缺失或不可执行，请检查完整包";
        try {
            File libs = new File(getApplicationInfo().nativeLibraryDir);
            android.content.SharedPreferences initSp = getSharedPreferences("settings", MODE_PRIVATE);
            int initCpus = GuestFiles.sanitizeCpus(initSp.getInt("vm_cpus", 2));
            int initMem = GuestFiles.sanitizeMemMb(initSp.getInt("vm_mem_mb", 512));
            InstanceContext instCtx = InstanceContext.resolveActive(getFilesDir(), initCpus, initMem);
            GuestFiles files = new GuestFiles(getFilesDir(), libs, instCtx.instanceDir);
            files.clearProxy();
            for (String name : new String[]{"librouter.so", "libuml-4k.so", "libumlstub-4k.so", "libqemu-system-aarch64.so", "libslirp.so"}) {
                File lib = new File(libs, name);
                if (!lib.isFile() || lib.length() == 0 || (!name.equals("libslirp.so") && !lib.canExecute())) throw new IOException();
            }
            error = "资源复制失败，请检查安装包和剩余空间";
            long version = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
            android.content.SharedPreferences prefs = getSharedPreferences("assets", MODE_PRIVATE);
            for (String name : new String[]{"check.gz", "system.sq", "nginx.tar"}) {
                File target = new File(files.home, name);
                if (prefs.getLong("version", -1) != version || target.length() == 0) {
                    try (InputStream source = getAssets().open(name)) {
                        GuestFiles.replace(target, source);
                    }
                }
            }
            prefs.edit().putLong("version", version).apply();
            error = "磁盘创建失败或已有磁盘尺寸异常";
            android.content.SharedPreferences sp = getSharedPreferences("settings", MODE_PRIVATE);
            boolean online = sp.getBoolean("online", false);
            int prefMemMb = GuestFiles.sanitizeMemMb(sp.getInt("vm_mem_mb", 512));
            int prefCpus = GuestFiles.sanitizeCpus(sp.getInt("vm_cpus", 2));
            boolean autoCompose = sp.getBoolean("auto_compose", false);
            int memMb = instCtx.isDefault ? prefMemMb : instCtx.memMb;
            int cpus = instCtx.isDefault ? prefCpus : instCtx.cpus;
            File instDisk = instCtx.diskPath;
            File instRootfs = instCtx.rootfsPath;
            activeInstanceName = instCtx.displayName;
            activeWebPort = instCtx.webPort;
            error = "读取系统代理失败，请检查网络权限";
            sessionProxy = online ? proxyForGuest() : null;
            String mirror = online ? sp.getString("registry_mirror", "").trim() : "";
            sessionMirror = mirror.matches("https?://[A-Za-z0-9.:-]+/?") ? mirror : null;
            sessionToken = generateToken();
            ptyReady = false;
            activeSessionId = health.beginSession(instCtx.instanceId, instCtx.displayName, cpus, memMb, System.currentTimeMillis());
            error = "磁盘准备失败，请检查磁盘大小和可用空间";
            ProcessBuilder builder = files.prepare(online, sessionProxy, sessionToken, sessionMirror,
                    memMb, cpus, autoCompose, instDisk, instRootfs);
            String hostFwds = new PortForwardStore(instCtx.instanceDir).prepareRouterEnvAndSnapshot();
            hostFwds = PortForwardStore.appendInstanceWebPortIfNeeded(hostFwds, instCtx.isDefault, instCtx.webPort);
            builder.environment().put("U39_HOSTFWDS", hostFwds);
            error = "路由启动失败，已有磁盘不会重新格式化";
            java.lang.Process p = builder.start();
            inbox = new File(files.home, "inbox");
            sequence = 1;
            boolean hasProxy = sessionProxy != null;
            sessionCpus = cpus;
            sessionMemMb = memMb;
            final String instLabel = instCtx.displayName;
            final int instPort = instCtx.webPort;
            main.post(() -> {
                sessionOnline = online;
                sessionHasProxy = hasProxy;
                guest = p;
                updateNotification("启动中 · " + instLabel + " · " + cpus + " 核 / " + memMb + " MiB");
                log("Linux 实例「" + instLabel + "」已启动 (" + cpus + "核 / " + memMb + "MiB · :" + instPort + ")，等待就绪");
            });
            new Thread(() -> monitor(p), "guest-console").start();
        } catch (Exception e) {
            finishSession(error, true, -1, RecoveryManager.REASON_LAUNCH_FAILED);
        }
    }

    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final ArrayDeque<String> commandHistory = new ArrayDeque<>();
    private static boolean scheduled;

    static String[] commands() {
        String[] items = commandHistory.toArray(new String[0]);
        java.util.Collections.reverse(java.util.Arrays.asList(items));
        return items;
    }
    static void clearCommands() { commandHistory.clear(); }
    private static synchronized void rememberCommand(String command) {
        if (commandHistory.size() == 30) commandHistory.removeFirst();
        commandHistory.addLast(command);
    }

    static synchronized String outputText() { return String.join("\n", lines); }
    static synchronized void clearOutput() { lines.clear(); }

    private static synchronized void appendOutput(String text) {
        if (lines.size() == 60) lines.removeFirst();
        lines.addLast(GuestProtocol.safeOutput(text, sessionProxy));
        if (scheduled) return;
        scheduled = true;
        main.postDelayed(() -> {
            synchronized (GuestService.class) { scheduled = false; }
            if (refresh != null) refresh.run();
        }, 80);
    }

    private static void receive(String line, boolean truncated) {
        line = GuestProtocol.normalize(line);
        if (line.startsWith("U39:OUT:")) {
            String text = line.substring(8);
            appendOutput(truncated || text.length() > 512 ? text.substring(0, Math.min(511, text.length())) + "…" : text);
            return;
        }
        if (truncated) return;
        line = line.trim();
        long sid = activeSessionId;
        long now = System.currentTimeMillis();
        if (line.matches("U39:(READY|PTY|PULL|NETWORK|DOCKER|LOADED|IMAGES|STOPPING|CLEAN|ERROR-disk-busy|ERROR-compose-up|EXIT=[0-9]{1,3})"))
            android.util.Log.i("U39Lifecycle", line);
        health.onLifecycleEvent(sid, line, now);
        RecoveryManager rm = activeRecovery;
        if (rm != null && (line.equals("U39:READY") || line.equals("U39:CLEAN") || line.equals("U39:STOPPING")
                || line.equals("U39:ERROR-disk-busy") || line.contains("Kernel panic"))) {
            rm.recordLifecycleEvent(line.contains("Kernel panic") ? "Kernel panic" : line);
        }
        if (line.equals("U39:PULL")) main.post(() -> log("U39:PULL · 正在拉取镜像"));
        else if (line.equals("U39:NETWORK")) main.post(() -> log("U39:NETWORK · 收到客体网络事件，连通性未验证"));
        else if (line.equals("U39:ERROR-compose-up")) main.post(() -> {
            ready = true; // The guest continues into its shell on this error.
            if (!stopping) status = "Compose 启动失败";
            log("U39:ERROR · Compose 启动失败，Linux 与 Docker 仍可用");
        });
        else if (line.equals("U39:ERROR-disk-busy")) main.post(() -> log("U39:ERROR-disk-busy · 数据盘卸载繁忙，已只读重挂"));
        else if (line.startsWith("U39:ERROR")) main.post(() -> {
            if (!stopping) status = "客体报错";
            log("U39:ERROR · 详细输出已隐藏");
        });
        else if (line.equals("U39:IMAGES")) main.post(() -> log("U39:IMAGES · 正在加载镜像"));
        else if (line.equals("U39:LOADED")) main.post(() -> log("U39:LOADED · 镜像已加载"));
        else if (line.equals("U39:PTY")) {
            main.post(() -> { ptyReady = true; log("U39:PTY · 控制通道与交互终端就绪"); });
            final String probeTok = sessionToken;
            new Thread(() -> {
                PtyClient.ExecResult pr = DockerClient.probeDockerInfo(probeTok);
                health.onDockerProbe(sid, pr.exitCode == 0, pr.exitCode == 0 ? ("Docker " + pr.output.trim()) : pr.output, System.currentTimeMillis());
                main.post(() -> { if (refresh != null) refresh.run(); });
            }, "u39-docker-probe").start();
        }
        else if (line.equals("U39:READY")) main.post(() -> {
            ready = true;
            if (bootStartMs > 0) lastBootDurationMs = Math.max(0L, System.currentTimeMillis() - bootStartMs);
            if (!stopping) {
                status = "已就绪";
                updateNotification("运行中 · " + sessionCpus + " 核 / " + sessionMemMb + " MiB · 已就绪");
                startWatchdogHeartbeat();
            }
            log("U39:READY");
        });
        else if (line.startsWith("U39:EXIT=") && line.matches("U39:EXIT=[0-9]{1,3}")) {
            int code = Integer.parseInt(line.substring(9));
            main.post(() -> log("命令返回码 " + code));
        }
        else if (line.equals("U39:STOPPING")) main.post(() -> {
            stopping = true;
            status = "客体关机中";
            updateNotification("正在安全卸载数据盘并关机…");
            log("U39:STOPPING");
        });
        else if (line.equals("U39:CLEAN")) main.post(() -> log("持久磁盘已安全卸载 (U39:CLEAN)"));
        else if (line.contains("reboot: Power down")) main.post(() -> log("客体已关机"));
        else if (line.contains("Kernel panic")) main.post(() -> { status = "内核异常"; log(status); });
    }

    private void monitor(java.lang.Process p) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            // Only LF ends a record. Never parse the tail of a long line as a new event.
            StringBuilder line = new StringBuilder();
            boolean truncated = false;
            int c;
            while ((c = reader.read()) != -1) {
                if (c == '\n') {
                    int n = line.length();
                    if (n > 0 && line.charAt(n - 1) == '\r') line.setLength(n - 1);
                    receive(line.toString(), truncated);
                    line.setLength(0);
                    truncated = false;
                } else if (line.length() < 520) line.append((char) c);
                else truncated = true;
            }
            if (line.length() > 0) receive(line.toString(), truncated);
        } catch (IOException e) {
            main.post(() -> { status = "控制台异常"; log("控制台读取中断，等待进程退出"); });
        }
        for (;;) {
            try {
                int code = p.waitFor();
                boolean unexpected = code != 0 || (!userRequestedStop && !stopping);
                String reason = userRequestedStop || stopping ? RecoveryManager.REASON_USER_STOP : RecoveryManager.REASON_PROCESS_CRASH;
                finishSession("路由已退出，返回码 " + code, unexpected, code, reason);
                return;
            } catch (InterruptedException ignored) { /* Keep tracking the live guest. */ }
        }
    }

    private void finishSession(String result, boolean failed, int exitCode, String reason) {
        long sid = activeSessionId;
        long now = System.currentTimeMillis();
        sessionProxy = null;
        sessionToken = null;
        ptyReady = false;
        releaseWakeLock();
        PortForwardStore.clearActiveSnapshot();
        health.onSessionFinished(sid, failed, result, now);
        boolean clean = health.hadCleanUnmount();
        android.content.SharedPreferences stopSp = getSharedPreferences("settings", MODE_PRIVATE);
        RecoveryManager rm = activeRecovery != null ? activeRecovery : RecoveryManager.forActiveInstance(
                getFilesDir(), GuestFiles.sanitizeCpus(stopSp.getInt("vm_cpus", 2)), GuestFiles.sanitizeMemMb(stopSp.getInt("vm_mem_mb", 512)));
        RecoveryManager.State st = rm.recordStop(reason, exitCode, clean, now);
        try { new GuestFiles(getFilesDir(), null).clearProxy(); }
        catch (IOException e) { main.post(() -> log("代理文件清理失败")); }

        android.content.SharedPreferences recSp = getSharedPreferences("settings", MODE_PRIVATE);
        boolean autoRecover = recSp.getBoolean("auto_recover", false);
        boolean autoRecoverPaused = recSp.getBoolean("auto_recover_paused", false);
        RecoveryManager.RecoveryDecision decision = null;
        if (failed && !userRequestedStop && autoRecover) {
            File libs = new File(getApplicationInfo().nativeLibraryDir);
            RecoveryManager.DiskReport rep = rm.inspectDisk(libs, false, false);
            decision = RecoveryManager.evaluateAutoRecovery(st, rep, true, autoRecoverPaused, now);
            if (decision.shouldRetry) {
                rm.recordAutoRetryScheduled(decision.nextRetryCount, decision.nextWindowStartMs);
            }
        }
        final RecoveryManager.RecoveryDecision finalDecision = decision;
        final android.content.Context appCtx = getApplicationContext();
        main.post(() -> {
            guest = null;
            activeService = null;
            running = busy = ready = stopping = false;
            stopWatchdogHeartbeat();
            sessionOnline = sessionHasProxy = foreground = false;
            stopForeground(true);
            status = failed ? "已停机 · 启动或运行失败" : (clean ? "已停机" : "已停机 · 磁盘待检查");
            log(result);
            if (finalDecision != null) {
                log("异常恢复策略：" + finalDecision.reason);
                if (finalDecision.shouldRetry) {
                    notifyRecoveryAlert("U39 Linux 异常退出，准备自动恢复", finalDecision.reason);
                    Runnable retryTask = () -> {
                        pendingAutoRecover = null;
                        if (!running && !busy && !userRequestedStop) {
                            Intent svc = new Intent(appCtx, GuestService.class).putExtra("trigger", "auto_recover");
                            try {
                                if (Build.VERSION.SDK_INT >= 26) appCtx.startForegroundService(svc);
                                else appCtx.startService(svc);
                            } catch (RuntimeException ignored) { }
                        }
                    };
                    pendingAutoRecover = retryTask;
                    main.postDelayed(retryTask, finalDecision.delayMs);
                } else {
                    notifyRecoveryAlert("U39 Linux 自动恢复已停止", finalDecision.reason);
                }
            }
            stopSelf();
        });
    }

    private static File inbox;
    private static int sequence;
    static boolean send(String command, boolean shutdown) {
        if (!running || stopping || (!shutdown && !ready)) return false;
        if (command.getBytes(StandardCharsets.UTF_8).length > 4080) {
            log("命令超过 4080 字节，未发送");
            return false;
        }
        if (command.trim().isEmpty() || command.indexOf('\n') >= 0 || command.indexOf('\r') >= 0 || command.indexOf(0) >= 0) {
            log("只接受单行命令");
            return false;
        }
        if (!shutdown && GuestProtocol.safeOutput(command, sessionProxy).equals(command)
                && !command.matches("(?i).*(password|token|secret|--password|-p |://).*")) rememberCommand(command);
        if (command.startsWith("docker pull ")) main.post(() -> log("U39:PULL · 已请求镜像拉取"));
        if (shutdown) {
            cancelPendingAutoRecover();
            userRequestedStop = true;
            stopping = true;
            status = "等待关机";
            updateNotification("正在请求正常关机…");
            log("请求正常关机");
        }
        io.execute(() -> {
            java.lang.Process p = guest;
            if (p == null) return;
            try {
                int n = sequence;
                byte[] data = (n + ":" + command + ":" + n).getBytes(StandardCharsets.UTF_8);
                if (data.length > 4096 || n > 1023 || (!shutdown && n >= 1023)) throw new IOException();
                try (RandomAccessFile f = new RandomAccessFile(inbox, "rw")) {
                    f.seek(n * 4096L);
                    f.write(java.util.Arrays.copyOf(data, 4096));
                    f.getFD().sync();
                }
                sequence++;
                main.post(() -> {
                    if (guest == p) log(shutdown ? "已发送 poweroff" : "命令已发送");
                });
            } catch (IOException e) {
                main.post(() -> {
                    if (guest != p) return;
                    if (shutdown) { stopping = false; status = "关机请求失败"; }
                    log("控制台写入失败");
                });
            }
        });
        return true;
    }

    private static void startWatchdogHeartbeat() {
        stopWatchdogHeartbeat();
        watchdog.reset();
        final long sid = activeSessionId;
        Runnable task = new Runnable() {
            @Override public void run() {
                if (heartbeatTask != this || !running || !ready || stopping || activeSessionId != sid) return;
                final String tok = sessionToken;
                if (tok != null && !tok.isEmpty()) {
                    new Thread(() -> {
                        PtyClient.ExecResult er = PtyClient.exec(tok,
                                "echo U39_HB; docker ps -q 2>/dev/null | wc -l", 6000, null);
                        boolean ok = er.exitCode == 0 && er.output != null && er.output.contains("U39_HB");
                        if (ok) {
                            watchdog.recordSuccess(System.currentTimeMillis());
                            int cnt = -1;
                            for (String ln : er.output.split("\n")) {
                                String t = ln.trim();
                                if (t.matches("[0-9]+")) { try { cnt = Integer.parseInt(t); } catch (NumberFormatException ignored) {} }
                            }
                            final int finalCnt = cnt;
                            checkThermalAndMemoryPressure();
                            main.post(() -> {
                                if (!running || stopping || activeSessionId != sid) return;
                                if (finalCnt >= 0) activeContainerCount = finalCnt;
                                updateNotification("运行中 · " + sessionCpus + " 核 / " + sessionMemMb + " MiB · 已就绪");
                            });
                        } else {
                            RecoveryManager.DesiredState ds = userRequestedStop
                                    ? RecoveryManager.DesiredState.USER_STOPPED : RecoveryManager.DesiredState.WANT_RUNNING;
                            if (watchdog.recordMiss(stopping, ds)) {
                                final String alertMsg = "PTY 控制通道连续 " + UnattendedWatchdog.MAX_CONSECUTIVE_MISSES
                                        + " 次未响应，请在应用内检查虚拟机状态或安全重启。";
                                dispatchWebhookAlert("heartbeat_miss", "U39 Linux 心跳超时告警", alertMsg, "CRITICAL");
                                main.post(() -> {
                                    log("看门狗告警：PTY 控制通道连续 " + UnattendedWatchdog.MAX_CONSECUTIVE_MISSES + " 次心跳超时");
                                    GuestService svc = activeService;
                                    if (svc != null) {
                                        svc.notifyRecoveryAlert("U39 Linux 心跳超时告警", alertMsg);
                                    }
                                });
                            }
                        }
                    }, "u39-hb").start();
                }
                if (heartbeatTask == this && running && !stopping && activeSessionId == sid) {
                    main.postDelayed(this, UnattendedWatchdog.HEARTBEAT_INTERVAL_MS);
                }
            }
        };
        heartbeatTask = task;
        main.postDelayed(task, UnattendedWatchdog.HEARTBEAT_INTERVAL_MS);
    }

    private static final WebhookNotifier.RateLimiter webhookLimiter =
            new WebhookNotifier.RateLimiter(WebhookNotifier.DEFAULT_COOLDOWN_MS);

    private static void checkThermalAndMemoryPressure() {
        GuestService svc = activeService;
        if (svc == null || stopping) return;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) svc.getSystemService(ACTIVITY_SERVICE);
            long hostAvailMb = 1024L;
            long hostTotalMb = 0L;
            if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                hostAvailMb = mi.availMem / (1024L * 1024L);
                hostTotalMb = mi.totalMem / (1024L * 1024L);
            }
            double tempC = 30.0;
            android.content.Intent bat = svc.registerReceiver(null,
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int rawT = bat.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 300);
                tempC = rawT / 10.0;
            }
            DeviceProfile profile = hostTotalMb > 0 ? DeviceProfile.genericArm64(hostTotalMb) : DeviceProfile.defaultU39();
            UnattendedWatchdog.PressureReport pr = UnattendedWatchdog.evaluateMemoryPressure(hostAvailMb, 0, tempC, profile);
            if (pr.level == UnattendedWatchdog.PressureLevel.CRITICAL) {
                String msg = pr.summary + " · " + pr.recommendation;
                dispatchWebhookAlert("pressure_critical", "U39 Linux 温控/内存高危告警", msg, "CRITICAL");
                main.post(() -> {
                    GuestService cur = activeService;
                    if (cur != null && running && !stopping) {
                        cur.notifyRecoveryAlert("U39 Linux 温控/内存高危告警", msg);
                    }
                });
            }
        } catch (Throwable ignored) { }
    }

    private static void dispatchWebhookAlert(String key, String title, String body, String severity) {
        GuestService svc = activeService;
        if (svc == null) return;
        android.content.SharedPreferences sp = svc.getSharedPreferences("settings", MODE_PRIVATE);
        if (!sp.getBoolean("webhook_enabled", false)) return;
        String url = sp.getString("webhook_url", "").trim();
        if (!WebhookNotifier.isValidWebhookUrl(url)) return;
        if (!webhookLimiter.tryAcquire(key, System.currentTimeMillis())) return;
        new Thread(() -> {
            WebhookNotifier.SendResult r = WebhookNotifier.send(url, title, body, severity, 8000);
            main.post(() -> log("Webhook 告警(" + key + "): " + r.summary));
        }, "u39-webhook").start();
    }

    private static void stopWatchdogHeartbeat() {
        Runnable t = heartbeatTask;
        heartbeatTask = null;
        if (t != null) main.removeCallbacks(t);
        watchdog.reset();
        webhookLimiter.reset();
    }


    @Override public void onDestroy() {
        stopWatchdogHeartbeat();
        if (running && !stopping) send("poweroff", true);
        releaseWakeLock();
        activeService = null;
        foreground = false;
        if (refresh != null) refresh.run();
        super.onDestroy();
    }
}
