package local.u39.containers;

import android.app.*;
import android.content.*;
import android.os.Build;
import java.io.File;

/**
 * 1.5 Optional Android BOOT_COMPLETED Receiver (disabled by default).
 * Always performs a disk health pre-check before starting GuestService;
 * never blindly boots or overwrites data.img on unclean/partial disk states.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        SharedPreferences sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        if (!sp.getBoolean("boot_autostart", false)) return;

        int defCpus = GuestFiles.sanitizeCpus(sp.getInt("vm_cpus", 2));
        int defMem = GuestFiles.sanitizeMemMb(sp.getInt("vm_mem_mb", 512));
        RecoveryManager rm = RecoveryManager.forActiveInstance(context.getFilesDir(), defCpus, defMem);
        long now = System.currentTimeMillis();
        rm.reconcileStaleRunning(false, now);
        File libs = new File(context.getApplicationInfo().nativeLibraryDir);
        RecoveryManager.DiskReport report = rm.inspectDisk(libs, false, false);
        if (!report.safeForAutoStart) {
            rm.recordBootBlocked(report.summary, now);
            notifyBootBlocked(context, report.summary);
            return;
        }
        Intent svc = new Intent(context, GuestService.class);
        svc.putExtra("trigger", "boot");
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc);
            else context.startService(svc);
        } catch (RuntimeException e) {
            rm.recordBootBlocked("开机启动前台服务受限: " + e.getMessage(), now);
        }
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
                    .setContentText("数据盘需检查，点按查看详情（未覆盖原盘）")
                    .setStyle(new Notification.BigTextStyle().bigText(detail))
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build());
        } catch (RuntimeException ignored) { }
    }
}
