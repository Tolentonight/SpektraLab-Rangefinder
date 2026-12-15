package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * Console 2001 skin art: the three surfaces of the preset, drawn
 * with plain Canvas gradients (no bitmaps, no shadow layers).
 *
 * <ul>
 *   <li>CHASSIS: the beveled brushed-metal body plate -- diagonal
 *       periwinkle gradient (#BCC8F2 -> #93A5DC -> #C9D3F6 ->
 *       #8296D2), fine vertical brushing, a white top-left bevel
 *       light and an indigo bottom-right bevel shade, border
 *       #5D6FB4. Used as the camera page root background.</li>
 *   <li>METAL: a raised metal plate/button (#D5DDF9 -> #A9B9E8 ->
 *       #8EA2DA) with the same bevel language. Unselected controls
 *       on this skin.</li>
 *   <li>CARBON: the carbon-black halftone plate (#262A35 ->
 *       #14161D, staggered white dots at low alpha, near-black
 *       border, top highlight). Selected states, the top status
 *       bar, the viewfinder bezel and the LED windows.</li>
 * </ul>
 *
 * <p>The static draw* helpers let the tactile views paint the same
 * surfaces inside their own onDraw (segmented control, engine
 * switch, EV dial, count window) without allocating a Drawable per
 * frame. All drawing is UI-thread only; the shared Paint/Path/RectF
 * scratch objects are reused and never retained across calls.
 *
 * <p>Amber is deliberately absent here: it is wayfinding only
 * (selected text, frame/level/focus lines, EV index, LED digits,
 * shutter centre) and the views that own those elements draw it.
 */
public class Console2001Drawable extends Drawable {

    public static final int CHASSIS = 0;
    public static final int METAL = 1;
    public static final int CARBON = 2;

    private final int kind;
    private final float radiusPx;
    private final float density;
    /** Corner screws (viewfinder bezel only; the page chassis is too
     *  crowded at its corners -- status icons above, deck below). */
    private final boolean screws;
    private int alpha = 255;

    private static final Paint PAINT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path CLIP = new Path();
    private static final RectF TMP = new RectF();
    private static final RectF INSET = new RectF();

    public Console2001Drawable(Context ctx, int kind, float radiusDp) {
        this(ctx, kind, radiusDp, false);
    }

    public Console2001Drawable(Context ctx, int kind, float radiusDp,
            boolean screws) {
        this.kind = kind;
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.radiusPx = radiusDp * density;
        this.screws = screws;
    }

    @Override
    public void draw(Canvas canvas) {
        final Rect b = getBounds();
        if (b.isEmpty()) return;
        TMP.set(b);
        final int save = alpha < 255
                ? canvas.saveLayerAlpha(TMP, alpha) : canvas.save();
        switch (kind) {
            case METAL:
                drawMetal(canvas, TMP, radiusPx, density);
                break;
            case CARBON:
                drawCarbon(canvas, TMP, radiusPx, density);
                if (screws) {
                    final float inset = 9f * density;
                    final float r = 3.2f * density;
                    drawScrew(canvas, b.left + inset, b.top + inset, r);
                    drawScrew(canvas, b.right - inset, b.top + inset, r);
                    drawScrew(canvas, b.left + inset, b.bottom - inset, r);
                    drawScrew(canvas, b.right - inset, b.bottom - inset, r);
                }
                break;
            default:
                drawChassis(canvas, TMP, density);
                break;
        }
        canvas.restoreToCount(save);
    }

    @Override
    public void setAlpha(int alpha) {
        this.alpha = alpha;
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        // Fixed palette by design; nothing to tint.
    }

    @Override
    public int getOpacity() {
        return alpha < 255 ? PixelFormat.TRANSLUCENT : PixelFormat.OPAQUE;
    }

    // ------------------------------------------------------------------
    // Surfaces. Each helper clips to its own rounded rect and leaves
    // the canvas state as it found it.
    // ------------------------------------------------------------------

    /** The page body: diagonal periwinkle gradient, vertical
     *  brushing, bevel light top-left / shade bottom-right. */
    public static void drawChassis(Canvas canvas, RectF r, float density) {
        PAINT.setStyle(Paint.Style.FILL);
        PAINT.setShader(new LinearGradient(r.left, r.top, r.right,
                r.bottom,
                new int[]{0xFFBCC8F2, 0xFF93A5DC, 0xFFC9D3F6, 0xFF8296D2,
                        0xFFA7B6E6},
                new float[]{0f, 0.34f, 0.55f, 0.78f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(r, PAINT);
        PAINT.setShader(null);
        // Brushing: 1px light/dark vertical pairs every 4dp, very
        // faint -- texture, not stripes.
        final float step = 4f * density;
        PAINT.setStrokeWidth(Math.max(1f, density * 0.5f));
        PAINT.setStyle(Paint.Style.STROKE);
        for (float x = r.left + step; x < r.right; x += step) {
            PAINT.setColor(0x14FFFFFF);
            canvas.drawLine(x, r.top, x, r.bottom, PAINT);
            PAINT.setColor(0x141E285A);
            canvas.drawLine(x + density, r.top, x + density, r.bottom,
                    PAINT);
        }
        drawBevel(canvas, r, 0f, density,
                0xB3FFFFFF, 0x8C263069);
        PAINT.setColor(TactileTheme.CONSOLE_BORDER);
        PAINT.setStrokeWidth(Math.max(1f, density));
        canvas.drawRect(r.left + density * 0.5f, r.top + density * 0.5f,
                r.right - density * 0.5f, r.bottom - density * 0.5f,
                PAINT);
    }

    /** A raised metal plate/button with bevel edges. */
    public static void drawMetal(Canvas canvas, RectF r, float radius,
            float density) {
        canvas.save();
        CLIP.reset();
        CLIP.addRoundRect(r, radius, radius, Path.Direction.CW);
        canvas.clipPath(CLIP);
        PAINT.setStyle(Paint.Style.FILL);
        PAINT.setShader(new LinearGradient(r.left, r.top, r.left,
                r.bottom,
                new int[]{0xFFD5DDF9, 0xFFA9B9E8, 0xFF8EA2DA},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(r, PAINT);
        PAINT.setShader(null);
        drawBevel(canvas, r, radius, density, 0xCCFFFFFF, 0x73262F5E);
        canvas.restore();
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setColor(TactileTheme.CONSOLE_BORDER);
        PAINT.setStrokeWidth(Math.max(1f, density));
        INSET.set(r.left + density * 0.5f, r.top + density * 0.5f,
                r.right - density * 0.5f, r.bottom - density * 0.5f);
        canvas.drawRoundRect(INSET, Math.max(0f, radius - density * 0.5f),
                Math.max(0f, radius - density * 0.5f), PAINT);
    }

    /** The carbon-black halftone plate (selected / LED / bezel). */
    public static void drawCarbon(Canvas canvas, RectF r, float radius,
            float density) {
        canvas.save();
        CLIP.reset();
        CLIP.addRoundRect(r, radius, radius, Path.Direction.CW);
        canvas.clipPath(CLIP);
        fillCarbon(canvas, r, density);
        canvas.restore();
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setColor(0xFF0B0C11);
        PAINT.setStrokeWidth(Math.max(1f, density));
        INSET.set(r.left + density * 0.5f, r.top + density * 0.5f,
                r.right - density * 0.5f, r.bottom - density * 0.5f);
        canvas.drawRoundRect(INSET, Math.max(0f, radius - density * 0.5f),
                Math.max(0f, radius - density * 0.5f), PAINT);
    }

    /** Carbon fill inside an arbitrary path (the segmented control's
     *  selected segment, whose outer corners alone are rounded).
     *  {@code bounds} is the path's bounding box, for the gradient
     *  and the dot grid phase. */
    public static void drawCarbonPath(Canvas canvas, Path path,
            RectF bounds, float density) {
        canvas.save();
        canvas.clipPath(path);
        fillCarbon(canvas, bounds, density);
        canvas.restore();
    }

    /** Carbon gradient + staggered halftone dots + top highlight.
     *  The caller clips. */
    private static void fillCarbon(Canvas canvas, RectF r, float density) {
        PAINT.setStyle(Paint.Style.FILL);
        PAINT.setShader(new LinearGradient(r.left, r.top, r.left,
                r.bottom,
                new int[]{0xFF2B2E38, TactileTheme.CONSOLE_CARBON,
                        0xFF1D2029},
                new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(r, PAINT);
        PAINT.setShader(null);
        // Halftone dots: 6dp grid, 0.9dp radius, white at ~14%,
        // alternate rows offset by half a step.
        final float step = 6f * density;
        final float dotR = Math.max(1f, 0.9f * density);
        PAINT.setColor(0x24FFFFFF);
        int row = 0;
        for (float y = r.top + step / 2f; y < r.bottom;
                y += step, row++) {
            final float xOff = (row % 2 == 0) ? 0f : step / 2f;
            for (float x = r.left + step / 2f + xOff; x < r.right;
                    x += step) {
                canvas.drawCircle(x, y, dotR, PAINT);
            }
        }
        // Top highlight + bottom shade: the plate sits inset.
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setStrokeWidth(Math.max(1f, density));
        PAINT.setColor(0x47FFFFFF);
        canvas.drawLine(r.left, r.top + density * 0.5f, r.right,
                r.top + density * 0.5f, PAINT);
        PAINT.setColor(0x66000000);
        canvas.drawLine(r.left, r.bottom - density * 0.5f, r.right,
                r.bottom - density * 0.5f, PAINT);
    }

    /** Bevel edges inside a rect: light along the top and left,
     *  shade along the bottom and right, inset 1.5dp so the border
     *  stroke stays outside them. The caller clips to the shape. */
    private static void drawBevel(Canvas canvas, RectF r, float radius,
            float density, int light, int shade) {
        final float inset = 1.5f * density;
        final float x0 = r.left + inset;
        final float y0 = r.top + inset;
        final float x1 = r.right - inset;
        final float y1 = r.bottom - inset;
        if (x1 <= x0 || y1 <= y0) return;
        // Keep the straight runs clear of the corner curves.
        final float c = Math.min(radius, Math.min(r.width(), r.height())
                / 2f);
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setStrokeWidth(Math.max(1f, 1.5f * density));
        PAINT.setColor(light);
        canvas.drawLine(x0 + c, y0, x1 - c, y0, PAINT);
        canvas.drawLine(x0, y0 + c, x0, y1 - c, PAINT);
        PAINT.setColor(shade);
        canvas.drawLine(x0 + c, y1, x1 - c, y1, PAINT);
        canvas.drawLine(x1, y0 + c, x1, y1 - c, PAINT);
    }

    /** One corner screw: domed metal disc with a slot at 38 degrees. */
    public static void drawScrew(Canvas canvas, float cx, float cy,
            float r) {
        PAINT.setStyle(Paint.Style.FILL);
        PAINT.setShader(new RadialGradient(cx - r * 0.3f, cy - r * 0.35f,
                r * 1.4f,
                new int[]{0xFFEEF2FF, 0xFF8B9CD6, 0xFF55659F},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, r, PAINT);
        PAINT.setShader(null);
        PAINT.setStyle(Paint.Style.STROKE);
        PAINT.setColor(0x8028326E);
        PAINT.setStrokeWidth(Math.max(1f, r * 0.18f));
        canvas.drawCircle(cx, cy, r - PAINT.getStrokeWidth() / 2f, PAINT);
        final double a = Math.toRadians(38);
        final float dx = (float) Math.cos(a) * r * 0.78f;
        final float dy = (float) Math.sin(a) * r * 0.78f;
        PAINT.setColor(0xBF232C5C);
        PAINT.setStrokeWidth(Math.max(1f, r * 0.3f));
        PAINT.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, PAINT);
        PAINT.setStrokeCap(Paint.Cap.BUTT);
    }
}
