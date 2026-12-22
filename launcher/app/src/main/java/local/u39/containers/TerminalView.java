package local.u39.containers;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Lightweight native VT100/ANSI terminal canvas with colors, cursor, and scrollback. */
final class TerminalView extends View {
    interface SizeListener { void onResize(int cols, int rows); }

    private static final int DEFAULT_FG = 0xffe6edf3;
    private static final int DEFAULT_BG = 0xff0d1117;
    private static final int CURSOR_BG = 0xff58a6ff;
    private static final int MAX_SCROLLBACK = 600;

    private static final int[] ANSI_16 = {
        0xff161b22, 0xffff7b72, 0xff3fb950, 0xffd29922,
        0xff58a6ff, 0xffbc8cff, 0xff39c5cf, 0xffb1bac4,
        0xff6e7681, 0xffffa198, 0xff56d364, 0xffe3b341,
        0xff79c0ff, 0xffd2a8ff, 0xff56d4dd, 0xfff0f6fc
    };

    private final Paint bgPaint = new Paint();
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float charW, lineH, baseline;
    private int cols = 80, rows = 24;
    private int curR = 0, curC = 0;
    private int fgColor = DEFAULT_FG, bgColor = DEFAULT_BG;
    private boolean bold = false, inverse = false;

    private char[][] screen;
    private int[][] screenFg;
    private int[][] screenBg;
    private final List<String> scrollback = new ArrayList<>();
    private final List<int[]> scrollFg = new ArrayList<>();
    private final List<int[]> scrollBg = new ArrayList<>();
    private int scrollOffset = 0;

    // UTF-8 & ANSI escape state
    private int state = 0; // 0=normal, 1=ESC, 2=CSI, 3=OSC
    private final StringBuilder escBuf = new StringBuilder();
    private final byte[] utfBuf = new byte[4];
    private int utfLen = 0, utfExpected = 0;

    private float lastTouchY;
    private SizeListener sizeListener;

    private float fontSizeSp = 13f;

