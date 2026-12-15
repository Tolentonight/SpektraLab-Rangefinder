package app.spektralab;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Phase 4: the bottom-right film viewfinder window -- the prototype's
 * old-camera viewing window (86x62dp, 14dp radius, dark inset frame
 * #232225, gold FILM / ISO labels, and a film-box card). Swipe
 * left/right to switch film, tap to open the film drawer. While
 * pressed the window scales to 0.97. The card's colours follow the
 * film's box scheme (Kodak yellow, Fuji green, B&W silver, generic
 * dark), exactly as FilmBoxArt draws them. Console 2001: the frame
 * is the carbon-black halftone plate; the card keeps its scheme
 * colours and gold labels (no amber here).
 */
public class TactileFilmWindowView extends View {

    /** Fired only from user swipes/taps. */
    public interface OnFilmWindowListener {
        /** Swipe: direction +1 = next film, -1 = previous film. */
        void onSwipeFilm(int direction);
        /** Tap: open the film drawer. */
        void onTapFilm();
    }

    private static final float WIDTH_DP = 86f;
    private static final float HEIGHT_DP = 62f;
    private static final float RADIUS_DP = 14f;
    private static final float CARD_RADIUS_DP = 6f;
    private static final float LABEL_SP = 8.5f;
    private static final float NAME_SP = 10.5f;
    private static final float SUB_SP = 8f;
    private static final float SWIPE_MARK_DP = 22f;
    private static final float SWIPE_FIRE_DP = 28f;

    private TactileTheme theme;
    private FilmBoxArt.FilmInfo info;
    private OnFilmWindowListener listener;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();

    private float downX;
    private float downY;
    private boolean swiping;

    public TactileFilmWindowView(Context context) {
        super(context);
        theme = TactileTheme.load(context);
        setClickable(true);
        textPaint.setTextAlign(Paint.Align.LEFT);
    }

    public void setTheme(TactileTheme t) {
        if (t == null) return;
        theme = t;
        invalidate();
    }

    /** The film this window shows (null = no film yet). */
    public void setInfo(FilmBoxArt.FilmInfo info) {
        this.info = info;
        invalidate();
    }

    public void setOnFilmWindowListener(OnFilmWindowListener l) {
        listener = l;
    }

    /** The card's body colour for a box scheme (FilmBoxArt's values). */
    private static int cardBody(int scheme) {
        switch (scheme) {
            case FilmBoxArt.SCHEME_FUJI: return 0xFF248A5E;
            case FilmBoxArt.SCHEME_BW: return 0xFFE3E5E8;
            case FilmBoxArt.SCHEME_GENERIC: return 0xFF272A36;
            default: return 0xFFF5B818;
        }
    }

    /** The card's text colour for a box scheme (FilmBoxArt's values). */
    private static int cardText(int scheme) {
        switch (scheme) {
            case FilmBoxArt.SCHEME_FUJI: return 0xFFFFFFFF;
            case FilmBoxArt.SCHEME_BW: return 0xFF141518;
            case FilmBoxArt.SCHEME_GENERIC: return 0xFFFFE5B4;
            default: return 0xFF181612;
        }
    }

    /** "ISO 400" from a display name ("Portra 400" -> "ISO 400"). */
    private static String isoTag(String name) {
        if (name == null) return "ISO";
        final java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(\\d+)").matcher(name);
        if (m.find()) return "ISO " + m.group(1);
        return "ISO";
    }

