package local.u39.containers;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.concurrent.ExecutorService;

/**
 * 1.5 Settings Panel: Background Keep-Alive (WakeLock / Battery Optimization),
 * Bounded Auto-Recovery, Optional Boot Autostart, and Disk Health Check / Offline Repair.
 */
final class RecoveryUi {
    private final Activity activity;
    private final ThemePalette p;
    private final GuestFiles files;
    private final ExecutorService bg;
    private final Handler ui;
    private final Runnable onChanged;

    private TextView summaryView;
    private TextView modeDescView;
    private final Button[] modeBtns = new Button[4];
    private Switch wakeSwitch;
    private Switch recoverSwitch;
    private Switch pauseRecoverSwitch;
    private Switch bootSwitch;
    private Switch unlockSwitch;
    private Switch lowBatSwitch;
    private Switch waitNetSwitch;
    private Button checkBtn;
    private boolean binding;

    RecoveryUi(Activity activity, ThemePalette p, GuestFiles files,
               ExecutorService bg, Handler ui, Runnable onChanged) {
        this.activity = activity;
        this.p = p;
        this.files = files;
        this.bg = bg;
        this.ui = ui;
        this.onChanged = onChanged;
    }

    View buildSection() {
        LinearLayout card = UiKit.panel(activity, p);
        LinearLayout head = new LinearLayout(activity);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(UiKit.text(activity, "无人值守服务器模式、保活与故障恢复", 15, p.FG, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(UiKit.badge(activity, "v5.8 后台运行", p.ACCENT, UiKit.withAlpha(p.ACCENT, 28)));
        card.addView(head);
        TextView hint = UiKit.text(activity,
                "• 默认保持手动模式，绝不静默修改现有启停习惯；仅在运行期间按需持有 Partial WakeLock\n"
                + "• 异常自动恢复采用指数退避（15s→30s→60s，10 分钟最多 2 次），支持随时暂停恢复",
                11, p.MUTED, false);
        card.addView(hint, UiKit.gapTop(activity, 4));

        SharedPreferences sp = activity.getSharedPreferences("settings", Context.MODE_PRIVATE);

        LinearLayout modeRow = new LinearLayout(activity);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER_VERTICAL);
        ServerPolicy.ServerMode[] modes = ServerPolicy.ServerMode.values();
        for (int i = 0; i < modes.length; i++) {
            final ServerPolicy.ServerMode m = modes[i];
            Button mb = UiKit.button(activity, p, m.label, UiKit.BtnStyle.SECONDARY, true);
            mb.setOnClickListener(v -> applyServerMode(sp, m));
            modeBtns[i] = mb;
            modeRow.addView(mb, UiKit.gapEnd(activity, 6));
        }
        card.addView(modeRow, UiKit.gapTop(activity, 8));

        modeDescView = UiKit.text(activity, "", 11, p.INFO, false);
        card.addView(modeDescView, UiKit.gapTop(activity, 4));

        summaryView = UiKit.text(activity, "", 12, p.MUTED, false);
        card.addView(summaryView, UiKit.gapTop(activity, 8));

        LinearLayout r1 = new LinearLayout(activity);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        wakeSwitch = new Switch(activity);
        wakeSwitch.setText("息屏后台保活（Partial WakeLock）");
        wakeSwitch.setTextColor(p.FG);
        wakeSwitch.setTextSize(13);
        wakeSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            sp.edit().putBoolean("keep_alive_wakelock", checked).putString("server_mode", ServerPolicy.ServerMode.CUSTOM.id).apply();
            GuestService.syncWakeLock(activity, checked);
            refresh();
            if (onChanged != null) onChanged.run();
        });
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        r1.addView(wakeSwitch, swLp);
        Button batBtn = UiKit.button(activity, p, "电池优化设置", UiKit.BtnStyle.SECONDARY, true);
        batBtn.setOnClickListener(v -> openBatteryOptimizationSettings());
        r1.addView(batBtn);
        card.addView(r1, UiKit.gapTop(activity, 10));

