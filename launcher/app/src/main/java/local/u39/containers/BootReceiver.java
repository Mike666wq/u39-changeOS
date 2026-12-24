package local.u39.containers;

import android.app.*;
import android.content.*;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.BatteryManager;
import android.os.Build;
import java.io.File;

/**
 * v5.8 Optional Android BOOT_COMPLETED / USER_UNLOCKED Receiver (disabled by default).
 * Enforces ServerPolicy.evaluateBootGate (user-stop respect, low-battery guard,
 * optional network check, and RecoveryManager disk health pre-check) before starting GuestService.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        boolean isUnlock = Intent.ACTION_USER_UNLOCKED.equals(action);
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !isUnlock) return;
        if (GuestService.running || GuestService.starting) return;

        final Context appCtx = context.getApplicationContext();
        final PendingResult pending = goAsync();
        Thread worker = new Thread(() -> {
            try {
                handleBootInBackground(appCtx, isUnlock);
            } finally {
                if (pending != null) pending.finish();
            }
        }, "u39-boot-gate");
        worker.setDaemon(true);
        worker.start();
    }

    private static void handleBootInBackground(Context context, boolean isUnlock) {
        if (GuestService.running || GuestService.starting) return;

        SharedPreferences sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        ServerPolicy.ServerMode mode = ServerPolicy.ServerMode.fromId(sp.getString("server_mode", "manual"));
        boolean bootAuto = sp.getBoolean("boot_autostart", false);
        boolean unlockResume = sp.getBoolean("boot_unlock_resume", false);
        boolean lowBatGuard = sp.getBoolean("boot_low_battery_guard", true);
        boolean waitNet = sp.getBoolean("boot_wait_network", false);
        boolean autoRecover = sp.getBoolean("auto_recover", false);
        boolean autoRecoverPaused = sp.getBoolean("auto_recover_paused", false);
        boolean keepAlive = sp.getBoolean("keep_alive_wakelock", false);
        int pollSec = sp.getInt("monitor_poll_sec", 5);
        ServerPolicy.StartupPolicy policy = new ServerPolicy.StartupPolicy(
                mode, bootAuto, unlockResume, 0, waitNet, lowBatGuard ? 20 : 0,
                autoRecover, autoRecoverPaused, keepAlive, pollSec);

        int defCpus = GuestFiles.sanitizeCpus(sp.getInt("vm_cpus", 2));
        int defMem = GuestFiles.sanitizeMemMb(sp.getInt("vm_mem_mb", 512));
        RecoveryManager rm = RecoveryManager.forActiveInstance(context.getFilesDir(), defCpus, defMem);
        long now = System.currentTimeMillis();
        rm.reconcileStaleRunning(false, now);
        RecoveryManager.State st = rm.loadState();
        File libs = new File(context.getApplicationInfo().nativeLibraryDir);
        RecoveryManager.DiskReport report = rm.inspectDisk(libs, false, false);

        int batPct = readBatteryPct(context);
        boolean charging = isCharging(context);
        boolean netOk = isNetworkConnected(context);

        long bootEpochMin = (System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()) / 60_000L;
        long lastHandledEpoch = sp.getLong("boot_handled_epoch_min", -1L);
        if (Math.abs(bootEpochMin - lastHandledEpoch) <= 2L) return;
        ServerPolicy.BootGateDecision gate = ServerPolicy.evaluateBootGate(
                policy, isUnlock, st.desiredState, st.lastReason, batPct, charging, netOk,
                report.safeForAutoStart, report.summary);
        if (!gate.allow) {
            if (bootAuto || unlockResume) {
                rm.recordBootBlocked(gate.reason, now);
                if (!report.safeForAutoStart) notifyBootBlocked(context, gate.reason);
            }
            return;
        }
        sp.edit().putLong("boot_handled_epoch_min", bootEpochMin).apply();
        Intent svc = new Intent(context, GuestService.class);
        svc.putExtra("trigger", isUnlock ? "unlock" : "boot");
        svc.putExtra("boot_delay_sec", gate.delaySec);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc);
            else context.startService(svc);
        } catch (RuntimeException e) {
            rm.recordBootBlocked("开机启动前台服务受限: " + e.getMessage(), now);
        }
    }

    private static int readBatteryPct(Context ctx) {
        try {
            BatteryManager bm = ctx.getSystemService(BatteryManager.class);
            if (bm != null) return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (RuntimeException ignored) { }
        return -1;
    }

    private static boolean isCharging(Context ctx) {
        try {
            Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (RuntimeException ignored) { }
        return false;
    }

    private static boolean isNetworkConnected(Context ctx) {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            NetworkInfo ni = cm == null ? null : cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (RuntimeException ignored) { }
        return true;
    }

    private static void notifyBootBlocked(Context context, String detail) {
        try {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm == null) return;
            nm.createNotificationChannel(new NotificationChannel(
                    GuestService.CHANNEL, "容器运行", NotificationManager.IMPORTANCE_LOW));
            PendingIntent open = PendingIntent.getActivity(
                    context, 1, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            nm.notify(40, new Notification.Builder(context, GuestService.CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle("U39 Linux 开机自启已阻止")
                    .setContentText("门控预检未通过，点按查看详情（未覆盖原盘）")
                    .setStyle(new Notification.BigTextStyle().bigText(detail))
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build());
        } catch (RuntimeException ignored) { }
    }
}
