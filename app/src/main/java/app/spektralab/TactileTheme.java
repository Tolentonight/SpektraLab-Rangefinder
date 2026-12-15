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
 *   <li>Console 2001 (light): periwinkle beveled brushed-metal
 *       chassis, carbon-black halftone selected states and LED
 *       windows, amber reserved for wayfinding only (selected text,
 *       viewfinder frame/level/focus, EV index, LED digits, shutter
 *       centre). The console2001 marker switches the tactile views
 *       to that drawing language; it is an internal preset flag,
 *       not part of the workshop JSON spec.</li>
 *   <li>自定义档位 ("custom:&lt;id&gt;"): user-saved palettes in the
 *       "我的自定义" drawer (see CustomSlots) -- Haze as the base,
 *       with four user-picked colours (switch / chassis /
 *       viewfinder frame lines / level line). The old single
 *       "custom" id resolves to the first slot (or Haze).</li>
 * </ul>
 *
 * <p>Auto-contrast: custom and workshop skins are built by
 * fromRoles() from a Haze base, so a dark chassis no longer leaves
 * Haze's dark text unreadable -- the text roles (onSurface,
 * onSurfaceVariant, outline, outlineVariant, the inverse pair) and
 * the container ladder are derived from the resolved surface
 * luminance. Explicitly supplied colours always win over the
 * derivation. The built-in presets and Pop keep their hand-tuned
 * colours untouched.
 *
 * <p>Shutter patterns: every skin carries a shutterPattern id
 * ("solid" / "dots" / "rings" / "starburst" / "checker" /
 * "stripes"); Pop defaults to starburst, everything else to solid.
 * The user can override it in the settings sheet (prefs key
 * "shutter_pattern"); the override wins over the skin default.
 * TactileShutterView draws the pattern on the shutter core.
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
    /** Console 2001 preset: periwinkle metal chassis, carbon-black
     *  halftone selected states, amber wayfinding only. */
    public static final String SKIN_CONSOLE2001 = "console2001";
    /** Cream Console preset: cream plastic chassis, dark-brown top
     *  bar with vent slots, orange wayfinding, orange selected fill. */
    public static final String SKIN_CREAM = "creamconsole";
    /** Legacy single-custom id. It is NOT in SKINS any more -- custom
     *  palettes live in slots ("custom:&lt;id&gt;", see CustomSlots)
     *  -- but a stored "custom" still resolves to the first slot
     *  (or Haze), so users who set it before slots keep their
     *  colours. isBuiltin("custom") stays true so a workshop skin
     *  can never take this id. */
    public static final String SKIN_CUSTOM = "custom";
    /** The built-in skins, in settings-sheet order. Custom slots and
     *  workshop skins are listed separately (see allSkinIds and the
     *  "我的自定义" drawer) and are not in this array. */
    public static final String[] SKINS = {SKIN_HAZE, SKIN_FOREST, SKIN_LEICA,
            SKIN_POP, SKIN_CONSOLE2001, SKIN_CREAM};
    public static final String[] SKIN_LABELS = {"Haze 粉灰", "Forest 绿机",
            "Leica 黑银", "Pop 波普", "Console 2001", "Cream Console"};

    // Console 2001 palette (only the console2001 preset and its
    // drawing branches read these; other skins never see them).
    /** Amber wayfinding light: selected text/glow, viewfinder
     *  frame/level/focus, EV index, LED digits, shutter centre.
     *  Used nowhere else on this skin. */
    public static final int CONSOLE_AMBER = 0xFFFFB000;
    /** Carbon-black halftone base (selected states, LED windows). */
    public static final int CONSOLE_CARBON = 0xFF14161D;
    /** Carbon gradient top / raised carbon edge. */
    public static final int CONSOLE_CARBON_HI = 0xFF262A35;
    /** Engraved label ink on the metal chassis. */
    public static final int CONSOLE_ENGRAVED = 0xFF2A3468;
    /** Chassis / plate border. */
    public static final int CONSOLE_BORDER = 0xFF5D6FB4;
    /** Pale periwinkle text on carbon (unselected LED-adjacent labels). */
    public static final int CONSOLE_PALE = 0xFFD5DDF9;

    // Cream Console palette (same retro-hardware layout, warm plastic).
    /** Orange wayfinding light (Cream's amber role). */
    public static final int CREAM_ORANGE = 0xFFFF7A1A;
    /** Dark-brown topbar / bezel / LED base. */
    public static final int CREAM_BROWN = 0xFF2B1810;
    public static final int CREAM_BROWN_HI = 0xFF4A2C1C;
    /** Engraved brown label ink. */
    public static final int CREAM_ENGRAVED = 0xFF5C3A1E;
    /** Chassis / plate border. */
    public static final int CREAM_BORDER = 0xFFB08D57;
    /** Cream text on brown / orange. */
    public static final int CREAM_PALE = 0xFFFDF3DF;

    private static final String PREFS = "tactile_theme";
    private static final String KEY_SKIN = "skin";
    /** Custom-palette colour keys (int ARGB, same prefs). */
    private static final String KEY_CUSTOM_PANEL_ACTIVE = "custom_panelActive";
    private static final String KEY_CUSTOM_CHASSIS = "custom_chassis";
    private static final String KEY_CUSTOM_FRAME_LINE = "custom_frameLine";
    private static final String KEY_CUSTOM_LEVEL_LINE = "custom_levelLine";
    /** Shutter-pattern user override (a pattern id string, same
     *  prefs). Absent means "follow the skin's own default". */
    private static final String KEY_SHUTTER_PATTERN = "shutter_pattern";

    /** Shutter pattern ids (drawn on the shutter core by
     *  TactileShutterView). */
    public static final String SHUTTER_PATTERN_SOLID = "solid";
    public static final String SHUTTER_PATTERN_DOTS = "dots";
    public static final String SHUTTER_PATTERN_RINGS = "rings";
    public static final String SHUTTER_PATTERN_STAR = "starburst";
    public static final String SHUTTER_PATTERN_CHECKER = "checker";
    public static final String SHUTTER_PATTERN_STRIPES = "stripes";
    public static final String[] SHUTTER_PATTERNS = {
            SHUTTER_PATTERN_SOLID, SHUTTER_PATTERN_DOTS,
            SHUTTER_PATTERN_RINGS, SHUTTER_PATTERN_STAR,
            SHUTTER_PATTERN_CHECKER, SHUTTER_PATTERN_STRIPES};
    public static final String[] SHUTTER_PATTERN_LABELS = {
            "纯色", "半调圆点", "同心圆", "星芒", "棋盘格", "斜条纹"};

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
    /** The skin's default shutter pattern id (one of
     *  SHUTTER_PATTERNS). Pop defaults to starburst, everything else
     *  to solid. A user override in prefs ("shutter_pattern") wins
     *  over this; see effectiveShutterPattern(). */
    public final String shutterPattern;
    /** True only for the Console 2001 preset: the tactile views draw
     *  the periwinkle metal / carbon halftone / amber-wayfinding
     *  language instead of the plain tactile fills. Internal preset
     *  marker (like panelPattern for Pop); workshop skins cannot set
     *  it and the JSON spec does not carry it. */
    public final boolean console2001;
    /** True only for Cream Console. console2001 stays true for both
     *  retro-hardware presets (it gates the shared layout/drawing
     *  language); creamConsole picks the warm palette variant. */
    public final boolean creamConsole;

    /** Wayfinding light colour of the retro preset in use. */
    public int retroWayfinding() {
        return creamConsole ? CREAM_ORANGE : CONSOLE_AMBER;
    }

    /** Engraved label ink of the retro preset in use. */
    public int retroEngraved() {
        return creamConsole ? CREAM_ENGRAVED : CONSOLE_ENGRAVED;
    }

    /** Pale text on the dark retro surfaces. */
    public int retroPale() {
        return creamConsole ? CREAM_PALE : CONSOLE_PALE;
    }

    /** Selected-state text: amber on carbon (Console), cream on
     *  orange fill (Cream). */
    public int retroSelectedText() {
        return creamConsole ? 0xFFFFF7EA : CONSOLE_AMBER;
    }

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
                         int frameLine, int levelLine, boolean panelPattern,
                         String shutterPattern, boolean console2001) {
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
        this.shutterPattern = shutterPattern != null
                && isValidShutterPattern(shutterPattern)
                ? shutterPattern : SHUTTER_PATTERN_SOLID;
        this.console2001 = console2001;
        this.creamConsole = SKIN_CREAM.equals(skin);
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
                0xCCFFFFFF, 0xFFF3B5DC, false, SHUTTER_PATTERN_SOLID,
                false);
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
                0xCCFFFFFF, 0xFFF2D488, false, SHUTTER_PATTERN_SOLID,
                false);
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
                0xCCFFFFFF, 0xFFD93829, false, SHUTTER_PATTERN_SOLID,
                false);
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
                0xCCFFFFFF, 0xFF0057B8, true, SHUTTER_PATTERN_STAR, false);
    }

    /** Console 2001: periwinkle beveled brushed-metal chassis
     *  (gradient #BCC8F2 -> #93A5DC -> #C9D3F6 -> #8296D2, drawn by
     *  Console2001Drawable; surface is its mid tone), carbon-black
     *  halftone selected states (panelActive / primaryContainer) with
     *  amber selected text (onPrimaryContainer), engraved indigo
     *  labels (onSurface) and amber frame/level lines. Amber is the
     *  primary/accent wayfinding colour and appears nowhere else:
     *  containers, text and outlines stay in the periwinkle family.
     *  Light theme (dark status-bar icons on the pale chassis);
     *  every colour is explicit, so auto-contrast never touches it. */
    public static TactileTheme console2001() {
        return new TactileTheme(SKIN_CONSOLE2001,
                CONSOLE_CARBON, CONSOLE_AMBER, 0xFFB9C6F0, 0xFF2C3140,
                0xBFFFFFFF, 0x59262F5E,
                CONSOLE_AMBER, CONSOLE_CARBON, CONSOLE_CARBON,
                CONSOLE_AMBER,
                CONSOLE_CARBON_HI, 0xFFC9D3F6, CONSOLE_ENGRAVED,
                CONSOLE_BORDER, 0xFFD5DDF9, CONSOLE_ENGRAVED,
                0xFF93A5DC, 0xFF8296D2, 0xFFC9D3F6,
                0xFFD5DDF9, 0xFFBCC8F2, 0xFFA9B9E8, 0xFF93A5DC, 0xFF8296D2,
                CONSOLE_ENGRAVED, 0xFF3D4C96, CONSOLE_BORDER, 0xFF7E90CC,
                0xFFB3261E, 0xFFF9DEDC, 0xFF601410, 0x80000000,
                CONSOLE_CARBON, CONSOLE_AMBER, CONSOLE_AMBER, 0xFFB9C6F0,
                false,
                0x33FFFFFF, CONSOLE_AMBER, false,
                SHUTTER_PATTERN_SOLID, true);
    }

    /** Cream Console: cream plastic chassis (gradient #F7ECD4 ->
     *  #ECD9B4 -> #FAF1DC -> #E2C491 drawn by Console2001Drawable;
     *  surface is its mid tone), dark-brown topbar/bezel/LED,
     *  orange selected fill (panelActive / primaryContainer) with
     *  cream selected text, engraved brown labels, orange
     *  frame/level wayfinding. Light theme; explicit colours. */
    public static TactileTheme creamConsole() {
        return new TactileTheme(SKIN_CREAM,
                0xFFF2620F, CREAM_ORANGE, 0xFFF7ECD4, 0xFF8A6A38,
                0xBFFFFFFF, 0x597A5428,
                CREAM_ORANGE, 0xFFFFF7EA, 0xFFF2620F,
                0xFFFFF7EA,
                CREAM_BROWN_HI, 0xFFFAF1DC, CREAM_ENGRAVED,
                CREAM_BORDER, 0xFFFDF6E3, CREAM_ENGRAVED,
                0xFFECD9B4, 0xFFE2C491, 0xFFFAF1DC,
                0xFFFDF6E3, 0xFFF7ECD4, 0xFFF0DCBA, 0xFFECD9B4, 0xFFE2C491,
                CREAM_ENGRAVED, 0xFF7A5428, CREAM_BORDER, 0xFFC9A86A,
                0xFFB3261E, 0xFFF9DEDC, 0xFF601410, 0x80000000,
                CREAM_BROWN, CREAM_ORANGE, CREAM_ORANGE, 0xFFF7ECD4,
                false,
                0x33FFFFFF, CREAM_ORANGE, false,
                SHUTTER_PATTERN_SOLID, true);
    }

    /** The theme for a built-in skin id; unknown ids fall back to Haze.
     *  "custom" without a Context cannot read the stored colours, so it
     *  also falls back to Haze here; use forSkin(Context, String) for
     *  custom and workshop ids. */
    public static TactileTheme forSkin(String skin) {
        if (SKIN_FOREST.equals(skin)) return forest();
        if (SKIN_LEICA.equals(skin)) return leica();
        if (SKIN_POP.equals(skin)) return pop();
        if (SKIN_CONSOLE2001.equals(skin)) return console2001();
        if (SKIN_CREAM.equals(skin)) return creamConsole();
        return haze();
    }

    /** The theme for any skin id, including custom slots and workshop
     *  skins. A missing slot or unreadable workshop file falls back
     *  to Haze. */
    public static TactileTheme forSkin(Context ctx, String skin) {
        if (skin != null && skin.startsWith("custom:")) {
            final CustomSlots.Slot slot =
                    CustomSlots.get(ctx, skin.substring(7));
            if (slot != null) return slotTheme(slot);
            return haze();
        }
        if (SKIN_CUSTOM.equals(skin)) return custom(ctx);
        if (skin != null && !isBuiltin(skin)) {
            final TactileTheme w = WorkshopSkinStore.load(ctx, skin);
            if (w != null) return w;
            return haze();
        }
        return forSkin(skin);
    }

    /** True for the built-in ids. "custom" (the legacy single-custom
     *  id) stays reserved even though it is no longer in SKINS, so a
     *  workshop skin can never take it. Slot ids ("custom:c1") are
     *  not built-in. */
    public static boolean isBuiltin(String skin) {
        if (SKIN_CUSTOM.equals(skin)) return true;
        for (String s : SKINS) {
            if (s.equals(skin)) return true;
        }
        return false;
    }

    /** All skin ids in settings-sheet order: the built-ins, then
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

    /** The legacy "custom" skin: the first slot when any exists
     *  (the migration turns the old single custom into slot "c1"),
     *  otherwise the old single-custom colours (or the Haze
     *  defaults when the user never picked any). */
    public static TactileTheme custom(Context ctx) {
        final CustomSlots.Slot first = CustomSlots.first(ctx);
        if (first != null) return slotTheme(first);
        final java.util.Map<String, Integer> colors =
                new java.util.HashMap<>();
        colors.put("panelActive", getCustomColor(ctx, 0));
        colors.put("chassis", getCustomColor(ctx, 1));
        colors.put("frameLine", getCustomColor(ctx, 2));
        colors.put("levelLine", getCustomColor(ctx, 3));
        return fromRoles(SKIN_CUSTOM, colors);
    }

    /** A slot's theme: Haze as the base, the slot's four colours
     *  overridden (auto-contrast included, via fromRoles). */
    public static TactileTheme slotTheme(CustomSlots.Slot slot) {
        final java.util.Map<String, Integer> colors =
                new java.util.HashMap<>();
        colors.put("panelActive", slot.panelActive);
        colors.put("chassis", slot.chassis);
        colors.put("frameLine", slot.frameLine);
        colors.put("levelLine", slot.levelLine);
        return fromRoles("custom:" + slot.id, colors);
    }

    /** Build a theme from a colour map, defaulting every missing role to
     *  Haze. Keys are the role names ("primary", "surface", "accent",
     *  "panelActive", "frameLine", "levelLine", ...); the aliases
     *  "switch" (= panelActive) and "chassis" (= surface) are also
     *  accepted. "dark", "panelPattern" and "shutterPattern" are not
     *  colours: pass them as the trailing arguments (workshop skins
     *  read them from the JSON top level). A supplied switch colour
     *  also drives primary and primaryContainer unless those are
     *  given explicitly, and picks the selected-segment text colour
     *  by luminance.
     *
     * <p>Auto-contrast: the text roles (onSurface, onSurfaceVariant,
     *  outline, outlineVariant, the inverse pair) and the container
     *  ladder are derived from the resolved surface when the map
     *  does not give them explicitly -- a dark chassis gets light
     *  text on matching dark panels, a light chassis gets dark text
     *  on light panels, and a mid chassis gets whichever text reads
     *  better (see takesLightText). Explicitly supplied colours
     *  always win, so a workshop skin that sets its own text or
     *  container colours is untouched. */
    public static TactileTheme fromRoles(String skin,
            java.util.Map<String, Integer> colors, boolean dark,
            boolean panelPattern, String shutterPattern) {
        final TactileTheme base = haze();
        final int panelActive = role(colors, "panelActive", "switch",
                base.panelActive);
        final int surface = role(colors, "surface", "chassis", base.surface);
        final int accent = role(colors, "accent", null, base.accent);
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
        // Auto-contrast (see takesLightText): the text family and
        // the container ladder follow the resolved surface together,
        // so text and the panels it sits on can never disagree -- a
        // dark chassis gets light text on dark panels, a light
        // chassis gets dark text on light panels.
        final boolean lightText = takesLightText(surface);
        final int onSurface = role(colors, "onSurface", null,
                lightText ? TEXT_LIGHT : TEXT_DARK);
        final int onSurfaceVariant = role(colors, "onSurfaceVariant",
                null, lightText ? 0xFFB7CDB9 : 0xFF6C6770);
        final int outline = role(colors, "outline", null,
                lightText ? 0xFF7FA387 : 0xFFA79BA2);
        final int outlineVariant = role(colors, "outlineVariant", null,
                lightText ? 0xFF3D6B4A : 0xFFD8CFD5);
        final int inverseSurface = role(colors, "inverseSurface", null,
                lightText ? TEXT_LIGHT : 0xFF2C2D32);
        final int inverseOnSurface = role(colors, "inverseOnSurface",
                null, lightText ? TEXT_DARK : 0xFFF7F1F4);
        // Containers: the ladder is built from the surface so panels
        // track the chassis (dark chassis -> dark panels). Explicit
        // values win; the factors mirror the Haze/Forest ladders
        // (lowest is the extreme, container sits near the surface).
        final int surfaceDim = role(colors, "surfaceDim", null,
                shade(surface, lightText ? -0.12f : -0.08f));
        final int surfaceBright = role(colors, "surfaceBright", null,
                shade(surface, lightText ? 0.14f : 0.06f));
        final int surfaceContainerLowest = role(colors,
                "surfaceContainerLowest", null,
                shade(surface, lightText ? -0.28f : 0.28f));
        final int surfaceContainerLow = role(colors,
                "surfaceContainerLow", null,
                shade(surface, lightText ? -0.14f : 0.14f));
        final int surfaceContainer = role(colors, "surfaceContainer",
                null, shade(surface, lightText ? -0.06f : 0.03f));
        final int surfaceContainerHigh = role(colors,
                "surfaceContainerHigh", null,
                shade(surface, lightText ? 0.10f : -0.06f));
        final int surfaceContainerHighest = role(colors,
                "surfaceContainerHighest", null,
                shade(surface, lightText ? 0.20f : -0.14f));
        return new TactileTheme(skin,
                panelActive, accent,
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
                surfaceDim,
                surfaceBright,
                surfaceContainerLowest,
                surfaceContainerLow,
                surfaceContainer,
                surfaceContainerHigh,
                surfaceContainerHighest,
                onSurface,
                onSurfaceVariant,
                outline,
                outlineVariant,
                role(colors, "error", null, base.error),
                role(colors, "errorContainer", null, base.errorContainer),
                role(colors, "onErrorContainer", null,
                        base.onErrorContainer),
                role(colors, "scrim", null, base.scrim),
                inverseSurface,
                inverseOnSurface,
                role(colors, "inversePrimary", null, accent),
                role(colors, "shutter", null, base.shutter),
                dark,
                role(colors, "frameLine", null, base.frameLine),
                role(colors, "levelLine", null, base.levelLine),
                panelPattern,
                shutterPattern, false);
    }

    /** fromRoles with a solid shutter pattern (the custom palette's
     *  form; the user override in prefs still applies on top). */
    public static TactileTheme fromRoles(String skin,
            java.util.Map<String, Integer> colors, boolean dark,
            boolean panelPattern) {
        return fromRoles(skin, colors, dark, panelPattern,
                SHUTTER_PATTERN_SOLID);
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

    /** The two text extremes auto-contrast picks between: Haze's
     *  onSurface (near-black) and Forest's onSurface (near-white).
     *  Text is always one of these two, never a mid grey and never
     *  the surface's inverse -- the extremes give the best contrast
     *  on any surface. */
    private static final int TEXT_DARK = 0xFF232227;
    private static final int TEXT_LIGHT = 0xFFF4F7F4;

    /** WCAG relative luminance of an ARGB colour, 0..1 (sRGB
     *  channels linearised first). */
    public static double relativeLuminance(int color) {
        final double r = linearChannel(((color >> 16) & 0xFF) / 255.0);
        final double g = linearChannel(((color >> 8) & 0xFF) / 255.0);
        final double b = linearChannel((color & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearChannel(double c) {
        return c <= 0.04045 ? c / 12.92
                : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** WCAG contrast ratio between two relative luminances. */
    private static double contrastRatio(double l1, double l2) {
        final double hi = Math.max(l1, l2);
        final double lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** True when a colour reads as dark: relative luminance below
     *  0.5, the midpoint of the luminance scale. 0.5 is the
     *  theme-level dark/light classification (the `dark` flag,
     *  status-bar icons, the switch's text). It is NOT the text
     *  rule: a 0.5 threshold would give only ~2:1 contrast on a
     *  mid-luminance surface, so text is picked by max contrast
     *  instead (see takesLightText). Both use relativeLuminance --
     *  one function, two decisions. */
    public static boolean isDarkColor(int color) {
        return relativeLuminance(color) < 0.5;
    }

    /** True when the surface takes light text: the light text
     *  extreme has the better contrast ratio against it. Dark
     *  surfaces get light text, light surfaces get dark text, and a
     *  mid surface gets whichever reads better -- never worse than
     *  ~4:1 for these two extremes (the two candidates tie at a
     *  surface luminance of ~0.18, where both give ~4.5:1). */
    private static boolean takesLightText(int surface) {
        final double l = relativeLuminance(surface);
        return contrastRatio(l, relativeLuminance(TEXT_LIGHT))
                >= contrastRatio(l, relativeLuminance(TEXT_DARK));
    }

    /** Blend a colour toward white (f > 0) or black (f < 0) by |f|.
     *  Builds the container ladder from an arbitrary surface. */
    private static int shade(int color, float f) {
        final int r = (color >> 16) & 0xFF;
        final int g = (color >> 8) & 0xFF;
        final int b = color & 0xFF;
        final float a = Math.abs(f);
        final int t = f >= 0 ? 255 : 0;
        final int nr = Math.round(r + (t - r) * a);
        final int ng = Math.round(g + (t - g) * a);
        final int nb = Math.round(b + (t - b) * a);
        return 0xFF000000 | (nr << 16) | (ng << 8) | nb;
    }

    // ------------------------------------------------------------------
    // Shutter patterns.
    // ------------------------------------------------------------------

    /** True for a known shutter pattern id. */
    public static boolean isValidShutterPattern(String id) {
        if (id == null) return false;
        for (String p : SHUTTER_PATTERNS) {
            if (p.equals(id)) return true;
        }
        return false;
    }

    /** Display label for a shutter pattern id ("纯色" for unknown). */
    public static String shutterPatternLabel(String id) {
        for (int i = 0; i < SHUTTER_PATTERNS.length; i++) {
            if (SHUTTER_PATTERNS[i].equals(id)) {
                return SHUTTER_PATTERN_LABELS[i];
            }
        }
        return SHUTTER_PATTERN_LABELS[0];
    }

    /** The user's shutter-pattern override, or null when the user
     *  never picked one (follow the skin's default). */
    public static String getShutterPatternOverride(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SHUTTER_PATTERN, null);
    }

    /** Store a shutter-pattern override; null clears it (follow the
     *  skin's default again). */
    public static void setShutterPatternOverride(Context ctx, String id) {
        final SharedPreferences.Editor e = ctx.getSharedPreferences(
                PREFS, Context.MODE_PRIVATE).edit();
        if (id == null) {
            e.remove(KEY_SHUTTER_PATTERN);
        } else {
            e.putString(KEY_SHUTTER_PATTERN, id);
        }
        e.apply();
    }

    /** The shutter pattern in effect: the user's override when one is
     *  stored (and valid), otherwise the skin's own default. */
    public static String effectiveShutterPattern(Context ctx,
            TactileTheme theme) {
        final String override = getShutterPatternOverride(ctx);
        if (override != null && isValidShutterPattern(override)) {
            return override;
        }
        if (theme != null && isValidShutterPattern(theme.shutterPattern)) {
            return theme.shutterPattern;
        }
        return SHUTTER_PATTERN_SOLID;
    }
}
