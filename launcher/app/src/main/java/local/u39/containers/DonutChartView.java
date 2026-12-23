package local.u39.containers;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;

/**
 * Compact Donut / Ring composition chart with right-side legend.
 * Shows breakdowns such as 4 GB Host RAM (UML / Android Other / Free) or Disk Used/Free.
 */
final class DonutChartView extends View {
    private final ThemePalette p;
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerValPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint legendDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint legendTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint legendValPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private String centerVal = "--";
    private String centerSub = "";
    private float[] values = new float[0];
    private int[] colors = new int[0];
    private String[] labels = new String[0];
    private String[] valTexts = new String[0];

    DonutChartView(Context context, ThemePalette p) {
        super(context);
        this.p = p;
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeCap(Paint.Cap.BUTT);

        centerValPaint.setColor(p.FG);
        centerValPaint.setTextAlign(Paint.Align.CENTER);
        centerValPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        centerSubPaint.setColor(p.MUTED);
        centerSubPaint.setTextAlign(Paint.Align.CENTER);

        legendDotPaint.setStyle(Paint.Style.FILL);
        legendTextPaint.setColor(p.MUTED);
        legendValPaint.setColor(p.FG);
        legendValPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }

    void setData(String centerVal, String centerSub, float[] values, int[] colors, String[] labels, String[] valTexts) {
        this.centerVal = centerVal == null ? "--" : centerVal;
        this.centerSub = centerSub == null ? "" : centerSub;
        this.values = values == null ? new float[0] : values;
        this.colors = colors == null ? new int[0] : colors;
        this.labels = labels == null ? new String[0] : labels;
        this.valTexts = valTexts == null ? new String[0] : valTexts;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? UiKit.dp(getContext(), 280) : MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, UiKit.dp(getContext(), 116));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float dia = Math.min(h - UiKit.dp(getContext(), 14), UiKit.dp(getContext(), 98));
        float r = dia / 2f;
        float stroke = Math.max(UiKit.dp(getContext(), 10), dia * 0.17f);
        float cx = UiKit.dp(getContext(), 10) + r;
        float cy = h / 2f;
        arcPaint.setStrokeWidth(stroke);
        float inset = stroke / 2f;
        arcRect.set(cx - r + inset, cy - r + inset, cx + r - inset, cy + r - inset);

        float total = 0f;
        for (float v : values) if (v > 0f) total += v;

        if (total <= 0f) {
            arcPaint.setColor(UiKit.withAlpha(p.FG, p.dark ? 32 : 24));
            canvas.drawArc(arcRect, 0, 360, false, arcPaint);
        } else {
            float start = -90f;
            float gap = values.length > 1 ? 2.5f : 0f;
            for (int i = 0; i < values.length; i++) {
                float v = Math.max(0f, values[i]);
                if (v <= 0f) continue;
                float sweep = (v / total) * 360f;
                arcPaint.setColor(i < colors.length ? colors[i] : p.ACCENT);
                float drawSweep = Math.max(1f, sweep - gap);
                canvas.drawArc(arcRect, start, drawSweep, false, arcPaint);
                start += sweep;
            }
        }

        // Center text
        centerValPaint.setTextSize(UiKit.dp(getContext(), 14));
        canvas.drawText(centerVal, cx, cy + UiKit.dp(getContext(), 3), centerValPaint);
        if (!centerSub.isEmpty()) {
            centerSubPaint.setTextSize(UiKit.dp(getContext(), 10));
            canvas.drawText(centerSub, cx, cy + UiKit.dp(getContext(), 17), centerSubPaint);
        }

        // Right-side legend
        float lx = cx + r + UiKit.dp(getContext(), 16);
        int count = labels.length;
        if (count <= 0 || lx >= w - 10) return;
        float rowH = Math.min(UiKit.dp(getContext(), 28), (h - UiKit.dp(getContext(), 12)) / count);
        float startY = (h - rowH * count) / 2f + rowH * 0.52f;
        legendTextPaint.setTextSize(UiKit.dp(getContext(), 11));
        legendValPaint.setTextSize(UiKit.dp(getContext(), 11));
        for (int i = 0; i < count; i++) {
            float y = startY + i * rowH;
            legendDotPaint.setColor(i < colors.length ? colors[i] : p.ACCENT);
            canvas.drawCircle(lx + UiKit.dp(getContext(), 4), y - UiKit.dp(getContext(), 4),
                    UiKit.dp(getContext(), 4), legendDotPaint);
            canvas.drawText(labels[i], lx + UiKit.dp(getContext(), 14), y, legendTextPaint);
            String vt = i < valTexts.length ? valTexts[i] : "";
            canvas.drawText(vt, Math.min(w - UiKit.dp(getContext(), 4) - legendValPaint.measureText(vt),
                    lx + UiKit.dp(getContext(), 98)), y, legendValPaint);
        }
    }
}
