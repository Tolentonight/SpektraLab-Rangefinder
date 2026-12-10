package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;

/**
 * Material 3 (Material You) colour system for the camera page.
 *
 * <p>No Material library, no androidx, no Gradle dependency: this project
 * builds with javac/d8/aapt2, so the theme is a plain data class resolved
 * from the framework's own dynamic-colour resources.
 *
 * <p>Dynamic colour: on Android 12+ the system publishes the wallpaper
 * palette as {@code system_accent1_*}, {@code system_accent2_*},
 * {@code system_accent3_*}, {@code system_neutral1_*} and
 * {@code system_neutral2_*} colours in the {@code android} package. They
 * are resolved with {@link Resources#getIdentifier} so the lookup is
 * safe on older releases (it returns 0 and the whole theme falls back).
 * The mapping follows the Material 3 tonal scheme: light uses the 600/100
 * steps, dark uses the 200/700 steps, so the palette follows the system
 * light/dark mode on its own.
 *
 * <p>Fallback: the baseline Material 3 palettes (light #6750A4, dark
 * #D0BCFF) when dynamic colour is unavailable or the user turns it off.
 * A theme is never half dynamic: if any key system colour is missing,
 * the entire palette falls back, never a mix.
 *
 * <p>Usage: {@code M3Theme theme = M3Theme.load(context);} then pass it to
 * every M3 view's {@code setTheme}. Re-load on configuration change (the
 * activity does this in {@code applySkinLayout}'s successor).
 *
 * <p>Phase 4: {@link TactileTheme} extends this class (the constructor is
 * protected and the class is no longer final) so the tactile camera page
 * can map its three skins onto these roles and add its own.
 */
public class M3Theme {

    // Colour roles (all ARGB ints).
    public final int primary;
    public final int onPrimary;
    public final int primaryContainer;
    public final int onPrimaryContainer;
    public final int secondary;
    public final int secondaryContainer;
    public final int onSecondaryContainer;
    public final int tertiary;
    public final int tertiaryContainer;
    public final int onTertiaryContainer;
    public final int surface;
    public final int surfaceDim;
    public final int surfaceBright;
    public final int surfaceContainerLowest;
    public final int surfaceContainerLow;
    public final int surfaceContainer;
    public final int surfaceContainerHigh;
    public final int surfaceContainerHighest;
    public final int onSurface;
    public final int onSurfaceVariant;
    public final int outline;
    public final int outlineVariant;
    public final int error;
    public final int errorContainer;
    public final int onErrorContainer;
    public final int scrim;
    public final int inverseSurface;
    public final int inverseOnSurface;
    public final int inversePrimary;
    /** The shutter button's disc colour. Normally the inverse surface
     *  (a dark disc on a light theme, light disc on a dark theme); the
     *  classic presets pin it to their signature colour (Leica red,
     *  Fuji green, Kodak yellow). */
    public final int shutter;
    /** True when the dark palette (or dark dynamic steps) is in use. */
    public final boolean dark;
    /** True when the colours actually came from the wallpaper palette. */
    public final boolean dynamic;

    private static final String PREFS = "m3_theme";
    private static final String KEY_DYNAMIC = "dynamic_color";

