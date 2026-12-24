package local.u39.containers;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * v3.3 Native VT100/ANSI terminal canvas:
 * - Selectable ColorScheme palettes (ANSI 16 + xterm-256 + truecolor SGR)
 * - Alternate screen buffer (?1049h/?1049l, ?47h/?47l) & scroll regions (CSI r) for vi/top/htop/less/nano
 * - UTF-8 & CJK wide-character cell alignment
 * - Hardware Bluetooth/USB keyboard input via InputListener + sticky modifier support
 * - Scrollback, visible/range text extraction, and dynamic resize
 */
final class TerminalView extends View {
    interface SizeListener { void onResize(int cols, int rows); }
    interface InputListener { void onInput(String data); }
    interface PasteListener {
        void onPasteText(String text, String source);
        void onClipboardPasteRequest(String source);
    }
    interface TitleListener { void onTitle(String title); }
    interface FocusListener { void onFocusRequested(); }

    private static final int MAX_SCROLLBACK = 800;

    private TerminalSessionManager.ColorScheme scheme = TerminalSessionManager.ColorScheme.DARK_GITHUB;
    private int defaultFg = scheme.defaultFg;
    private int defaultBg = scheme.defaultBg;
    private int cursorBg = scheme.cursorBg;
    private int[] ansi16 = scheme.ansi16;

    private final Paint bgPaint = new Paint();
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float charW, lineH, baseline;
    private int cols = 80, rows = 24;
    private int curR = 0, curC = 0;
    private int savedR = 0, savedC = 0;
    private int scrollTop = 0, scrollBottom = 23;
    private int fgColor = defaultFg, bgColor = defaultBg;
    private boolean bold = false, inverse = false;

    private char[][] screen;
    private int[][] screenFg;
    private int[][] screenBg;

    // Alternate screen buffer for full-screen curses/TUI apps (vi, top, htop, less, nano)
    private boolean altScreenActive = false;
    private volatile boolean bracketedPasteMode = false;
    private char[][] mainScreen;
    private int[][] mainFg;
    private int[][] mainBg;
    private int mainCurR = 0, mainCurC = 0;

    private final List<String> scrollback = new ArrayList<>();
    private final List<int[]> scrollFg = new ArrayList<>();
    private final List<int[]> scrollBg = new ArrayList<>();
    private int scrollOffset = 0;

    // UTF-8 & ANSI escape state
    private int state = 0; // 0=normal, 1=ESC, 2=CSI, 3=OSC, 4=ESC_CHARSET
    private final StringBuilder escBuf = new StringBuilder();
    private final byte[] utfBuf = new byte[4];
    private int utfLen = 0, utfExpected = 0;

    private float lastTouchY;
    private float downTouchX, downTouchY;
    private boolean touchMoved = false;
    private boolean autoCrOnLf = false;
    private boolean highlightEnabled = true;
    private boolean activePaneBorder = false;
    private boolean showPaneBorder = false;
    private String searchQuery = "";
    private String searchQueryLower = "";
    private int searchFocusLogicalLine = -1;
    private boolean cursorVisible = true;
    private final Runnable cursorBlinkTask = new Runnable() {
        @Override public void run() {
            cursorVisible = !cursorVisible;
            invalidate();
            postDelayed(this, 550);
        }
    };
    private SizeListener sizeListener;
    private InputListener inputListener;
    private TitleListener titleListener;
    private FocusListener focusListener;
    private float fontSizeSp = 13f;

    TerminalView(Context context) {
        super(context);
        textPaint.setTypeface(Typeface.MONOSPACE);
        applyFontSize(13f);
        initGrid(cols, rows);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(cursorBlinkTask);
        cursorVisible = true;
        postDelayed(cursorBlinkTask, 550);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(cursorBlinkTask);
        super.onDetachedFromWindow();
    }

    private void resetCursorBlink() {
        cursorVisible = true;
        removeCallbacks(cursorBlinkTask);
        postDelayed(cursorBlinkTask, 550);
    }

    synchronized void setColorScheme(TerminalSessionManager.ColorScheme newScheme) {
        if (newScheme == null) return;
        int oldFg = this.defaultFg;
        int oldBg = this.defaultBg;
        this.scheme = newScheme;
        this.defaultFg = newScheme.defaultFg;
        this.defaultBg = newScheme.defaultBg;
        this.cursorBg = newScheme.cursorBg;
        this.ansi16 = newScheme.ansi16;
        if (fgColor == oldFg) fgColor = defaultFg;
        if (bgColor == oldBg) bgColor = defaultBg;
        remapGridDefaults(screenFg, screenBg, oldFg, oldBg);
        if (mainFg != null && mainBg != null) {
            remapGridDefaults(mainFg, mainBg, oldFg, oldBg);
        }
        for (int i = 0; i < scrollFg.size(); i++) {
            int[] fgRow = scrollFg.get(i);
            int[] bgRow = scrollBg.get(i);
            for (int c = 0; c < fgRow.length; c++) {
                if (fgRow[c] == oldFg) fgRow[c] = defaultFg;
                if (bgRow[c] == oldBg) bgRow[c] = defaultBg;
            }
        }
        postInvalidate();
    }

