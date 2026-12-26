package local.u39.containers;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;
import android.widget.LinearLayout;

/**
 * v7.0 Pure-Canvas wireframe vector icon library (zero external image assets).
 * Renders crisp 1.6dp rounded-cap SF-Symbols-inspired operational icons.
 */
final class VectorIcon {

    enum Kind {
        DASHBOARD,
        COMPUTE,
        TERMINAL,
        STORAGE,
        NETWORK,
        SETTINGS,
        PLAY,
        STOP,
        RESTART,
        LOGS,
        QR,
        SEARCH,
        PLUS,
        CLOSE,
        FOLDER,
        FILE,
        SHIELD,
        BACKUP,
        BELL,
        CHEVRON_RIGHT,
        LAB,
        NOTES
    }

    static int iconCount() {
        return Kind.values().length;
    }

    static Drawable drawable(Context ctx, Kind kind, int color, int sizeDp) {
        int px = UiKit.dp(ctx, sizeDp);
        float strokePx = Math.max(1.5f, ctx.getResources().getDisplayMetrics().density * 1.6f);
        return new IconDrawable(kind, color, px, strokePx);
    }

    static ImageView view(Context ctx, Kind kind, int color, int sizeDp) {
        ImageView iv = new ImageView(ctx);
        int px = UiKit.dp(ctx, sizeDp);
        iv.setImageDrawable(drawable(ctx, kind, color, sizeDp));
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        return iv;
    }

    private static final class IconDrawable extends Drawable {
        private final Kind kind;
        private final int sizePx;
        private final Paint paint;
        private final Paint fillPaint;
        private final Path path = new Path();
        private final RectF rect = new RectF();