    protected M3Theme(int primary, int onPrimary, int primaryContainer,
                    int onPrimaryContainer, int secondary,
                    int secondaryContainer, int onSecondaryContainer,
                    int tertiary, int tertiaryContainer,
                    int onTertiaryContainer, int surface, int surfaceDim,
                    int surfaceBright, int surfaceContainerLowest,
                    int surfaceContainerLow, int surfaceContainer,
                    int surfaceContainerHigh, int surfaceContainerHighest,
                    int onSurface, int onSurfaceVariant, int outline,
                    int outlineVariant, int error, int errorContainer,
                    int onErrorContainer, int scrim, int inverseSurface,
                    int inverseOnSurface, int inversePrimary, int shutter, boolean dark,
                    boolean dynamic) {
        this.primary = primary;
        this.onPrimary = onPrimary;
        this.primaryContainer = primaryContainer;
        this.onPrimaryContainer = onPrimaryContainer;
        this.secondary = secondary;
        this.secondaryContainer = secondaryContainer;
        this.onSecondaryContainer = onSecondaryContainer;
        this.tertiary = tertiary;
        this.tertiaryContainer = tertiaryContainer;
        this.onTertiaryContainer = onTertiaryContainer;
        this.surface = surface;
        this.surfaceDim = surfaceDim;
        this.surfaceBright = surfaceBright;
        this.surfaceContainerLowest = surfaceContainerLowest;
        this.surfaceContainerLow = surfaceContainerLow;
        this.surfaceContainer = surfaceContainer;
        this.surfaceContainerHigh = surfaceContainerHigh;
        this.surfaceContainerHighest = surfaceContainerHighest;
        this.onSurface = onSurface;
        this.onSurfaceVariant = onSurfaceVariant;
        this.outline = outline;
        this.outlineVariant = outlineVariant;
        this.error = error;
        this.errorContainer = errorContainer;
        this.onErrorContainer = onErrorContainer;
        this.scrim = scrim;
        this.inverseSurface = inverseSurface;
        this.inverseOnSurface = inverseOnSurface;
        this.inversePrimary = inversePrimary;
        this.shutter = shutter;
        this.dark = dark;
        this.dynamic = dynamic;
    }