    TerminalSessionManager.ColorScheme getColorScheme() { return scheme; }

    private void remapGridDefaults(int[][] fgs, int[][] bgs, int oldFg, int oldBg) {
        for (int r = 0; r < fgs.length; r++) {
            for (int c = 0; c < fgs[r].length; c++) {
                if (fgs[r][c] == oldFg) fgs[r][c] = defaultFg;
                if (bgs[r][c] == oldBg) bgs[r][c] = defaultBg;
            }
        }
    }

    private void applyFontSize(float sp) {
        fontSizeSp = Math.max(9f, Math.min(22f, sp));
        float density = getResources().getDisplayMetrics().density;
        textPaint.setTextSize(fontSizeSp * density);
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        charW = Math.max(6f, textPaint.measureText("M"));
        lineH = Math.max(12f, (float) Math.ceil(fm.descent - fm.ascent + 2f * density));
        baseline = -fm.ascent + density;
    }

    float getFontSizeSp() { return fontSizeSp; }

    void setFontSizeSp(float sp) {
        applyFontSize(sp);
        int w = getWidth();
        int h = getHeight();
        if (w > 0 && h > 0) {
            int pad = (int) (6 * getResources().getDisplayMetrics().density);
            int nc = Math.max(24, (int) ((w - pad * 2) / charW));
            int nr = Math.max(6, (int) ((h - pad * 2) / lineH));
            if (nc != cols || nr != rows) {
                resizeGrid(nc, nr);
                if (sizeListener != null) sizeListener.onResize(cols, rows);
            }
        }
        invalidate();
    }

    void setSizeListener(SizeListener listener) { this.sizeListener = listener; }
    private PasteListener pasteListener;
    void setInputListener(InputListener listener) { this.inputListener = listener; }
    void setPasteListener(PasteListener listener) { this.pasteListener = listener; }
    boolean isBracketedPasteMode() { return bracketedPasteMode; }
    void setTitleListener(TitleListener listener) { this.titleListener = listener; }
    void setFocusListener(FocusListener listener) { this.focusListener = listener; }
    void setAutoCrOnLf(boolean enabled) { this.autoCrOnLf = enabled; }
    void setHighlightEnabled(boolean enabled) { this.highlightEnabled = enabled; postInvalidate(); }
    boolean isHighlightEnabled() { return highlightEnabled; }
    void setPaneBorderState(boolean showBorder, boolean active) {
        this.showPaneBorder = showBorder;
        this.activePaneBorder = active;
        postInvalidate();
    }
    synchronized List<Integer> searchLines(String query) {
        List<Integer> hits = new ArrayList<>();
        String q = query == null ? "" : query.trim();
        this.searchQuery = q;
        this.searchQueryLower = q.toLowerCase(java.util.Locale.ROOT);
        if (q.isEmpty()) {
            this.searchFocusLogicalLine = -1;
            postInvalidate();
            return hits;
        }
        int totalHist = scrollback.size();
        for (int i = 0; i < totalHist; i++) {
            if (scrollback.get(i).toLowerCase(java.util.Locale.ROOT).contains(searchQueryLower)) {
                hits.add(i);
            }
        }
        for (int r = 0; r < rows; r++) {
            if (rowToCleanString(screen[r]).toLowerCase(java.util.Locale.ROOT).contains(searchQueryLower)) {
                hits.add(totalHist + r);
            }
        }
        postInvalidate();
        return hits;
    }
    synchronized void jumpToLogicalLine(int logicalLine) {
        this.searchFocusLogicalLine = logicalLine;
        int totalHist = scrollback.size();
        if (logicalLine < 0) {
            scrollOffset = 0;
        } else if (logicalLine >= totalHist) {
            scrollOffset = 0;
        } else {
            int desired = totalHist - logicalLine + Math.max(0, rows / 3);
            scrollOffset = Math.max(0, Math.min(totalHist, desired));
        }
        postInvalidate();
    }
    synchronized void clearSearch() {
        this.searchQuery = "";
        this.searchQueryLower = "";
        this.searchFocusLogicalLine = -1;
        postInvalidate();
    }
    void showSoftKeyboard() {
        requestFocus();
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }
    int getCols() { return cols; }
    int getRows() { return rows; }

    private void initGrid(int c, int r) {
        cols = c;
        rows = r;
        scrollTop = 0;
        scrollBottom = rows - 1;
        screen = new char[rows][cols];
        screenFg = new int[rows][cols];
        screenBg = new int[rows][cols];
        for (int i = 0; i < rows; i++) clearRow(i);
        curR = 0;
        curC = 0;
    }