        IconDrawable(Kind kind, int color, int sizePx, float strokePx) {
            this.kind = kind;
            this.sizePx = sizePx;
            this.paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.paint.setStyle(Paint.Style.STROKE);
            this.paint.setColor(color);
            this.paint.setStrokeWidth(strokePx);
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            this.paint.setStrokeJoin(Paint.Join.ROUND);

            this.fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.fillPaint.setStyle(Paint.Style.FILL);
            this.fillPaint.setColor(color);
        }

        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); fillPaint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); fillPaint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            float w = b.width() > 0 ? b.width() : sizePx;
            float h = b.height() > 0 ? b.height() : sizePx;
            float s = Math.min(w, h);
            float ox = b.left + (w - s) * 0.5f;
            float oy = b.top + (h - s) * 0.5f;
            float u = s / 24f; // 24x24 virtual grid

            c.save();
            c.translate(ox, oy);
            path.reset();

            switch (kind) {
                case DASHBOARD:
                    // 2x2 rounded grid
                    drawRoundRect(c, 3 * u, 3 * u, 10.5f * u, 10.5f * u, 2 * u);
                    drawRoundRect(c, 13.5f * u, 3 * u, 21 * u, 10.5f * u, 2 * u);
                    drawRoundRect(c, 3 * u, 13.5f * u, 10.5f * u, 21 * u, 2 * u);
                    drawRoundRect(c, 13.5f * u, 13.5f * u, 21 * u, 21 * u, 2 * u);
                    break;
                case COMPUTE:
                    // Isometric container cube
                    path.moveTo(12 * u, 2.5f * u);
                    path.lineTo(20.5f * u, 7.2f * u);
                    path.lineTo(20.5f * u, 16.8f * u);
                    path.lineTo(12 * u, 21.5f * u);
                    path.lineTo(3.5f * u, 16.8f * u);
                    path.lineTo(3.5f * u, 7.2f * u);
                    path.close();
                    c.drawPath(path, paint);
                    c.drawLine(3.5f * u, 7.2f * u, 12 * u, 12 * u, paint);
                    c.drawLine(20.5f * u, 7.2f * u, 12 * u, 12 * u, paint);
                    c.drawLine(12 * u, 12 * u, 12 * u, 21.5f * u, paint);
                    break;
                case TERMINAL:
                    drawRoundRect(c, 2.5f * u, 4 * u, 21.5f * u, 20 * u, 2.5f * u);
                    path.moveTo(6.5f * u, 9.5f * u);
                    path.lineTo(10 * u, 12.5f * u);
                    path.lineTo(6.5f * u, 15.5f * u);
                    c.drawPath(path, paint);
                    c.drawLine(12 * u, 15.5f * u, 17 * u, 15.5f * u, paint);
                    break;
                case STORAGE:
                    // Stacked disk cylinder
                    rect.set(4 * u, 3.5f * u, 20 * u, 8.5f * u);
                    c.drawOval(rect, paint);
                    c.drawLine(4 * u, 6 * u, 4 * u, 18 * u, paint);
                    c.drawLine(20 * u, 6 * u, 20 * u, 18 * u, paint);
                    rect.set(4 * u, 9.5f * u, 20 * u, 14.5f * u);
                    c.drawArc(rect, 0, 180, false, paint);
                    rect.set(4 * u, 15.5f * u, 20 * u, 20.5f * u);
                    c.drawArc(rect, 0, 180, false, paint);
                    break;
                case NETWORK:
                    // Globe with meridian & equator
                    c.drawCircle(12 * u, 12 * u, 9 * u, paint);
                    c.drawLine(3 * u, 12 * u, 21 * u, 12 * u, paint);
                    rect.set(8 * u, 3 * u, 16 * u, 21 * u);
                    c.drawOval(rect, paint);
                    break;
                case SETTINGS:
                    // Sliders (3 horizontal bars with knobs)
                    c.drawLine(3 * u, 6.5f * u, 21 * u, 6.5f * u, paint);
                    c.drawLine(3 * u, 12 * u, 21 * u, 12 * u, paint);
                    c.drawLine(3 * u, 17.5f * u, 21 * u, 17.5f * u, paint);
                    c.drawCircle(8.5f * u, 6.5f * u, 2.2f * u, fillPaint);
                    c.drawCircle(15.5f * u, 12 * u, 2.2f * u, fillPaint);
                    c.drawCircle(10 * u, 17.5f * u, 2.2f * u, fillPaint);
                    break;
                case PLAY:
                    path.moveTo(7 * u, 4.5f * u);
                    path.lineTo(19.5f * u, 12 * u);
                    path.lineTo(7 * u, 19.5f * u);
                    path.close();
                    c.drawPath(path, paint);
                    break;
                case STOP:
                    drawRoundRect(c, 5.5f * u, 5.5f * u, 18.5f * u, 18.5f * u, 2.2f * u);
                    break;
                case RESTART:
                    rect.set(4.5f * u, 4.5f * u, 19.5f * u, 19.5f * u);
                    c.drawArc(rect, -60, 290, false, paint);
                    path.moveTo(15.5f * u, 3.5f * u);
                    path.lineTo(19.5f * u, 5.5f * u);
                    path.lineTo(16.8f * u, 9 * u);
                    c.drawPath(path, paint);
                    break;
                case LOGS:
                    drawRoundRect(c, 4 * u, 3 * u, 20 * u, 21 * u, 2 * u);
                    c.drawLine(7.5f * u, 8 * u, 16.5f * u, 8 * u, paint);
                    c.drawLine(7.5f * u, 12 * u, 16.5f * u, 12 * u, paint);
                    c.drawLine(7.5f * u, 16 * u, 13.5f * u, 16 * u, paint);
                    break;
                case QR:
                    drawRoundRect(c, 3.5f * u, 3.5f * u, 10 * u, 10 * u, 1.2f * u);
                    drawRoundRect(c, 14 * u, 3.5f * u, 20.5f * u, 10 * u, 1.2f * u);
                    drawRoundRect(c, 3.5f * u, 14 * u, 10 * u, 20.5f * u, 1.2f * u);
                    c.drawRect(14 * u, 14 * u, 17 * u, 17 * u, fillPaint);
                    c.drawRect(18 * u, 18 * u, 20.5f * u, 20.5f * u, fillPaint);
                    break;
                case SEARCH:
                    c.drawCircle(10.5f * u, 10.5f * u, 6.5f * u, paint);
                    c.drawLine(15.3f * u, 15.3f * u, 20.5f * u, 20.5f * u, paint);
                    break;
                case PLUS:
                    c.drawLine(12 * u, 5 * u, 12 * u, 19 * u, paint);
                    c.drawLine(5 * u, 12 * u, 19 * u, 12 * u, paint);
                    break;
                case CLOSE:
                    c.drawLine(6 * u, 6 * u, 18 * u, 18 * u, paint);
                    c.drawLine(18 * u, 6 * u, 6 * u, 18 * u, paint);
                    break;
                case FOLDER:
                    path.moveTo(3 * u, 6.5f * u);
                    path.lineTo(9.5f * u, 6.5f * u);
                    path.lineTo(11.5f * u, 8.8f * u);
                    path.lineTo(21 * u, 8.8f * u);
                    path.lineTo(21 * u, 18.5f * u);
                    path.lineTo(3 * u, 18.5f * u);
                    path.close();
                    c.drawPath(path, paint);
                    break;
                case FILE:
                    path.moveTo(5.5f * u, 3 * u);
                    path.lineTo(14.5f * u, 3 * u);
                    path.lineTo(18.5f * u, 7 * u);
                    path.lineTo(18.5f * u, 21 * u);
                    path.lineTo(5.5f * u, 21 * u);
                    path.close();
                    c.drawPath(path, paint);
                    path.reset();
                    path.moveTo(14.5f * u, 3 * u);
                    path.lineTo(14.5f * u, 7 * u);
                    path.lineTo(18.5f * u, 7 * u);
                    c.drawPath(path, paint);
                    break;
                case SHIELD:
                    path.moveTo(12 * u, 2.8f * u);
                    path.lineTo(19.5f * u, 6 * u);
                    path.lineTo(19.5f * u, 12.2f * u);
                    path.quadTo(19.5f * u, 18 * u, 12 * u, 21.2f * u);
                    path.quadTo(4.5f * u, 18 * u, 4.5f * u, 12.2f * u);
                    path.lineTo(4.5f * u, 6 * u);
                    path.close();
                    c.drawPath(path, paint);
                    break;
                case BACKUP:
                    // Archive box with down arrow
                    drawRoundRect(c, 3.5f * u, 4.5f * u, 20.5f * u, 19.5f * u, 2.2f * u);
                    c.drawLine(12 * u, 8 * u, 12 * u, 15.5f * u, paint);
                    path.moveTo(8.8f * u, 12.5f * u);
                    path.lineTo(12 * u, 15.8f * u);
                    path.lineTo(15.2f * u, 12.5f * u);
                    c.drawPath(path, paint);
                    break;
                case BELL:
                    path.moveTo(18 * u, 16 * u);
                    path.lineTo(6 * u, 16 * u);
                    path.lineTo(7.2f * u, 13.5f * u);
                    path.lineTo(7.2f * u, 9.5f * u);
                    rect.set(7.2f * u, 4.5f * u, 16.8f * u, 14.1f * u);
                    path.arcTo(rect, 180, 180, false);
                    path.lineTo(16.8f * u, 13.5f * u);
                    path.close();
                    c.drawPath(path, paint);
                    c.drawCircle(12 * u, 19.2f * u, 1.4f * u, fillPaint);
                    break;
                case CHEVRON_RIGHT:
                    path.moveTo(9 * u, 6 * u);
                    path.lineTo(15.5f * u, 12 * u);
                    path.lineTo(9 * u, 18 * u);
                    c.drawPath(path, paint);
                    break;
                case LAB:
                    // Erlenmeyer flask wireframe on 24x24 grid
                    c.drawLine(8.5f * u, 3.5f * u, 15.5f * u, 3.5f * u, paint);
                    path.moveTo(10 * u, 3.5f * u);
                    path.lineTo(10 * u, 9.2f * u);
                    path.lineTo(4.6f * u, 18.4f * u);
                    path.quadTo(3.8f * u, 20.2f * u, 5.8f * u, 20.5f * u);
                    path.lineTo(18.2f * u, 20.5f * u);
                    path.quadTo(20.2f * u, 20.2f * u, 19.4f * u, 18.4f * u);
                    path.lineTo(14 * u, 9.2f * u);
                    path.lineTo(14 * u, 3.5f * u);
                    c.drawPath(path, paint);
                    c.drawLine(7.4f * u, 15 * u, 16.6f * u, 15 * u, paint);
                    c.drawCircle(11 * u, 17.6f * u, 1.0f * u, fillPaint);
                    break;
                case NOTES:
                    // Notebook / knowledge base wireframe on 24x24 grid
                    drawRoundRect(c, 4.5f * u, 3 * u, 19.5f * u, 21 * u, 2 * u);
                    c.drawLine(8.5f * u, 3 * u, 8.5f * u, 21 * u, paint);
                    c.drawLine(11 * u, 8 * u, 16.5f * u, 8 * u, paint);
                    c.drawLine(11 * u, 12 * u, 16.5f * u, 12 * u, paint);
                    c.drawLine(11 * u, 16 * u, 14.5f * u, 16 * u, paint);
                    break;
            }
            c.restore();
        }

        private void drawRoundRect(Canvas c, float l, float t, float r, float b, float rad) {
            rect.set(l, t, r, b);
            c.drawRoundRect(rect, rad, rad, paint);
        }
    }
}
