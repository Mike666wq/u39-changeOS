package local.u39.containers;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * v7.0-M1 macOS-style right-side Inspector Drawer (landscape) / 82% BottomSheet (portrait).
 * Eliminates modal AlertDialog interruptions and adapts cleanly on orientation changes.
 */
final class InspectorDrawer extends FrameLayout {
    private final ThemePalette p;
    private final View scrim;
    private final LinearLayout sheet;
    private final View edgeLine;
    private final TextView titleTv;
    private final TextView subtitleTv;
    private final FrameLayout bodyHost;
    private boolean open;
    private Runnable onCloseListener;

    InspectorDrawer(Context ctx, ThemePalette p) {
        super(ctx);
        this.p = p;
        setVisibility(View.GONE);
        setClickable(true);
        setFocusable(true);

        scrim = new View(ctx);
        scrim.setBackgroundColor(p.dark ? 0x88000000 : 0x55000000);
        scrim.setOnClickListener(v -> close());
        addView(scrim, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);

        // Top accent / border line (repurposed on portrait vs landscape)
        edgeLine = new View(ctx);
        edgeLine.setBackgroundColor(p.EDGE);

        // Header
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(UiKit.dp(ctx, 16), UiKit.dp(ctx, 14), UiKit.dp(ctx, 12), UiKit.dp(ctx, 12));

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleTv = UiKit.text(ctx, "", 15, p.FG, true);
        titleTv.setSingleLine(true);
        subtitleTv = UiKit.mono(ctx, "", 11, p.MUTED);
        subtitleTv.setSingleLine(true);
        titleCol.addView(titleTv);
        titleCol.addView(subtitleTv, UiKit.gapTop(ctx, 2));
        header.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout closeBtn = new FrameLayout(ctx);
        int csz = UiKit.dp(ctx, 32);
        closeBtn.setBackground(UiKit.rippleBg(UiKit.withAlpha(p.EDGE, p.dark ? 90 : 120), UiKit.dp(ctx, 16), 0, 0, p.ripple));
        ImageView closeIcon = VectorIcon.view(ctx, VectorIcon.Kind.CLOSE, p.FG, 16);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(UiKit.dp(ctx, 16), UiKit.dp(ctx, 16), Gravity.CENTER);
        closeBtn.addView(closeIcon, ilp);
        closeBtn.setOnClickListener(v -> close());
        header.addView(closeBtn, new LinearLayout.LayoutParams(csz, csz));

        sheet.addView(edgeLine, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 1)));
        sheet.addView(header);
        sheet.addView(UiKit.divider(ctx, p, false));

        bodyHost = new FrameLayout(ctx);
        sheet.addView(bodyHost, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        addView(sheet);
        applyLayoutForConfig();
    }

    /** Pure-logic width calculation for landscape inspector: min(400dp, 45% of screen width). */
    static int computeDrawerWidthPx(int screenWidthPx, int dp400Px) {
        if (screenWidthPx <= 0) return dp400Px;
        int maxAllowed = (int) (screenWidthPx * 0.45f);
        return Math.min(dp400Px, maxAllowed);
    }

    /** Pure-logic height calculation for portrait BottomSheet: 82% of screen height. */
    static int computeBottomSheetHeightPx(int screenHeightPx) {
        if (screenHeightPx <= 0) return 0;
        return (int) (screenHeightPx * 0.82f);
    }

    void applyLayoutForConfig() {
        Context ctx = getContext();
        boolean compact = UiKit.isCompact(ctx);
        int sw = ctx.getResources().getDisplayMetrics().widthPixels;
        int sh = ctx.getResources().getDisplayMetrics().heightPixels;
        LayoutParams slp;
        if (compact) {
            int h = computeBottomSheetHeightPx(sh);
            slp = new LayoutParams(LayoutParams.MATCH_PARENT, h > 0 ? h : LayoutParams.MATCH_PARENT);
            slp.gravity = Gravity.BOTTOM;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(p.CARD_ELEVATED);
            float r = UiKit.dp(ctx, 16);
            bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            bg.setStroke(UiKit.dp(ctx, 1), p.EDGE);
            sheet.setBackground(bg);
            edgeLine.setVisibility(View.GONE);
        } else {
            int w = computeDrawerWidthPx(sw, UiKit.dp(ctx, 400));
            slp = new LayoutParams(w, LayoutParams.MATCH_PARENT);
            slp.gravity = Gravity.END;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(p.CARD_ELEVATED);
            bg.setStroke(UiKit.dp(ctx, 1), p.EDGE);
            sheet.setBackground(bg);
            edgeLine.setVisibility(View.GONE);
        }
        sheet.setLayoutParams(slp);
    }

    void open(String title, String subtitleMono, View content) {
        open(title, subtitleMono, content, true, null);
    }

    void open(String title, String subtitleMono, View content, boolean wrapInScroll, Runnable onClose) {
        this.onCloseListener = onClose;
        titleTv.setText(title != null ? title : "");
        if (subtitleMono != null && !subtitleMono.isEmpty()) {
            subtitleTv.setText(subtitleMono);
            subtitleTv.setVisibility(View.VISIBLE);
        } else {
            subtitleTv.setVisibility(View.GONE);
        }
        bodyHost.removeAllViews();
        if (content != null) {
            if (wrapInScroll) {
                ScrollView sv = new ScrollView(getContext());
                sv.setFillViewport(true);
                sv.addView(content);
                bodyHost.addView(sv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            } else {
                bodyHost.addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            }
        }
        applyLayoutForConfig();
        open = true;
        setVisibility(View.VISIBLE);
        bringToFront();
    }

    void close() {
        if (!open) return;
        open = false;
        setVisibility(View.GONE);
        bodyHost.removeAllViews();
        if (onCloseListener != null) {
            Runnable cb = onCloseListener;
            onCloseListener = null;
            cb.run();
        }
    }

    boolean isOpen() {
        return open;
    }
}
