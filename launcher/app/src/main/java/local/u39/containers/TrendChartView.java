package local.u39.containers;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.*;

/**
 * 2.8 Lightweight native Android Canvas dual-series trend chart for MonitorUi:
 * - Series 1 (ACCENT): Guest Linux memory usage % (0..100%)
 * - Series 2 (WARN): Tablet battery temperature °C (15..65°C scaled to chart height)
 */
final class TrendChartView extends View {
    private final ThemePalette p;
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint memPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tempPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<StabilityTracker.Point> points = Collections.emptyList();

    TrendChartView(Context ctx, ThemePalette p) {
        super(ctx);
        this.p = p;
        float d = getResources().getDisplayMetrics().density;
        gridPaint.setColor(p.EDGE);
        gridPaint.setStrokeWidth(1f * d);
        textPaint.setColor(p.MUTED);
        textPaint.setTextSize(10f * d);
        memPaint.setColor(p.ACCENT);
        memPaint.setStyle(Paint.Style.STROKE);
        memPaint.setStrokeWidth(2.2f * d);
        tempPaint.setColor(p.WARN);
        tempPaint.setStyle(Paint.Style.STROKE);
        tempPaint.setStrokeWidth(2.2f * d);
    }

    void setPoints(List<StabilityTracker.Point> pts) {
        this.points = pts == null ? Collections.emptyList() : new ArrayList<>(pts);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float d = getResources().getDisplayMetrics().density;
        float padL = 36f * d, padR = 12f * d, padT = 18f * d, padB = 18f * d;
        float chartW = Math.max(1f, w - padL - padR);
        float chartH = Math.max(1f, h - padT - padB);

        // Horizontal grid lines (0%, 50%, 100%)
        for (int i = 0; i <= 2; i++) {
            float y = padT + chartH * (i / 2f);
            canvas.drawLine(padL, y, w - padR, y, gridPaint);
            String lbl = (100 - i * 50) + "%";
            canvas.drawText(lbl, 4f * d, y + 3f * d, textPaint);
        }

        // Legend
        canvas.drawText("■ 绿线: 客体内存(%)   ■ 橙线: 电池温度(15–65°C)   样本数: " + points.size(),
                padL, 12f * d, textPaint);

        if (points.size() < 2) {
            canvas.drawText("持续采样满 2 个点后自动绘制历史趋势曲线…", padL + 8f * d, padT + chartH * 0.55f, textPaint);
            return;
        }

        int n = points.size();
        Path memPath = new Path();
        Path tempPath = new Path();
        boolean memStarted = false;
        boolean tempStarted = false;

        for (int i = 0; i < n; i++) {
            StabilityTracker.Point pt = points.get(i);
            float x = padL + chartW * (i / (float) (n - 1));
            if (pt.guestMemPct >= 0) {
                float normM = Math.max(0f, Math.min(1f, (float) (pt.guestMemPct / 100.0)));
                float yM = padT + chartH * (1f - normM);
                if (!memStarted) { memPath.moveTo(x, yM); memStarted = true; }
                else memPath.lineTo(x, yM);
            }
            if (pt.batteryTempC > 0) {
                float normT = Math.max(0f, Math.min(1f, (float) ((pt.batteryTempC - 15.0) / 50.0)));
                float yT = padT + chartH * (1f - normT);
                if (!tempStarted) { tempPath.moveTo(x, yT); tempStarted = true; }
                else tempPath.lineTo(x, yT);
            }
        }
        if (memStarted) canvas.drawPath(memPath, memPaint);
        if (tempStarted) canvas.drawPath(tempPath, tempPaint);
    }
}
