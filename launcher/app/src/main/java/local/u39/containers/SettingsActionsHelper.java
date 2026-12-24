package local.u39.containers;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/** Extracted Settings network/snapshot/diagnostics/webhook UI actions (v7.0-M3). */
final class SettingsActionsHelper {

    interface ToastSink {
        void toast(String msg);
    }

    private SettingsActionsHelper() {}

    static void testProxyConnectivity(ExecutorService bg, Handler ui, String host, String portStr, ToastSink sink) {
        int port;
        try { port = Integer.parseInt(portStr); }
        catch (NumberFormatException e) { sink.toast("端口无效"); return; }
        if (host.isEmpty() || port <= 0 || port > 65535) { sink.toast("请先填写有效的代理主机和端口"); return; }
        sink.toast("正在测试 " + host + ":" + port + " …");
        bg.execute(() -> {
            long t0 = System.currentTimeMillis();
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 3000);
                long dt = System.currentTimeMillis() - t0;
                ui.post(() -> sink.toast("代理连通 (" + dt + " ms)"));
            } catch (IOException e) {
                ui.post(() -> sink.toast("代理不可达: " + e.getMessage()));
            }
        });
    }

    static void testMirrorConnectivity(ExecutorService bg, Handler ui, String raw, ToastSink sink) {
        if (!raw.matches("https?://[A-Za-z0-9.:-]+/?")) { sink.toast("请填写有效的镜像加速源 URL"); return; }
        String base = raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
        sink.toast("正在测试加速源…");
        bg.execute(() -> {
            long t0 = System.currentTimeMillis();
            try {
                HttpURLConnection c = (HttpURLConnection) new java.net.URL(base + "/v2/").openConnection();
                c.setRequestMethod("HEAD");
                c.setConnectTimeout(4000);
                c.setReadTimeout(4000);
                int code = c.getResponseCode();
                c.disconnect();
                long dt = System.currentTimeMillis() - t0;
                ui.post(() -> sink.toast("加速源响应 HTTP " + code + " (" + dt + " ms)"));
            } catch (IOException e) {
                ui.post(() -> sink.toast("加速源不可达: " + e.getMessage()));
            }
        });
    }

    static void runSnapshot(GuestFiles files, ExecutorService bg, Handler ui, boolean restore, ToastSink sink, Runnable onDone) {
        if (!GuestService.idle()) { sink.toast("请先停止引擎后再操作快照"); return; }
        sink.toast(restore ? "正在恢复 2 GiB 快照…" : "正在创建 2 GiB 快照…");
        bg.execute(() -> {
            try {
                if (restore) files.restoreSnapshot(); else files.snapshot();
                ui.post(() -> { sink.toast(restore ? "快照恢复完成" : "快照创建完成"); if (onDone != null) onDone.run(); });
            } catch (IOException e) {
                ui.post(() -> sink.toast("快照操作失败: " + e.getMessage()));
            }
        });
    }

    static void refreshDiagnostics(Activity activity, GuestFiles files, ExecutorService bg, Handler ui, SettingsHubUi settingsHubUi) {
        bg.execute(() -> {
            StatusCheck sc = new StatusCheck(activity, files);
            ui.post(() -> {
                if (settingsHubUi != null) {
                    settingsHubUi.setDiagText("SELinux: " + sc.security + "\n端口 39488: " + sc.port + "\n" + sc.storage);
                }
            });
        });
    }

    static LinearLayout buildWebhookAlertPanel(Activity activity, ThemePalette p, SharedPreferences prefs,
                                               ExecutorService bg, Handler ui, String appVer, ToastSink sink) {
        LinearLayout card = UiKit.panel(activity, p);
        card.addView(UiKit.text(activity, "无人值守远程告警 Webhook（v6.4）", 15, p.FG, true));
        card.addView(UiKit.text(activity, "支持飞书、钉钉、Bark 与通用 JSON Webhook。当看门狗检测到 PTY 心跳连续 3 次超时、电池高温（≥48°C）或宿主内存告急时自动推送（内置 15 分钟冷却防刷屏）。", 11, p.MUTED, false), UiKit.gapTop(activity, 4));
        TextView statusTv = UiKit.text(activity, "", 12, p.ACCENT, false);
        card.addView(statusTv, UiKit.gapTop(activity, 6));
        CheckBox enCheck = new CheckBox(activity);
        enCheck.setText("启用看门狗远程 Webhook 告警");
        enCheck.setTextColor(p.FG);
        enCheck.setChecked(prefs.getBoolean("webhook_enabled", false));
        card.addView(enCheck, UiKit.gapTop(activity, 4));
        EditText urlInput = UiKit.input(activity, p, "输入完整 Webhook 地址（留空保持当前配置）", false);
        card.addView(urlInput, UiKit.gapTop(activity, 4));
        Runnable refreshStatus = () -> {
            String saved = prefs.getString("webhook_url", "");
            boolean en = prefs.getBoolean("webhook_enabled", false);
            statusTv.setText("当前状态：" + (en ? "已启用" : "未启用") + " · " + WebhookNotifier.maskUrl(saved));
        };
        refreshStatus.run();
        enCheck.setOnCheckedChangeListener((b, c) -> {
            prefs.edit().putBoolean("webhook_enabled", c).apply();
            refreshStatus.run();
        });
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button saveBtn = UiKit.button(activity, p, "保存地址", UiKit.BtnStyle.PRIMARY, true);
        saveBtn.setOnClickListener(v -> {
            String u = urlInput.getText().toString().trim();
            if (!WebhookNotifier.isValidWebhookUrl(u)) {
                sink.toast("请输入有效的 Webhook 地址");
                return;
            }
            prefs.edit().putString("webhook_url", u).putBoolean("webhook_enabled", true).apply();
            enCheck.setChecked(true);
            urlInput.setText("");
            refreshStatus.run();
            sink.toast("Webhook 地址已保存（已脱敏存储展示）");
        });
        row.addView(saveBtn, UiKit.gapEnd(activity, 6));
        Button testBtn = UiKit.button(activity, p, "发送测试告警", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        testBtn.setOnClickListener(v -> {
            String u = urlInput.getText().toString().trim();
            if (u.isEmpty()) u = prefs.getString("webhook_url", "").trim();
            if (!WebhookNotifier.isValidWebhookUrl(u)) {
                sink.toast("请先输入并保存有效的 Webhook 地址");
                return;
            }
            final String targetUrl = u;
            sink.toast("正在发送测试 Webhook 告警…");
            bg.execute(() -> {
                WebhookNotifier.SendResult res = WebhookNotifier.send(targetUrl,
                        "U39 Linux 测试告警",
                        "来自优学派 U39 Linux 管理器 v" + appVer + " 的连通性测试消息。",
                        "INFO", 8000);
                ui.post(() -> sink.toast(res.summary));
            });
        });
        row.addView(testBtn, UiKit.gapEnd(activity, 6));
        Button clearBtn = UiKit.button(activity, p, "清除", UiKit.BtnStyle.SECONDARY, true);
        clearBtn.setOnClickListener(v -> {
            prefs.edit().remove("webhook_url").putBoolean("webhook_enabled", false).apply();
            enCheck.setChecked(false);
            urlInput.setText("");
            refreshStatus.run();
            sink.toast("已清除 Webhook 配置");
        });
        row.addView(clearBtn);
        card.addView(row, UiKit.gapTop(activity, 8));
        return card;
    }

    interface TextSink {
        void show(String title, String body);
    }

    static Map<String, String> collectBackupSettings(SharedPreferences prefs) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("vm_cpus", String.valueOf(prefs.getInt("vm_cpus", 2)));
        m.put("vm_mem_mb", String.valueOf(prefs.getInt("vm_mem_mb", 512)));
        m.put("auto_compose", String.valueOf(prefs.getBoolean("auto_compose", false)));
        m.put("online", String.valueOf(prefs.getBoolean("online", false)));
        m.put("proxy_mode", prefs.getString("proxy_mode", "auto"));
        m.put("proxy_host", prefs.getString("proxy_host", "127.0.0.1"));
        m.put("proxy_port", String.valueOf(prefs.getInt("proxy_port", 7890)));
        m.put("registry_mirror", prefs.getString("registry_mirror", ""));
        m.put("theme_mode", prefs.getString("theme", "light"));
        return m;
    }

    static void applyRestoredSettings(SharedPreferences prefs, Map<String, String> m) {
        if (m == null || m.isEmpty()) return;
        SharedPreferences.Editor ed = prefs.edit();
        try { if (m.containsKey("vm_cpus")) ed.putInt("vm_cpus", GuestFiles.sanitizeCpus(Integer.parseInt(m.get("vm_cpus")))); } catch (NumberFormatException ignored) {}
        try { if (m.containsKey("vm_mem_mb")) ed.putInt("vm_mem_mb", GuestFiles.sanitizeMemMb(Integer.parseInt(m.get("vm_mem_mb")))); } catch (NumberFormatException ignored) {}
        if (m.containsKey("auto_compose")) ed.putBoolean("auto_compose", Boolean.parseBoolean(m.get("auto_compose")));
        if (m.containsKey("online")) ed.putBoolean("online", Boolean.parseBoolean(m.get("online")));
        if (m.containsKey("proxy_mode")) ed.putString("proxy_mode", m.get("proxy_mode"));
        if (m.containsKey("proxy_host")) ed.putString("proxy_host", m.get("proxy_host"));
        try { if (m.containsKey("proxy_port")) ed.putInt("proxy_port", Integer.parseInt(m.get("proxy_port"))); } catch (NumberFormatException ignored) {}
        if (m.containsKey("registry_mirror")) ed.putString("registry_mirror", m.get("registry_mirror"));
        if (m.containsKey("theme_mode")) ed.putString("theme", m.get("theme_mode"));
        ed.apply();
    }

    static void showRedactedDiagnostics(Activity activity, SharedPreferences prefs, PortForwardStore portStore,
                                        ExecutorService bg, Handler ui, String appVerName, long appVerCode,
                                        boolean copyToClipboard, ToastSink toastSink, TextSink textSink) {
        bg.execute(() -> {
            String devSummary = android.os.Build.MODEL + " · Android " + android.os.Build.VERSION.RELEASE
                    + " (API " + android.os.Build.VERSION.SDK_INT + ") · " + android.os.Build.SUPPORTED_ABIS[0];
            String se = DiagnosticsReport.readSelinuxMode();
            StringBuilder evSb = new StringBuilder();
            synchronized (GuestService.events) {
                for (String ev : GuestService.events) evSb.append(ev).append('\n');
            }
            String report = DiagnosticsReport.build(
                    appVerName, appVerCode, devSummary, se,
                    prefs.getBoolean("online", false), prefs.getBoolean("auto_compose", false),
                    GuestFiles.sanitizeCpus(prefs.getInt("vm_cpus", 2)),
                    GuestFiles.sanitizeMemMb(prefs.getInt("vm_mem_mb", 512)),
                    activity.getFilesDir(), GuestService.health, portStore, evSb.toString());
            ui.post(() -> {
                if (copyToClipboard) {
                    ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("u39_diagnostics", report));
                    toastSink.toast("已复制脱敏诊断报告到剪贴板");
                } else {
                    textSink.show("脱敏诊断报告（v" + appVerName + "）", report);
                }
            });
        });
    }
}
