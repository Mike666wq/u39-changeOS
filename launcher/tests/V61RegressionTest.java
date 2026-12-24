package local.u39.containers;

import java.nio.charset.StandardCharsets;

/**
 * v6.1 Terminal Interaction & Linux UX Regression Suite:
 * 1. Utf8StreamDecoder: 1-byte split CJK (3-byte) & emoji (4-byte) + malformed recovery without dropping ESC/ASCII
 * 2. SessionMeta.appendLogBytes: multi-chunk split UTF-8 produces zero U+FFFD replacement chars
 * 3. DECCKM (Application Cursor Keys) & F1-F12 key encoding
 * 4. Safe SSH command builder: quotes valid flags/hosts and rejects shell metacharacter injection
 */
public final class V61RegressionTest {
    private static int passCount = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void pass(String name) {
        passCount++;
        System.out.println("PASS [V61-" + passCount + "] " + name);
    }

    public static void main(String[] args) {
        testUtf8StreamDecoderSplitAndRecovery();
        testSessionLogSplitUtf8();
        testDecckmAndFunctionKeys();
        testSafeSshCommandBuilder();
        System.out.println("ALL V61 REGRESSION TESTS PASSED (" + passCount + "/" + passCount + ")");
    }

    private static void testUtf8StreamDecoderSplitAndRecovery() {
        Utf8StreamDecoder dec = new Utf8StreamDecoder();
        String sample = "优学派U39终端交互🚀测试\u001b[32mOK\u001b[0m\n";
        byte[] raw = sample.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder();
        // Feed strictly 1 byte at a time to stress every multi-byte boundary
        for (int i = 0; i < raw.length; i++) {
            out.append(dec.decode(raw, i, 1));
        }
        check(sample.equals(out.toString()), "1-byte split UTF-8 round-trip mismatch: " + out);

        // Malformed lead byte followed immediately by ESC and ASCII must not drop ESC or ASCII
        byte[] bad = new byte[] { (byte) 0xe4, (byte) 0xb8, 0x1b, '[', 'H', 'A' };
        String recovered = dec.decode(bad, 0, bad.length);
        check("\ufffd\u001b[HA".equals(recovered), "malformed UTF-8 recovery dropped ESC/ASCII: " + recovered);
        pass("Utf8StreamDecoder 1-byte split CJK/emoji & malformed ESC recovery");
    }

    private static void testSessionLogSplitUtf8() {
        TerminalSessionManager mgr = new TerminalSessionManager();
        TerminalSessionManager.SessionMeta meta = mgr.createHostSession();
        String text = "中文输出日志边界验证：容器运行正常\n";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        // Split right in the middle of a 3-byte Chinese character (at byte 1, 2, 4, 7...)
        int pos = 0;
        int[] steps = new int[] { 1, 1, 2, 1, 3, 2, 1 };
        int si = 0;
        while (pos < bytes.length) {
            int n = Math.min(steps[si % steps.length], bytes.length - pos);
            byte[] slice = new byte[n];
            System.arraycopy(bytes, pos, slice, 0, n);
            meta.appendLogBytes(slice, n);
            pos += n;
            si++;
        }
        String log = meta.getBoundedLog();
        check(!log.contains("\ufffd"), "session log contained U+FFFD replacement char: " + log);
        check(text.equals(log), "session log mismatch: " + log);
        pass("SessionMeta.appendLogBytes zero U+FFFD across split UTF-8 chunks");
    }

    private static void testDecckmAndFunctionKeys() {
        // Normal cursor mode (DECCKM off)
        check("\u001b[A".equals(TerminalSessionManager.encodeSpecialKey("UP", false, false, false, false)), "normal UP");
        check("\u001b[H".equals(TerminalSessionManager.encodeSpecialKey("HOME", false, false, false, false)), "normal HOME");
        // Application cursor mode (DECCKM on, used by vim/less/nano/htop)
        check("\u001bOA".equals(TerminalSessionManager.encodeSpecialKey("UP", false, false, false, true)), "DECCKM UP");
        check("\u001bOB".equals(TerminalSessionManager.encodeSpecialKey("DOWN", false, false, false, true)), "DECCKM DOWN");
        check("\u001bOC".equals(TerminalSessionManager.encodeSpecialKey("RIGHT", false, false, false, true)), "DECCKM RIGHT");
        check("\u001bOD".equals(TerminalSessionManager.encodeSpecialKey("LEFT", false, false, false, true)), "DECCKM LEFT");
        check("\u001bOH".equals(TerminalSessionManager.encodeSpecialKey("HOME", false, false, false, true)), "DECCKM HOME");
        check("\u001bOF".equals(TerminalSessionManager.encodeSpecialKey("END", false, false, false, true)), "DECCKM END");
        // Modified arrow still uses CSI 1;mod even when DECCKM is on
        check("\u001b[1;5D".equals(TerminalSessionManager.encodeSpecialKey("LEFT", true, false, false, true)), "Ctrl+Left");
        // F1-F12
        check("\u001bOP".equals(TerminalSessionManager.encodeSpecialKey("F1", false, false, false, false)), "F1");
        check("\u001bOS".equals(TerminalSessionManager.encodeSpecialKey("F4", false, false, false, false)), "F4");
        check("\u001b[15~".equals(TerminalSessionManager.encodeSpecialKey("F5", false, false, false, false)), "F5");
        check("\u001b[21~".equals(TerminalSessionManager.encodeSpecialKey("F10", false, false, false, false)), "F10");
        check("\u001b[24~".equals(TerminalSessionManager.encodeSpecialKey("F12", false, false, false, false)), "F12");
        pass("DECCKM application cursor keys & F1-F12 xterm sequences");
    }

    private static void testSafeSshCommandBuilder() {
        String c1 = TerminalSessionManager.buildSafeSshCommand("root@192.168.31.10");
        check("ssh 'root@192.168.31.10'".equals(c1), "basic ssh: " + c1);
        String c2 = TerminalSessionManager.buildSafeSshCommand("-p 2222 -o StrictHostKeyChecking=accept-new user@host");
        check("ssh '-p' '2222' '-o' 'StrictHostKeyChecking=accept-new' 'user@host'".equals(c2), "ssh flags: " + c2);
        check(TerminalSessionManager.buildSafeSshCommand("root@host; rm -rf /") == null, "reject ;");
        check(TerminalSessionManager.buildSafeSshCommand("root@host $(id)") == null, "reject $()");
        check(TerminalSessionManager.buildSafeSshCommand("root@host `id`") == null, "reject backtick");
        check(TerminalSessionManager.buildSafeSshCommand("root@host | cat") == null, "reject pipe");
        check(TerminalSessionManager.buildSafeSshCommand("root@host\nid") == null, "reject newline");
        pass("Safe SSH command builder quoting & injection rejection");
    }
}