    private void resizeGrid(int nc, int nr) {
        synchronized (this) {
            char[][] ns = new char[nr][nc];
            int[][] nfg = new int[nr][nc];
            int[][] nbg = new int[nr][nc];
            for (int i = 0; i < nr; i++) {
                Arrays.fill(ns[i], ' ');
                Arrays.fill(nfg[i], defaultFg);
                Arrays.fill(nbg[i], defaultBg);
            }
            int copyR = Math.min(rows, nr);
            int copyC = Math.min(cols, nc);
            for (int r = 0; r < copyR; r++) {
                System.arraycopy(screen[r], 0, ns[r], 0, copyC);
                System.arraycopy(screenFg[r], 0, nfg[r], 0, copyC);
                System.arraycopy(screenBg[r], 0, nbg[r], 0, copyC);
            }
            screen = ns;
            screenFg = nfg;
            screenBg = nbg;
            cols = nc;
            rows = nr;
            scrollTop = 0;
            scrollBottom = rows - 1;
            curR = Math.max(0, Math.min(rows - 1, curR));
            curC = Math.max(0, Math.min(cols - 1, curC));
        }
    }

    private void clearRow(int r) {
        if (r < 0 || r >= rows) return;
        Arrays.fill(screen[r], ' ');
        Arrays.fill(screenFg[r], defaultFg);
        Arrays.fill(screenBg[r], defaultBg);
    }

    synchronized void clearAll() {
        scrollback.clear();
        scrollFg.clear();
        scrollBg.clear();
        scrollOffset = 0;
        for (int i = 0; i < rows; i++) clearRow(i);
        curR = 0;
        curC = 0;
        postInvalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int pad = (int) (6 * getResources().getDisplayMetrics().density);
        int nc = Math.max(24, (int) ((w - pad * 2) / charW));
        int nr = Math.max(6, (int) ((h - pad * 2) / lineH));
        if (nc != cols || nr != rows) {
            resizeGrid(nc, nr);
            if (sizeListener != null) sizeListener.onResize(cols, rows);
        }
        invalidate();
    }

    synchronized void feed(byte[] data, int length) {
        for (int i = 0; i < length; i++) {
            int b = data[i] & 0xff;
            if (utfExpected > 0) {
                if ((b & 0xc0) == 0x80) {
                    utfBuf[utfLen++] = (byte) b;
                    if (utfLen == utfExpected) {
                        String s = new String(utfBuf, 0, utfLen, StandardCharsets.UTF_8);
                        utfLen = 0;
                        utfExpected = 0;
                        for (int k = 0; k < s.length(); k++) feedChar(s.charAt(k));
                    }
                    continue;
                } else {
                    utfLen = 0;
                    utfExpected = 0;
                }
            }
            if (b < 0x80) {
                feedChar((char) b);
            } else if ((b & 0xe0) == 0xc0) {
                utfBuf[0] = (byte) b; utfLen = 1; utfExpected = 2;
            } else if ((b & 0xf0) == 0xe0) {
                utfBuf[0] = (byte) b; utfLen = 1; utfExpected = 3;
            } else if ((b & 0xf8) == 0xf0) {
                utfBuf[0] = (byte) b; utfLen = 1; utfExpected = 4;
            }
        }
        scrollOffset = 0;
        postInvalidate();
    }

    private void feedChar(char ch) {
        if (state == 4) {
            // Skip single charset designator byte after ESC ( or ESC )
            state = 0;
            return;
        }
        if (state == 1) { // ESC
            if (ch == '[') {
                state = 2;
                escBuf.setLength(0);
            } else if (ch == ']') {
                state = 3;
                escBuf.setLength(0);
            } else if (ch == '(' || ch == ')' || ch == '*' || ch == '+') {
                state = 4;
            } else if (ch == '7') {
                savedR = curR; savedC = curC; state = 0;
            } else if (ch == '8') {
                curR = Math.max(0, Math.min(rows - 1, savedR));
                curC = Math.max(0, Math.min(cols - 1, savedC));
                state = 0;
            } else if (ch == 'M') {
                reverseIndex();
                state = 0;
            } else if (ch == 'D') {
                lineFeed();
                state = 0;
            } else if (ch == 'E') {
                curC = 0;
                lineFeed();
                state = 0;
            } else if (ch == 'c') {
                // Full terminal reset
                exitAltScreen();
                scrollTop = 0; scrollBottom = rows - 1;
                fgColor = defaultFg; bgColor = defaultBg; bold = false; inverse = false;
                for (int r = 0; r < rows; r++) clearRow(r);
                curR = 0; curC = 0;
                state = 0;
            } else {
                state = 0;
            }
            return;
        }
        if (state == 2) { // CSI
            if (ch >= 0x40 && ch <= 0x7e) {
                handleCsi(ch, escBuf.toString());
                state = 0;
            } else if (escBuf.length() < 64) {
                escBuf.append(ch);
            } else {
                state = 0;
            }
            return;
        }
        if (state == 3) { // OSC (window title 0; / 2;)
            if (ch == '\u0007' || (ch == '\\' && escBuf.length() > 0 && escBuf.charAt(escBuf.length() - 1) == '\u001b')) {
                String payload = escBuf.toString();
                if (ch == '\\' && payload.endsWith("\u001b")) {
                    payload = payload.substring(0, payload.length() - 1);
                }
                handleOsc(payload);
                state = 0;
            } else if (escBuf.length() < 256) {
                escBuf.append(ch);
            } else {
                state = 0;
            }
            return;
        }

        switch (ch) {
            case '\u001b': state = 1; break;
            case '\r': curC = 0; break;
            case '\n':
            case '\u000b':
            case '\u000c':
                if (autoCrOnLf) curC = 0;
                lineFeed();
                break;
            case '\b':
                if (curC > 0) curC--;
                break;
            case '\t':
                curC = Math.min(cols - 1, ((curC / 8) + 1) * 8);
                break;
            case '\u0007':
            case '\u0000':
                break;
            default:
                if (ch >= 0x20) putChar(ch);
                break;
        }
    }

