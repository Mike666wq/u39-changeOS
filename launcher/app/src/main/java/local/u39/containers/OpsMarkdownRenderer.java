package local.u39.containers;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v10.1.0 Pure-Java Markdown Block Parser + Native Android Rich Renderer.
 * - parseBlocks(String) has zero Android dependencies so host JVM tests verify it directly.
 * - renderInto(...) draws crisp native headings, bold/italic/inline-code spans, bullet lists,
 *   left-accented blockquotes, scrollable bordered tables, and dark code cards with Copy
 *   & Run-in-Terminal actions.
 */
final class OpsMarkdownRenderer {
    private OpsMarkdownRenderer() { }

    enum BlockKind {
        HEADING, PARAGRAPH, CODE, TABLE, QUOTE, LIST
    }

    static final class MdBlock {
        final BlockKind kind;
        final int level; // 1..3 for heading
        final String lang; // for code
        final String text;
        final List<String> items; // for list
        final List<List<String>> rows; // for table (row 0 = header)

        MdBlock(BlockKind kind, int level, String lang, String text,
                List<String> items, List<List<String>> rows) {
            this.kind = kind;
            this.level = level;
            this.lang = lang == null ? "" : lang;
            this.text = text == null ? "" : text;
            this.items = items == null ? Collections.emptyList() : items;
            this.rows = rows == null ? Collections.emptyList() : rows;
        }
    }

    private static final Pattern HEADING_RE = Pattern.compile("^(#{1,4})\\s+(.+)$");
    private static final Pattern LIST_RE = Pattern.compile("^\\s*(?:[-*+]|\\d+[.)])\\s+(.+)$");
    private static final Pattern INLINE_RE = Pattern.compile("(`[^`\\n]+`|\\*\\*[^*\\n]+\\*\\*|\\*[^*\\n]+\\*)");

