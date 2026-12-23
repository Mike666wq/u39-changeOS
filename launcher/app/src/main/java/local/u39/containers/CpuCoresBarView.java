package local.u39.containers;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import java.util.Arrays;

/**
 * Per-core vertical CPU bar spectrum widget.
 * Supports both Android host cores (cpu0..cpu7 frequency MHz + online state)
 * and UML guest vCPUs (cpu0..cpu3 real-time /proc/stat utilization %).
 */
final class CpuCoresBarView extends View {
    private final ThemePalette p;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private String[] labels = new String[0];
    private float[] pcts = new float[0];
    private String[] valTexts = new String[0];
    private boolean[] onlineFlags = new boolean[0];
    private int defaultActiveColor;

    CpuCoresBarView(Context context, ThemePalette p) {
        super(context);
        this.p = p;
        this.defaultActiveColor = p.ACCENT;

        trackPaint.setColor(UiKit.withAlpha(p.FG, p.dark ? 28 : 22));
        trackPaint.setStyle(Paint.Style.FILL);

        barPaint.setStyle(Paint.Style.FILL);
        dotPaint.setStyle(Paint.Style.FILL);

        labelPaint.setColor(p.MUTED);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.MONOSPACE);

        valPaint.setColor(p.FG);
        valPaint.setTextAlign(Paint.Align.CENTER);
        valPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }

    void setCores(String[] labels, float[] pcts, String[] valTexts, boolean[] onlineFlags, int baseColor) {
        this.labels = labels == null ? new String[0] : Arrays.copyOf(labels, labels.length);
        this.pcts = pcts == null ? new float[0] : Arrays.copyOf(pcts, pcts.length);
        this.valTexts = valTexts == null ? new String[0] : Arrays.copyOf(valTexts, valTexts.length);
        this.onlineFlags = onlineFlags == null ? new boolean[0] : Arrays.copyOf(onlineFlags, onlineFlags.length);
        if (baseColor != 0) this.defaultActiveColor = baseColor;
        invalidate();
    }

    private int colorFor(float pct, boolean online) {
        if (!online) return UiKit.withAlpha(p.MUTED, 70);
        if (pct >= 82f) return p.ERROR;
        if (pct >= 58f) return p.WARN;
        return defaultActiveColor;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? UiKit.dp(getContext(), 320) : MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, UiKit.dp(getContext(), 118));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int n = labels.length;
        if (n <= 0) return;

        float w = getWidth();
        float h = getHeight();
        float padX = UiKit.dp(getContext(), 4);
        float topArea = UiKit.dp(getContext(), 20);
        float botArea = UiKit.dp(getContext(), 24);
        float barAreaH = Math.max(UiKit.dp(getContext(), 40), h - topArea - botArea);

        float slotW = (w - padX * 2f) / n;
        float barW = Math.min(UiKit.dp(getContext(), 38), slotW * 0.62f);
        float radius = Math.min(UiKit.dp(getContext(), 6), barW * 0.35f);

        valPaint.setTextSize(UiKit.dp(getContext(), 10));
        labelPaint.setTextSize(UiKit.dp(getContext(), 10));

        for (int i = 0; i < n; i++) {
            float cx = padX + slotW * i + slotW / 2f;
            float left = cx - barW / 2f;
            float right = cx + barW / 2f;
            float top = topArea;
            float bottom = topArea + barAreaH;

            boolean online = i < onlineFlags.length && onlineFlags[i];
            float pct = i < pcts.length ? Math.max(0f, Math.min(100f, pcts[i])) : 0f;

            // Track background
            rect.set(left, top, right, bottom);
            canvas.drawRoundRect(rect, radius, radius, trackPaint);

            // Fill bar
            float fillH = online ? Math.max(UiKit.dp(getContext(), 4), barAreaH * (pct / 100f)) : UiKit.dp(getContext(), 3);
            barPaint.setColor(colorFor(pct, online));
            rect.set(left, bottom - fillH, right, bottom);
            canvas.drawRoundRect(rect, radius, radius, barPaint);

            // Top value text
            String vt = i < valTexts.length ? valTexts[i] : "--";
            valPaint.setColor(online ? p.FG : p.MUTED);
            canvas.drawText(vt, cx, top - UiKit.dp(getContext(), 5), valPaint);

            // Bottom online dot + core label
            float dotY = bottom + UiKit.dp(getContext(), 12);
            dotPaint.setColor(online ? colorFor(pct, true) : UiKit.withAlpha(p.MUTED, 90));
            canvas.drawCircle(cx - UiKit.dp(getContext(), 14), dotY - UiKit.dp(getContext(), 4),
                    UiKit.dp(getContext(), 3), dotPaint);
            canvas.drawText(labels[i], cx + UiKit.dp(getContext(), 3), dotY, labelPaint);
        }
    }
}
