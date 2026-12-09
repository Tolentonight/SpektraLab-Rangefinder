package app.spektralab;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;

/**
 * Phase 3 (polish): shared tactile drawing language, translated from the
 * HTML/CSS prototype.
 *
 * <p>The prototype's rule is "no heavy outlines". Layers are separated by:
 *
 * <ul>
 *   <li>a hard offset shadow in a darker body shade (the CSS "0 5px 0"
 *       ledge) -- a solid rounded rect drawn 5dp below the element;</li>
 *   <li>a soft blurred shadow (the CSS "0 10px 18px rgba(...)") -- drawn
 *       with {@link Paint#setShadowLayer};</li>
 *   <li>a 1px translucent LIGHT hairline (the CSS 1px
 *       var(--chassis-border)) -- the only "border" allowed, it reads as
 *       an edge highlight, never as a dark outline;</li>
 *   <li>a top inner highlight (the CSS "inset 0 1px 0
 *       rgba(255,255,255,0.32)");</li>
 *   <li>when pressed, the hard ledge shrinks to 1px, the soft shadow
 *       shrinks, and an inner top shade deepens (the CSS "inset 0 2px 6px
 *       rgba(0,0,0,0.35)"), while the element itself translates
 *       (2.5dp, 2.5dp) -- the view handles the translation, this class
 *       draws the shadows.</li>
 * </ul>
 *
 * <p>Every tactile view in the camera page (pill buttons, engine track,
 * dial well, shutter, cartridge, roll window, sheets) draws through these
 * helpers so the "no heavy border" rule lives in exactly one place.
 */
public final class TactileStyle {

    private TactileStyle() {
    }

    /** Density of the current display, for dp conversion. */
    public static float density(android.content.Context context) {
        return context.getResources().getDisplayMetrics().density;
    }

    /**
     * Draw a raised tactile element: hard offset ledge + soft shadow +
     * vertical gradient fill + 1px light hairline + top highlight. When
     * {@code pressed} the ledge shrinks to 1dp and an inner top shade
     * deepens. The caller draws the element's content (text, icons)
     * afterwards; the press translation itself is the caller's job
     * (setTranslationX/Y).
     *
     * @param fillTop    gradient top colour (e.g. skin.surface or
     *                   skin.accent)
     * @param fillBottom gradient bottom colour (e.g. a darker shade, or
     *                   skin.accentDeep)
     * @param large      true for the big elements (shutter, deck windows:
     *                   5dp ledge / 10dp soft shadow), false for small
     *                   ones (pill buttons: 3dp ledge / 6dp soft shadow)
     */
    public static void drawRaised(Canvas canvas, RectF rect, float radius,
                                  float density, CameraSkin skin,
                                  int fillTop, int fillBottom,
                                  boolean pressed, boolean large) {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float ledge = density * (pressed ? 1f : (large ? 5f : 3f));
        final float softDy = density * (pressed ? 3f : (large ? 10f : 6f));
        final float softBlur = density * (pressed ? 4f : (large ? 10f : 6f));

        // 1. Hard offset ledge: the shape shifted down, in the dark body
        // shade. The main shape covers its top, leaving a solid ledge.
        paint.setShader(null);
        paint.clearShadowLayer();
        paint.setColor(pressed ? skin.groove : skin.shadowSolid);
        final RectF ledgeRect = new RectF(rect);
        ledgeRect.offset(0, ledge);
        canvas.drawRoundRect(ledgeRect, radius, radius, paint);

        // 2. Soft blurred shadow + gradient fill, in one draw.
        paint.setShader(new LinearGradient(rect.left, rect.top,
                rect.left, rect.bottom, fillTop, fillBottom,
                Shader.TileMode.CLAMP));
        paint.setShadowLayer(softBlur, 0, softDy,
                pressed ? skin.shadowSoftSm : skin.shadowSoft);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.clearShadowLayer();
        paint.setShader(null);

        // 3. 1px translucent light hairline (the only border allowed).
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, density));
        paint.setColor(skin.border);
        final RectF hair = new RectF(rect);
        hair.inset(density * 0.5f, density * 0.5f);
        canvas.drawRoundRect(hair, Math.max(0f, radius - density * 0.5f),
                Math.max(0f, radius - density * 0.5f), paint);
        paint.setStyle(Paint.Style.FILL);

        // 4. Top inner highlight: white fading out over the top ~30%.
        final float hiH = rect.height() * 0.35f;
        paint.setShader(new LinearGradient(rect.left, rect.top,
                rect.left, rect.top + hiH,
                0x52FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);

        // 5. Pressed: deepen the inner top shade.
        if (pressed) {
            final float shH = rect.height() * 0.45f;
            paint.setShader(new LinearGradient(rect.left, rect.top,
                    rect.left, rect.top + shH,
                    0x59000000, 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, paint);
            paint.setShader(null);
        }
    }

    /**
     * Draw a recessed well (engine track, dial well, settings rows):
     * well-colour fill, a dark inner shadow at the top, a light inner
     * line at the bottom, and the 1px light hairline. No outer shadow --
     * a well sinks into the body, it does not float above it.
     */
    public static void drawWell(Canvas canvas, RectF rect, float radius,
                                float density, CameraSkin skin) {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        // Fill.
        paint.setShader(null);
        paint.clearShadowLayer();
        paint.setColor(skin.well);
        canvas.drawRoundRect(rect, radius, radius, paint);

        // Top inner shadow: dark fading out over the top ~35%.
        final float shH = rect.height() * 0.4f;
        paint.setShader(new LinearGradient(rect.left, rect.top,
                rect.left, rect.top + shH,
                skin.recessDark, 0x00000000, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setShader(null);

        // Bottom inner light line: a 1px line just inside the bottom edge.
        paint.setColor(skin.recessLight);
        paint.setStrokeWidth(Math.max(1f, density));
        paint.setStyle(Paint.Style.STROKE);
        final float cy = rect.bottom - density * 1.5f;
        final float inset = radius + density;
        canvas.drawLine(rect.left + inset, cy, rect.right - inset, cy, paint);
        paint.setStyle(Paint.Style.FILL);

        // 1px light hairline around the well.
        paint.setColor(skin.border);
        final RectF hair = new RectF(rect);
        hair.inset(density * 0.5f, density * 0.5f);
        canvas.drawRoundRect(hair, Math.max(0f, radius - density * 0.5f),
                Math.max(0f, radius - density * 0.5f), paint);
    }

    /**
     * Clip the canvas to a rounded rect and return the path, so the caller
     * can draw content (a bitmap, a tick strip) that must not spill past
     * the corners. The caller must call {@code canvas.restore()} after.
     */
    public static Path clipRoundRect(Canvas canvas, RectF rect, float radius) {
        final Path path = new Path();
        path.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(path);
        return path;
    }
}
