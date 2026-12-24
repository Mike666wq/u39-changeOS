package local.u39.containers;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Desktop-style macOS Cloud-Ops UI primitives for U39 Linux v7.0. */
final class UiKit {
    enum BtnStyle { PRIMARY, SECONDARY, DANGER, GHOST, ACCENT_OUTLINE }

    interface IntCallback {
        void onSelect(int index);
    }

    static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** v6.8.0+ Pure-logic responsive breakpoint: portrait or narrow (<720dp) switches to compact shell. */
    static boolean isCompactScreen(int screenWidthDp, int orientation) {
        return orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
                || (screenWidthDp > 0 && screenWidthDp < 720);
    }

    static boolean isCompact(Context ctx) {
        if (ctx == null || ctx.getResources() == null) return false;
        android.content.res.Configuration cfg = ctx.getResources().getConfiguration();
        return isCompactScreen(cfg.screenWidthDp, cfg.orientation);
    }

    static android.widget.HorizontalScrollView scrollableRow(Context ctx, LinearLayout inner) {
        android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setFillViewport(false);
        hsv.addView(inner);
        return hsv;
    }

    static int sidebarBg(ThemePalette p) {
        return p.SIDEBAR_BG;
    }

    static int headerBg(ThemePalette p) {
        return p.CARD_ELEVATED;
    }

    static int rowHoverBg(ThemePalette p) {
        return p.dark ? 0xff1c232d : 0xfff1f5f9;
    }