    private static boolean isWideChar(char ch) {
        if (ch < 0x1100) return false;
        return (ch >= 0x1100 && ch <= 0x115f)
                || (ch >= 0x2e80 && ch <= 0xa4cf)
                || (ch >= 0xac00 && ch <= 0xd7a3)
                || (ch >= 0xf900 && ch <= 0xfaff)
                || (ch >= 0xfe10 && ch <= 0xfe6f)
                || (ch >= 0xff00 && ch <= 0xff60)
                || (ch >= 0xffe0 && ch <= 0xffe6);
    }

    private void putChar(char ch) {
        boolean wide = isWideChar(ch);
        if (curC >= cols || (wide && curC + 1 >= cols)) {
            curC = 0;
            lineFeed();
        }
        int fg = inverse ? bgColor : fgColor;
        int bg = inverse ? fgColor : bgColor;
        screen[curR][curC] = ch;
        screenFg[curR][curC] = fg;
        screenBg[curR][curC] = bg;
        curC++;
        if (wide && curC < cols) {
            screen[curR][curC] = '\0'; // continuation cell
            screenFg[curR][curC] = fg;
            screenBg[curR][curC] = bg;
            curC++;
        }
    }

    private void lineFeed() {
        if (curR == scrollBottom) {
            scrollUpRegion(scrollTop, scrollBottom, 1);
        } else if (curR < rows - 1) {
            curR++;
        }
    }

    private void reverseIndex() {
        if (curR == scrollTop) {
            scrollDownRegion(scrollTop, scrollBottom, 1);
        } else if (curR > 0) {
            curR--;
        }
    }

    private void scrollUpRegion(int top, int bottom, int count) {
        int n = Math.max(1, Math.min(count, bottom - top + 1));
        for (int k = 0; k < n; k++) {
            if (!altScreenActive && top == 0 && bottom == rows - 1) {
                scrollback.add(new String(screen[0]));
                scrollFg.add(Arrays.copyOf(screenFg[0], cols));
                scrollBg.add(Arrays.copyOf(screenBg[0], cols));
                if (scrollback.size() > MAX_SCROLLBACK) {
                    scrollback.remove(0);
                    scrollFg.remove(0);
                    scrollBg.remove(0);
                }
            }
            for (int r = top; r < bottom; r++) {
                screen[r] = screen[r + 1];
                screenFg[r] = screenFg[r + 1];
                screenBg[r] = screenBg[r + 1];
            }
            screen[bottom] = new char[cols];
            screenFg[bottom] = new int[cols];
            screenBg[bottom] = new int[cols];
            clearRow(bottom);
        }
    }

    private void scrollDownRegion(int top, int bottom, int count) {
        int n = Math.max(1, Math.min(count, bottom - top + 1));
        for (int k = 0; k < n; k++) {
            for (int r = bottom; r > top; r--) {
                screen[r] = screen[r - 1];
                screenFg[r] = screenFg[r - 1];
                screenBg[r] = screenBg[r - 1];
            }
            screen[top] = new char[cols];
            screenFg[top] = new int[cols];
            screenBg[top] = new int[cols];
            clearRow(top);
        }
    }

    private void enterAltScreen() {
        if (altScreenActive) return;
        altScreenActive = true;
        mainScreen = screen;
        mainFg = screenFg;
        mainBg = screenBg;
        mainCurR = curR;
        mainCurC = curC;
        screen = new char[rows][cols];
        screenFg = new int[rows][cols];
        screenBg = new int[rows][cols];
        for (int r = 0; r < rows; r++) clearRow(r);
        curR = 0;
        curC = 0;
        scrollTop = 0;
        scrollBottom = rows - 1;
    }

