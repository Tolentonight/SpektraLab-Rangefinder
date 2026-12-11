package app.spektralab;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;

/**
 * Halftone dots: a restrained grid of small dots, drawn over a panel
 * background. Used by the Pop skin (TactileTheme.panelPattern) on the
 * camera page's finder housing -- the dots are a print texture, not a
 * wallpaper, so the spacing is wide (16dp) and the dots are small
 * (1.3dp radius) and faint (black at ~10% alpha). Rows are offset by
 * half a step, the classic staggered halftone layout.
 */
public class HalftoneDotsDrawable extends Drawable {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float spacingPx;
    private final float radiusPx;

    /** @param dotColor the dots' colour (alpha included, e.g. black
     *  at ~10%: 0x1A000000). @param spacingDp distance between dot
     *  centres. @param radiusDp dot radius. */
    public HalftoneDotsDrawable(android.content.Context ctx,
            int dotColor, float spacingDp, float radiusDp) {
        final float density =
                ctx.getResources().getDisplayMetrics().density;
        spacingPx = spacingDp * density;
        radiusPx = radiusDp * density;
        paint.setColor(dotColor);
        paint.setStyle(Paint.Style.FILL);
    }

    @Override
    public void draw(Canvas canvas) {
        if (spacingPx <= 0 || radiusPx <= 0) return;
        final android.graphics.Rect b = getBounds();
        if (b.isEmpty()) return;
        int row = 0;
        for (float y = b.top + spacingPx / 2f; y < b.bottom;
                y += spacingPx, row++) {
            final float xOff = (row % 2 == 0) ? 0f : spacingPx / 2f;
            for (float x = b.left + spacingPx / 2f + xOff; x < b.right;
                    x += spacingPx) {
                canvas.drawCircle(x, y, radiusPx, paint);
            }
        }
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }

    /** dp helper for callers that draw their own dots. */
    public static float dp(android.content.Context ctx, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics());
    }
}
