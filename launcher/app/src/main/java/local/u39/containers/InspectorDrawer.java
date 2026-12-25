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
 * v7.0-M3 macOS-style right-side Inspector Drawer (landscape) / 82% BottomSheet (portrait).
 * - Sticky bottom footer slot keeps Save/Deploy/Copy actions visible above soft keyboard.
 * - Monotonic sessionToken + targetId prevents stale async responses (e.g. container A logs)
 *   from overwriting a newer drawer session (container B).
 */
final class InspectorDrawer extends FrameLayout {
    private final ThemePalette p;
    private final View scrim;
    private final LinearLayout sheet;
    private final View edgeLine;
    private final TextView titleTv;
    private final TextView subtitleTv;
    private final FrameLayout bodyHost;
    private final View footerDivider;
    private final LinearLayout footerHost;
    private boolean open;
    private long sessionSeq = 0L;
    private long activeSessionToken = 0L;
    private String activeTargetId = "";
    private Runnable onCloseListener;
    private Runnable stateChangeListener;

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

        // v7.0-M3 Sticky Footer (stays pinned even when body scrolls or keyboard opens)
        footerDivider = UiKit.divider(ctx, p, false);
        footerDivider.setVisibility(View.GONE);
        sheet.addView(footerDivider);

        footerHost = new LinearLayout(ctx);
        footerHost.setOrientation(LinearLayout.HORIZONTAL);
        footerHost.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        footerHost.setBackgroundColor(p.SIDEBAR_BG);
        footerHost.setPadding(UiKit.dp(ctx, 14), UiKit.dp(ctx, 10), UiKit.dp(ctx, 14), UiKit.dp(ctx, 10));
        footerHost.setVisibility(View.GONE);
        sheet.addView(footerHost, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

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

    /** Pure-logic async anti-cross-talk guard for unit tests & runtime callbacks. */
    static boolean isSessionMatch(long activeToken, long callbackToken, boolean drawerOpen) {
        return drawerOpen && activeToken > 0L && activeToken == callbackToken;
    }

    /** Pure-logic targetId-aware guard. */
    static boolean isSessionMatch(long activeToken, String activeTarget,
                                  long callbackToken, String callbackTarget, boolean drawerOpen) {
        if (!isSessionMatch(activeToken, callbackToken, drawerOpen)) return false;
        if (callbackTarget == null || callbackTarget.isEmpty()) return true;
        return callbackTarget.equals(activeTarget);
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
            int w = computeDrawerWidthPx(sw, UiKit.dp(ctx, 420));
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

    long open(String title, String subtitleMono, View content) {
        return open("", title, subtitleMono, content, null, true, null);
    }

    long open(String title, String subtitleMono, View content, boolean wrapInScroll, Runnable onClose) {
        return open("", title, subtitleMono, content, null, wrapInScroll, onClose);
    }

    /**
     * Opens the drawer for a specific targetId with an optional sticky footer,
     * returning a monotonic sessionToken that async tasks must check via isSessionActive().
     */
    long open(String targetId, String title, String subtitleMono, View content,
              View footer, boolean wrapInScroll, Runnable onClose) {
        if (this.open && this.onCloseListener != null) {
            Runnable prev = this.onCloseListener;
            this.onCloseListener = null;
            prev.run();
        }
        this.sessionSeq++;
        this.activeSessionToken = this.sessionSeq;
        this.activeTargetId = targetId == null ? "" : targetId;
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

        setFooter(footer);
        applyLayoutForConfig();
        open = true;
        setVisibility(View.VISIBLE);
        bringToFront();
        if (stateChangeListener != null) stateChangeListener.run();
        return activeSessionToken;
    }

    void setFooter(View footer) {
        footerHost.removeAllViews();
        if (footer != null) {
            footerHost.addView(footer, new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            footerDivider.setVisibility(View.VISIBLE);
            footerHost.setVisibility(View.VISIBLE);
        } else {
            footerDivider.setVisibility(View.GONE);
            footerHost.setVisibility(View.GONE);
        }
    }

    boolean isSessionActive(long token) {
        return isSessionMatch(activeSessionToken, token, open);
    }

    boolean isSessionActive(long token, String targetId) {
        return isSessionMatch(activeSessionToken, activeTargetId, token, targetId, open);
    }

    long currentSessionToken() {
        return activeSessionToken;
    }

    String currentTargetId() {
        return activeTargetId;
    }

    String currentTitle() {
        return titleTv != null && titleTv.getText() != null ? titleTv.getText().toString() : "";
    }

    String currentSubtitle() {
        return subtitleTv != null && subtitleTv.getText() != null ? subtitleTv.getText().toString() : "";
    }

    void setStateChangeListener(Runnable r) {
        this.stateChangeListener = r;
    }

    void close() {
        if (!open) return;
        open = false;
        activeSessionToken = 0L;
        activeTargetId = "";
        setVisibility(View.GONE);
        bodyHost.removeAllViews();
        footerHost.removeAllViews();
        footerDivider.setVisibility(View.GONE);
        footerHost.setVisibility(View.GONE);
        if (onCloseListener != null) {
            Runnable cb = onCloseListener;
            onCloseListener = null;
            cb.run();
        }
        if (stateChangeListener != null) stateChangeListener.run();
    }

    boolean isOpen() {
        return open;
    }
}
