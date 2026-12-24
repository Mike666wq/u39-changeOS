package local.u39.containers;

/**
 * v6.7 Localhost-only Host <-> Guest file bridge catalog (WebDAV / FileBrowser).
 * Strictly binds to 127.0.0.1 loopback so Android file managers (MT Manager / Files)
 * can exchange files with /persist without exposing the tablet storage to the LAN.
 */
final class LocalBridgeCatalog {
    static final int DEFAULT_WEBDAV_PORT = 18085;
    static final int DEFAULT_FILEBROWSER_PORT = 18086;

    static String webDavComposeYaml(int guestPort, String mountDir) {
        int port = sanitizeLoopbackPort(guestPort, DEFAULT_WEBDAV_PORT);
        String dir = sanitizePersistDir(mountDir);
        return "# U39 Local WebDAV Bridge v6.7 (Loopback Only · linux/arm64)\n"
                + "# 仅绑定 127.0.0.1:" + port + "，请在平板端「网络中心」添加回环端口转发后供 MT 管理器 / 文件 App 挂载\n"
                + "services:\n"
                + "  webdav-bridge:\n"
                + "    image: bytemark/webdav:latest\n"
                + "    restart: unless-stopped\n"
                + "    mem_limit: 96m\n"
                + "    cpus: 0.5\n"
                + "    ports:\n"
                + "      - \"127.0.0.1:" + port + ":80\"\n"
                + "    environment:\n"
                + "      - AUTH_TYPE=Basic\n"
                + "      - USERNAME=${WEBDAV_USER:-u39}\n"
                + "      - PASSWORD=${WEBDAV_PASS:-change-me}\n"
                + "    volumes:\n"
                + "      - " + dir + ":/var/lib/dav/data\n";
    }

    static String fileBrowserBridgeComposeYaml(int guestPort, String mountDir) {
        int port = sanitizeLoopbackPort(guestPort, DEFAULT_FILEBROWSER_PORT);
        String dir = sanitizePersistDir(mountDir);
        return "# U39 Local FileBrowser Bridge v6.7 (Loopback Only · linux/arm64)\n"
                + "# 仅绑定 127.0.0.1:" + port + "，不暴露局域网\n"
                + "services:\n"
                + "  filebrowser-bridge:\n"
                + "    image: filebrowser/filebrowser:latest\n"
                + "    restart: unless-stopped\n"
                + "    mem_limit: 128m\n"
                + "    cpus: 0.5\n"
                + "    ports:\n"
                + "      - \"127.0.0.1:" + port + ":80\"\n"
                + "    volumes:\n"
                + "      - " + dir + ":/srv\n";
    }

    static String buildWebDavEnvTemplate(String user, String password) {
        String u = (user == null || user.trim().isEmpty()) ? "u39" : user.trim();
        String pw = (password == null || password.trim().isEmpty()) ? "change-me" : password.trim();
        return "# 本地 WebDAV 桥接凭据（chmod 600 同步到客体）\n"
                + "WEBDAV_USER=" + u + "\n"
                + "WEBDAV_PASS=" + pw + "\n";
    }

    static boolean isLoopbackOnlyYaml(String yaml) {
        if (yaml == null) return false;
        return yaml.contains("\"127.0.0.1:") && !yaml.contains("\"0.0.0.0:");
    }

    private static int sanitizeLoopbackPort(int port, int fallback) {
        if (port < 1024 || port > 65535 || port == 18089 || port == 39489) return fallback;
        return port;
    }

    private static String sanitizePersistDir(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "/persist";
        String s = raw.trim();
        if (!s.startsWith("/persist") || s.contains("..") || s.contains("'") || s.contains("\"")) {
            return "/persist";
        }
        return s;
    }
}
