package app.spektralab;

import android.content.Context;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * App-wide typography: Newsreader (OFL-1.1, The Newsreader Project
 * Authors, Production Type) for all Latin/digit text, loaded from
 * assets/fonts/ as static instances (Regular 400, Bold 700, Italic
 * 400, BoldItalic 700, optical size 14). The instances are cut from
 * the variable font with fonttools (see docs/FONTS.md).
 *
 * <p>Chinese renders in Noto Serif SC Light (wght 300, OFL-1.1,
 * Google), cut to the characters this app displays (see
 * subset_noto.py; 1,080 unique CJK chars, 417,692 bytes). On
 * Android 10+ (API 29) each face is a composite built with
 * {@link Typeface.CustomFallbackBuilder}: Newsreader first, the
 * Noto Serif SC Light subset as the custom fallback, so a mixed
 * string ("Haze 粉灰", "配药中 · 剩余 0:42") draws Latin in
 * Newsreader and Chinese in the light Song face from one typeface.
 * On older Android the builder does not exist, so the faces are
 * plain Newsreader and Chinese falls back to the platform font.
 *
 * <p>If a font file is missing (e.g. an older build), every method
 * degrades to the platform face the code used before (DEFAULT,
 * DEFAULT_BOLD, SERIF italic), so the app never crashes on a
 * missing asset.
 */
public final class AppFonts {

    private AppFonts() {
    }

    private static final String HAN_PATH = "fonts/NotoSerifSC-Light-subset.ttf";

    private static Typeface sRegular;
    private static Typeface sBold;
    private static Typeface sItalic;
    private static Typeface sBoldItalic;
    private static boolean sTried;

    private static void ensure(Context ctx) {
        if (sTried) return;
        sTried = true;
        final Context app = ctx.getApplicationContext();
        sRegular = face(app, "fonts/Newsreader-Regular.ttf", 400, false);
        sBold = face(app, "fonts/Newsreader-Bold.ttf", 700, false);
        sItalic = face(app, "fonts/Newsreader-Italic.ttf", 400, true);
        sBoldItalic = face(app, "fonts/Newsreader-BoldItalic.ttf", 700, true);
    }

    /** One face: the Newsreader + Noto Serif SC Light composite on
     *  API 29+, plain Newsreader below it, null if the file is gone. */
    private static Typeface face(Context ctx, String latinPath,
                                 int weight, boolean italic) {
        final Typeface composite = composite(ctx, latinPath, weight, italic);
        if (composite != null) return composite;
        return load(ctx, latinPath);
    }

    /** Newsreader first, the Noto Serif SC Light subset as the custom
     *  fallback. Returns null below API 29 or when either file cannot
     *  be built (the caller then falls back to plain Newsreader). */
    private static Typeface composite(Context ctx, String latinPath,
                                      int weight, boolean italic) {
        if (android.os.Build.VERSION.SDK_INT < 29) return null;
        try {
            final android.graphics.fonts.Font latin =
                    new android.graphics.fonts.Font.Builder(
                            ctx.getAssets(), latinPath).build();
            final android.graphics.fonts.Font han =
                    new android.graphics.fonts.Font.Builder(
                            ctx.getAssets(), HAN_PATH).build();
            // CustomFallbackBuilder takes a FontFamily, not a Font:
            // each side is wrapped in its own one-font family.
            // setStyle takes a FontStyle object, not (weight, italic).
            return new Typeface.CustomFallbackBuilder(
                            new android.graphics.fonts.FontFamily.Builder(latin).build())
                    .setStyle(new android.graphics.fonts.FontStyle(weight,
                            italic ? android.graphics.fonts.FontStyle.FONT_SLANT_ITALIC
                                    : android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT))
                    .addCustomFallback(
                            new android.graphics.fonts.FontFamily.Builder(han).build())
                    .build();
        } catch (Exception e) {
            return null;
        }
    }

    private static Typeface load(Context ctx, String path) {
        try {
            return Typeface.createFromAsset(ctx.getAssets(), path);
        } catch (Exception e) {
            return null;
        }
    }

    /** The face for a TextView/Paint style
     *  (Typeface.NORMAL / BOLD / ITALIC / BOLD_ITALIC). Loads the
     *  fonts on first use. */
    public static Typeface forStyle(Context ctx, int style) {
        ensure(ctx);
        return forStyle(style);
    }

    /** The cached face for a style, or the platform face if the
     *  fonts have not been loaded yet. For static drawing code with
     *  no Context (FilmBoxArt): the cache is warm by draw time,
     *  because the hosting Activity's font walk runs first. */
    public static Typeface forStyle(int style) {
        switch (style) {
            case Typeface.BOLD:
                return sBold != null ? sBold : Typeface.DEFAULT_BOLD;
            case Typeface.ITALIC:
                return sItalic != null ? sItalic
                        : Typeface.create(Typeface.SERIF, Typeface.ITALIC);
            case Typeface.BOLD_ITALIC:
                return sBoldItalic != null ? sBoldItalic
                        : Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC);
            default:
                return sRegular != null ? sRegular : Typeface.DEFAULT;
        }
    }

    /** Set one TextView to the face matching the style it already
     *  has (a view set to BOLD keeps BOLD, in Newsreader + the
     *  Noto Serif SC Light fallback). */
    public static void applyTo(TextView tv) {
        if (tv == null) return;
        final Typeface cur = tv.getTypeface();
        final int style = cur == null ? Typeface.NORMAL : cur.getStyle();
        tv.setTypeface(forStyle(tv.getContext(), style));
    }

    /** Recursively set every TextView under this view, preserving
     *  each view's bold/italic style. Call after a screen (or a
     *  sheet/drawer) is built; views created later need their own
     *  call. */
    public static void applyTo(View v) {
        if (v == null) return;
        if (v instanceof TextView) {
            applyTo((TextView) v);
        } else if (v instanceof ViewGroup) {
            final ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                applyTo(g.getChildAt(i));
            }
        }
    }

    /** Set a custom view's Paint to the face for the given style,
     *  and turn fake bold off (a real bold face must not be faked
     *  on top of it). Loads the fonts on first use. */
    public static void applyToPaint(Context ctx, Paint paint, int style) {
        ensure(ctx);
        applyToPaint(paint, style);
    }

    /** Same, for static drawing code with no Context: uses the cached
     *  faces, or the platform face if they have not loaded yet. */
    public static void applyToPaint(Paint paint, int style) {
        if (paint == null) return;
        paint.setTypeface(forStyle(style));
        paint.setFakeBoldText(false);
    }
}
