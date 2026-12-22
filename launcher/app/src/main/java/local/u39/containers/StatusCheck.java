package local.u39.containers;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.ProxyInfo;
import android.net.Uri;
import android.os.Build;
import android.os.StatFs;
import java.io.*;
import java.net.*;
import java.util.Arrays;
import java.util.Locale;

// Only display non-sensitive observations. Never return proxy addresses to the UI.
final class StatusCheck {
    final String security, network, notifications, storage, port;

    StatusCheck(Context app, GuestFiles files) {
        security = selinux();
        network = "INTERNET " + permission(app, "INTERNET")
                + "\nACCESS_NETWORK_STATE " + permission(app, "ACCESS_NETWORK_STATE")
                + "\n系统代理 · " + proxy(app);
        notifications = "FOREGROUND_SERVICE " + permission(app, "FOREGROUND_SERVICE")
                + "\nPOST_NOTIFICATIONS " + declaration(app)
                + (Build.VERSION.SDK_INT < 33 ? "\n当前系统无需通知运行时授权" : "\n请在通知设置中检查允许状态")
                + "\n" + notificationState(app);
        long diskLen = files.diskSize();
        storage = files.disk().getAbsolutePath() + "\n数据盘 " + GuestFiles.formatDiskSize(diskLen) + " · " + diskFileState(files.disk())
                + "\n快照 · " + snapshotFileState(files.snapshotFile())
                + "\n撤销文件 · " + diskFileState(files.undo())
                + "\n可用空间 · " + space(files.home, diskLen);
        port = probe();
    }

    private static String permission(Context app, String name) {
        return app.checkSelfPermission("android.permission." + name) == PackageManager.PERMISSION_GRANTED
                ? "可用，无需授权" : "缺失，请检查安装包或系统策略";
    }

    private static String declaration(Context app) {
        try {
            String[] names = app.getPackageManager().getPackageInfo(app.getPackageName(),
                    PackageManager.GET_PERMISSIONS).requestedPermissions;
            return names != null && Arrays.asList(names).contains("android.permission.POST_NOTIFICATIONS")
                    ? "已声明" : "未声明";
        } catch (PackageManager.NameNotFoundException | RuntimeException e) { return "未知"; }
    }

    private static String notificationState(Context app) {
        try {
            NotificationManager manager = app.getSystemService(NotificationManager.class);
            NotificationChannel channel = manager.getNotificationChannel(GuestService.CHANNEL);
            return "应用通知 · " + (manager.areNotificationsEnabled() ? "开启" : "关闭，请打开通知设置")
                    + "\n容器运行渠道 · " + (channel == null ? "未创建" :
                    channel.getImportance() == NotificationManager.IMPORTANCE_NONE ? "关闭，请打开通知设置" : "开启");
        } catch (RuntimeException e) { return "通知状态未知，请打开通知设置"; }
    }

    private static String proxy(Context app) {
        try {
            ProxyInfo info = app.getSystemService(ConnectivityManager.class).getDefaultProxy();
            if (info == null) return "无";
            if (!Uri.EMPTY.equals(info.getPacFileUrl())) return "PAC，未支持";
            return GuestProtocol.proxy(info.getHost(), info.getPort()) == null ? "配置不支持" : "手动 HTTP";
        } catch (RuntimeException e) { return "未知"; }
    }

    private static String selinux() {
        try (FileInputStream in = new FileInputStream("/sys/fs/selinux/enforce")) {
            int value = in.read();
            if (value == '1') return "Enforcing";
            if (value == '0') return "Permissive";
        } catch (IOException | SecurityException ignored) { }
        return "Unknown（系统状态不可读）";
    }

    private static String diskFileState(File file) {
        if (!file.exists()) return "不存在";
        return file.isFile() && GuestFiles.isValidDiskSize(file.length())
                ? "存在，" + GuestFiles.formatDiskSize(file.length()) + "（大小符合）"
                : "类型或大小异常";
    }

    private static String snapshotFileState(File file) {
        if (!file.exists()) return "不存在";
        long payload = file.length() - 32;
        return file.isFile() && GuestFiles.isValidDiskSize(payload)
                ? "存在，" + GuestFiles.formatDiskSize(payload) + "（含校验尾）"
                : "类型或大小异常";
    }

    private static String space(File home, long diskBytes) {
        try {
            long bytes = new StatFs(home.getPath()).getAvailableBytes();
            return String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
                    + (bytes < diskBytes + (8L << 20) ? "（快照操作空间不足）" : "");
        } catch (RuntimeException e) { return "未知"; }
    }

    private static String probe() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 39488), 400);
            return "可连接，未验证 HTTP";
        } catch (IOException | RuntimeException e) { return "当前无法连接"; }
    }
}