        recoverSwitch = new Switch(activity);
        recoverSwitch.setText("异常退出自动恢复（指数退避，10 分钟内最多 2 次）");
        recoverSwitch.setTextColor(p.FG);
        recoverSwitch.setTextSize(13);
        recoverSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            sp.edit().putBoolean("auto_recover", checked).putString("server_mode", ServerPolicy.ServerMode.CUSTOM.id).apply();
            refresh();
            if (onChanged != null) onChanged.run();
        });
        card.addView(recoverSwitch, UiKit.gapTop(activity, 8));

        pauseRecoverSwitch = new Switch(activity);
        pauseRecoverSwitch.setText("暂停自动恢复（排查故障或维护期间临时禁止自动拉起）");
        pauseRecoverSwitch.setTextColor(p.FG);
        pauseRecoverSwitch.setTextSize(13);
        pauseRecoverSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            sp.edit().putBoolean("auto_recover_paused", checked).apply();
            refresh();
            if (onChanged != null) onChanged.run();
        });
        card.addView(pauseRecoverSwitch, UiKit.gapTop(activity, 6));

        bootSwitch = new Switch(activity);
        bootSwitch.setText("Android 开机自动启动 Linux（先检查数据盘，异常则阻止）");
        bootSwitch.setTextColor(p.FG);
        bootSwitch.setTextSize(13);
        bootSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            if (checked) {
                binding = true;
                bootSwitch.setChecked(false);
                binding = false;
                new AlertDialog.Builder(activity)
                        .setTitle("开启 Android 开机自动启动")
                        .setMessage("开启后，平板开机完成时会自动检查数据盘状态；仅当数据盘完好且无残留/脏卸载标记时才启动 Linux 前台服务。\n\n若检测到异常，将阻止自启并发送通知提醒，不会覆盖原有数据盘。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("确认开启", (d, w) -> {
                            sp.edit().putBoolean("boot_autostart", true).apply();
                            refresh();
                            if (onChanged != null) onChanged.run();
                        })
                        .show();
            } else {
                sp.edit().putBoolean("boot_autostart", false).apply();
                refresh();
                if (onChanged != null) onChanged.run();
            }
        });
        card.addView(bootSwitch, UiKit.gapTop(activity, 8));

        unlockSwitch = new Switch(activity);
        unlockSwitch.setText("首次解锁后恢复运行（依赖系统 BOOT_COMPLETED 派发，遵循门控保护）");
        unlockSwitch.setTextColor(p.FG);
        unlockSwitch.setTextSize(13);
        unlockSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            sp.edit().putBoolean("boot_unlock_resume", checked).putString("server_mode", ServerPolicy.ServerMode.CUSTOM.id).apply();
            refresh();
            if (onChanged != null) onChanged.run();
        });
        card.addView(unlockSwitch, UiKit.gapTop(activity, 6));

        lowBatSwitch = new Switch(activity);
        lowBatSwitch.setText("低电量保护（未充电且电量低于 20% 时阻止自动启动）");
        lowBatSwitch.setTextColor(p.FG);
        lowBatSwitch.setTextSize(13);
        lowBatSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            sp.edit().putBoolean("boot_low_battery_guard", checked).apply();
            refresh();
            if (onChanged != null) onChanged.run();
        });
        card.addView(lowBatSwitch, UiKit.gapTop(activity, 6));

        waitNetSwitch = new Switch(activity);
        waitNetSwitch.setText("等待网络可用后再自启（无网络时暂缓启动）");
        waitNetSwitch.setTextColor(p.FG);
        waitNetSwitch.setTextSize(13);
        waitNetSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            sp.edit().putBoolean("boot_wait_network", checked).apply();
            refresh();
            if (onChanged != null) onChanged.run();
        });
        card.addView(waitNetSwitch, UiKit.gapTop(activity, 6));

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        checkBtn = UiKit.button(activity, p, "检查数据盘状态", UiKit.BtnStyle.ACCENT_OUTLINE, true);
        checkBtn.setOnClickListener(v -> runDiskCheckDialog());
        actions.addView(checkBtn, UiKit.gapEnd(activity, 8));
        Button auditBtn = UiKit.button(activity, p, "Ext4 与可靠性体检", UiKit.BtnStyle.SECONDARY, true);
        auditBtn.setOnClickListener(v -> runStorageAuditDialog());
        actions.addView(auditBtn);
        card.addView(actions, UiKit.gapTop(activity, 10));

        refresh();
        return card;
    }

    private void applyServerMode(SharedPreferences sp, ServerPolicy.ServerMode mode) {
        if (mode == ServerPolicy.ServerMode.CUSTOM) {
            sp.edit().putString("server_mode", mode.id).apply();
            refresh();
            if (onChanged != null) onChanged.run();
            return;
        }
        Runnable commit = () -> {
            ServerPolicy.StartupPolicy preset = ServerPolicy.StartupPolicy.presetForMode(mode);
            sp.edit()
                    .putString("server_mode", mode.id)
                    .putBoolean("keep_alive_wakelock", preset.wakeLockEnabled)
                    .putBoolean("auto_recover", preset.autoRecoverEnabled)
                    .putBoolean("auto_recover_paused", false)
                    .putBoolean("boot_autostart", preset.bootAutoStart)
                    .putBoolean("boot_unlock_resume", preset.unlockResume)
                    .putBoolean("boot_low_battery_guard", preset.minBatteryPct > 0)
                    .putBoolean("boot_wait_network", preset.waitForNetwork)
                    .putInt("monitor_poll_sec", preset.pollIntervalSec)
                    .apply();
            GuestService.syncWakeLock(activity, preset.wakeLockEnabled);
            refresh();
            if (onChanged != null) onChanged.run();
            Toast.makeText(activity, "已切换为 " + mode.label, Toast.LENGTH_SHORT).show();
        };
        if (mode == ServerPolicy.ServerMode.ALWAYS_ON && !sp.getBoolean("boot_autostart", false)) {
            new AlertDialog.Builder(activity)
                    .setTitle("切换为常驻模式")
                    .setMessage("常驻模式将开启 Partial WakeLock、异常指数退避恢复及开机/解锁自动恢复（仍受低电量与数据盘健康门控保护）。是否确认？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确认切换", (d, w) -> commit.run())
                    .show();
        } else {
            commit.run();
        }
    }

    void refresh() {
        if (summaryView == null) return;
        SharedPreferences sp = activity.getSharedPreferences("settings", Context.MODE_PRIVATE);
        ServerPolicy.ServerMode curMode = ServerPolicy.ServerMode.fromId(sp.getString("server_mode", "manual"));
        ServerPolicy.ServerMode[] modes = ServerPolicy.ServerMode.values();
        for (int i = 0; i < modes.length; i++) {
            if (modeBtns[i] != null) {
                boolean sel = modes[i] == curMode;
                modeBtns[i].setTextColor(sel ? p.ACCENT : p.FG);
                modeBtns[i].setBackground(UiKit.roundBg(
                        sel ? UiKit.withAlpha(p.ACCENT, 26) : UiKit.withAlpha(p.EDGE, 120),
                        UiKit.dp(activity, 8),
                        sel ? p.ACCENT : p.EDGE, UiKit.dp(activity, 1)));
            }
        }
        if (modeDescView != null) modeDescView.setText("当前模式：" + curMode.label + " — " + curMode.summary);

        binding = true;
        if (wakeSwitch != null) wakeSwitch.setChecked(sp.getBoolean("keep_alive_wakelock", false));
        if (recoverSwitch != null) recoverSwitch.setChecked(sp.getBoolean("auto_recover", false));
        if (pauseRecoverSwitch != null) pauseRecoverSwitch.setChecked(sp.getBoolean("auto_recover_paused", false));
        if (bootSwitch != null) bootSwitch.setChecked(sp.getBoolean("boot_autostart", false));
        if (unlockSwitch != null) unlockSwitch.setChecked(sp.getBoolean("boot_unlock_resume", false));
        if (lowBatSwitch != null) lowBatSwitch.setChecked(sp.getBoolean("boot_low_battery_guard", true));
        if (waitNetSwitch != null) waitNetSwitch.setChecked(sp.getBoolean("boot_wait_network", false));
        binding = false;

        RecoveryManager rm = new RecoveryManager(files.home, files.instanceDir);
        rm.reconcileStaleRunning(GuestService.running, System.currentTimeMillis());
        RecoveryManager.State st = rm.loadState();

        boolean ignoringBat = false;
        try {
            PowerManager pm = activity.getSystemService(PowerManager.class);
            if (pm != null && Build.VERSION.SDK_INT >= 23) {
                ignoringBat = pm.isIgnoringBatteryOptimizations(activity.getPackageName());
            }
        } catch (RuntimeException ignored) { }

        StringBuilder sb = new StringBuilder();
        sb.append("上次退出：").append(RecoveryManager.reasonLabel(st.lastReason));
        if (st.lastExitCode != 0) sb.append(" (code=").append(st.lastExitCode).append(")");
        sb.append(" · 卸载状态：").append(st.cleanUnmount ? "已洁净卸载" : "待检查");
        if (st.lastEvent != null && !st.lastEvent.isEmpty()) {
            sb.append("\n最后事件：").append(st.lastEvent);
        }
        sb.append("\n电池优化：").append(ignoringBat ? "已加入白名单" : "受系统电池优化限制")
          .append(" · 唤醒锁：").append(GuestService.isWakeLockHeld() ? "持有中" : "未持有")
          .append(" · 自动恢复：").append(sp.getBoolean("auto_recover_paused", false) ? "已暂停" : (st.retryCount + "/" + RecoveryManager.MAX_AUTO_RETRIES));
        summaryView.setText(sb.toString());
    }

    private void openBatteryOptimizationSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            activity.startActivity(i);
        } catch (ActivityNotFoundException e) {
            try {
                Intent app = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(app);
            } catch (RuntimeException ex) {
                Toast.makeText(activity, "无法打开系统电池设置", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void runDiskCheckDialog() {
        boolean running = GuestService.running || GuestService.starting || GuestService.busy;
        AlertDialog prog = new AlertDialog.Builder(activity)
                .setTitle("正在检查数据盘状态")
                .setMessage(running ? "Linux 运行中，正在检查文件结构与卸载状态…"
                        : "Linux 已停机，正在执行离线只读 ext4 检查 (e2fsck -f -n)…")
                .setCancelable(false)
                .show();
        bg.execute(() -> {
            RecoveryManager rm = new RecoveryManager(files.home, files.instanceDir);
            rm.reconcileStaleRunning(GuestService.running, System.currentTimeMillis());
            RecoveryManager.DiskReport rep = rm.inspectDisk(files.libs, running, !running);
            ui.post(() -> {
                if (prog.isShowing()) prog.dismiss();
                refresh();
                AlertDialog.Builder b = new AlertDialog.Builder(activity)
                        .setTitle(rep.safeForAutoStart ? "数据盘检查通过" : "数据盘状态告警")
                        .setMessage(rep.summary)
                        .setPositiveButton("确定", null);
                if (!running && rep.diskExists && rep.diskSizeValid && (rep.uncleanShutdown || (rep.fsckAttempted && !rep.fsckClean))) {
                    b.setNeutralButton("离线修复 (e2fsck -f -p)", (d, w) -> confirmOfflineRepair());
                }
                b.show();
            });
        });
    }

    private void runStorageAuditDialog() {
        boolean running = GuestService.running || GuestService.starting || GuestService.busy;
        bg.execute(() -> {
            RecoveryManager.StorageAudit audit = RecoveryManager.auditInstanceStorage(files.instanceDir);
            ui.post(() -> {
                AlertDialog.Builder b = new AlertDialog.Builder(activity)
                        .setTitle("磁盘健康与数据可靠性体检（v3.6）")
                        .setMessage(audit.formatReport())
                        .setPositiveButton("确定", null);
                if (!running && !audit.orphanFiles.isEmpty()) {
                    b.setNeutralButton("安全清理残留", (d, w) -> {
                        int removed = RecoveryManager.cleanupSafeOrphans(files.instanceDir, GuestService.running);
                        Toast.makeText(activity, "已清理 " + removed + " 个临时残留文件（未触碰原盘与撤销副本）", Toast.LENGTH_SHORT).show();
                        refresh();
                    });
                }
                b.show();
            });
        });
    }

    private void confirmOfflineRepair() {
        new AlertDialog.Builder(activity)
                .setTitle("确认执行离线 ext4 修复")
                .setMessage("将对停机态的 data.img 执行 e2fsck -f -p 并随后执行只读复核 (e2fsck -f -n)。建议先确认已有快照或完整环境备份。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始修复", (d, w) -> {
                    AlertDialog prog = new AlertDialog.Builder(activity)
                            .setTitle("正在离线修复数据盘")
                            .setMessage("正在执行 e2fsck -f -p 与只读复核…")
                            .setCancelable(false)
                            .show();
                    bg.execute(() -> {
                        try {
                            String res = new RecoveryManager(files.home, files.instanceDir)
                                    .repairDiskOffline(files.libs, DiskExpander.SYSTEM_RUNNER, null);
                            ui.post(() -> {
                                if (prog.isShowing()) prog.dismiss();
                                refresh();
                                if (onChanged != null) onChanged.run();
                                new AlertDialog.Builder(activity)
                                        .setTitle("离线修复完成")
                                        .setMessage(res)
                                        .setPositiveButton("确定", null)
                                        .show();
                            });
                        } catch (Exception e) {
                            ui.post(() -> {
                                if (prog.isShowing()) prog.dismiss();
                                new AlertDialog.Builder(activity)
                                        .setTitle("离线修复失败")
                                        .setMessage(String.valueOf(e.getMessage()))
                                        .setPositiveButton("确定", null)
                                        .show();
                            });
                        }
                    });
                })
                .show();
    }
}