    /** True when the system is in night mode. */
    public static boolean isDark(Context ctx) {
        final int night = ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Whether the user wants dynamic (wallpaper) colour. Default on. */
    public static boolean getDynamicColorEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_DYNAMIC, true);
    }

    public static void setDynamicColorEnabled(Context ctx, boolean enabled) {
        final SharedPreferences prefs =
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit().putBoolean(KEY_DYNAMIC, enabled).apply();
    }

    /** True when the framework dynamic-colour resources exist at all. */
    public static boolean dynamicColorAvailable(Context ctx) {
        return ctx.getResources().getIdentifier("system_accent1_600",
                "color", "android") != 0;
    }

    /** Resolve the theme: dynamic wallpaper palette when available and
     *  enabled, otherwise the baseline Material 3 light/dark palette. */
    public static M3Theme load(Context ctx) {
        final boolean dark = isDark(ctx);
        if (getDynamicColorEnabled(ctx)) {
            final M3Theme dyn = loadDynamic(ctx, dark);
            if (dyn != null) return dyn;
        }
        return loadBaseline(dark);
    }

    /** Darkroom theme for the roll page: the dark baseline palette with
     *  a safelight-red primary and a warm tungsten tertiary. Dynamic
     *  colour is deliberately off here -- a darkroom keeps its own
     *  light. */
    public static M3Theme darkroom() {
        return new M3Theme(
                0xFFFF8A80, 0xFF5F1410, 0xFF7A2E28, 0xFFFFDAD6,
                0xFFCCC2DC, 0xFF4A4458, 0xFFE8DEF8,
                0xFFF2C57C, 0xFF5A3D1E, 0xFFFFE9C4,
                0xFF141218, 0xFF141218, 0xFF3B383E,
                0xFF0F0D13, 0xFF1D1B20, 0xFF211F26, 0xFF2B2930, 0xFF36343B,
                0xFFE6E0E9, 0xFFCAC4D0, 0xFF938F99, 0xFF49454F,
                0xFFF2B8B5, 0xFF8C1D18, 0xFFF9DEDC,
                0xFF000000,
                0xFFE6E0E9, 0xFF322F35, 0xFFFF8A80, 0xFFFF8A80, true, false);
    }

    // ------------------------------------------------------------------ presets

    /** Camera style presets. AUTO follows the system/dynamic colour;
     *  the three classics pin a fixed palette (build #51 feedback:
     *  keep Leica's silver body + red shutter, Fuji's white/green/
     *  yellow, Kodak's black/yellow). */
    public static final int STYLE_AUTO = 0;
    public static final int STYLE_LEICA = 1;
    public static final int STYLE_FUJI = 2;
    public static final int STYLE_KODAK = 3;
    private static final String KEY_STYLE = "style_preset";

    public static int getStylePreset(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_STYLE, STYLE_AUTO);
    }

    public static void setStylePreset(Context ctx, int style) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_STYLE, style).apply();
    }

    /** The camera page theme: a classic preset when one is picked,
     *  otherwise the dynamic/baseline theme. */
    public static M3Theme loadForCamera(Context ctx) {
        switch (getStylePreset(ctx)) {
            case STYLE_LEICA: return leica();
            case STYLE_FUJI: return fuji();
            case STYLE_KODAK: return kodak();
            default: return load(ctx);
        }
    }

    /** Leica: silver-grey body, red as the signature accent, red
     *  shutter button (the red dot). Light theme. */
    public static M3Theme leica() {
        return new M3Theme(
                0xFFE20612, 0xFFFFFFFF, 0xFFFBD9DB, 0xFF5C0A0E,
                0xFF6B6B6B, 0xFFD8D8D8, 0xFF1F1F1F,
                0xFF8A8A8A, 0xFFD0D0D0, 0xFF1F1F1F,
                0xFFECECEC, 0xFFDCDCDC, 0xFFFFFFFF,
                0xFFFFFFFF, 0xFFF4F4F4, 0xFFE2E2E2, 0xFFD6D6D6, 0xFFCBCBCB,
                0xFF1A1A1A, 0xFF4A4A4A, 0xFF8A8A8A, 0xFFC8C8C8,
                0xFFB3261E, 0xFFF9DEDC, 0xFF410E0B,
                0xFF000000,
                0xFF1A1A1A, 0xFFECECEC, 0xFFFF8A80, 0xFFE20612, false, false);
    }

    /** Fuji: white body, green primary, yellow tertiary, green shutter. */
    public static M3Theme fuji() {
        return new M3Theme(
                0xFF2E7D32, 0xFFFFFFFF, 0xFFC8E6C9, 0xFF1B5E20,
                0xFF6D7C6A, 0xFFDCE8D8, 0xFF1F2A1D,
                0xFFF2B705, 0xFFFFF3C4, 0xFF4A3600,
                0xFFFAFAF7, 0xFFE8E6DF, 0xFFFFFFFF,
                0xFFFFFFFF, 0xFFF5F4F0, 0xFFEFEDE7, 0xFFE8E6DF, 0xFFE1DED6,
                0xFF1C1F1A, 0xFF4C524A, 0xFF7A8278, 0xFFC8CCC4,
                0xFFB3261E, 0xFFF9DEDC, 0xFF410E0B,
                0xFF000000,
                0xFF1C1F1A, 0xFFFAFAF7, 0xFFA5D6A7, 0xFF2E7D32, false, false);
    }

    /** Kodak: black body, Kodak-yellow primary and shutter. Dark theme. */
    public static M3Theme kodak() {
        return new M3Theme(
                0xFFFFBF00, 0xFF1A1A1A, 0xFF6B5200, 0xFFFFE082,
                0xFFD8CFC0, 0xFF3A352C, 0xFFEDE6D6,
                0xFFFF8A00, 0xFF5A2E00, 0xFFFFDDB3,
                0xFF141414, 0xFF141414, 0xFF2E2E2E,
                0xFF0A0A0A, 0xFF1A1A1A, 0xFF1F1F1F, 0xFF2A2A2A, 0xFF353535,
                0xFFF5F0E6, 0xFFC8C0B0, 0xFF8A8172, 0xFF3A352C,
                0xFFF2B8B5, 0xFF8C1D18, 0xFFF9DEDC,
                0xFF000000,
                0xFFF5F0E6, 0xFF1A1A1A, 0xFF8A6D00, 0xFFFFBF00, true, false);
    }

    /** Apply an alpha (0..1) to an ARGB colour, keeping its RGB. */
    public static int alpha(int color, float f) {
        final int a = Math.round(255f * Math.max(0f, Math.min(1f, f)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    // ------------------------------------------------------------------ dynamic

    private static int sys(Resources res, String name) {
        final int id = res.getIdentifier(name, "color", "android");
        return id != 0 ? res.getColor(id, null) : 0;
    }

    /** The dynamic palette, or null when any key colour is missing. */
    private static M3Theme loadDynamic(Context ctx, boolean dark) {
        final Resources res = ctx.getResources();
        // Resolve every colour first; a single 0 means "not dynamic".
        final int a1, a2, a3, n1, n2;
        if (dark) {
            a1 = sys(res, "system_accent1_200");
            final int a1c = sys(res, "system_accent1_100");
            final int a1p = sys(res, "system_accent1_700");
            final int a1o = sys(res, "system_accent1_900");
            a2 = sys(res, "system_accent2_200");
            final int a2c = sys(res, "system_accent2_700");
            final int a2o = sys(res, "system_accent2_100");
            a3 = sys(res, "system_accent3_200");
            final int a3c = sys(res, "system_accent3_700");
            final int a3o = sys(res, "system_accent3_100");
            n1 = sys(res, "system_neutral1_900");
            final int n1lowest = sys(res, "system_neutral1_1000");
            final int n1low = sys(res, "system_neutral1_900");
            final int n1c = sys(res, "system_neutral1_800");
            final int n1h = sys(res, "system_neutral1_700");
            final int n1hh = sys(res, "system_neutral1_600");
            final int n1on = sys(res, "system_neutral1_100");
            final int n1dim = sys(res, "system_neutral1_800");
            final int n1bright = sys(res, "system_neutral1_700");
            n2 = sys(res, "system_neutral2_300");
            final int n2out = sys(res, "system_neutral2_600");
            final int n2outv = sys(res, "system_neutral2_700");
            final int n1inv = sys(res, "system_neutral1_100");
            final int n1invOn = sys(res, "system_neutral1_900");
            final int a1inv = sys(res, "system_accent1_600");
            if (a1 == 0 || a1c == 0 || a1p == 0 || a1o == 0 || a2 == 0
                    || a2c == 0 || a2o == 0 || a3 == 0 || a3c == 0
                    || a3o == 0 || n1 == 0 || n1lowest == 0 || n1low == 0
                    || n1c == 0 || n1h == 0 || n1hh == 0 || n1on == 0
                    || n1dim == 0 || n1bright == 0 || n2 == 0
                    || n2out == 0 || n2outv == 0 || n1inv == 0
                    || n1invOn == 0 || a1inv == 0) return null;
            return new M3Theme(a1, a1o, a1p, a1c,
                    a2, a2c, a2o,
                    a3, a3c, a3o,
                    n1, n1dim, n1bright,
                    n1lowest, n1low, n1c, n1h, n1hh,
                    n1on, n2, n2out, n2outv,
                    0xFFF2B8B5, 0xFF8C1D18, 0xFFF9DEDC,
                    0xFF000000,
                    n1inv, n1invOn, a1inv, n1inv, true, true);
        } else {
            a1 = sys(res, "system_accent1_600");
            final int a1p = sys(res, "system_accent1_100");
            final int a1o = sys(res, "system_accent1_900");
            a2 = sys(res, "system_accent2_600");
            final int a2c = sys(res, "system_accent2_100");
            final int a2o = sys(res, "system_accent2_900");
            a3 = sys(res, "system_accent3_600");
            final int a3c = sys(res, "system_accent3_100");
            final int a3o = sys(res, "system_accent3_900");
            n1 = sys(res, "system_neutral1_50");
            final int n1lowest = sys(res, "system_neutral1_0");
            final int n1low = sys(res, "system_neutral1_50");
            final int n1c = sys(res, "system_neutral1_100");
            final int n1h = sys(res, "system_neutral1_200");
            final int n1hh = sys(res, "system_neutral1_300");
            final int n1on = sys(res, "system_neutral1_900");
            final int n1dim = sys(res, "system_neutral1_200");
            final int n1bright = sys(res, "system_neutral1_0");
            n2 = sys(res, "system_neutral2_700");
            final int n2out = sys(res, "system_neutral2_500");
            final int n2outv = sys(res, "system_neutral2_200");
            final int n1inv = sys(res, "system_neutral1_800");
            final int n1invOn = sys(res, "system_neutral1_100");
            final int a1inv = sys(res, "system_accent1_300");
            if (a1 == 0 || a1p == 0 || a1o == 0 || a2 == 0
                    || a2c == 0 || a2o == 0 || a3 == 0 || a3c == 0
                    || a3o == 0 || n1 == 0 || n1lowest == 0 || n1low == 0
                    || n1c == 0 || n1h == 0 || n1hh == 0 || n1on == 0
                    || n1dim == 0 || n1bright == 0 || n2 == 0
                    || n2out == 0 || n2outv == 0 || n1inv == 0
                    || n1invOn == 0 || a1inv == 0) return null;
            return new M3Theme(a1, 0xFFFFFFFF, a1p, a1o,
                    a2, a2c, a2o,
                    a3, a3c, a3o,
                    n1, n1dim, n1bright,
                    n1lowest, n1low, n1c, n1h, n1hh,
                    n1on, n2, n2out, n2outv,
                    0xFFB3261E, 0xFFF9DEDC, 0xFF410E0B,
                    0xFF000000,
                    n1inv, n1invOn, a1inv, n1inv, false, true);
        }
    }

    // ------------------------------------------------------------------ baseline

    /** The baseline Material 3 palettes (M3 spec values). */
    private static M3Theme loadBaseline(boolean dark) {
        if (dark) {
            return new M3Theme(
                    0xFFD0BCFF, 0xFF381E72, 0xFF4F378B, 0xFFEADDFF,
                    0xFFCCC2DC, 0xFF4A4458, 0xFFE8DEF8,
                    0xFFEFB8C8, 0xFF633B48, 0xFFFFD8E4,
                    0xFF141218, 0xFF141218, 0xFF3B383E,
                    0xFF0F0D13, 0xFF1D1B20, 0xFF211F26, 0xFF2B2930, 0xFF36343B,
                    0xFFE6E0E9, 0xFFCAC4D0, 0xFF938F99, 0xFF49454F,
                    0xFFF2B8B5, 0xFF8C1D18, 0xFFF9DEDC,
                    0xFF000000,
                    0xFFE6E0E9, 0xFF322F35, 0xFF6750A4, 0xFFE6E0E9, true, false);
        } else {
            return new M3Theme(
                    0xFF6750A4, 0xFFFFFFFF, 0xFFEADDFF, 0xFF21005D,
                    0xFF625B71, 0xFFE8DEF8, 0xFF1D192B,
                    0xFF7D5260, 0xFFFFD8E4, 0xFF31111D,
                    0xFFFEF7FF, 0xFFDED8E1, 0xFFFEF7FF,
                    0xFFFFFFFF, 0xFFF7F2FA, 0xFFF3EDF7, 0xFFECE6F0, 0xFFE6E0E9,
                    0xFF1D1B20, 0xFF49454F, 0xFF79747E, 0xFFCAC4D0,
                    0xFFB3261E, 0xFFF9DEDC, 0xFF410E0B,
                    0xFF000000,
                    0xFF322F35, 0xFFF5EFF7, 0xFFD0BCFF, 0xFF322F35, false, false);
        }
    }
}
