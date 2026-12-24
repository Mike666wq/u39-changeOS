package local.u39.containers;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Desktop-style UI primitives for U39 Docker 1.0. */
final class UiKit {
    enum BtnStyle { PRIMARY, SECONDARY, DANGER, GHOST, ACCENT_OUTLINE }

    static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    /** v6.8.0 Pure-logic responsive breakpoint: portrait or narrow (<720dp) switches to top-bar vertical shell. */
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
        return p.dark ? 0xff11161d : 0xffeef2f6;
    }

    static int headerBg(ThemePalette p) {
        return p.dark ? 0xff131922 : 0xfff8fafc;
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
        tv.setBackground(roundBg(bg, dp(ctx, 10), 0, 0));
        tv.setPadding(dp(ctx, 7), dp(ctx, 2), dp(ctx, 7), dp(ctx, 2));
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
        b.setPadding(dp(ctx, compact ? 8 : 14), dp(ctx, compact ? 4 : 6), dp(ctx, compact ? 8 : 14), dp(ctx, compact ? 4 : 6));
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        int r = dp(ctx, 6);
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
        e.setBackground(roundBg(p.BG, dp(ctx, 6), p.EDGE, dp(ctx, 1)));
        e.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        e.setSingleLine(true);
        return e;
    }

    static LinearLayout panel(Context ctx, ThemePalette p) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBg(p.CARD, dp(ctx, 10), p.EDGE, dp(ctx, 1)));
        int pad = dp(ctx, 14);
        box.setPadding(pad, pad, pad, pad);
        return box;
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
            case READY: color = p.ACCENT; badgeText = "就绪"; break;
            default: color = p.MUTED; badgeText = "空"; break;
        }
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        box.setBackground(roundBg(withAlpha(color, p.dark ? 28 : 18), dp(ctx, 10), withAlpha(color, 110), dp(ctx, 1)));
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
