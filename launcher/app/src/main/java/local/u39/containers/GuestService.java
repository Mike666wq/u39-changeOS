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
    static boolean busy, starting, running, stopping, ready;
    static boolean idle() { return !busy && !starting && !running; }
    static boolean canSend() { return running && ready && !stopping; }
    static String status = "已停机";
    static Runnable refresh;
    private static volatile java.lang.Process guest;
    private static volatile String sessionProxy;
    static volatile String sessionToken;
    static volatile boolean ptyReady;
    static final HealthState health = new HealthState();
    static volatile long activeSessionId = 0;
    static final String CHANNEL = "guest";

    static boolean foreground, sessionOnline, sessionHasProxy;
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
        if (events.size() == 60) events.removeFirst();
        events.addLast(android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis()) + "  " + text);
        if (refresh != null) refresh.run();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? null : intent.getAction();
        if ("local.u39.containers.STOP".equals(action)) {
            if (running) send("poweroff", true);
            else stopSelf(id);
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;
        if (intent == null || action != null || busy) {
            stopSelf(id);
            return START_NOT_STICKY;
        }
        starting = false;
        try {
            enterForeground();
            foreground = true;
        } catch (RuntimeException e) {
            status = "前台服务启动失败";
            log("请检查应用详情、通知设置和安装包");
            stopSelf(id);
            return START_NOT_STICKY;
        }
        running = busy = true;
        stopping = ready = false;
        status = "启动中";
        log("检查运行文件");
        io.execute(this::launch);
        return START_NOT_STICKY;
    }

    private void enterForeground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "容器运行", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        startForeground(39, new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("U39 容器")
            .setContentText("点按查看状态或关机").setOngoing(true).setContentIntent(open).build());
    }

    private void launch() {
        String error = "运行库缺失或不可执行，请检查完整包";
        try {
            File libs = new File(getApplicationInfo().nativeLibraryDir);
            GuestFiles files = new GuestFiles(getFilesDir(), libs);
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
            int memMb = GuestFiles.sanitizeMemMb(sp.getInt("vm_mem_mb", 512));
            int cpus = GuestFiles.sanitizeCpus(sp.getInt("vm_cpus", 2));
            boolean autoCompose = sp.getBoolean("auto_compose", false);
            error = "读取系统代理失败，请检查网络权限";
            sessionProxy = online ? proxyForGuest() : null;
            String mirror = online ? sp.getString("registry_mirror", "").trim() : "";
            sessionMirror = mirror.matches("https?://[A-Za-z0-9.:-]+/?") ? mirror : null;
            sessionToken = generateToken();
            ptyReady = false;
            activeSessionId = health.beginSession(cpus, memMb, System.currentTimeMillis());
            error = "磁盘准备失败，请检查磁盘大小和可用空间";
            ProcessBuilder builder = files.prepare(online, sessionProxy, sessionToken, sessionMirror, memMb, cpus, autoCompose);
            String hostFwds = new PortForwardStore(files.home).prepareRouterEnvAndSnapshot();
            builder.environment().put("U39_HOSTFWDS", hostFwds);
            error = "路由启动失败，已有磁盘不会重新格式化";
            java.lang.Process p = builder.start();
            inbox = new File(files.home, "inbox");
            sequence = 1;
            boolean hasProxy = sessionProxy != null;
            main.post(() -> {
                sessionOnline = online;
                sessionHasProxy = hasProxy;
                guest = p;
                log("Linux 虚拟机已启动 (" + cpus + "核 / " + memMb + "MiB)，等待就绪");
            });
            new Thread(() -> monitor(p), "guest-console").start();
        } catch (Exception e) {
            finishSession(error, true);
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
            if (!stopping) status = "已就绪";
            log("U39:READY");
        });
        else if (line.startsWith("U39:EXIT=") && line.matches("U39:EXIT=[0-9]{1,3}")) {
            int code = Integer.parseInt(line.substring(9));
            main.post(() -> log("命令返回码 " + code));
        }
        else if (line.equals("U39:STOPPING")) main.post(() -> {
            stopping = true;
            status = "客体关机中";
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
                finishSession("路由已退出，返回码 " + code, code != 0);
                return;
            } catch (InterruptedException ignored) { /* Keep tracking the live guest. */ }
        }
    }

    private void finishSession(String result, boolean failed) {
        long sid = activeSessionId;
        sessionProxy = null;
        sessionToken = null;
        ptyReady = false;
        PortForwardStore.clearActiveSnapshot();
        health.onSessionFinished(sid, failed, result, System.currentTimeMillis());
        try { new GuestFiles(getFilesDir(), null).clearProxy(); }
        catch (IOException e) { main.post(() -> log("代理文件清理失败")); }
        main.post(() -> {
            guest = null;
            running = busy = ready = stopping = false;
            sessionOnline = sessionHasProxy = foreground = false;
            stopForeground(true);
            status = failed ? "已停机 · 启动或运行失败" : (health.hadCleanUnmount() ? "已停机" : "已停机 · 磁盘待检查");
            log(result);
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
            stopping = true;
            status = "等待关机";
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

    @Override public void onDestroy() {
        if (running && !stopping) send("poweroff", true);
        foreground = false;
        if (refresh != null) refresh.run();
        super.onDestroy();
    }
}
