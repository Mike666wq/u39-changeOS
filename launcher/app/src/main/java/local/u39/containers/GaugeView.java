package local.u39.containers;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Custom Canvas 240-degree circular instrument dial gauge for the Overview resource dashboard.
 * Pure Android SDK (API 30+), zero external dependencies, supports light/dark ThemePalette and smooth animations.
 */
final class GaugeView extends View {
    private static final float START_ANGLE = 150f;
    private static final float SWEEP_ANGLE = 240f;

    private final ThemePalette p;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private String title = "";
    private String valueText = "--";
    private String subText = "";
    private float targetPct = 0f;
    private float displayPct = 0f;
    private boolean autoColor = true;
    private int customColor = 0;
    private boolean activeState = true;
    private ValueAnimator animator;

    GaugeView(Context context, ThemePalette p, String title) {
        super(context);
        this.p = p;
        this.title = title == null ? "" : title;

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setColor(UiKit.withAlpha(p.FG, p.dark ? 34 : 26));

        tickPaint.setStyle(Paint.Style.STROKE);
        tickPaint.setStrokeCap(Paint.Cap.ROUND);
        tickPaint.setColor(UiKit.withAlpha(p.MUTED, p.dark ? 95 : 80));

        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setColor(p.ACCENT);

        valuePaint.setColor(p.FG);
        valuePaint.setTextAlign(Paint.Align.CENTER);
        valuePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        subPaint.setColor(p.MUTED);
        subPaint.setTextAlign(Paint.Align.CENTER);
        subPaint.setTypeface(Typeface.MONOSPACE);

        titlePaint.setColor(p.FG);
        titlePaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
    }

    void setData(float pct, String valueText, String subText, boolean autoColor, int customColor, boolean active) {
        float clamped = Math.max(0f, Math.min(100f, pct));
        this.valueText = valueText == null ? "--" : valueText;
        this.subText = subText == null ? "" : subText;
        this.autoColor = autoColor;
        this.customColor = customColor;
        this.activeState = active;

        if (Math.abs(clamped - targetPct) > 0.4f) {
            targetPct = clamped;
            if (animator != null) animator.cancel();
            animator = ValueAnimator.ofFloat(displayPct, targetPct);
            animator.setDuration(360);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(a -> {
                displayPct = (float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        } else {
            targetPct = clamped;
            displayPct = clamped;
            invalidate();
        }
    }

    private int resolveArcColor(float pct) {
        if (!activeState) return UiKit.withAlpha(p.MUTED, 110);
        if (!autoColor && customColor != 0) return customColor;
        if (pct >= 82f) return p.ERROR;
        if (pct >= 60f) return p.WARN;
        return p.ACCENT;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int wMode = MeasureSpec.getMode(widthMeasureSpec);
        int wSize = MeasureSpec.getSize(widthMeasureSpec);
        int desiredW = UiKit.dp(getContext(), 132);
        int width = wMode == MeasureSpec.UNSPECIFIED ? desiredW : wSize;
        int height = Math.max(UiKit.dp(getContext(), 126), (int) (width * 0.88f));
        int maxH = UiKit.dp(getContext(), 168);
        if (height > maxH) height = maxH;
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float padTop = UiKit.dp(getContext(), 10);
        float titleArea = UiKit.dp(getContext(), 22);
        float availH = h - padTop - titleArea;
        float dia = Math.min(w - UiKit.dp(getContext(), 18), availH * 1.06f);
        if (dia < UiKit.dp(getContext(), 64)) dia = UiKit.dp(getContext(), 64);
        float r = dia / 2f;
        float cx = w / 2f;
        float cy = padTop + r + (availH - dia * 0.88f) * 0.35f;

        float stroke = Math.max(UiKit.dp(getContext(), 7), dia * 0.105f);
        trackPaint.setStrokeWidth(stroke);
        arcPaint.setStrokeWidth(stroke);
        arcPaint.setColor(resolveArcColor(displayPct));

        float inset = stroke / 2f;
        arcRect.set(cx - r + inset, cy - r + inset, cx + r - inset, cy + r - inset);

        // Background track
        canvas.drawArc(arcRect, START_ANGLE, SWEEP_ANGLE, false, trackPaint);

        // Subtle outer scale ticks (0, 20, 40, 60, 80, 100%)
        tickPaint.setStrokeWidth(Math.max(1.5f, UiKit.dp(getContext(), 1)));
        float tickOuter = r - stroke * 1.25f;
        float tickInner = tickOuter - Math.max(4f, dia * 0.045f);
        for (int i = 0; i <= 5; i++) {
            double rad = Math.toRadians(START_ANGLE + (SWEEP_ANGLE * i / 5f));
            float cos = (float) Math.cos(rad);
            float sin = (float) Math.sin(rad);
            canvas.drawLine(cx + cos * tickInner, cy + sin * tickInner,
                    cx + cos * tickOuter, cy + sin * tickOuter, tickPaint);
        }

        // Progress arc
        float sweep = SWEEP_ANGLE * (displayPct / 100f);
        if (sweep > 0.5f) {
            canvas.drawArc(arcRect, START_ANGLE, sweep, false, arcPaint);
        }

        // Value text in center
        float valSize = Math.max(UiKit.dp(getContext(), 15), dia * 0.21f);
        valuePaint.setTextSize(valSize);
        valuePaint.setColor(activeState ? p.FG : p.MUTED);
        float valY = cy + valSize * 0.20f;
        canvas.drawText(valueText, cx, valY, valuePaint);

        // Subtitle inside bottom arc opening
        if (!subText.isEmpty()) {
            float subSize = Math.max(UiKit.dp(getContext(), 9), Math.min(UiKit.dp(getContext(), 11), dia * 0.095f));
            subPaint.setTextSize(subSize);
            canvas.drawText(trim(subText, 18), cx, cy + r * 0.56f, subPaint);
        }

        // Title at bottom
        float titleSize = Math.max(UiKit.dp(getContext(), 11), Math.min(UiKit.dp(getContext(), 13), dia * 0.115f));
        titlePaint.setTextSize(titleSize);
        canvas.drawText(title, cx, h - UiKit.dp(getContext(), 6), titlePaint);
    }

    private static String trim(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
