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
 *       #D93829, accent #D93829, shutter core #D93829;</li>
 *   <li>Pop 波普 (light, v1 celebration): chassis #FFD500, panel
 *       white, active #E30613, accent #0057B8, shutter core black,
 *       with a halftone-dot panel pattern and a starburst selected
 *       segment (see panelPattern).</li>
 *   <li>自定义 (light): Haze as the base, with four user-picked
 *       colours (switch / chassis / viewfinder frame lines / level
 *       line) stored in the same prefs; see custom().</li>
 * </ul>
 *
 * <p>Workshop skins (see WorkshopSkinStore and
 * docs/WORKSHOP-SKIN-SPEC.md) are user-submitted JSON files installed
 * under filesDir/skins/workshop. They are not in SKINS (the built-in
 * ids); use allSkinIds/allSkinLabels to list built-ins plus installed
 * workshop skins, and forSkin(Context, String) to resolve any id.
 * A missing or unreadable workshop file falls back to Haze, never
 * crashes.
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
    /** v1 celebration preset: pop art, halftone panel, starburst switch. */
    public static final String SKIN_POP = "pop";
    /** User-picked palette: Haze base, four colours overridden. */
    public static final String SKIN_CUSTOM = "custom";
    /** The built-in skins, in settings-sheet order. Workshop skins are
     *  listed separately (see allSkinIds) and are not in this array. */
    public static final String[] SKINS = {SKIN_HAZE, SKIN_FOREST, SKIN_LEICA,
            SKIN_POP, SKIN_CUSTOM};
    public static final String[] SKIN_LABELS = {"Haze 粉灰", "Forest 绿机",
            "Leica 黑银", "Pop 波普", "自定义"};

    private static final String PREFS = "tactile_theme";
    private static final String KEY_SKIN = "skin";
    /** Custom-palette colour keys (int ARGB, same prefs). */
    private static final String KEY_CUSTOM_PANEL_ACTIVE = "custom_panelActive";
    private static final String KEY_CUSTOM_CHASSIS = "custom_chassis";
    private static final String KEY_CUSTOM_FRAME_LINE = "custom_frameLine";
    private static final String KEY_CUSTOM_LEVEL_LINE = "custom_levelLine";

    /** The skin's id ("haze" / "forest" / "leica" / "pop" / "custom" /
     *  a workshop name). */
    public final String skin;
    /** The skin's active fill (selected segment, engine thumb, EV
     *  indicator, shutter-speed button highlight). */
    public final int panelActive;
    /** The skin's accent (selected film card border, EV/MF tick marks). */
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
    /** The viewfinder frame lines (grid) colour. Was a fixed white
     *  (0xCCFFFFFF) in CameraOverlayView; split out so the custom
     *  palette and workshop skins can set it. */
    public final int frameLine;
    /** The level line and centre dot colour. Was theme.primary in
     *  CameraOverlayView; split out so changing it never touches the
     *  film card border (which reads accent). The green "level ok"
     *  state is separate (CameraOverlayView.LEVEL_OK_COLOR). */
    public final int levelLine;
    /** True when the skin gets the celebration treatment: a halftone-dot
     *  pattern on the camera panel (CameraActivity.applyTheme) and a
     *  thick black border + starburst on the selected segment
     *  (M3SegmentedView). Only Pop sets this. */
    public final boolean panelPattern;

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
                         int shutter, boolean dark,
                         int frameLine, int levelLine, boolean panelPattern) {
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
        this.frameLine = frameLine;
        this.levelLine = levelLine;
        this.panelPattern = panelPattern;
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
                0xFF2C2D32, 0xFFF7F1F4, 0xFFE58AC4, 0xFF2C2D32, false,
                0xCCFFFFFF, 0xFFF3B5DC, false);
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
                0xFFF4F7F4, 0xFF2F5D3E, 0xFFEB6A38, 0xFFF3D68A, true,
                0xCCFFFFFF, 0xFFF2D488, false);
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
                0xFFF2F2F4, 0xFF2C2E33, 0xFFD93829, 0xFFD93829, true,
                0xCCFFFFFF, 0xFFD93829, false);
    }

    /** Pop 波普: v1 celebration preset. Loud pop-art colours -- bright
     *  yellow chassis, white panel, red active, blue accent, black
     *  shutter -- with a halftone-dot panel pattern (panelPattern) and
     *  a starburst selected segment (M3SegmentedView). Light theme;
     *  the black outline role is deliberate (bold comic outlines). */
    public static TactileTheme pop() {
        return new TactileTheme(SKIN_POP,
                0xFFE30613, 0xFF0057B8, 0xFF111111, 0xFFE30613,
                0xFFFFFFFF, 0x66000000,
                0xFFE30613, 0xFFFFFFFF, 0xFFFFD9DB, 0xFF5C0A0E,
                0xFF0057B8, 0xFFD6E4FF, 0xFF002A5C,
                0xFFFFD500, 0xFFFFF3C4, 0xFF4A3600,
                0xFFFFD500, 0xFFE6BF00, 0xFFFFE14D,
                0xFFFFFFFF, 0xFFFFF8E1, 0xFFFFFFFF, 0xFFF5F5F5, 0xFFEEEEEE,
                0xFF111111, 0xFF4A4A4A, 0xFF111111, 0xFF8A8A8A,
                0xFFB3261E, 0xFFF9DEDC, 0xFF410E0B, 0x80000000,
                0xFF111111, 0xFFFFFFFF, 0xFFE30613, 0xFF111111, false,
                0xCCFFFFFF, 0xFF0057B8, true);
    }

    /** The theme for a built-in skin id; unknown ids fall back to Haze.
     *  "custom" without a Context cannot read the stored colours, so it
     *  also falls back to Haze here; use forSkin(Context, String) for
     *  custom and workshop ids. */
    public static TactileTheme forSkin(String skin) {
        if (SKIN_FOREST.equals(skin)) return forest();
        if (SKIN_LEICA.equals(skin)) return leica();
        if (SKIN_POP.equals(skin)) return pop();
        return haze();
    }

    /** The theme for any skin id, including custom and workshop skins.
     *  A missing or unreadable workshop file falls back to Haze. */
    public static TactileTheme forSkin(Context ctx, String skin) {
        if (SKIN_CUSTOM.equals(skin)) return custom(ctx);
        if (skin != null && !isBuiltin(skin)) {
            final TactileTheme w = WorkshopSkinStore.load(ctx, skin);
            if (w != null) return w;
            return haze();
        }
        return forSkin(skin);
    }

    /** True for the five built-in ids. */
    public static boolean isBuiltin(String skin) {
        for (String s : SKINS) {
            if (s.equals(skin)) return true;
        }
        return false;
    }

    /** All skin ids in settings-sheet order: the five built-ins, then
     *  the installed workshop skins (by name). */
    public static String[] allSkinIds(Context ctx) {
        final java.util.List<WorkshopSkinStore.WorkshopSkin> installed =
                WorkshopSkinStore.list(ctx);
        final String[] ids = new String[SKINS.length + installed.size()];
        System.arraycopy(SKINS, 0, ids, 0, SKINS.length);
        for (int i = 0; i < installed.size(); i++) {
            ids[SKINS.length + i] = installed.get(i).name;
        }
        return ids;
    }

    /** Display labels for allSkinIds, in the same order. */
    public static String[] allSkinLabels(Context ctx) {
        final java.util.List<WorkshopSkinStore.WorkshopSkin> installed =
                WorkshopSkinStore.list(ctx);
        final String[] labels =
                new String[SKIN_LABELS.length + installed.size()];
        System.arraycopy(SKIN_LABELS, 0, labels, 0, SKIN_LABELS.length);
        for (int i = 0; i < installed.size(); i++) {
            labels[SKIN_LABELS.length + i] = installed.get(i).label;
        }
        return labels;
    }

    /** The index of a skin id in allSkinIds (0 for unknown). */
    public static int skinIndex(Context ctx, String skin) {
        final String[] ids = allSkinIds(ctx);
        for (int i = 0; i < ids.length; i++) {
            if (ids[i].equals(skin)) return i;
        }
        return 0;
    }

    /** The index of a built-in skin id in SKINS (0 for unknown). */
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
        return forSkin(ctx, getSkin(ctx));
    }

    // ------------------------------------------------------------------
    // Custom palette + workshop skins: Haze base, role overrides.
    // ------------------------------------------------------------------

    /** The four user-picked colours of the custom palette, in prefs-key
     *  order: switch (panelActive), chassis (surface), frameLine,
     *  levelLine. Defaults are a calm Haze-adjacent set, never black
     *  or white. */
    public static final int[] CUSTOM_DEFAULTS = {
            0xFFE58AC4, 0xFFEFE8EC, 0xCCFFFFFF, 0xFFF3B5DC};
    public static final String[] CUSTOM_KEYS = {
            KEY_CUSTOM_PANEL_ACTIVE, KEY_CUSTOM_CHASSIS,
            KEY_CUSTOM_FRAME_LINE, KEY_CUSTOM_LEVEL_LINE};
    /** Display names for the four custom colours, same order. */
    public static final String[] CUSTOM_TITLES = {
            "开关颜色", "主体框架颜色", "取景器内线框颜色", "水平辅助线颜色"};

    /** Read one custom colour from prefs (default when never stored). */
    public static int getCustomColor(Context ctx, int index) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(CUSTOM_KEYS[index], CUSTOM_DEFAULTS[index]);
    }

    /** Store one custom colour. */
    public static void setCustomColor(Context ctx, int index, int color) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(CUSTOM_KEYS[index], color).apply();
    }

    /** The custom skin: Haze as the base, only the four palette colours
     *  overridden (a deliberate decision -- the rest of the M3 roles
     *  stay Haze's, so the custom skin always reads as one coherent
     *  light theme). The switch colour also drives primary and
     *  primaryContainer (the three are equal in every preset, and the
     *  selected segment is filled from primaryContainer); the
     *  selected-segment text is picked by the switch colour's
     *  luminance so dark text never lands on a dark switch colour.
     *  dark follows the chassis luminance, so the status-bar icons
     *  stay readable. Note: the remaining text colours stay Haze's
     *  dark ones, so a very dark chassis will read poorly -- pick a
     *  light chassis, or a future pass can flip the text roles too. */
    public static TactileTheme custom(Context ctx) {
        final java.util.Map<String, Integer> colors =
                new java.util.HashMap<>();
        colors.put("panelActive", getCustomColor(ctx, 0));
        colors.put("chassis", getCustomColor(ctx, 1));
        colors.put("frameLine", getCustomColor(ctx, 2));
        colors.put("levelLine", getCustomColor(ctx, 3));
        return fromRoles(SKIN_CUSTOM, colors);
    }

    /** Build a theme from a colour map, defaulting every missing role to
     *  Haze. Keys are the role names ("primary", "surface", "accent",
     *  "panelActive", "frameLine", "levelLine", ...); the aliases
     *  "switch" (= panelActive) and "chassis" (= surface) are also
     *  accepted. "dark" and "panelPattern" are not colours: pass them
     *  as the two trailing arguments (workshop skins read them from
     *  the JSON top level). A supplied switch colour also drives
     *  primary and primaryContainer unless those are given explicitly,
     *  and picks the selected-segment text colour by luminance. */
    public static TactileTheme fromRoles(String skin,
            java.util.Map<String, Integer> colors, boolean dark,
            boolean panelPattern) {
        final TactileTheme base = haze();
        final int panelActive = role(colors, "panelActive", "switch",
                base.panelActive);
        final int surface = role(colors, "surface", "chassis", base.surface);
        final int onPrimaryContainer;
        final int onPrimary;
        if (colors.containsKey("onPrimaryContainer")) {
            onPrimaryContainer = colors.get("onPrimaryContainer");
        } else if (colors.containsKey("panelActive")
                || colors.containsKey("switch")) {
            onPrimaryContainer = isDarkColor(panelActive)
                    ? 0xFFFFFFFF : 0xFF1C181B;
        } else {
            onPrimaryContainer = base.onPrimaryContainer;
        }
        if (colors.containsKey("onPrimary")) {
            onPrimary = colors.get("onPrimary");
        } else if (colors.containsKey("panelActive")
                || colors.containsKey("switch")) {
            onPrimary = isDarkColor(panelActive) ? 0xFFFFFFFF : 0xFF1C181B;
        } else {
            onPrimary = base.onPrimary;
        }
        return new TactileTheme(skin,
                panelActive, role(colors, "accent", null, base.accent),
                role(colors, "shutterCore", null, base.shutterCore),
                role(colors, "shutterRing", null, base.shutterRing),
                role(colors, "shadowLight", null, base.shadowLight),
                role(colors, "shadowDark", null, base.shadowDark),
                role(colors, "primary", null, panelActive),
                onPrimary,
                role(colors, "primaryContainer", null, panelActive),
                onPrimaryContainer,
                role(colors, "secondary", null, base.secondary),
                role(colors, "secondaryContainer", null,
                        base.secondaryContainer),
                role(colors, "onSecondaryContainer", null,
                        base.onSecondaryContainer),
                role(colors, "tertiary", null, base.tertiary),
                role(colors, "tertiaryContainer", null,
                        base.tertiaryContainer),
                role(colors, "onTertiaryContainer", null,
                        base.onTertiaryContainer),
                surface,
                role(colors, "surfaceDim", null, base.surfaceDim),
                role(colors, "surfaceBright", null, base.surfaceBright),
                role(colors, "surfaceContainerLowest", null,
                        base.surfaceContainerLowest),
                role(colors, "surfaceContainerLow", null,
                        base.surfaceContainerLow),
                role(colors, "surfaceContainer", null,
                        base.surfaceContainer),
                role(colors, "surfaceContainerHigh", null,
                        base.surfaceContainerHigh),
                role(colors, "surfaceContainerHighest", null,
                        base.surfaceContainerHighest),
                role(colors, "onSurface", null, base.onSurface),
                role(colors, "onSurfaceVariant", null,
                        base.onSurfaceVariant),
                role(colors, "outline", null, base.outline),
                role(colors, "outlineVariant", null, base.outlineVariant),
                role(colors, "error", null, base.error),
                role(colors, "errorContainer", null, base.errorContainer),
                role(colors, "onErrorContainer", null,
                        base.onErrorContainer),
                role(colors, "scrim", null, base.scrim),
                role(colors, "inverseSurface", null, base.inverseSurface),
                role(colors, "inverseOnSurface", null,
                        base.inverseOnSurface),
                role(colors, "inversePrimary", null, base.inversePrimary),
                role(colors, "shutter", null, base.shutter),
                dark,
                role(colors, "frameLine", null, base.frameLine),
                role(colors, "levelLine", null, base.levelLine),
                panelPattern);
    }

    /** fromRoles with dark derived from the resolved surface colour and
     *  no pattern (the custom palette's form). */
    public static TactileTheme fromRoles(String skin,
            java.util.Map<String, Integer> colors) {
        final int surface = role(colors, "surface", "chassis",
                haze().surface);
        return fromRoles(skin, colors, isDarkColor(surface), false);
    }

    /** One role from the map: the primary key, then the alias, then the
     *  fallback. A null alias means "no alias". */
    private static int role(java.util.Map<String, Integer> colors,
            String key, String alias, int fallback) {
        final Integer v = colors.get(key);
        if (v != null) return v.intValue();
        if (alias != null) {
            final Integer a = colors.get(alias);
            if (a != null) return a.intValue();
        }
        return fallback;
    }

    /** True when a colour reads as dark (luminance below half). */
    public static boolean isDarkColor(int color) {
        final int r = (color >> 16) & 0xFF;
        final int g = (color >> 8) & 0xFF;
        final int b = color & 0xFF;
        return (0.299 * r + 0.587 * g + 0.114 * b) < 128.0;
    }
}
