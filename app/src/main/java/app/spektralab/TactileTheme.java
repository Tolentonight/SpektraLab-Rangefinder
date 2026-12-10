package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Phase 4: the tactile camera page's theme -- three machine skins from
 * the user's HTML prototype (UIdesign_4_d2ki.html), mapped onto the
 * Material 3 roles so every existing M3 view (sheets, segmented,
 * switches, box art) follows the skin with no changes of its own.
 *
 * <p>Skins (prototype CSS variables, translucent panel colours already
 * composited over the chassis into solid colours):
 *
 * <ul>
 *   <li>Haze 粉灰 (light): chassis #EFE8EC, panel #F8F5F7, active
 *       #F3B5DC, accent #E58AC4, shutter core #2C2D32;</li>
 *   <li>Forest 绿机 (dark): chassis #2F5D3E, panel #21422C, active
 *       #F2D488, accent #EB6A38, shutter core #F3D68A;</li>
 *   <li>Leica 旁轴黑银 (dark): chassis #2C2E33, panel #3F4145, active
 *       #D93829, accent #D93829, shutter core #D93829.</li>
 * </ul>
 *
 * <p>Mapping notes: the selected segment's text is dark #1C181B on every
 * skin (the prototype's zoom strip uses dark text even on the red Leica
 * active colour); the engine switch's labels use the main text colour,
 * as the prototype does. The film window and its card keep the
 * prototype's fixed colours (#232225 window, #F5B924 card, #F4B41A gold
 * labels) on all skins, and the flash-on knob is #F5B942.
 *
 * <p>The skin is stored in SharedPreferences ("tactile_theme", key
 * "skin", default "haze"). The old Material You dynamic-colour and
 * style-preset settings are not used on the camera page any more: a
 * tactile skin is a fixed palette by design.
 */
public class TactileTheme extends M3Theme {

    public static final String SKIN_HAZE = "haze";
    public static final String SKIN_FOREST = "forest";
    public static final String SKIN_LEICA = "leica";
    public static final String[] SKINS = {SKIN_HAZE, SKIN_FOREST, SKIN_LEICA};
    public static final String[] SKIN_LABELS = {"Haze 粉灰", "Forest 绿机", "Leica 黑银"};

    private static final String PREFS = "tactile_theme";
    private static final String KEY_SKIN = "skin";

    /** The skin's id ("haze" / "forest" / "leica"). */
    public final String skin;
    /** The skin's active fill (selected segment, engine thumb, EV
     *  indicator, shutter-speed button highlight). */
    public final int panelActive;
    /** The skin's accent (selected film card border, level line). */
    public final int accent;
    /** The shutter button's core colour. */
    public final int shutterCore;
    /** The shutter button's outer ring colour. */
    public final int shutterRing;
    /** The light edge highlight (prototype --shadow-light). */
    public final int shadowLight;
    /** The dark edge shadow (prototype --shadow-dark). */
    public final int shadowDark;
    /** The film window's dark inset background (fixed #232225). */
    public final int filmWindowBg;
    /** The film card's gold background (fixed #F5B924). */
    public final int filmCardBg;
    /** The film window's gold label colour (fixed #F4B41A). */
    public final int gold;
    /** The flash slider's "on" knob colour (fixed #F5B942). */
    public final int flashOn;

    private TactileTheme(String skin, int panelActive, int accent,
                         int shutterCore, int shutterRing, int shadowLight,
                         int shadowDark,
                         int primary, int onPrimary, int primaryContainer,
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
                         int inverseOnSurface, int inversePrimary,
                         int shutter, boolean dark) {
        super(primary, onPrimary, primaryContainer, onPrimaryContainer,
                secondary, secondaryContainer, onSecondaryContainer,
                tertiary, tertiaryContainer, onTertiaryContainer, surface,
                surfaceDim, surfaceBright, surfaceContainerLowest,
                surfaceContainerLow, surfaceContainer, surfaceContainerHigh,
                surfaceContainerHighest, onSurface, onSurfaceVariant,
                outline, outlineVariant, error, errorContainer,
                onErrorContainer, scrim, inverseSurface, inverseOnSurface,
                inversePrimary, shutter, dark, false);
        this.skin = skin;
        this.panelActive = panelActive;
        this.accent = accent;
        this.shutterCore = shutterCore;
        this.shutterRing = shutterRing;
        this.shadowLight = shadowLight;
        this.shadowDark = shadowDark;
        this.filmWindowBg = 0xFF232225;
        this.filmCardBg = 0xFFF5B924;
        this.gold = 0xFFF4B41A;
        this.flashOn = 0xFFF5B942;
    }

