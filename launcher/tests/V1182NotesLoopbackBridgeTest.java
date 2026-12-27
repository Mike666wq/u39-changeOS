package local.u39.containers;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * v11.8.2 Pure-Java Regression Tests for NotesLoopbackBridge and Away OpenWebUI WebView Tunneling.
 * Zero android.* or org.json.* imports.
 */
public final class V1182NotesLoopbackBridgeTest {

    public static void main(String[] args) throws Exception {
        testUrlParsingAndPolicy();
        testSocks5EndToEndTunnel();
        testHttpConnectFallbackTunnel();
        testStaticWiring();
        System.out.println("ALL V1182 NOTES LOOPBACK BRIDGE TESTS PASSED");
    }

    private static void testUrlParsingAndPolicy() {
        NotesLoopbackBridge.TargetEndpoint ep = NotesLoopbackBridge.parseHttpTarget("http://10.144.144.13:3000/notes");
        assertTrue(ep != null, "parse 10.144.144.13:3000");
        assertEq("http", ep.scheme, "scheme");
        assertEq("10.144.144.13", ep.host, "host");
        assertEq(3000, ep.port, "port");

        NotesLoopbackBridge.TargetEndpoint defPort = NotesLoopbackBridge.parseHttpTarget("http://mint.local");
        assertTrue(defPort != null && defPort.port == 80, "default http port 80");

        assertTrue(NotesLoopbackBridge.shouldBridge("http://10.144.144.13:3000"), "bridge EasyTier IP");
        assertTrue(NotesLoopbackBridge.shouldBridge("http://192.168.31.60:3000"), "bridge LAN IP");
        assertTrue(!NotesLoopbackBridge.shouldBridge("http://127.0.0.1:18300"), "never bridge loopback");
        assertTrue(!NotesLoopbackBridge.shouldBridge("http://localhost:3000"), "never bridge localhost");
        assertTrue(!NotesLoopbackBridge.shouldBridge("https://example.com"), "do not rewrite https");
        assertTrue(!NotesLoopbackBridge.shouldBridge(""), "empty returns false");

        assertEq("http://127.0.0.1:18300/notes?tab=1",
                NotesLoopbackBridge.rewritePathUrl("http://127.0.0.1:18300/", "/notes?tab=1"),
                "rewritePathUrl strips trailing slash and preserves query");
    }

    private static void testSocks5EndToEndTunnel() throws Exception {
        final String expectedBody = "OPENWEBUI_SOCKS5_OK";
        ServerSocket targetSs = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final int targetPort = targetSs.getLocalPort();
        Thread targetThread = startMiniHttpServer(targetSs, expectedBody);

        ServerSocket socksSs = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final int socksPort = socksSs.getLocalPort();
        Thread socksThread = startMiniSocks5Server(socksSs, targetPort);

        NotesLoopbackBridge bridge = new NotesLoopbackBridge();
        try {
            // Use RFC 5737 test IP so shouldBridge() returns true while mock SOCKS5 routes to targetSs.
            String base1 = bridge.ensureBridgeBaseUrl("http://10.144.144.13:3000", socksPort, -1);
            assertTrue(base1.startsWith("http://127.0.0.1:"), "bridge binds strictly to 127.0.0.1");
            int port1 = bridge.activeLocalPort();
            assertTrue(port1 > 0, "activeLocalPort > 0");

            String base2 = bridge.ensureBridgeBaseUrl("http://10.144.144.13:3000", socksPort, -1);
            assertEq(base1, base2, "bridge reuses same local port for identical target/proxy");

            String resp = httpGet(NotesLoopbackBridge.rewritePathUrl(base1, "/notes"));
            assertTrue(resp.contains("200 OK") && resp.contains(expectedBody), "SOCKS5 tunnel returns 200 OK body: " + resp);

            bridge.stop();
            assertEq(-1, bridge.activeLocalPort(), "activeLocalPort is -1 after stop");
        } finally {
            bridge.stop();
            socksSs.close();
            targetSs.close();
            targetThread.join(1000);
            socksThread.join(1000);
        }
    }

    private static void testHttpConnectFallbackTunnel() throws Exception {
        final String expectedBody = "OPENWEBUI_CONNECT_OK";
        ServerSocket targetSs = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final int targetPort = targetSs.getLocalPort();
        Thread targetThread = startMiniHttpServer(targetSs, expectedBody);

        ServerSocket proxySs = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final int proxyPort = proxySs.getLocalPort();
        Thread proxyThread = startMiniHttpConnectProxy(proxySs, targetPort);

        NotesLoopbackBridge bridge = new NotesLoopbackBridge();
        try {
            String base = bridge.ensureBridgeBaseUrl("http://10.144.144.13:3000", -1, proxyPort);
            String resp = httpGet(NotesLoopbackBridge.rewritePathUrl(base, "/api/config"));
            assertTrue(resp.contains("200 OK") && resp.contains(expectedBody), "HTTP CONNECT fallback returns 200 OK body: " + resp);
        } finally {
            bridge.stop();
            proxySs.close();
            targetSs.close();
            targetThread.join(1000);
            proxyThread.join(1000);
        }
    }

