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
 * <p>Newsreader has no CJK glyphs, so Chinese text falls back to the
 * platform font automatically (Android draws every glyph the
 * typeface lacks with the system fallback). That is a property of
 * the font, not a bug in this loader: Latin and digits render in
 * Newsreader, Chinese keeps the system sans.
 *
 * <p>If a font file is missing (e.g. an older build), every method
 * degrades to the platform face the code used before (DEFAULT,
 * DEFAULT_BOLD, SERIF italic), so the app never crashes on a
 * missing asset.
 */
public final class AppFonts {

    private AppFonts() {
    }

    private static Typeface sRegular;
    private static Typeface sBold;
    private static Typeface sItalic;
    private static Typeface sBoldItalic;
    private static boolean sTried;

    private static void ensure(Context ctx) {
        if (sTried) return;
        sTried = true;
        final Context app = ctx.getApplicationContext();
        sRegular = load(app, "fonts/Newsreader-Regular.ttf");
        sBold = load(app, "fonts/Newsreader-Bold.ttf");
        sItalic = load(app, "fonts/Newsreader-Italic.ttf");
        sBoldItalic = load(app, "fonts/Newsreader-BoldItalic.ttf");
    }

    private static Typeface load(Context ctx, String path) {
        try {
            return Typeface.createFromAsset(ctx.getAssets(), path);
        } catch (Exception e) {
            return null;
        }
    }

    /** The Newsreader face for a TextView/Paint style
     *  (Typeface.NORMAL / BOLD / ITALIC / BOLD_ITALIC). Loads the
     *  fonts on first use. */
    public static Typeface forStyle(Context ctx, int style) {
        ensure(ctx);
        return forStyle(style);
    }

    /** The cached Newsreader face for a style, or the platform face
     *  if the fonts have not been loaded yet. For static drawing code
     *  with no Context (FilmBoxArt): the cache is warm by draw time,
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

    /** Set one TextView to the Newsreader face matching the style it
     *  already has (a view set to BOLD keeps BOLD, in Newsreader). */
    public static void applyTo(TextView tv) {
        if (tv == null) return;
        final Typeface cur = tv.getTypeface();
        final int style = cur == null ? Typeface.NORMAL : cur.getStyle();
        tv.setTypeface(forStyle(tv.getContext(), style));
    }

    /** Recursively set every TextView under this view to Newsreader,
     *  preserving each view's bold/italic style. Call after a screen
     *  (or a sheet/drawer) is built; views created later need their
     *  own call. */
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

    /** Set a custom view's Paint to the Newsreader face for the given
     *  style, and turn fake bold off (a real bold face must not be
     *  faked on top of it). Loads the fonts on first use. */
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