    private void exitAltScreen() {
        if (!altScreenActive) return;
        altScreenActive = false;
        if (mainScreen != null && mainScreen.length == rows && mainScreen[0].length == cols) {
            screen = mainScreen;
            screenFg = mainFg;
            screenBg = mainBg;
        } else if (mainScreen != null) {
            char[][] restored = new char[rows][cols];
            int[][] rfg = new int[rows][cols];
            int[][] rbg = new int[rows][cols];
            for (int r = 0; r < rows; r++) {
                Arrays.fill(restored[r], ' ');
                Arrays.fill(rfg[r], defaultFg);
                Arrays.fill(rbg[r], defaultBg);
            }
            int cr = Math.min(rows, mainScreen.length);
            int cc = Math.min(cols, mainScreen[0].length);
            for (int r = 0; r < cr; r++) {
                System.arraycopy(mainScreen[r], 0, restored[r], 0, cc);
                System.arraycopy(mainFg[r], 0, rfg[r], 0, cc);
                System.arraycopy(mainBg[r], 0, rbg[r], 0, cc);
            }
            screen = restored;
            screenFg = rfg;
            screenBg = rbg;
        }
        mainScreen = null;
        mainFg = null;
        mainBg = null;
        curR = Math.max(0, Math.min(rows - 1, mainCurR));
        curC = Math.max(0, Math.min(cols - 1, mainCurC));
        scrollTop = 0;
        scrollBottom = rows - 1;
    }

    private void handleOsc(String payload) {
        if (payload == null || titleListener == null) return;
        int semi = payload.indexOf(';');
        if (semi <= 0 || semi >= payload.length() - 1) return;
        String code = payload.substring(0, semi).trim();
        if ("0".equals(code) || "2".equals(code)) {
            String title = payload.substring(semi + 1).trim();
            if (!title.isEmpty()) {
                final String cleanTitle = title.length() > 36 ? title.substring(0, 36) + "…" : title;
                final TitleListener tl = titleListener;
                post(() -> tl.onTitle(cleanTitle));
            }
        }
    }

    private int parseArg(String[] parts, int idx, int def) {
        if (idx >= parts.length || parts[idx].isEmpty()) return def;
        try { return Integer.parseInt(parts[idx]); } catch (NumberFormatException e) { return def; }
    }