    static List<MdBlock> parseBlocks(String md) {
        if (md == null || md.trim().isEmpty()) return Collections.emptyList();
        String[] lines = md.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        List<MdBlock> out = new ArrayList<>();
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                i++;
                continue;
            }
            // Fenced code block
            if (trimmed.startsWith("```")) {
                String lang = trimmed.substring(3).trim();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < lines.length && !lines[i].trim().startsWith("```")) {
                    if (code.length() > 0) code.append('\n');
                    code.append(lines[i]);
                    i++;
                }
                if (i < lines.length) i++; // consume closing fence
                out.add(new MdBlock(BlockKind.CODE, 0, lang, code.toString(), null, null));
                continue;
            }
            // Heading
            Matcher hm = HEADING_RE.matcher(trimmed);
            if (hm.matches()) {
                int lvl = Math.min(3, hm.group(1).length());
                out.add(new MdBlock(BlockKind.HEADING, lvl, "", hm.group(2).trim(), null, null));
                i++;
                continue;
            }
            // Table (header line with | + separator line with ---)
            if (trimmed.contains("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1].trim())) {
                List<List<String>> rows = new ArrayList<>();
                rows.add(splitTableRow(trimmed));
                i += 2; // skip header & separator
                while (i < lines.length) {
                    String rl = lines[i].trim();
                    if (rl.isEmpty() || !rl.contains("|")) break;
                    rows.add(splitTableRow(rl));
                    i++;
                }
                out.add(new MdBlock(BlockKind.TABLE, 0, "", "", null, rows));
                continue;
            }
            // Horizontal rule (skip visually or keep quiet)
            if (trimmed.matches("^[-*_]{3,}$")) {
                i++;
                continue;
            }
            // Blockquote
            if (trimmed.startsWith(">")) {
                StringBuilder q = new StringBuilder();
                while (i < lines.length && lines[i].trim().startsWith(">")) {
                    String ql = lines[i].trim().substring(1).trim();
                    if (q.length() > 0) q.append('\n');
                    q.append(ql);
                    i++;
                }
                out.add(new MdBlock(BlockKind.QUOTE, 0, "", q.toString(), null, null));
                continue;
            }
            // List
            if (LIST_RE.matcher(line).matches()) {
                List<String> items = new ArrayList<>();
                while (i < lines.length) {
                    Matcher lm = LIST_RE.matcher(lines[i]);
                    if (lm.matches()) {
                        items.add(lm.group(1).trim());
                        i++;
                    } else if (lines[i].trim().isEmpty()) {
                        break;
                    } else if (lines[i].startsWith("  ") && !items.isEmpty()) {
                        int last = items.size() - 1;
                        items.set(last, items.get(last) + " " + lines[i].trim());
                        i++;
                    } else {
                        break;
                    }
                }
                out.add(new MdBlock(BlockKind.LIST, 0, "", "", items, null));
                continue;
            }
            // Paragraph
            StringBuilder para = new StringBuilder();
            while (i < lines.length) {
                String pl = lines[i].trim();
                if (pl.isEmpty() || pl.startsWith("```") || pl.startsWith(">")
                        || HEADING_RE.matcher(pl).matches()
                        || LIST_RE.matcher(lines[i]).matches()
                        || (pl.contains("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1].trim()))) {
                    break;
                }
                if (para.length() > 0) para.append('\n');
                para.append(pl);
                i++;
            }
            if (para.length() > 0) {
                out.add(new MdBlock(BlockKind.PARAGRAPH, 0, "", para.toString(), null, null));
            }
        }
        return out;
    }

    private static boolean isTableSeparator(String line) {
        if (!line.contains("-")) return false;
        String stripped = line.replace("|", "").replace(":", "").replace("-", "").replace(" ", "");
        return stripped.isEmpty();
    }

    private static List<String> splitTableRow(String line) {
        String s = line.trim();
        if (s.startsWith("|")) s = s.substring(1);
        if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
        String[] parts = s.split("\\|", -1);
        List<String> cells = new ArrayList<>();
        for (String pt : parts) cells.add(pt.trim());
        return cells;
    }

    static boolean isShellLang(String lang) {
        String l = lang == null ? "" : lang.trim().toLowerCase(Locale.ROOT);
        return "sh".equals(l) || "bash".equals(l) || "shell".equals(l) || "zsh".equals(l) || "console".equals(l);
    }

    static void renderInto(Context ctx,
                           ThemePalette p,
                           LinearLayout container,
                           String md,
                           Consumer<String> onCopy,
                           Consumer<String> onRunInTerminal) {
        container.removeAllViews();
        List<MdBlock> blocks = parseBlocks(md);
        if (blocks.isEmpty()) {
            TextView tv = UiKit.text(ctx, md == null ? "" : md, 12, p.FG, false);
            tv.setTextIsSelectable(true);
            container.addView(tv);
            return;
        }
        for (int i = 0; i < blocks.size(); i++) {
            MdBlock b = blocks.get(i);
            boolean hasNext = i < blocks.size() - 1;
            switch (b.kind) {
                case HEADING: {
                    int sp = b.level == 1 ? 14 : (b.level == 2 ? 13 : 12);
                    int col = b.level <= 2 ? p.ACCENT : p.FG;
                    TextView tv = UiKit.text(ctx, "", sp, col, true);
                    tv.setText(formatInline(b.text, p));
                    tv.setTextIsSelectable(true);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = UiKit.dp(ctx, i == 0 ? 0 : 8);
                    lp.bottomMargin = UiKit.dp(ctx, hasNext ? 4 : 0);
                    container.addView(tv, lp);
                    break;
                }
                case LIST: {
                    LinearLayout listBox = new LinearLayout(ctx);
                    listBox.setOrientation(LinearLayout.VERTICAL);
                    for (String item : b.items) {
                        LinearLayout row = new LinearLayout(ctx);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        TextView bullet = UiKit.text(ctx, "• ", 12, p.ACCENT, true);
                        row.addView(bullet);
                        TextView tv = UiKit.text(ctx, "", 12, p.FG, false);
                        tv.setLineSpacing(UiKit.dp(ctx, 2), 1.0f);
                        tv.setText(formatInline(item, p));
                        tv.setTextIsSelectable(true);
                        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                        listBox.addView(row, UiKit.gapBottom(ctx, 3));
                    }
                    container.addView(listBox, hasNext ? UiKit.gapBottom(ctx, 5) : new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    break;
                }
                case QUOTE: {
                    LinearLayout qBox = new LinearLayout(ctx);
                    qBox.setOrientation(LinearLayout.HORIZONTAL);
                    qBox.setBackground(UiKit.roundBg(UiKit.withAlpha(p.ACCENT, p.dark ? 22 : 12),
                            UiKit.dp(ctx, 6), 0, 0));
                    View bar = new View(ctx);
                    bar.setBackgroundColor(p.ACCENT);
                    qBox.addView(bar, new LinearLayout.LayoutParams(UiKit.dp(ctx, 3), LinearLayout.LayoutParams.MATCH_PARENT));
                    TextView tv = UiKit.text(ctx, "", 11, p.MUTED, false);
                    tv.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 6), UiKit.dp(ctx, 8), UiKit.dp(ctx, 6));
                    tv.setText(formatInline(b.text, p));
                    tv.setTextIsSelectable(true);
                    qBox.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    container.addView(qBox, hasNext ? UiKit.gapBottom(ctx, 6) : new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    break;
                }
                case CODE: {
                    LinearLayout card = new LinearLayout(ctx);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackground(UiKit.roundBg(p.TERM, UiKit.dp(ctx, 8), p.EDGE, UiKit.dp(ctx, 1)));
                    LinearLayout head = new LinearLayout(ctx);
                    head.setOrientation(LinearLayout.HORIZONTAL);
                    head.setGravity(Gravity.CENTER_VERTICAL);
                    head.setBackgroundColor(UiKit.withAlpha(p.EDGE, p.dark ? 70 : 40));
                    head.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 3), UiKit.dp(ctx, 6), UiKit.dp(ctx, 3));
                    head.addView(UiKit.mono(ctx, b.lang.isEmpty() ? "code" : b.lang, 10, p.MUTED),
                            new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    if (isShellLang(b.lang) && onRunInTerminal != null) {
                        Button runBtn = UiKit.button(ctx, p, "终端运行", UiKit.BtnStyle.ACCENT_OUTLINE, true);
                        runBtn.setTextSize(9);
                        runBtn.setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 2), UiKit.dp(ctx, 6), UiKit.dp(ctx, 2));
                        runBtn.setOnClickListener(v -> onRunInTerminal.accept(b.text));
                        head.addView(runBtn, UiKit.gapEnd(ctx, 4));
                    }
                    if (onCopy != null) {
                        Button copyBtn = UiKit.button(ctx, p, "复制", UiKit.BtnStyle.SECONDARY, true);
                        copyBtn.setTextSize(9);
                        copyBtn.setPadding(UiKit.dp(ctx, 6), UiKit.dp(ctx, 2), UiKit.dp(ctx, 6), UiKit.dp(ctx, 2));
                        copyBtn.setOnClickListener(v -> onCopy.accept(b.text));
                        head.addView(copyBtn);
                    }
                    card.addView(head);
                    HorizontalScrollView hs = new HorizontalScrollView(ctx);
                    hs.setHorizontalScrollBarEnabled(false);
                    TextView codeTv = UiKit.mono(ctx, b.text, 10, p.terminalText);
                    codeTv.setPadding(UiKit.dp(ctx, 10), UiKit.dp(ctx, 8), UiKit.dp(ctx, 10), UiKit.dp(ctx, 8));
                    codeTv.setTextIsSelectable(true);
                    hs.addView(codeTv);
                    card.addView(hs);
                    container.addView(card, hasNext ? UiKit.gapBottom(ctx, 6) : new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    break;
                }
                case TABLE: {
                    HorizontalScrollView hs = new HorizontalScrollView(ctx);
                    hs.setHorizontalScrollBarEnabled(true);
                    LinearLayout table = new LinearLayout(ctx);
                    table.setOrientation(LinearLayout.VERTICAL);
                    table.setBackground(UiKit.roundBg(p.BG, UiKit.dp(ctx, 6), p.EDGE, UiKit.dp(ctx, 1)));
                    for (int r = 0; r < b.rows.size(); r++) {
                        List<String> cells = b.rows.get(r);
                        LinearLayout row = new LinearLayout(ctx);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        boolean isHdr = r == 0;
                        if (isHdr) row.setBackgroundColor(p.SIDEBAR_BG);
                        else if (r % 2 == 0) row.setBackgroundColor(UiKit.withAlpha(p.EDGE, p.dark ? 28 : 16));
                        for (int c = 0; c < cells.size(); c++) {
                            TextView cell = UiKit.text(ctx, "", 10, isHdr ? p.FG : p.MUTED, isHdr);
                            cell.setText(formatInline(cells.get(c), p));
                            cell.setPadding(UiKit.dp(ctx, 8), UiKit.dp(ctx, 5), UiKit.dp(ctx, 8), UiKit.dp(ctx, 5));
                            cell.setMinimumWidth(UiKit.dp(ctx, 68));
                            row.addView(cell);
                            if (c < cells.size() - 1) {
                                View sep = new View(ctx);
                                sep.setBackgroundColor(UiKit.withAlpha(p.EDGE, 120));
                                row.addView(sep, new LinearLayout.LayoutParams(UiKit.dp(ctx, 1), LinearLayout.LayoutParams.MATCH_PARENT));
                            }
                        }
                        table.addView(row);
                        if (r < b.rows.size() - 1) {
                            table.addView(UiKit.divider(ctx, p, false));
                        }
                    }
                    hs.addView(table);
                    container.addView(hs, hasNext ? UiKit.gapBottom(ctx, 6) : new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    break;
                }
                case PARAGRAPH:
                default: {
                    TextView tv = UiKit.text(ctx, "", 12, p.FG, false);
                    tv.setLineSpacing(UiKit.dp(ctx, 2), 1.0f);
                    tv.setText(formatInline(b.text, p));
                    tv.setTextIsSelectable(true);
                    container.addView(tv, hasNext ? UiKit.gapBottom(ctx, 5) : new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    break;
                }
            }
        }
    }

    private static CharSequence formatInline(String raw, ThemePalette p) {
        if (raw == null || raw.isEmpty()) return "";
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        Matcher m = INLINE_RE.matcher(raw);
        int last = 0;
        while (m.find()) {
            if (m.start() > last) ssb.append(raw.substring(last, m.start()));
            String tok = m.group(1);
            int start = ssb.length();
            if (tok.startsWith("`") && tok.endsWith("`") && tok.length() >= 2) {
                String inner = tok.substring(1, tok.length() - 1);
                ssb.append(inner);
                int end = ssb.length();
                ssb.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new BackgroundColorSpan(UiKit.withAlpha(p.ACCENT, p.dark ? 40 : 24)),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new ForegroundColorSpan(p.ACCENT), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (tok.startsWith("**") && tok.endsWith("**") && tok.length() >= 4) {
                String inner = tok.substring(2, tok.length() - 2);
                ssb.append(inner);
                ssb.setSpan(new StyleSpan(Typeface.BOLD), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (tok.startsWith("*") && tok.endsWith("*") && tok.length() >= 2) {
                String inner = tok.substring(1, tok.length() - 1);
                ssb.append(inner);
                ssb.setSpan(new StyleSpan(Typeface.ITALIC), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else {
                ssb.append(tok);
            }
            last = m.end();
        }
        if (last < raw.length()) ssb.append(raw.substring(last));
        return ssb;
    }
}