    static GradientDrawable roundBg(int fill, int radiusPx, int strokeColor, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0) d.setStroke(strokePx, strokeColor);
        return d;
    }

    static RippleDrawable rippleBg(int fill, int radiusPx, int strokeColor, int strokePx, int rippleColor) {
        GradientDrawable content = roundBg(fill, radiusPx, strokeColor, strokePx);
        GradientDrawable mask = roundBg(0xffffffff, radiusPx, 0, 0);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    static View divider(Context ctx, ThemePalette p, boolean vertical) {
        View v = new View(ctx);
        v.setBackgroundColor(p.EDGE);
        LinearLayout.LayoutParams lp = vertical
                ? new LinearLayout.LayoutParams(dp(ctx, 1), LinearLayout.LayoutParams.MATCH_PARENT)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 1));
        v.setLayoutParams(lp);
        return v;
    }

    static View dot(Context ctx, int color, int sizeDp, int marginEndDp) {
        View v = new View(ctx);
        int sz = dp(ctx, sizeDp);
        v.setBackground(roundBg(color, sz, 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
        if (marginEndDp > 0) lp.setMarginEnd(dp(ctx, marginEndDp));
        v.setLayoutParams(lp);
        return v;
    }

    static TextView text(Context ctx, String s, int sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    static TextView mono(Context ctx, String s, int sp, int color) {
        TextView tv = text(ctx, s, sp, color, false);
        tv.setTypeface(Typeface.MONOSPACE);
        return tv;
    }

    static TextView badge(Context ctx, String s, int fg, int bg) {
        TextView tv = text(ctx, s, 11, fg, true);
        tv.setBackground(roundBg(bg, dp(ctx, 999), 0, 0));
        tv.setPadding(dp(ctx, 8), dp(ctx, 2), dp(ctx, 8), dp(ctx, 2));
        tv.setSingleLine(true);
        return tv;
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | ((alpha & 0xff) << 24);
    }

    static Button button(Context ctx, ThemePalette p, String label, BtnStyle style, boolean compact) {
        Button b = new Button(ctx, null, 0, p.widgetTheme);
        b.setText(label);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 12 : 13);
        b.setMinHeight(0);
        b.setMinimumHeight(dp(ctx, compact ? 30 : 36));
        b.setMinWidth(0);
        b.setMinimumWidth(dp(ctx, compact ? 38 : 64));
        b.setPadding(dp(ctx, compact ? 10 : 14), dp(ctx, compact ? 4 : 6), dp(ctx, compact ? 10 : 14), dp(ctx, compact ? 4 : 6));
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        int r = dp(ctx, 8);
        int stroke = dp(ctx, 1);
        switch (style) {
            case PRIMARY:
                b.setTextColor(p.onAccent);
                b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setBackground(rippleBg(p.ACCENT, r, 0, 0, p.ripple));
                break;
            case DANGER:
                b.setTextColor(p.ERROR);
                b.setBackground(rippleBg(withAlpha(p.ERROR, p.dark ? 36 : 22), r, withAlpha(p.ERROR, 110), stroke, p.ripple));
                break;
            case ACCENT_OUTLINE:
                b.setTextColor(p.ACCENT);
                b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setBackground(rippleBg(withAlpha(p.ACCENT, p.dark ? 28 : 18), r, p.ACCENT, stroke, p.ripple));
                break;
            case GHOST:
                b.setTextColor(p.FG);
                b.setBackground(rippleBg(0x00000000, r, 0, 0, p.ripple));
                break;
            case SECONDARY:
            default:
                b.setTextColor(p.FG);
                b.setBackground(rippleBg(p.CARD, r, p.EDGE, stroke, p.ripple));
                break;
        }
        return b;
    }

    static void setBtnEnabled(Button b, boolean enabled) {
        if (b == null) return;
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1.0f : 0.38f);
    }

    static void setBtnEnabled(Button b, boolean enabled, String label) {
        if (b == null) return;
        if (label != null) b.setText(label);
        setBtnEnabled(b, enabled);
    }

    static EditText input(Context ctx, ThemePalette p, String hint, boolean monospace) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setTextColor(p.FG);
        e.setHintTextColor(p.MUTED);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        if (monospace) e.setTypeface(Typeface.MONOSPACE);
        e.setBackground(roundBg(p.BG, dp(ctx, 8), p.EDGE, dp(ctx, 1)));
        e.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        e.setSingleLine(true);
        return e;
    }

    static LinearLayout panel(Context ctx, ThemePalette p) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(p.CARD, dp(ctx, 12), p.EDGE, dp(ctx, 1)));
        int pad = dp(ctx, 14);
        box.setPadding(pad, pad, pad, pad);
        return box;
    }

    // =========================================================================
    // v7.0-M1 macOS Cloud-Ops Primitives
    // =========================================================================

    /** macOS-style pill Segmented Control with programmatic active state update. */
    static final class SegmentedBar extends LinearLayout {
        private final ThemePalette p;
        private final TextView[] items;

        SegmentedBar(Context ctx, ThemePalette p, String[] labels, int activeIdx, IntCallback onSelect) {
            super(ctx);
            this.p = p;
            this.items = new TextView[labels.length];
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setBackground(roundBg(p.dark ? 0xff0b0f14 : 0xffe2e8f0, dp(ctx, 8), p.EDGE, dp(ctx, 1)));
            int pad = dp(ctx, 3);
            setPadding(pad, pad, pad, pad);

            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView tv = text(ctx, labels[i], 12, p.MUTED, false);
                tv.setSingleLine(true);
                tv.setGravity(Gravity.CENTER);
                tv.setPadding(dp(ctx, 12), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5));
                tv.setOnClickListener(v -> {
                    setSelectedIndex(idx);
                    if (onSelect != null) onSelect.onSelect(idx);
                });
                items[i] = tv;
                addView(tv, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            }
            setSelectedIndex(activeIdx);
        }

        void setSelectedIndex(int activeIdx) {
            Context ctx = getContext();
            for (int i = 0; i < items.length; i++) {
                boolean sel = (i == activeIdx);
                items[i].setTextColor(sel ? p.FG : p.MUTED);
                items[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                items[i].setBackground(sel
                        ? roundBg(p.CARD_ELEVATED, dp(ctx, 6), p.EDGE, dp(ctx, 1))
                        : null);
            }
        }
    }

    static SegmentedBar segmentedControl(Context ctx, ThemePalette p, String[] labels, int activeIdx, IntCallback onSelect) {
        return new SegmentedBar(ctx, p, labels, activeIdx, onSelect);
    }

    /** Unified card top header with optional wireframe icon, title, subtitle, and trailing control. */
    static LinearLayout cardHeader(Context ctx, ThemePalette p, VectorIcon.Kind icon, String title, String subtitle, View trailing) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (icon != null) {
            ImageView iv = VectorIcon.view(ctx, icon, p.ACCENT, 18);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18));
            ilp.setMarginEnd(dp(ctx, 8));
            row.addView(iv, ilp);
        }
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(ctx, title, 14, p.FG, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = text(ctx, subtitle, 11, p.MUTED, false);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(sub, gapTop(ctx, 2));
        }
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (trailing != null) {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.setMarginStart(dp(ctx, 8));
            row.addView(trailing, tlp);
        }
        return row;
    }

    /** Monospace KPI summary card with accent dot/bar. */
    static LinearLayout kpiCard(Context ctx, ThemePalette p, String label, String valueMono, String sub, int accentColor) {
        LinearLayout card = panel(ctx, p);
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(dot(ctx, accentColor, 7, 6));
        TextView lbl = text(ctx, label, 11, p.MUTED, true);
        lbl.setSingleLine(true);
        top.addView(lbl);
        card.addView(top);

        TextView val = mono(ctx, valueMono, 18, p.FG);
        val.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        val.setSingleLine(true);
        val.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(val, gapTop(ctx, 6));

        if (sub != null && !sub.isEmpty()) {
            TextView subTv = text(ctx, sub, 11, p.MUTED, false);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(subTv, gapTop(ctx, 3));
        }
        return card;
    }

    /** Unified macOS list row with leading icon, title, monospace subtitle, and trailing widget. */
    static LinearLayout listTile(Context ctx, ThemePalette p, VectorIcon.Kind icon, String title, String subtitleMono, View trailing) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        row.setBackground(rippleBg(p.CARD, dp(ctx, 10), p.EDGE, dp(ctx, 1), p.ripple));
        if (icon != null) {
            ImageView iv = VectorIcon.view(ctx, icon, p.MUTED, 18);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18));
            ilp.setMarginEnd(dp(ctx, 10));
            row.addView(iv, ilp);
        }
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(ctx, title, 13, p.FG, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        if (subtitleMono != null && !subtitleMono.isEmpty()) {
            TextView sub = mono(ctx, subtitleMono, 11, p.MUTED);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(sub, gapTop(ctx, 2));
        }
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (trailing != null) {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.setMarginStart(dp(ctx, 8));
            row.addView(trailing, tlp);
        }
        return row;
    }

    /** macOS System Settings grouped section container (uppercase muted label + rounded card body). */
    static final class FormSection {
        final LinearLayout wrapper;
        final LinearLayout body;
        private final Context ctx;
        private final ThemePalette p;

        FormSection(Context ctx, ThemePalette p, String sectionTitle) {
            this.ctx = ctx;
            this.p = p;
            wrapper = new LinearLayout(ctx);
            wrapper.setOrientation(LinearLayout.VERTICAL);
            if (sectionTitle != null && !sectionTitle.isEmpty()) {
                TextView hdr = text(ctx, sectionTitle.toUpperCase(), 11, p.MUTED, true);
                hdr.setLetterSpacing(0.06f);
                hdr.setPadding(dp(ctx, 4), 0, dp(ctx, 4), dp(ctx, 6));
                wrapper.addView(hdr);
            }
            body = new LinearLayout(ctx);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setBackground(roundBg(p.CARD, dp(ctx, 12), p.EDGE, dp(ctx, 1)));
            body.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
            wrapper.addView(body, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        void addRow(View row) {
            if (body.getChildCount() > 0) {
                View d = divider(ctx, p, false);
                LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) d.getLayoutParams();
                dlp.topMargin = dp(ctx, 10);
                dlp.bottomMargin = dp(ctx, 10);
                body.addView(d, dlp);
            }
            body.addView(row);
        }
    }

    static FormSection formSection(Context ctx, ThemePalette p, String sectionTitle) {
        return new FormSection(ctx, p, sectionTitle);
    }

    private static final String SNACKBAR_TAG = "u39_snackbar";

    /** Lightweight bottom Snackbar (3s auto-dismiss) anchored inside a FrameLayout root. */
    static void showSnackbar(ViewGroup root, ThemePalette p, String msg, String actionLabel, Runnable onAction) {
        if (root == null || msg == null) return;
        Context ctx = root.getContext();
        View existing = root.findViewWithTag(SNACKBAR_TAG);
        if (existing != null) root.removeView(existing);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setTag(SNACKBAR_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(roundBg(p.CARD_ELEVATED, dp(ctx, 10), p.EDGE, dp(ctx, 1)));
        bar.setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10));
        bar.setElevation(dp(ctx, 6));

        TextView tv = text(ctx, msg, 13, p.FG, false);
        bar.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (actionLabel != null && onAction != null) {
            Button act = button(ctx, p, actionLabel, BtnStyle.GHOST, true);
            act.setTextColor(p.ACCENT);
            act.setTypeface(Typeface.DEFAULT_BOLD);
            act.setOnClickListener(v -> {
                root.removeView(bar);
                onAction.run();
            });
            bar.addView(act);
        }

        if (root instanceof FrameLayout) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(ctx, 36);
            lp.leftMargin = dp(ctx, 20);
            lp.rightMargin = dp(ctx, 20);
            root.addView(bar, lp);
        } else {
            root.addView(bar);
        }

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (bar.getParent() == root) root.removeView(bar);
        }, 3000);
    }

    static LinearLayout emptyState(Context ctx, ThemePalette p, String title, String subtitle, String actionLabel, View.OnClickListener onAction) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(ctx, 28), dp(ctx, 44), dp(ctx, 28), dp(ctx, 44));
        TextView t = text(ctx, title, 16, p.FG, true);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = text(ctx, subtitle, 13, p.MUTED, false);
            sub.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(ctx, 6);
            box.addView(sub, slp);
        }
        if (actionLabel != null && onAction != null) {
            Button b = button(ctx, p, actionLabel, BtnStyle.PRIMARY, false);
            b.setOnClickListener(onAction);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(ctx, 14);
            box.addView(b, blp);
        }
        return box;
    }

    enum PageState { LOADING, EMPTY, READY, PARTIAL, STALE, ERROR, OFFLINE }

    static LinearLayout pageStateBanner(Context ctx, ThemePalette p, PageState state,
                                        String message, String actionLabel, View.OnClickListener onAction) {
        int color;
        String badgeText;
        switch (state) {
            case LOADING: color = p.INFO; badgeText = "加载中"; break;
            case PARTIAL: color = p.WARN; badgeText = "部分可用"; break;
            case STALE: color = p.WARN; badgeText = "待刷新"; break;
            case ERROR: color = p.ERROR; badgeText = "异常"; break;
            case OFFLINE: color = p.MUTED; badgeText = "离线"; break;
            case READY: color = p.SUCCESS; badgeText = "就绪"; break;
            default: color = p.MUTED; badgeText = "空"; break;
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        box.setBackground(roundBg(withAlpha(color, p.dark ? 28 : 18), dp(ctx, 12), withAlpha(color, 110), dp(ctx, 1)));
        box.addView(badge(ctx, badgeText, color, withAlpha(color, 36)), gapEnd(ctx, 8));
        box.addView(text(ctx, message, 12, p.FG, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (actionLabel != null && onAction != null) {
            Button b = button(ctx, p, actionLabel, BtnStyle.SECONDARY, true);
            b.setOnClickListener(onAction);
            box.addView(b);
        }
        return box;
    }

    static LinearLayout.LayoutParams gapEnd(Context ctx, int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(ctx, dpVal));
        return lp;
    }

    static LinearLayout.LayoutParams gapTop(Context ctx, int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, dpVal);
        return lp;
    }

    static LinearLayout.LayoutParams gapBottom(Context ctx, int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, dpVal);
        return lp;
    }
}