    /** The card's sub-line: the ISO line without its "ISO NNN · "
     *  prefix ("ISO 400 · 36EXP" -> "36EXP"). */
    private static String cardSub(String iso) {
        if (iso == null) return "";
        return iso.replaceFirst("^ISO \\d+ · ", "");
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(resolveSize((int) dp(WIDTH_DP), widthMeasureSpec),
                resolveSize((int) dp(HEIGHT_DP), heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final TactileTheme t = theme;
        final float w = getWidth();
        final float h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (t.console2001) {
            drawRetroWindow(canvas, w, h);
            return;
        }
        // Window: dark inset frame, darker top edge, lighter bottom edge.
        tmpRect.set(0, 0, w, h);
        if (t.console2001) {
            Console2001Drawable.drawCarbon(canvas, tmpRect,
                    dp(RADIUS_DP),
                    getResources().getDisplayMetrics().density,
                    Console2001Drawable.variantOf(t));
        } else {
            fillPaint.setColor(t.filmWindowBg);
            canvas.drawRoundRect(tmpRect, dp(RADIUS_DP), dp(RADIUS_DP),
                    fillPaint);
        }
        edgePaint.setColor(t.console2001 ? 0x00000000 : 0x66000000);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1.5f)));
        // The edge lines must end where the corner curve begins
        // (x = radius): the old 6dp inset let the line ends float
        // outside the rounded corners, past the curve.
        canvas.drawLine(dp(RADIUS_DP), dp(1.5f),
                w - dp(RADIUS_DP), dp(1.5f), edgePaint);
        edgePaint.setColor(t.console2001 ? 0x00000000 : t.shadowLight);
        canvas.drawLine(dp(RADIUS_DP), h - dp(1.5f),
                w - dp(RADIUS_DP), h - dp(1.5f), edgePaint);
        // Top row: FILM | ISO, gold, 8.5sp bold, slight letter spacing.
        textPaint.setTypeface(AppFonts.forStyle(getContext(),
                android.graphics.Typeface.BOLD));
        textPaint.setTextSize(sp(LABEL_SP));
        textPaint.setLetterSpacing(0.05f);
        textPaint.setColor(t.gold);
        final String iso = info == null ? "ISO" : isoTag(info.name);
        final Paint.FontMetrics fmLabel = textPaint.getFontMetrics();
        final float labelY = dp(5) - fmLabel.ascent;
        canvas.drawText("FILM", dp(5), labelY, textPaint);
        final float isoW = textPaint.measureText(iso);
        canvas.drawText(iso, w - dp(5) - isoW, labelY, textPaint);
        // Film card: scheme body colour, name + sub-line.
        final float cardTop = dp(5) + (fmLabel.descent - fmLabel.ascent)
                + dp(3);
        final float cardBottom = h - dp(5);
        tmpRect.set(dp(5), cardTop, w - dp(5), cardBottom);
        final int scheme = info == null
                ? FilmBoxArt.SCHEME_KODAK : info.scheme;
        fillPaint.setColor(cardBody(scheme));
        canvas.drawRoundRect(tmpRect, dp(CARD_RADIUS_DP),
                dp(CARD_RADIUS_DP), fillPaint);
        textPaint.setColor(cardText(scheme));
        textPaint.setLetterSpacing(0f);
        final String name = info == null ? "Portra 400" : info.name;
        final String sub = info == null ? "36EXP" : cardSub(info.iso);
        textPaint.setTextSize(sp(NAME_SP));
        textPaint.setTypeface(AppFonts.forStyle(getContext(),
                android.graphics.Typeface.BOLD));
        final Paint.FontMetrics fmName = textPaint.getFontMetrics();
        final float nameH = fmName.descent - fmName.ascent;
        textPaint.setTextSize(sp(SUB_SP));
        textPaint.setTypeface(AppFonts.forStyle(getContext(),
                android.graphics.Typeface.NORMAL));
        final Paint.FontMetrics fmSub = textPaint.getFontMetrics();
        final float subH = fmSub.descent - fmSub.ascent;
        final float textBlock = nameH + dp(1) + subH;
        float ty = tmpRect.centerY() - textBlock / 2f;
        textPaint.setTextSize(sp(NAME_SP));
        textPaint.setTypeface(AppFonts.forStyle(getContext(),
                android.graphics.Typeface.BOLD));
        final float nameW = textPaint.measureText(name);
        canvas.drawText(name, tmpRect.centerX() - nameW / 2f,
                ty - fmName.ascent, textPaint);
        ty += nameH + dp(1);
        textPaint.setTextSize(sp(SUB_SP));
        textPaint.setTypeface(AppFonts.forStyle(getContext(),
                android.graphics.Typeface.NORMAL));
        final float subW = textPaint.measureText(sub);
        canvas.drawText(sub, tmpRect.centerX() - subW / 2f,
                ty - fmSub.ascent, textPaint);
    }

    /** Retro film window: film-scheme gradient behind sprocket-hole
     *  strips top and bottom, film name centred. */
    private void drawRetroWindow(Canvas canvas, float w, float h) {
        final TactileTheme t = theme;
        final int scheme = info == null
                ? FilmBoxArt.SCHEME_KODAK : info.scheme;
        canvas.save();
        final android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(new android.graphics.RectF(0, 0, w, h),
                dp(7f), dp(7f), android.graphics.Path.Direction.CW);
        canvas.clipPath(clip);
        fillPaint.setShader(new android.graphics.LinearGradient(
                0, 0, 0, h,
                new int[]{cardBody(scheme), 0xFF2C2140, 0xFF171126},
                new float[]{0f, 0.53f, 1f},
                android.graphics.Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, fillPaint);
        fillPaint.setShader(null);
        // Sprocket strips: dark band, pale holes every 14dp.
        for (int strip = 0; strip < 2; strip++) {
            final float y0 = strip == 0 ? 0f : h - dp(7f);
            fillPaint.setColor(0xFF0E0C16);
            canvas.drawRect(0, y0, w, y0 + dp(7f), fillPaint);
            fillPaint.setColor(0xD9FFF0D2);
            for (float x = dp(5f); x < w - dp(4f); x += dp(14f)) {
                canvas.drawRoundRect(x, y0 + dp(1.5f), x + dp(4f),
                        y0 + dp(5.5f), dp(1f), dp(1f), fillPaint);
            }
        }
        final String name = info == null ? "Portra 400" : info.name;
        textPaint.setTypeface(AppFonts.forStyle(getContext(),
                android.graphics.Typeface.BOLD));
        textPaint.setLetterSpacing(0.04f);
        textPaint.setColor(0xFFFFF6E0);
        textPaint.setShadowLayer(dp(3f), 0f, dp(1f), 0xCC000000);
        // Shrink (then ellipsize) long names to fit inside the
        // window instead of truncating both ends (LomoChrome Purple).
        float nameSize = 10f;
        textPaint.setTextSize(sp(nameSize));
        while (nameSize > 7f
                && textPaint.measureText(name) > w - dp(12f)) {
            nameSize -= 0.5f;
            textPaint.setTextSize(sp(nameSize));
        }
        final String shown = android.text.TextUtils.ellipsize(name,
                new android.text.TextPaint(textPaint), w - dp(12f),
                android.text.TextUtils.TruncateAt.END).toString();
        final float nameW = textPaint.measureText(shown);
        final Paint.FontMetrics fm = textPaint.getFontMetrics();
        canvas.drawText(shown, (w - nameW) / 2f,
                h / 2f - (fm.ascent + fm.descent) / 2f, textPaint);
        textPaint.clearShadowLayer();
        textPaint.setLetterSpacing(0f);
        canvas.restore();
        edgePaint.setStyle(Paint.Style.STROKE);
        edgePaint.setColor(t.creamConsole ? 0xFF170D08 : 0xFF0B0C11);
        edgePaint.setStrokeWidth(Math.max(1f, dp(1f)));
        canvas.drawRoundRect(dp(0.5f), dp(0.5f), w - dp(0.5f),
                h - dp(0.5f), dp(7f), dp(7f), edgePaint);
        edgePaint.setStyle(Paint.Style.FILL);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        final float x = e.getX();
        final float y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                swiping = false;
                setScaleX(0.97f);
                setScaleY(0.97f);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(x - downX) > dp(SWIPE_MARK_DP)) swiping = true;
                return true;
            case MotionEvent.ACTION_UP: {
                setScaleX(1f);
                setScaleY(1f);
                final float dx = x - downX;
                if (swiping && Math.abs(dx) > dp(SWIPE_FIRE_DP)) {
                    if (listener != null) {
                        listener.onSwipeFilm(dx < 0 ? 1 : -1);
                    }
                    performHapticFeedback(
                            HapticFeedbackConstants.VIRTUAL_KEY);
                } else if (Math.abs(dx) < dp(SWIPE_MARK_DP)
                        && Math.abs(y - downY) < dp(SWIPE_MARK_DP)) {
                    if (listener != null) listener.onTapFilm();
                    performClick();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                setScaleX(1f);
                setScaleY(1f);
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }
}
