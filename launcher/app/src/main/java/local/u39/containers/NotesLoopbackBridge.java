package local.u39.containers;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Set;

/**
 * v11.8.2 Pure-Java Loopback TCP Bridge for OpenWebUI Notes WebView (Away Mode).
 *
 * Because HomeGatewayVpnService excludes this app itself (addDisallowedApplication) to prevent
 * EasyTier routing loops, NotesWebUi's WebView cannot reach EasyTier virtual IPs like
 * 10.144.144.13:3000 directly over wlan0 when away from home.
 *
 * This bridge listens strictly on 127.0.0.1 (preferred port 18300 so localStorage/JWT/Cookies
 * keep a stable origin) and transparently relays raw TCP bytes through the local EasyTier
 * SOCKS5 listener (:10808, RFC 1928) or falls back to an HTTP CONNECT proxy (:7897).
 *
 * Zero android.* or org.json.* dependencies for direct host JVM unit testing.
 */
final class NotesLoopbackBridge {

    static final int PREFERRED_PORT = 18300;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int SOCKET_BUF_SIZE = 16 * 1024;

    static final class TargetEndpoint {
        final String scheme;
        final String host;
        final int port;

        TargetEndpoint(String scheme, String host, int port) {
            this.scheme = scheme;
            this.host = host;
            this.port = port;
        }
    }

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private int localPort = -1;
    private String activeHost = "";
    private int activePort = -1;
    private int activeSocks5Port = -1;
    private int activeHttpProxyPort = -1;
    private volatile boolean stopped = true;
    private final Set<Socket> activeSockets = Collections.newSetFromMap(new IdentityHashMap<Socket, Boolean>());