    private static void testStaticWiring() throws Exception {
        File javaDir = locateJavaSourceDir();
        String notesSrc = new String(FilesRead(new File(javaDir, "NotesWebUi.java")), StandardCharsets.UTF_8);
        assertTrue(notesSrc.contains("NotesLoopbackBridge"), "NotesWebUi uses NotesLoopbackBridge");
        assertTrue(notesSrc.contains("ensureBridgeBaseUrl"), "NotesWebUi starts bridge on bg thread");
        assertTrue(notesSrc.contains("onReceivedError"), "NotesWebUi reports main-frame WebView load errors");
        assertTrue(notesSrc.contains("EasyTier · 隧道"), "NotesWebUi shows tunnel badge when active");
        assertTrue(!notesSrc.contains("JavascriptInterface"), "NotesWebUi keeps zero JavascriptInterface");
    }

    private static byte[] FilesRead(File f) throws IOException {
        return java.nio.file.Files.readAllBytes(f.toPath());
    }

    private static File locateJavaSourceDir() {
        File[] candidates = new File[] {
                new File("app/src/main/java/local/u39/containers"),
                new File("launcher/app/src/main/java/local/u39/containers")
        };
        for (File c : candidates) {
            if (c.isDirectory() && new File(c, "NotesWebUi.java").isFile()) return c;
        }
        throw new AssertionError("Cannot locate Java source dir from cwd=" + new File(".").getAbsolutePath());
    }

    private static Thread startMiniHttpServer(final ServerSocket ss, final String body) {
        Thread t = new Thread(() -> {
            try (Socket s = ss.accept()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
                String line;
                while ((line = br.readLine()) != null && !line.isEmpty()) { /* drain headers */ }
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                String resp = "HTTP/1.1 200 OK\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n" + body;
                OutputStream out = s.getOutputStream();
                out.write(resp.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) { }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static Thread startMiniSocks5Server(final ServerSocket ss, final int redirectPort) {
        Thread t = new Thread(() -> {
            try (Socket client = ss.accept()) {
                InputStream in = client.getInputStream();
                OutputStream out = client.getOutputStream();
                byte[] greet = readN(in, 3);
                if (greet[0] != 0x05) return;
                out.write(new byte[] {0x05, 0x00});
                out.flush();
                byte[] reqHdr = readN(in, 4);
                if (reqHdr[3] == 0x01) readN(in, 6);
                else if (reqHdr[3] == 0x03) {
                    int len = in.read();
                    readN(in, len + 2);
                }
                try (Socket up = new Socket()) {
                    up.connect(new InetSocketAddress("127.0.0.1", redirectPort), 3000);
                    out.write(new byte[] {0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0});
                    out.flush();
                    relayBoth(client, up);
                }
            } catch (IOException ignored) { }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static Thread startMiniHttpConnectProxy(final ServerSocket ss, final int redirectPort) {
        Thread t = new Thread(() -> {
            try (Socket client = ss.accept()) {
                BufferedReader br = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1));
                String reqLine = br.readLine();
                if (reqLine == null || !reqLine.startsWith("CONNECT ")) return;
                String line;
                while ((line = br.readLine()) != null && !line.isEmpty()) { /* drain */ }
                try (Socket up = new Socket()) {
                    up.connect(new InetSocketAddress("127.0.0.1", redirectPort), 3000);
                    OutputStream out = client.getOutputStream();
                    out.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    relayBoth(client, up);
                }
            } catch (IOException ignored) { }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void relayBoth(final Socket a, final Socket b) {
        Thread t1 = new Thread(() -> copyAll(a, b));
        t1.setDaemon(true);
        t1.start();
        copyAll(b, a);
        try { t1.join(1000); } catch (InterruptedException ignored) { }
    }

    private static void copyAll(Socket src, Socket dst) {
        byte[] buf = new byte[4096];
        try {
            InputStream in = src.getInputStream();
            OutputStream out = dst.getOutputStream();
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                out.flush();
            }
            try { dst.shutdownOutput(); } catch (IOException ignored) { }
        } catch (IOException ignored) { }
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) throw new IOException("EOF");
            off += r;
        }
        return b;
    }

    private static String httpGet(String rawUrl) throws IOException {
        NotesLoopbackBridge.TargetEndpoint ep = NotesLoopbackBridge.parseHttpTarget(rawUrl);
        java.net.URI uri = java.net.URI.create(rawUrl);
        String path = uri.getRawPath() + (uri.getRawQuery() != null ? ("?" + uri.getRawQuery()) : "");
        try (Socket s = new Socket("127.0.0.1", ep.port)) {
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            String req = "GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + ep.port + "\r\nConnection: close\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = s.getInputStream();
            byte[] buf = new byte[4096];
            StringBuilder sb = new StringBuilder();
            int n;
            while ((n = in.read(buf)) != -1) {
                sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
            return sb.toString();
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("ASSERT FAILED: " + msg);
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("ASSERT EQ FAILED (" + msg + "): expected=<" + expected + "> actual=<" + actual + ">");
        }
    }
}