    TerminalView(Context context) {
        super(context);
        textPaint.setTypeface(Typeface.MONOSPACE);
        applyFontSize(13f);
        initGrid(cols, rows);
        setFocusable(true);
        setClickable(true);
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
            int nc = Math.max(20, (int) ((w - 16) / charW));
            int nr = Math.max(8, (int) ((h - 16) / lineH));
            if (nc != cols || nr != rows) {
                initGrid(nc, nr);
                if (sizeListener != null) sizeListener.onResize(cols, rows);
            }
        }
        invalidate();
    }

    void setSizeListener(SizeListener listener) { this.sizeListener = listener; }
    int getCols() { return cols; }
    int getRows() { return rows; }

    private void initGrid(int c, int r) {
        cols = c;
        rows = r;
        screen = new char[rows][cols];
        screenFg = new int[rows][cols];
        screenBg = new int[rows][cols];
        for (int i = 0; i < rows; i++) clearRow(i);
        curR = 0;
        curC = 0;
    }

    private void clearRow(int r) {
        Arrays.fill(screen[r], ' ');
        Arrays.fill(screenFg[r], DEFAULT_FG);
        Arrays.fill(screenBg[r], DEFAULT_BG);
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
        int pad = (int) (10 * getResources().getDisplayMetrics().density);
        int nc = Math.max(24, (int) ((w - pad * 2) / charW));
        int nr = Math.max(6, (int) ((h - pad * 2) / lineH));
        if (nc != cols || nr != rows) {
            synchronized (this) {
                char[][] ns = new char[nr][nc];
                int[][] nfg = new int[nr][nc];
                int[][] nbg = new int[nr][nc];
                for (int i = 0; i < nr; i++) {
                    Arrays.fill(ns[i], ' ');
                    Arrays.fill(nfg[i], DEFAULT_FG);
                    Arrays.fill(nbg[i], DEFAULT_BG);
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
                curR = Math.min(curR, rows - 1);
                curC = Math.min(curC, cols - 1);
            }
            if (sizeListener != null) sizeListener.onResize(nc, nr);
        }
    }

    synchronized void feed(byte[] data, int length) {
        for (int i = 0; i < length; i++) {
            int b = data[i] & 0xff;
            if (utfExpected > 0 && (b & 0xc0) == 0x80) {
                utfBuf[utfLen++] = (byte) b;
                if (utfLen == utfExpected) {
                    String s = new String(utfBuf, 0, utfLen, StandardCharsets.UTF_8);
                    utfExpected = 0;
                    utfLen = 0;
                    for (int k = 0; k < s.length(); k++) processChar(s.charAt(k));
                }
                continue;
            } else {
                utfExpected = 0;
                utfLen = 0;
            }
            if (b < 0x80) {
                processChar((char) b);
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

    private void processChar(char ch) {
        if (state == 3) { // OSC terminated by BEL or ESC \
            if (ch == 0x07) state = 0;
            else if (ch == 0x1b) state = 1;
            return;
        }
        if (state == 1) { // after ESC
            if (ch == '[') { state = 2; escBuf.setLength(0); }
            else if (ch == ']') { state = 3; escBuf.setLength(0); }
            else if (ch == '(' || ch == ')') { state = 0; }
            else if (ch == 'c') { clearAll(); state = 0; }
            else state = 0;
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
        switch (ch) {
            case 0x1b: state = 1; break;
            case '\r': curC = 0; break;
            case '\n': lineFeed(); break;
            case '\b': if (curC > 0) curC--; break;
            case '\t': curC = Math.min(cols - 1, ((curC / 8) + 1) * 8); break;
            case 0x07: break;
            default:
                if (ch >= 0x20) putChar(ch);
                break;
        }
    }

    private void putChar(char ch) {
        if (curC >= cols) {
            curC = 0;
            lineFeed();
        }
        screen[curR][curC] = ch;
        int f = inverse ? bgColor : fgColor;
        int b = inverse ? fgColor : bgColor;
        screenFg[curR][curC] = f;
        screenBg[curR][curC] = b;
        curC++;
    }

    private void lineFeed() {
        if (curR + 1 < rows) {
            curR++;
        } else {
            scrollback.add(new String(screen[0]));
            scrollFg.add(screenFg[0].clone());
            scrollBg.add(screenBg[0].clone());
            if (scrollback.size() > MAX_SCROLLBACK) {
                scrollback.remove(0);
                scrollFg.remove(0);
                scrollBg.remove(0);
            }
            for (int r = 0; r < rows - 1; r++) {
                screen[r] = screen[r + 1];
                screenFg[r] = screenFg[r + 1];
                screenBg[r] = screenBg[r + 1];
            }
            screen[rows - 1] = new char[cols];
            screenFg[rows - 1] = new int[cols];
            screenBg[rows - 1] = new int[cols];
            clearRow(rows - 1);
        }
    }

    private int parseArg(String[] parts, int idx, int def) {
        if (idx >= parts.length || parts[idx].isEmpty()) return def;
        try { return Integer.parseInt(parts[idx]); } catch (NumberFormatException e) { return def; }
    }

    private void handleCsi(char cmd, String raw) {
        String clean = raw.startsWith("?") ? raw.substring(1) : raw;
        String[] parts = clean.isEmpty() ? new String[0] : clean.split(";");
        switch (cmd) {
            case 'A': curR = Math.max(0, curR - Math.max(1, parseArg(parts, 0, 1))); break;
            case 'B': curR = Math.min(rows - 1, curR + Math.max(1, parseArg(parts, 0, 1))); break;
            case 'C': curC = Math.min(cols - 1, curC + Math.max(1, parseArg(parts, 0, 1))); break;
            case 'D': curC = Math.max(0, curC - Math.max(1, parseArg(parts, 0, 1))); break;
            case 'G': curC = Math.max(0, Math.min(cols - 1, parseArg(parts, 0, 1) - 1)); break;
            case 'd': curR = Math.max(0, Math.min(rows - 1, parseArg(parts, 0, 1) - 1)); break;
            case 'H':
            case 'f':
                curR = Math.max(0, Math.min(rows - 1, parseArg(parts, 0, 1) - 1));
                curC = Math.max(0, Math.min(cols - 1, parseArg(parts, 1, 1) - 1));
                break;
            case 'J': {
                int mode = parseArg(parts, 0, 0);
                if (mode == 2 || mode == 3) {
                    for (int r = 0; r < rows; r++) clearRow(r);
                    if (mode == 2) { curR = 0; curC = 0; }
                } else if (mode == 0) {
                    for (int c = curC; c < cols; c++) { screen[curR][c] = ' '; screenFg[curR][c] = DEFAULT_FG; screenBg[curR][c] = DEFAULT_BG; }
                    for (int r = curR + 1; r < rows; r++) clearRow(r);
                } else if (mode == 1) {
                    for (int r = 0; r < curR; r++) clearRow(r);
                    for (int c = 0; c <= Math.min(curC, cols - 1); c++) { screen[curR][c] = ' '; screenFg[curR][c] = DEFAULT_FG; screenBg[curR][c] = DEFAULT_BG; }
                }
                break;
            }
            case 'K': {
                int mode = parseArg(parts, 0, 0);
                int from = mode == 0 ? Math.min(curC, cols) : 0;
                int to = mode == 1 ? Math.min(curC + 1, cols) : cols;
                for (int c = from; c < to; c++) { screen[curR][c] = ' '; screenFg[curR][c] = DEFAULT_FG; screenBg[curR][c] = DEFAULT_BG; }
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
            fgColor = DEFAULT_FG; bgColor = DEFAULT_BG; bold = false; inverse = false;
            return;
        }
        for (int i = 0; i < parts.length; i++) {
            int p = parseArg(parts, i, 0);
            if (p == 0) { fgColor = DEFAULT_FG; bgColor = DEFAULT_BG; bold = false; inverse = false; }
            else if (p == 1) bold = true;
            else if (p == 7) inverse = true;
            else if (p == 22) bold = false;
            else if (p == 27) inverse = false;
            else if (p >= 30 && p <= 37) fgColor = ANSI_16[(p - 30) + (bold ? 8 : 0)];
            else if (p == 39) fgColor = DEFAULT_FG;
            else if (p >= 40 && p <= 47) bgColor = ANSI_16[p - 40];
            else if (p == 49) bgColor = DEFAULT_BG;
            else if (p >= 90 && p <= 97) fgColor = ANSI_16[(p - 90) + 8];
            else if (p >= 100 && p <= 107) bgColor = ANSI_16[(p - 100) + 8];
            else if ((p == 38 || p == 48) && i + 2 < parts.length && parseArg(parts, i + 1, 0) == 5) {
                int color = xterm256(parseArg(parts, i + 2, 7));
                if (p == 38) fgColor = color; else bgColor = color;
                i += 2;
            }
        }
    }

    private static int xterm256(int idx) {
        if (idx < 0) return DEFAULT_FG;
        if (idx < 16) return ANSI_16[idx];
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

    synchronized String getVisibleText() {
        StringBuilder sb = new StringBuilder();
        for (int r = 0; r < rows; r++) {
            String line = new String(screen[r]).replaceAll("\\s+$", "");
            sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            lastTouchY = event.getY();
            return true;
        }
        if (event.getAction() == MotionEvent.ACTION_MOVE) {
            float dy = event.getY() - lastTouchY;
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
        return super.onTouchEvent(event);
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        bgPaint.setColor(DEFAULT_BG);
        canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);
        float pad = 10 * getResources().getDisplayMetrics().density;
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
            for (int c = 0; c < limit; c++) {
                boolean isCursor = scrollOffset == 0 && (logical - totalHist == curR) && c == Math.min(curC, cols - 1);
                int bg = isCursor ? CURSOR_BG : (c < bgs.length ? bgs[c] : DEFAULT_BG);
                if (bg != DEFAULT_BG) {
                    bgPaint.setColor(bg);
                    canvas.drawRect(pad + c * charW, y, pad + (c + 1) * charW, y + lineH, bgPaint);
                }
                char ch = lineChars[c];
                if (ch != ' ') {
                    textPaint.setColor(isCursor ? DEFAULT_BG : (c < fgs.length ? fgs[c] : DEFAULT_FG));
                    canvas.drawText(String.valueOf(ch), pad + c * charW, y + baseline, textPaint);
                }
            }
        }
    }
}