    /** Haze 粉灰: light, pink-grey chassis, pink active. */
    public static TactileTheme haze() {
        return new TactileTheme(SKIN_HAZE,
                0xFFF3B5DC, 0xFFE58AC4, 0xFF2C2D32, 0xFFD8CFD5,
                0xB8FFFFFF, 0x291C1E26,
                0xFFF3B5DC, 0xFF1C181B, 0xFFF3B5DC, 0xFF1C181B,
                0xFFE58AC4, 0xFFF3B5DC, 0xFF1C181B,
                0xFFE58AC4, 0xFFF9D8EC, 0xFF4A2A3E,
                0xFFEFE8EC, 0xFFE2D8DE, 0xFFF7F1F4,
                0xFFFDF9FB, 0xFFF8F5F7, 0xFFF3EDF1, 0xFFEADFE6, 0xFFDFD3DA,
                0xFF232227, 0xFF6C6770, 0xFFA79BA2, 0xFFD8CFD5,
                0xFFB3261E, 0xFFF9DEDC, 0xFF601410, 0x80000000,
                0xFF2C2D32, 0xFFF7F1F4, 0xFFE58AC4, 0xFF2C2D32, false);
    }

    /** Forest 绿机: dark green chassis, pale-yellow active. */
    public static TactileTheme forest() {
        return new TactileTheme(SKIN_FOREST,
                0xFFF2D488, 0xFFEB6A38, 0xFFF3D68A, 0xFF1C3926,
                0x3891D4A5, 0x730A180F,
                0xFFF2D488, 0xFF1C181B, 0xFFF2D488, 0xFF1C181B,
                0xFFEB6A38, 0xFFF2D488, 0xFF1C181B,
                0xFFEB6A38, 0xFF5A2E18, 0xFFFFD9C2,
                0xFF2F5D3E, 0xFF26492F, 0xFF3A6B49,
                0xFF1E3A26, 0xFF21422C, 0xFF275134, 0xFF2C5E3B, 0xFF336843,
                0xFFF4F7F4, 0xFFB7CDB9, 0xFF7FA387, 0xFF3D6B4A,
                0xFFFFB4AB, 0xFF93000A, 0xFFFFDAD6, 0x80000000,
                0xFFF4F7F4, 0xFF2F5D3E, 0xFFEB6A38, 0xFFF3D68A, true);
    }

    /** Leica 旁轴黑银: dark grey chassis, red active and red shutter. */
    public static TactileTheme leica() {
        return new TactileTheme(SKIN_LEICA,
                0xFFD93829, 0xFFD93829, 0xFFD93829, 0xFF494D56,
                0x1FFFFFFF, 0x8C000000,
                0xFFD93829, 0xFFFFFFFF, 0xFFD93829, 0xFF1C181B,
                0xFFD93829, 0xFFD93829, 0xFFFFFFFF,
                0xFFD93829, 0xFF5A1A14, 0xFFFFDAD6,
                0xFF2C2E33, 0xFF222429, 0xFF383A40,
                0xFF1E1F23, 0xFF2A2C31, 0xFF3F4145, 0xFF484A50, 0xFF51535B,
                0xFFF2F2F4, 0xFFA3A7B2, 0xFF6E727C, 0xFF494D56,
                0xFFFFB4AB, 0xFF93000A, 0xFFFFDAD6, 0x80000000,
                0xFFF2F2F4, 0xFF2C2E33, 0xFFD93829, 0xFFD93829, true);
    }

    /** The theme for a skin id; unknown ids fall back to Haze. */
    public static TactileTheme forSkin(String skin) {
        if (SKIN_FOREST.equals(skin)) return forest();
        if (SKIN_LEICA.equals(skin)) return leica();
        return haze();
    }

    /** The index of a skin id in SKINS (0 for unknown). */
    public static int skinIndex(String skin) {
        for (int i = 0; i < SKINS.length; i++) {
            if (SKINS[i].equals(skin)) return i;
        }
        return 0;
    }

    /** The stored skin id, default Haze. */
    public static String getSkin(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SKIN, SKIN_HAZE);
    }

    public static void setSkin(Context ctx, String skin) {
        final SharedPreferences prefs =
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_SKIN, skin).apply();
    }

    /** Load the stored skin's theme. */
    public static TactileTheme load(Context ctx) {
        return forSkin(getSkin(ctx));
    }
}