    static TargetEndpoint parseHttpTarget(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
            String host = uri.getHost();
            if (host == null || host.trim().isEmpty()) return null;
            host = host.trim();
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            int port = uri.getPort();
            if (port <= 0) port = "https".equals(scheme) ? 443 : 80;
            if (port > 65535) return null;
            return new TargetEndpoint(scheme, host, port);
        } catch (Exception ignored) {
            return null;
        }
    }

    static boolean shouldBridge(String rawBaseUrl) {
        TargetEndpoint ep = parseHttpTarget(rawBaseUrl);
        if (ep == null) return false;
        if (!"http".equals(ep.scheme)) return false;
        String low = ep.host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(low) || "127.0.0.1".equals(low) || "::1".equals(low) || low.startsWith("127.")) {
            return false;
        }
        return true;
    }

    static String rewritePathUrl(String bridgeBaseUrl, String pathAndQuery) {
        String base = bridgeBaseUrl == null ? "" : bridgeBaseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        String p = (pathAndQuery == null || pathAndQuery.trim().isEmpty()) ? "/notes" : pathAndQuery.trim();
        if (!p.startsWith("/")) p = "/" + p;
        return base + p;
    }

    synchronized String ensureBridgeBaseUrl(String targetBaseUrl, int socks5Port, int httpProxyPort) throws IOException {
        TargetEndpoint target = parseHttpTarget(targetBaseUrl);
        if (target == null || !"http".equals(target.scheme)) {
            throw new IOException("仅支持为 HTTP 目标地址建立本地回环隧道: " + targetBaseUrl);
        }
        if (!shouldBridge(targetBaseUrl)) {
            throw new IOException("目标地址无需隧道转发: " + targetBaseUrl);
        }
        if (socks5Port <= 0 && httpProxyPort <= 0) {
            throw new IOException("未检测到可用的回家代理端口（SOCKS5/HTTP）");
        }

        if (!stopped && serverSocket != null && !serverSocket.isClosed()
                && localPort > 0
                && activeHost.equals(target.host)
                && activePort == target.port
                && activeSocks5Port == socks5Port
                && activeHttpProxyPort == httpProxyPort) {
            return "http://127.0.0.1:" + localPort;
        }

        stop();

        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        ServerSocket ss;
        try {
            ss = new ServerSocket(PREFERRED_PORT, 32, loopback);
        } catch (BindException busy) {
            ss = new ServerSocket(0, 32, loopback);
        }

        this.serverSocket = ss;
        this.localPort = ss.getLocalPort();
        this.activeHost = target.host;
        this.activePort = target.port;
        this.activeSocks5Port = socks5Port;
        this.activeHttpProxyPort = httpProxyPort;
        this.stopped = false;

        final ServerSocket acceptSs = ss;
        final String tHost = target.host;
        final int tPort = target.port;
        final int s5 = socks5Port;
        final int hp = httpProxyPort;

        Thread t = new Thread(() -> acceptLoop(acceptSs, tHost, tPort, s5, hp),
                "u39-notes-bridge-" + localPort);
        t.setDaemon(true);
        this.acceptThread = t;
        t.start();

        return "http://127.0.0.1:" + localPort;
    }

    synchronized int activeLocalPort() {
        return (!stopped && serverSocket != null && !serverSocket.isClosed()) ? localPort : -1;
    }

    synchronized void stop() {
        stopped = true;
        if (serverSocket != null) {
            try { serverSocket.close(); } catch (IOException ignored) { }
            serverSocket = null;
        }
        synchronized (activeSockets) {
            for (Socket s : activeSockets) {
                closeQuietly(s);
            }
            activeSockets.clear();
        }
        acceptThread = null;
        localPort = -1;
        activeHost = "";
        activePort = -1;
        activeSocks5Port = -1;
        activeHttpProxyPort = -1;
    }

    private void acceptLoop(ServerSocket ss, String targetHost, int targetPort, int socks5Port, int httpProxyPort) {
        while (!stopped && !ss.isClosed()) {
            final Socket client;
            try {
                client = ss.accept();
            } catch (IOException e) {
                break;
            }
            trackSocket(client);
            Thread worker = new Thread(() -> handleClient(client, targetHost, targetPort, socks5Port, httpProxyPort),
                    "u39-notes-conn");
            worker.setDaemon(true);
            worker.start();
        }
    }

    private void handleClient(Socket client, String targetHost, int targetPort, int socks5Port, int httpProxyPort) {
        Socket upstream = null;
        try {
            client.setTcpNoDelay(true);
            upstream = openUpstream(targetHost, targetPort, socks5Port, httpProxyPort);
            upstream.setTcpNoDelay(true);
            trackSocket(upstream);

            final Socket c = client;
            final Socket u = upstream;
            Thread pumpUp = new Thread(() -> pumpBytes(c, u), "u39-notes-up");
            pumpUp.setDaemon(true);
            pumpUp.start();
            pumpBytes(u, c);
            try { pumpUp.join(2000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        } catch (IOException ignored) {
            // Upstream unavailable or client closed early
        } finally {
            untrackAndClose(upstream);
            untrackAndClose(client);
        }
    }

    private static Socket openUpstream(String targetHost, int targetPort, int socks5Port, int httpProxyPort) throws IOException {
        if (socks5Port > 0) {
            return openViaSocks5("127.0.0.1", socks5Port, targetHost, targetPort);
        }
        if (httpProxyPort > 0) {
            return openViaHttpConnect("127.0.0.1", httpProxyPort, targetHost, targetPort);
        }
        throw new IOException("No proxy port available");
    }

    private static Socket openViaSocks5(String proxyHost, int proxyPort, String targetHost, int targetPort) throws IOException {
        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(proxyHost, proxyPort), CONNECT_TIMEOUT_MS);
            sock.setSoTimeout(CONNECT_TIMEOUT_MS);
            OutputStream out = sock.getOutputStream();
            InputStream in = sock.getInputStream();

            // RFC 1928 Greeting: VER=5, NMETHODS=1, METHOD=0x00 (No Auth)
            out.write(new byte[] {0x05, 0x01, 0x00});
            out.flush();
            int ver = in.read();
            int method = in.read();
            if (ver != 0x05 || method != 0x00) {
                throw new IOException("SOCKS5 握手失败: ver=" + ver + " method=" + method);
            }

            // RFC 1928 CONNECT request
            byte[] ipv4 = parseIpv4Literal(targetHost);
            if (ipv4 != null) {
                byte[] req = new byte[10];
                req[0] = 0x05; // VER
                req[1] = 0x01; // CMD CONNECT
                req[2] = 0x00; // RSV
                req[3] = 0x01; // ATYP IPv4
                System.arraycopy(ipv4, 0, req, 4, 4);
                req[8] = (byte) ((targetPort >> 8) & 0xFF);
                req[9] = (byte) (targetPort & 0xFF);
                out.write(req);
            } else {
                byte[] hostBytes = targetHost.getBytes(StandardCharsets.UTF_8);
                if (hostBytes.length > 255) {
                    throw new IOException("目标域名过长: " + targetHost);
                }
                byte[] req = new byte[7 + hostBytes.length];
                req[0] = 0x05;
                req[1] = 0x01;
                req[2] = 0x00;
                req[3] = 0x03; // ATYP DOMAINNAME
                req[4] = (byte) hostBytes.length;
                System.arraycopy(hostBytes, 0, req, 5, hostBytes.length);
                req[5 + hostBytes.length] = (byte) ((targetPort >> 8) & 0xFF);
                req[6 + hostBytes.length] = (byte) (targetPort & 0xFF);
                out.write(req);
            }
            out.flush();

            // RFC 1928 Reply
            byte[] hdr = readExact(in, 4);
            if (hdr[0] != 0x05 || hdr[1] != 0x00) {
                throw new IOException("SOCKS5 连接失败: rep=" + (hdr[1] & 0xFF));
            }
            int atyp = hdr[3] & 0xFF;
            if (atyp == 0x01) {
                readExact(in, 4 + 2);
            } else if (atyp == 0x04) {
                readExact(in, 16 + 2);
            } else if (atyp == 0x03) {
                int len = in.read();
                if (len < 0) throw new IOException("SOCKS5 响应截断");
                readExact(in, len + 2);
            } else {
                throw new IOException("不支持的 SOCKS5 地址类型: " + atyp);
            }

            sock.setSoTimeout(0);
            return sock;
        } catch (IOException ex) {
            closeQuietly(sock);
            throw ex;
        }
    }

    private static Socket openViaHttpConnect(String proxyHost, int proxyPort, String targetHost, int targetPort) throws IOException {
        Socket sock = new Socket();
        try {
            sock.connect(new InetSocketAddress(proxyHost, proxyPort), CONNECT_TIMEOUT_MS);
            sock.setSoTimeout(CONNECT_TIMEOUT_MS);
            OutputStream out = sock.getOutputStream();
            String authority = targetHost.contains(":") ? ("[" + targetHost + "]:" + targetPort) : (targetHost + ":" + targetPort);
            String req = "CONNECT " + authority + " HTTP/1.1\r\n"
                    + "Host: " + authority + "\r\n"
                    + "Proxy-Connection: keep-alive\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();

            InputStream in = sock.getInputStream();
            StringBuilder headers = new StringBuilder();
            int state = 0;
            int b;
            while ((b = in.read()) != -1) {
                headers.append((char) b);
                if (headers.length() > 16 * 1024) {
                    throw new IOException("HTTP CONNECT 响应头过长");
                }
                if (state == 0 && b == '\r') state = 1;
                else if (state == 1 && b == '\n') state = 2;
                else if (state == 2 && b == '\r') state = 3;
                else if (state == 3 && b == '\n') break;
                else state = (b == '\r') ? 1 : 0;
            }
            String resp = headers.toString();
            int nl = resp.indexOf("\r\n");
            String statusLine = nl >= 0 ? resp.substring(0, nl) : resp.trim();
            if (!statusLine.startsWith("HTTP/1.1 200") && !statusLine.startsWith("HTTP/1.0 200")
                    && !statusLine.contains(" 200 ")) {
                throw new IOException("HTTP CONNECT 失败: " + statusLine);
            }
            sock.setSoTimeout(0);
            return sock;
        } catch (IOException ex) {
            closeQuietly(sock);
            throw ex;
        }
    }

    private static byte[] parseIpv4Literal(String host) {
        if (host == null) return null;
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String s = parts[i];
            if (s.isEmpty() || s.length() > 3) return null;
            int v = 0;
            for (int j = 0; j < s.length(); j++) {
                char c = s.charAt(j);
                if (c < '0' || c > '9') return null;
                v = v * 10 + (c - '0');
            }
            if (v > 255) return null;
            out[i] = (byte) v;
        }
        try {
            if (InetAddress.getByAddress(out) instanceof Inet4Address) return out;
        } catch (IOException ignored) { }
        return null;
    }

    private static byte[] readExact(InputStream in, int count) throws IOException {
        byte[] buf = new byte[count];
        int off = 0;
        while (off < count) {
            int n = in.read(buf, off, count - off);
            if (n < 0) throw new IOException("EOF before reading " + count + " bytes");
            off += n;
        }
        return buf;
    }

    private static void pumpBytes(Socket src, Socket dst) {
        byte[] buf = new byte[SOCKET_BUF_SIZE];
        try {
            InputStream in = src.getInputStream();
            OutputStream out = dst.getOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
            try { dst.shutdownOutput(); } catch (IOException ignored) { }
        } catch (IOException ignored) {
            // Normal close / reset during tunneling
        }
    }

    private void trackSocket(Socket s) {
        if (s == null) return;
        synchronized (activeSockets) {
            activeSockets.add(s);
        }
    }

    private void untrackAndClose(Socket s) {
        if (s == null) return;
        synchronized (activeSockets) {
            activeSockets.remove(s);
        }
        closeQuietly(s);
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try { s.close(); } catch (IOException ignored) { }
    }
}
