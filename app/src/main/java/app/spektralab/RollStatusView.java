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
 * Phase 3 (polish): the bottom deck's left window, translated from the
 * HTML/CSS prototype (#previewThumbBtn / #rollCounterBtn).
 *
 * <p>Two faces, one slot -- the blind-shooting rule is enforced here, in
 * the view itself. The window is a tactile button (surface, soft
 * shadow, 1px light hairline, 16dp radius, 62dp tall):
 *
 * <ul>
 *   <li>Normal mode: the latest finished photo as a rounded thumbnail
 *       (centre-cropped, 12dp radius) with a shot-count badge
 *       ("1张", dark pill, bottom-right). Tap opens it in the viewer.
 *       No photo yet shows a small picture glyph.</li>
 *   <li>Realistic mode: the photo is strictly hidden. The window becomes
 *       the roll counter -- "盲拍胶卷" (9sp) / count ("12/36", mono
 *       bold) / "点此剪片" (9sp, accent-secondary). Tap opens the roll
 *       page (load a roll / early cut lives there).</li>
 * </ul>
 *
 * <p>The activity sets the face (setRealistic), the thumbnail
 * (setThumbnail, loaded on a worker thread), the shot count
 * (setShotCount) and the roll text (setRoll). Taps are a plain
 * OnClickListener -- the activity decides where they go.
 */
public class RollStatusView extends View {

    private CameraSkin skin = CameraSkin.of(CameraSkin.Theme.HAZE,
            CameraSkin.Chassis.CAPSULE);

    private boolean realistic = false;
    private Bitmap thumbnail;
    private int shotCount = 0;
    private String rollCount = "";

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

    public void setShotCount(int shotCount) {
        this.shotCount = shotCount;
        invalidate();
    }

    /** Roll counter text, e.g. "12/36". The film itself is shown in the
     *  cartridge window, so this view shows no film code. */
    public void setRoll(String count) {
        this.rollCount = count == null ? "" : count;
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

        rect.set(0, 0, w, h);
        // Tactile window: surface, soft shadow, hairline, 16dp radius.
        TactileStyle.drawRaised(canvas, rect, dp(16), density, skin,
                skin.surface, skin.surface, false, false);

        final float inset = dp(4);
        final RectF inner = new RectF(inset, inset, w - inset, h - inset);

        if (realistic) {
            // "盲拍胶卷" / count / "点此剪片", centred.
            paint.setStyle(Paint.Style.FILL);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setColor(skin.text);
            paint.setAlpha(191);
            paint.setFakeBoldText(true);
            paint.setTextSize(dp(9));
            canvas.drawText("盲拍胶卷", w / 2f, h / 2f - dp(9), paint);
            paint.setAlpha(255);
            paint.setTextSize(dp(13));
            canvas.drawText(rollCount, w / 2f, h / 2f + dp(5), paint);
            paint.setFakeBoldText(false);
            paint.setColor(skin.accentSecondary);
            paint.setTextSize(dp(9));
            canvas.drawText("点此剪片", w / 2f, h / 2f + dp(17), paint);
            return;
        }

        if (thumbnail != null && !thumbnail.isRecycled()) {
            // Centre-crop the thumbnail into the inner rounded rect.
            canvas.save();
            final Path clip = new Path();
            clip.addRoundRect(inner, dp(12), dp(12), Path.Direction.CW);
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
            // Shot-count badge, bottom-right (prototype: dark pill).
            if (shotCount > 0) {
                final String badge = shotCount + "张";
                paint.setTextSize(dp(9));
                paint.setFakeBoldText(true);
                final float textW = paint.measureText(badge);
                final float bw2 = textW + dp(10);
                final float bh2 = dp(16);
                final float bx = w - dp(6) - bw2;
                final float by = h - dp(6) - bh2;
                paint.setColor(0xB3000000);
                canvas.drawRoundRect(bx, by, bx + bw2, by + bh2,
                        dp(4), dp(4), paint);
                paint.setColor(0xFFFFFFFF);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(badge, bx + bw2 / 2f,
                        by + bh2 / 2f + dp(9) * 0.35f, paint);
                paint.setFakeBoldText(false);
                paint.setTextAlign(Paint.Align.LEFT);
            }
            return;
        }

        // No photo yet: a small picture glyph (mountain + sun).
        paint.setColor(skin.textDim);
        paint.setStyle(Paint.Style.STROKE);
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
