package local.u39.containers;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import java.util.Locale;

/**
 * Smooth rolling area/line chart (ring buffer) for real-time metrics:
 * Host RAM %, UML RAM %, UML Load 1m, Battery Temp C.
 */
final class LiveTrendView extends View {
    private static final int MAX_SAMPLES = 100;

    private final ThemePalette p;
    private final String label;
    private final String unit;
    private final int color;
    private final float fixedMin;
    private final float fixedMax; // <= 0 means auto-scale
    private int heightDp = 98;

    private final float[] buf = new float[MAX_SAMPLES];
    private int count = 0;
    private int head = 0;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    LiveTrendView(Context context, ThemePalette p, String label, String unit, int color, float fixedMin, float fixedMax) {
        super(context);
        this.p = p;
        this.label = label;
        this.unit = unit;
        this.color = color;
        this.fixedMin = fixedMin;
        this.fixedMax = fixedMax;

        gridPaint.setColor(UiKit.withAlpha(p.FG, p.dark ? 26 : 18));
        gridPaint.setStrokeWidth(Math.max(1f, UiKit.dp(context, 1)));

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(UiKit.dp(context, 2));
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setColor(color);

        fillPaint.setStyle(Paint.Style.FILL);
        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(color);

        titlePaint.setColor(p.MUTED);
        titlePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        valPaint.setColor(p.FG);
        valPaint.setTextAlign(Paint.Align.RIGHT);
        valPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));

        axisPaint.setColor(UiKit.withAlpha(p.MUTED, 190));
        axisPaint.setTypeface(Typeface.MONOSPACE);
    }

    void addSample(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return;
        buf[head] = value;
        head = (head + 1) % MAX_SAMPLES;
        if (count < MAX_SAMPLES) count++;
        invalidate();
    }

    void setHeightDp(int dp) {
        this.heightDp = Math.max(40, dp);
        requestLayout();
    }

    void setSamples(double[] vals) {
        count = 0;
        head = 0;
        if (vals != null) {
            int start = Math.max(0, vals.length - MAX_SAMPLES);
            for (int i = start; i < vals.length; i++) {
                double d = vals[i];
                if (Double.isNaN(d) || Double.isInfinite(d)) continue;
                buf[head] = (float) d;
                head = (head + 1) % MAX_SAMPLES;
                if (count < MAX_SAMPLES) count++;
            }
        }
        invalidate();
    }

    void clearSamples() {
        count = 0;
        head = 0;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? UiKit.dp(getContext(), 220) : MeasureSpec.getSize(widthMeasureSpec);
        setMeasuredDimension(w, UiKit.dp(getContext(), heightDp));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float padX = UiKit.dp(getContext(), 6);
        float topY = UiKit.dp(getContext(), 24);
        float botY = h - UiKit.dp(getContext(), 10);
        float chartH = Math.max(UiKit.dp(getContext(), 32), botY - topY);
        float chartW = w - padX * 2f;

        titlePaint.setTextSize(UiKit.dp(getContext(), 11));
        valPaint.setTextSize(UiKit.dp(getContext(), 12));
        axisPaint.setTextSize(UiKit.dp(getContext(), 9));

        canvas.drawText(label, padX, UiKit.dp(getContext(), 14), titlePaint);

        // Horizontal grid lines (0%, 50%, 100%)
        for (int i = 0; i <= 2; i++) {
            float gy = topY + chartH * (i / 2f);
            canvas.drawLine(padX, gy, w - padX, gy, gridPaint);
        }

        if (count <= 0) {
            valPaint.setColor(p.MUTED);
            canvas.drawText("--", w - padX, UiKit.dp(getContext(), 14), valPaint);
            return;
        }
        valPaint.setColor(p.FG);

        float minV = fixedMax > fixedMin ? fixedMin : Float.MAX_VALUE;
        float maxV = fixedMax > fixedMin ? fixedMax : -Float.MAX_VALUE;
        float latest = 0f;
        for (int i = 0; i < count; i++) {
            int idx = (head - count + i + MAX_SAMPLES) % MAX_SAMPLES;
            float v = buf[idx];
            if (fixedMax <= fixedMin) {
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
            if (i == count - 1) latest = v;
        }
        if (fixedMax <= fixedMin) {
            float span = Math.max(1f, maxV - minV);
            minV = Math.max(0f, minV - span * 0.2f);
            maxV = maxV + span * 0.2f;
        }

        String fmt = (Math.abs(latest - Math.round(latest)) < 0.05f && !unit.contains("°") && !"".equals(unit))
                ? String.format(Locale.US, "%.0f%s", latest, unit)
                : String.format(Locale.US, "%.1f%s", latest, unit);
        canvas.drawText(fmt, w - padX, UiKit.dp(getContext(), 14), valPaint);

        linePath.reset();
        fillPath.reset();
        int denom = Math.max(1, count - 1);
        float lastX = padX, lastY = botY;
        for (int i = 0; i < count; i++) {
            int idx = (head - count + i + MAX_SAMPLES) % MAX_SAMPLES;
            float v = buf[idx];
            float t = (v - minV) / Math.max(0.001f, maxV - minV);
            t = Math.max(0f, Math.min(1f, t));
            float x = (count == 1) ? (padX + chartW / 2f) : (padX + chartW * (i / (float) denom));
            float y = botY - t * chartH;
            if (i == 0) {
                linePath.moveTo(x, y);
                fillPath.moveTo(x, botY);
                fillPath.lineTo(x, y);
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
            lastX = x;
            lastY = y;
        }
        if (count >= 2) {
            fillPath.lineTo(lastX, botY);
            fillPath.close();
            fillPaint.setShader(new LinearGradient(0, topY, 0, botY,
                    UiKit.withAlpha(color, p.dark ? 88 : 66),
                    UiKit.withAlpha(color, 4),
                    Shader.TileMode.CLAMP));
            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);
        }
        canvas.drawCircle(lastX, lastY, UiKit.dp(getContext(), 4), dotPaint);
        canvas.drawText(String.format(Locale.US, "%.0f", maxV), padX + 2, topY + UiKit.dp(getContext(), 9), axisPaint);
    }
}
