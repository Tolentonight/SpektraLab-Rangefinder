package app.spektralab;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * Phase 3: the bottom deck's left window.
 *
 * <p>Two faces, one slot -- the blind-shooting rule is enforced here, in
 * the view itself:
 *
 * <ul>
 *   <li>Normal mode: the latest finished photo as a rounded thumbnail
 *       (centre-cropped). Tap opens it in the viewer. No photo yet shows
 *       a small picture glyph.</li>
 *   <li>Realistic mode: the photo is strictly hidden. The window becomes
 *       the roll counter ("14/36" + the film code). Tap opens the roll
 *       page (load a roll / early cut lives there).</li>
 * </ul>
 *
 * <p>The activity sets the face (setRealistic), the thumbnail
 * (setThumbnail, loaded on a worker thread), and the roll text
 * (setRoll). Taps are a plain OnClickListener -- the activity decides
 * where they go.
 */
public class RollStatusView extends View {

    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);

    private boolean realistic = false;
    private Bitmap thumbnail;
    private String rollCount = "";
    private String rollFilm = "";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();

    public RollStatusView(Context context) {
        super(context);
        init();
    }

    public RollStatusView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setClickable(true);
    }

    public void setSkin(CameraSkin skin) {
        if (skin != null) this.skin = skin;
        invalidate();
    }

    public void setRealistic(boolean realistic) {
        this.realistic = realistic;
        invalidate();
    }

    public void setThumbnail(Bitmap thumbnail) {
        this.thumbnail = thumbnail;
        invalidate();
    }

    public void setRoll(String count, String film) {
        this.rollCount = count == null ? "" : count;
        this.rollFilm = film == null ? "" : film;
        invalidate();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        final int w = getWidth();
        final int h = getHeight();
        if (w <= 0 || h <= 0) return;
        final float density = getResources().getDisplayMetrics().density;

        final float radius = dp(10);
        rect.set(0, 0, w, h);

        // Slot: dark groove with a light bottom edge.
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(skin.bodyDark);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(skin.groove);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);

        final float inset = dp(3);
        final RectF inner = new RectF(inset, inset, w - inset, h - inset);

        if (realistic) {
            // Roll counter: big count, small film code under it.
            paint.setColor(skin.text);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setFakeBoldText(true);
            paint.setTextSize(dp(17));
            canvas.drawText(rollCount, w / 2f, h / 2f + dp(1), paint);
            paint.setFakeBoldText(false);
            paint.setColor(skin.textDim);
            paint.setTextSize(dp(10));
            final String film = rollFilm.length() > 12
                    ? rollFilm.substring(0, 12) : rollFilm;
            canvas.drawText(film, w / 2f, h / 2f + dp(15), paint);
            return;
        }

        if (thumbnail != null && !thumbnail.isRecycled()) {
            // Centre-crop the thumbnail into the inner rounded rect.
            canvas.save();
            final Path clip = new Path();
            clip.addRoundRect(inner, dp(8), dp(8), Path.Direction.CW);
            canvas.clipPath(clip);
            final int bw = thumbnail.getWidth();
            final int bh = thumbnail.getHeight();
            final float scale = Math.max(inner.width() / bw, inner.height() / bh);
            final float dw = bw * scale;
            final float dh = bh * scale;
            final float dx = inner.centerX() - dw / 2f;
            final float dy = inner.centerY() - dh / 2f;
            srcRect.set(0, 0, bw, bh);
            dstRect.set(dx, dy, dx + dw, dy + dh);
            canvas.drawBitmap(thumbnail, srcRect, dstRect, paint);
            canvas.restore();
            return;
        }

        // No photo yet: a small picture glyph (mountain + sun).
        paint.setColor(skin.textDim);
        paint.setStrokeWidth(dp(1.5f));
        final float cx = w / 2f;
        final float cy = h / 2f;
        final RectF frame = new RectF(cx - dp(13), cy - dp(10),
                cx + dp(13), cy + dp(10));
        canvas.drawRoundRect(frame, dp(3), dp(3), paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx + dp(6), cy - dp(4), dp(2.5f), paint);
        final Path mountain = new Path();
        mountain.moveTo(cx - dp(13), cy + dp(10));
        mountain.lineTo(cx - dp(3), cy - dp(2));
        mountain.lineTo(cx + dp(2), cy + dp(4));
        mountain.lineTo(cx + dp(6), cy - dp(1));
        mountain.lineTo(cx + dp(13), cy + dp(10));
        mountain.close();
        canvas.drawPath(mountain, paint);
    }
}
