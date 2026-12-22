package local.u39.containers;

import java.util.regex.Pattern;

final class GuestProtocol {
    private static final Pattern PREFIX = Pattern.compile("^(?:[ \\t\\r]|\033\\[[0-?]*[ -/]*[@-~]|\033[()][A-Za-z0-9])+");
    private static final String PART = "[a-z0-9]+(?:(?:[._]|__|-++)[a-z0-9]+)*";
    private static final Pattern IMAGE = Pattern.compile("(?:[a-z0-9][a-z0-9.-]*:[0-9]{1,5}/)?" + PART
            + "(?:/" + PART + ")*(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?(?:@sha256:[a-f0-9]{64})?");

    static String normalize(String line) { return PREFIX.matcher(line).replaceFirst(""); }

    static String pull(String image) {
        if (image.length() > 255 || !IMAGE.matcher(image).matches()) return null;
        return "docker pull '" + image + "' >/dev/null 2>&1 && echo 拉取成功 || { echo 拉取失败; exit 1; }";
    }

    static String proxy(String host, int port) {
        if (host == null || !host.matches("[A-Za-z0-9.-]{1,253}") || port < 1 || port > 65535) return null;
        return "http://" + (host.equals("127.0.0.1") ? "10.0.2.2" : host) + ":" + port;
    }

    static String safeOutput(String line, String proxy) {
        String plain = line.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ");
        if (plain.matches("(?i).*(proxy|https?://[^ ]*@).*")) return "[敏感输出已隐藏]";
        if (proxy != null) {
            String host = proxy.substring(7, proxy.lastIndexOf(':'));
            if (plain.toLowerCase(java.util.Locale.ROOT).contains(host.toLowerCase(java.util.Locale.ROOT)))
                return "[代理信息已隐藏]";
        }
        return plain;
    }
}