    private void handleCsi(char cmd, String raw) {
        boolean priv = raw.startsWith("?");
        String clean = priv ? raw.substring(1) : raw;
        String[] parts = clean.isEmpty() ? new String[0] : clean.split(";");
        if (priv) {
            if (cmd == 'h' || cmd == 'l') {
                for (String pt : parts) {
                    int mode;
                    try { mode = Integer.parseInt(pt); } catch (NumberFormatException e) { continue; }
                    if (mode == 1049 || mode == 1047 || mode == 47) {
                        if (cmd == 'h') enterAltScreen();
                        else exitAltScreen();
                    } else if (mode == 2004) {
                        bracketedPasteMode = (cmd == 'h');
                    }
                }
            }
            return;
        }
        switch (cmd) {
            case 'A': curR = Math.max(scrollTop, curR - Math.max(1, parseArg(parts, 0, 1))); break;
            case 'B': curR = Math.min(scrollBottom, curR + Math.max(1, parseArg(parts, 0, 1))); break;
            case 'C': curC = Math.min(cols - 1, curC + Math.max(1, parseArg(parts, 0, 1))); break;
            case 'D': curC = Math.max(0, curC - Math.max(1, parseArg(parts, 0, 1))); break;
            case 'E': curC = 0; curR = Math.min(rows - 1, curR + Math.max(1, parseArg(parts, 0, 1))); break;
            case 'F': curC = 0; curR = Math.max(0, curR - Math.max(1, parseArg(parts, 0, 1))); break;
            case 'G': curC = Math.max(0, Math.min(cols - 1, parseArg(parts, 0, 1) - 1)); break;
            case 'd': curR = Math.max(0, Math.min(rows - 1, parseArg(parts, 0, 1) - 1)); break;
            case 'H':
            case 'f':
                curR = Math.max(0, Math.min(rows - 1, parseArg(parts, 0, 1) - 1));
                curC = Math.max(0, Math.min(cols - 1, parseArg(parts, 1, 1) - 1));
                break;
            case 'r': {
                int top = Math.max(1, parseArg(parts, 0, 1)) - 1;
                int bot = Math.min(rows, parseArg(parts, 1, rows)) - 1;
                if (top < bot) {
                    scrollTop = top;
                    scrollBottom = bot;
                } else {
                    scrollTop = 0;
                    scrollBottom = rows - 1;
                }
                curR = 0;
                curC = 0;
                break;
            }
            case 'L':
                if (curR >= scrollTop && curR <= scrollBottom) {
                    scrollDownRegion(curR, scrollBottom, Math.max(1, parseArg(parts, 0, 1)));
                }
                break;
            case 'M':
                if (curR >= scrollTop && curR <= scrollBottom) {
                    scrollUpRegion(curR, scrollBottom, Math.max(1, parseArg(parts, 0, 1)));
                }
                break;
            case 'S':
                scrollUpRegion(scrollTop, scrollBottom, Math.max(1, parseArg(parts, 0, 1)));
                break;
            case 'T':
                scrollDownRegion(scrollTop, scrollBottom, Math.max(1, parseArg(parts, 0, 1)));
                break;
            case 'P': { // Delete characters
                int n = Math.max(1, parseArg(parts, 0, 1));
                for (int c = curC; c < cols; c++) {
                    if (c + n < cols) {
                        screen[curR][c] = screen[curR][c + n];
                        screenFg[curR][c] = screenFg[curR][c + n];
                        screenBg[curR][c] = screenBg[curR][c + n];
                    } else {
                        screen[curR][c] = ' ';
                        screenFg[curR][c] = defaultFg;
                        screenBg[curR][c] = defaultBg;
                    }
                }
                break;
            }
            case '@': { // Insert blank characters
                int n = Math.max(1, parseArg(parts, 0, 1));
                for (int c = cols - 1; c >= curC; c--) {
                    if (c - n >= curC) {
                        screen[curR][c] = screen[curR][c - n];
                        screenFg[curR][c] = screenFg[curR][c - n];
                        screenBg[curR][c] = screenBg[curR][c - n];
                    } else {
                        screen[curR][c] = ' ';
                        screenFg[curR][c] = defaultFg;
                        screenBg[curR][c] = defaultBg;
                    }
                }
                break;
            }
            case 'X': { // Erase characters
                int n = Math.max(1, parseArg(parts, 0, 1));
                int to = Math.min(cols, curC + n);
                for (int c = curC; c < to; c++) {
                    screen[curR][c] = ' ';
                    screenFg[curR][c] = defaultFg;
                    screenBg[curR][c] = defaultBg;
                }
                break;
            }
            case 's': savedR = curR; savedC = curC; break;
            case 'u':
                curR = Math.max(0, Math.min(rows - 1, savedR));
                curC = Math.max(0, Math.min(cols - 1, savedC));
                break;
            case 'J': {
                int mode = parseArg(parts, 0, 0);
                if (mode == 2 || mode == 3) {
                    for (int r = 0; r < rows; r++) clearRow(r);
                    if (mode == 2) { curR = 0; curC = 0; }
                } else if (mode == 0) {
                    for (int c = curC; c < cols; c++) { screen[curR][c] = ' '; screenFg[curR][c] = defaultFg; screenBg[curR][c] = defaultBg; }
                    for (int r = curR + 1; r < rows; r++) clearRow(r);
                } else if (mode == 1) {
                    for (int r = 0; r < curR; r++) clearRow(r);
                    for (int c = 0; c <= Math.min(curC, cols - 1); c++) { screen[curR][c] = ' '; screenFg[curR][c] = defaultFg; screenBg[curR][c] = defaultBg; }
                }
                break;
            }
            case 'K': {
                int mode = parseArg(parts, 0, 0);
                int from = mode == 0 ? Math.min(curC, cols) : 0;
                int to = mode == 1 ? Math.min(curC + 1, cols) : cols;
                for (int c = from; c < to; c++) { screen[curR][c] = ' '; screenFg[curR][c] = defaultFg; screenBg[curR][c] = defaultBg; }
                break;
            }
            case 'm':
                applySgr(parts);
                break;
            default:
                break;
        }
    }

    private void applySgr(String[] parts) {
        if (parts.length == 0) {
            fgColor = defaultFg; bgColor = defaultBg; bold = false; inverse = false;
            return;
        }
        for (int i = 0; i < parts.length; i++) {
            int p = parseArg(parts, i, 0);
            if (p == 0) { fgColor = defaultFg; bgColor = defaultBg; bold = false; inverse = false; }
            else if (p == 1) bold = true;
            else if (p == 7) inverse = true;
            else if (p == 22) bold = false;
            else if (p == 27) inverse = false;
            else if (p >= 30 && p <= 37) fgColor = ansi16[(p - 30) + (bold ? 8 : 0)];
            else if (p == 39) fgColor = defaultFg;
            else if (p >= 40 && p <= 47) bgColor = ansi16[p - 40];
            else if (p == 49) bgColor = defaultBg;
            else if (p >= 90 && p <= 97) fgColor = ansi16[(p - 90) + 8];
            else if (p >= 100 && p <= 107) bgColor = ansi16[(p - 100) + 8];
            else if ((p == 38 || p == 48) && i + 2 < parts.length && parseArg(parts, i + 1, 0) == 5) {
                int color = xterm256(parseArg(parts, i + 2, 7));
                if (p == 38) fgColor = color; else bgColor = color;
                i += 2;
            } else if ((p == 38 || p == 48) && i + 4 < parts.length && parseArg(parts, i + 1, 0) == 2) {
                int r = Math.max(0, Math.min(255, parseArg(parts, i + 2, 0)));
                int g = Math.max(0, Math.min(255, parseArg(parts, i + 3, 0)));
                int b = Math.max(0, Math.min(255, parseArg(parts, i + 4, 0)));
                int color = 0xff000000 | (r << 16) | (g << 8) | b;
                if (p == 38) fgColor = color; else bgColor = color;
                i += 4;
            }
        }
    }

    private int xterm256(int idx) {
        if (idx < 0) return defaultFg;
        if (idx < 16) return ansi16[idx];
        if (idx < 232) {
            int v = idx - 16;
            int r = (v / 36) * 51;
            int g = ((v / 6) % 6) * 51;
            int b = (v % 6) * 51;
            return 0xff000000 | (r << 16) | (g << 8) | b;
        }
        int gray = Math.min(255, (idx - 232) * 10 + 8);
        return 0xff000000 | (gray << 16) | (gray << 8) | gray;
    }

    private static String rowToCleanString(char[] row) {
        StringBuilder sb = new StringBuilder(row.length);
        for (char c : row) {
            if (c != '\0') sb.append(c);
        }
        return sb.toString().replaceAll("\\s+$", "");
    }

    synchronized String getVisibleText() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < rows; r++) {
            sb.append(rowToCleanString(screen[r])).append('\n');
        }
        return sb.toString().trim();
    }

    synchronized List<String> getVisibleLines() {
        List<String> out = new ArrayList<>(rows);
        for (int r = 0; r < rows; r++) {
            out.add(rowToCleanString(screen[r]));
        }
        return out;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        // Prevent Android focus traversal from stealing TAB or arrow keys on Bluetooth/USB keyboards
        if (inputListener != null && event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int kc = event.getKeyCode();
            if (kc == KeyEvent.KEYCODE_TAB || kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN
                    || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (onKeyDown(kc, event)) return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (inputListener == null) return super.onKeyDown(keyCode, event);
        resetCursorBlink();
        boolean ctrl = event.isCtrlPressed();
        boolean alt = event.isAltPressed();
        boolean shift = event.isShiftPressed();

        if (pasteListener != null) {
            if ((keyCode == KeyEvent.KEYCODE_V && ctrl && !alt)
                    || (keyCode == KeyEvent.KEYCODE_INSERT && shift && !ctrl && !alt)) {
                pasteListener.onClipboardPasteRequest("外接键盘");
                return true;
            }
        }

        String mapped = null;
        switch (keyCode) {
            case KeyEvent.KEYCODE_ESCAPE: mapped = TerminalSessionManager.encodeSpecialKey("ESC", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_TAB: mapped = TerminalSessionManager.encodeSpecialKey("TAB", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                mapped = TerminalSessionManager.encodeSpecialKey("ENTER", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_DEL: mapped = TerminalSessionManager.encodeSpecialKey("BS", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_FORWARD_DEL: mapped = TerminalSessionManager.encodeSpecialKey("DEL", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_DPAD_UP: mapped = TerminalSessionManager.encodeSpecialKey("UP", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_DPAD_DOWN: mapped = TerminalSessionManager.encodeSpecialKey("DOWN", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_DPAD_LEFT: mapped = TerminalSessionManager.encodeSpecialKey("LEFT", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: mapped = TerminalSessionManager.encodeSpecialKey("RIGHT", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_MOVE_HOME: mapped = TerminalSessionManager.encodeSpecialKey("HOME", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_MOVE_END: mapped = TerminalSessionManager.encodeSpecialKey("END", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_PAGE_UP: mapped = TerminalSessionManager.encodeSpecialKey("PGUP", ctrl, alt, shift); break;
            case KeyEvent.KEYCODE_PAGE_DOWN: mapped = TerminalSessionManager.encodeSpecialKey("PGDN", ctrl, alt, shift); break;
            default:
                int uni = event.getUnicodeChar(event.getMetaState() & ~KeyEvent.META_CTRL_MASK & ~KeyEvent.META_ALT_MASK);
                if (uni > 0 && uni < 0x10000) {
                    mapped = TerminalSessionManager.encodeModifierChar((char) uni, ctrl, alt, false);
                }
                break;
        }
        if (mapped != null && !mapped.isEmpty()) {
            inputListener.onInput(mapped);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_NONE;
        return new BaseInputConnection(this, false) {
            @Override public boolean commitText(CharSequence text, int newCursorPosition) {
                if (text != null && text.length() > 0) {
                    String str = text.toString();
                    if (pasteListener != null && TerminalPasteController.shouldInterceptImeCommit(str)) {
                        pasteListener.onPasteText(str, "输入法/剪贴板");
                    } else if (inputListener != null) {
                        inputListener.onInput(str);
                    }
                }
                return true;
            }
            @Override public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                if (inputListener != null && beforeLength > 0) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < beforeLength; i++) sb.append('\u007f');
                    inputListener.onInput(sb.toString());
                }
                return true;
            }
            @Override public boolean sendKeyEvent(KeyEvent event) {
                if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (onKeyDown(event.getKeyCode(), event)) return true;
                }
                return super.sendKeyEvent(event);
            }
        };
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            requestFocus();
            if (focusListener != null) focusListener.onFocusRequested();
            downTouchX = event.getX();
            downTouchY = event.getY();
            lastTouchY = event.getY();
            touchMoved = false;
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_MOVE) {
            float dy = event.getY() - lastTouchY;
            if (Math.abs(event.getY() - downTouchY) > 12f || Math.abs(event.getX() - downTouchX) > 12f) {
                touchMoved = true;
            }
            if (Math.abs(dy) >= lineH) {
                int step = (int) (dy / lineH);
                lastTouchY = event.getY();
                synchronized (this) {
                    scrollOffset = Math.max(0, Math.min(scrollback.size(), scrollOffset + step));
                }
                invalidate();
            }
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_UP && !touchMoved) {
            showSoftKeyboard();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        bgPaint.setColor(defaultBg);
        canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);
        float pad = 6 * getResources().getDisplayMetrics().density;
        int totalHist = scrollback.size();
        for (int r = 0; r < rows; r++) {
            float y = pad + r * lineH;
            int logical = totalHist - scrollOffset + r;
            char[] lineChars;
            int[] fgs, bgs;
            if (logical < totalHist && logical >= 0) {
                String s = scrollback.get(logical);
                lineChars = s.toCharArray();
                fgs = scrollFg.get(logical);
                bgs = scrollBg.get(logical);
            } else {
                int sr = logical - totalHist;
                if (sr < 0 || sr >= rows) continue;
                lineChars = screen[sr];
                fgs = screenFg[sr];
                bgs = screenBg[sr];
            }
            int limit = Math.min(lineChars.length, cols);
            int[] kwHighlights = highlightEnabled ? XshellStore.computeRowHighlights(lineChars, limit) : null;
            boolean[] searchHitCols = null;
            if (!searchQueryLower.isEmpty() && limit > 0) {
                String rowStr = new String(lineChars, 0, limit).toLowerCase(java.util.Locale.ROOT);
                int sIdx = rowStr.indexOf(searchQueryLower);
                while (sIdx >= 0) {
                    if (searchHitCols == null) searchHitCols = new boolean[limit];
                    for (int k = sIdx; k < Math.min(limit, sIdx + searchQueryLower.length()); k++) {
                        searchHitCols[k] = true;
                    }
                    sIdx = rowStr.indexOf(searchQueryLower, sIdx + Math.max(1, searchQueryLower.length()));
                }
            }
            for (int c = 0; c < limit; c++) {
                boolean isCursor = cursorVisible && scrollOffset == 0 && (logical - totalHist == curR) && c == Math.min(curC, cols - 1);
                boolean isSearchHit = searchHitCols != null && searchHitCols[c];
                int bg;
                if (isCursor) {
                    bg = cursorBg;
                } else if (isSearchHit) {
                    bg = (logical == searchFocusLogicalLine) ? 0xffd29922 : 0xff5a4209;
                } else {
                    bg = (c < bgs.length ? bgs[c] : defaultBg);
                }
                if (bg != defaultBg) {
                    bgPaint.setColor(bg);
                    canvas.drawRect(pad + c * charW, y, pad + (c + 1) * charW, y + lineH, bgPaint);
                }
                char ch = lineChars[c];
                if (ch != ' ' && ch != '\0') {
                    int cellFg = (c < fgs.length ? fgs[c] : defaultFg);
                    if (isCursor || (isSearchHit && logical == searchFocusLogicalLine)) {
                        cellFg = defaultBg;
                    } else if (kwHighlights != null && cellFg == defaultFg && kwHighlights[c] != 0) {
                        cellFg = kwHighlights[c];
                    }
                    textPaint.setColor(cellFg);
                    canvas.drawText(String.valueOf(ch), pad + c * charW, y + baseline, textPaint);
                }
            }
        }
        if (showPaneBorder) {
            float bw = (activePaneBorder ? 2.5f : 1f) * getResources().getDisplayMetrics().density;
            bgPaint.setColor(activePaneBorder ? 0xff388bfd : 0xff30363d);
            canvas.drawRect(0, 0, getWidth(), bw, bgPaint);
            canvas.drawRect(0, getHeight() - bw, getWidth(), getHeight(), bgPaint);
            canvas.drawRect(0, 0, bw, getHeight(), bgPaint);
            canvas.drawRect(getWidth() - bw, 0, getWidth(), getHeight(), bgPaint);
        }
    }
}
