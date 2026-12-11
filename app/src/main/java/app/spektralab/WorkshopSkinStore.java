package app.spektralab;

import android.content.Context;
import android.graphics.Color;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Creative workshop: user-submitted camera skins.
 *
 * <p>A skin is a JSON file (see docs/WORKSHOP-SKIN-SPEC.md):
 * {"format": "spektra-skin", "version": 1, "name": "my_skin",
 * "label": "My Skin", "colors": {"switch": "#E30613", ...}}.
 * Installed skins live in filesDir/skins/workshop/&lt;name&gt;.json --
 * app-private storage, never committed to git, never in /tmp, no
 * network, no new permission (the file picker needs none).
 *
 * <p>Validation is strict and specific: validate() returns null when
 * the file is good, otherwise a Chinese message naming the exact
 * problem (which field is missing, which colour value is illegal),
 * so the user can fix the file instead of guessing. A file that
 * fails validation is never installed. A file that becomes unreadable
 * after install is skipped by list() and falls back to Haze in
 * TactileTheme.forSkin -- it can never crash the camera page.
 *
 * <p>Colour values are #RRGGBB or #AARRGGBB only (checked by regex
 * before Color.parseColor, so named colours and #RGB are refused
 * with a clear message). Unknown colour keys are ignored (forward
 * compatibility). The skin name must be [A-Za-z0-9_]+ and must not
 * collide with a built-in skin id.
 */
public class WorkshopSkinStore {

    private static final String TAG = "WorkshopSkin";
    /** Installed skins live here (filesDir/skins/workshop). */
    private static final String DIR_NAME = "skins";
    private static final String WORKSHOP_DIR = "workshop";
    /** Refuse absurd files; a skin is a few hundred bytes. */
    private static final int MAX_FILE_BYTES = 64 * 1024;
    private static final Pattern NAME_PATTERN =
            Pattern.compile("^[A-Za-z0-9_]+$");
    private static final Pattern COLOR_PATTERN =
            Pattern.compile("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$");

    /** One installed workshop skin: its id and display label. */
    public static final class WorkshopSkin {
        public final String name;
        public final String label;

        public WorkshopSkin(String name, String label) {
            this.name = name;
            this.label = label;
        }
    }

    /** The workshop directory, created on first use. */
    public static File workshopDir(Context ctx) {
        final File dir = new File(new File(ctx.getFilesDir(), DIR_NAME),
                WORKSHOP_DIR);
        dir.mkdirs();
        return dir;
    }

    /** Installed skins, sorted by name. A corrupt file is skipped
     *  (logged, not fatal) so one bad file cannot hide the rest. */
    public static List<WorkshopSkin> list(Context ctx) {
        final List<WorkshopSkin> out = new ArrayList<>();
        final File dir = workshopDir(ctx);
        final File[] files = dir.listFiles();
        if (files == null) return out;
        for (File f : files) {
            if (!f.isFile() || !f.getName().endsWith(".json")) continue;
            try {
                final JSONObject json =
                        new JSONObject(readFile(f));
                final String name = json.optString("name", "");
                if (!isValidName(name)) continue;
                String label = json.optString("label", "");
                if (label.trim().isEmpty()) label = name;
                out.add(new WorkshopSkin(name, label));
            } catch (Throwable t) {
                Log.w(TAG, "skip unreadable workshop skin "
                        + f.getName() + ": " + t.getMessage());
            }
        }
        out.sort((a, b) -> a.name.compareTo(b.name));
        return out;
    }

    /** Load an installed skin's theme, or null when the file is
     *  missing or fails validation. Never throws. */
    public static TactileTheme load(Context ctx, String name) {
        if (!isValidName(name)) return null;
        final File f = new File(workshopDir(ctx), name + ".json");
        if (!f.isFile()) return null;
        try {
            final String text = readFile(f);
            final String error = validate(text);
            if (error != null) {
                Log.w(TAG, "workshop skin " + name + " invalid: " + error);
                return null;
            }
            final JSONObject json = new JSONObject(text);
            final Map<String, Integer> colors = parseColors(json);
            final boolean dark;
            if (json.has("dark")) {
                dark = json.getBoolean("dark");
            } else {
                final Integer surface = colors.get("surface");
                final Integer chassis = colors.get("chassis");
                final int s = surface != null ? surface
                        : chassis != null ? chassis
                        : TactileTheme.haze().surface;
                dark = TactileTheme.isDarkColor(s);
            }
            final boolean pattern = json.optBoolean("pattern", false);
            final String shutterPattern =
                    json.optString("shutterPattern",
                            TactileTheme.SHUTTER_PATTERN_SOLID);
            return TactileTheme.fromRoles(name, colors, dark, pattern,
                    shutterPattern);
        } catch (Throwable t) {
            Log.w(TAG, "load workshop skin " + name + " failed: "
                    + t.getMessage());
            return null;
        }
    }

    /** Validate skin JSON text. Returns null when the file is good,
     *  otherwise a Chinese message naming the exact problem. */
    public static String validate(String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return "文件是空的";
        }
        if (jsonText.length() > MAX_FILE_BYTES) {
            return "文件过大（超过 64 KB），不是一个外观文件";
        }
        final JSONObject json;
        try {
            json = new JSONObject(jsonText);
        } catch (Throwable t) {
            return "JSON 解析失败：" + t.getMessage();
        }
        if (!json.has("format")) {
            return "缺少 format 字段，应为 \"spektra-skin\"";
        }
        if (!"spektra-skin".equals(json.optString("format", ""))) {
            return "format 应为 \"spektra-skin\"，现在是 \""
                    + json.optString("format", "") + "\"";
        }
        if (!json.has("version")) {
            return "缺少 version 字段，应为 1";
        }
        if (json.optInt("version", -1) != 1) {
            return "version 不支持：" + json.optInt("version", -1)
                    + "，本应用只支持 1";
        }
        if (!json.has("name")) {
            return "缺少 name 字段（英文 id，如 \"my_skin\"）";
        }
        final String name = json.optString("name", "");
        if (!isValidName(name)) {
            return "name \"" + name + "\" 不合法，只能用字母、数字、下划线";
        }
        if (TactileTheme.isBuiltin(name)) {
            return "name \"" + name + "\" 与内置皮肤重名，请换一个";
        }
        if (!json.has("label")) {
            return "缺少 label 字段（显示名，如 \"我的皮肤\"）";
        }
        if (json.optString("label", "").trim().isEmpty()) {
            return "label 不能为空";
        }
        if (!json.has("colors")) {
            return "缺少 colors 字段（至少要给一个颜色）";
        }
        final JSONObject colors;
        try {
            colors = json.getJSONObject("colors");
        } catch (Throwable t) {
            return "colors 应为一个对象，如 {\"switch\": \"#E30613\"}";
        }
        if (colors.length() == 0) {
            return "colors 不能为空，至少要给一个颜色";
        }
        final Iterator<String> keys = colors.keys();
        while (keys.hasNext()) {
            final String key = keys.next();
            final Object value = colors.opt(key);
            if (!(value instanceof String)) {
                return "颜色 \"" + key + "\" 的值应为字符串，如 \"#E30613\"";
            }
            final String v = (String) value;
            if (!COLOR_PATTERN.matcher(v).matches()) {
                return "颜色 \"" + key + "\" 的值 \"" + v
                        + "\" 不合法，应为 #RRGGBB 或 #AARRGGBB";
            }
        }
        if (json.has("dark") && !(json.opt("dark") instanceof Boolean)) {
            return "\"dark\" 应为 true 或 false";
        }
        if (json.has("pattern")
                && !(json.opt("pattern") instanceof Boolean)) {
            return "\"pattern\" 应为 true 或 false";
        }
        if (json.has("shutterPattern")) {
            final Object sp = json.opt("shutterPattern");
            if (!(sp instanceof String)
                    || !TactileTheme.isValidShutterPattern((String) sp)) {
                return "shutterPattern 应为 "
                        + "solid/dots/rings/starburst/checker/stripes 之一";
            }
        }
        return null;
    }

    /** Validate and install a skin file. Returns null on success,
     *  otherwise the validation/install error message. */
    public static String install(Context ctx, String jsonText) {
        final String error = validate(jsonText);
        if (error != null) return error;
        final String name;
        try {
            name = new JSONObject(jsonText).getString("name");
        } catch (Throwable t) {
            return "JSON 解析失败：" + t.getMessage();
        }
        final File dir = workshopDir(ctx);
        final File tmp = new File(dir, name + ".json.tmp");
        final File dst = new File(dir, name + ".json");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(jsonText.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            return "写入失败：" + e.getMessage();
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            return "写入失败：无法保存文件";
        }
        return null;
    }

    /** Delete an installed skin. Returns true when the file is gone. */
    public static boolean delete(Context ctx, String name) {
        if (!isValidName(name)) return false;
        final File dir = workshopDir(ctx);
        new File(dir, name + ".json.tmp").delete();
        return new File(dir, name + ".json").delete();
    }

    /** A usable skin id: letters, digits, underscore, not built-in. */
    public static boolean isValidName(String name) {
        return name != null && NAME_PATTERN.matcher(name).matches()
                && !TactileTheme.isBuiltin(name);
    }

    /** The colours object as role-name -> ARGB int. The caller has
     *  already validated, so parseColor cannot fail here; a failure
     *  still throws IllegalArgumentException naming the key. */
    private static Map<String, Integer> parseColors(JSONObject json)
            throws Exception {
        final JSONObject colors = json.getJSONObject("colors");
        final Map<String, Integer> out = new HashMap<>();
        final Iterator<String> keys = colors.keys();
        while (keys.hasNext()) {
            final String key = keys.next();
            final String value = colors.getString(key);
            try {
                out.put(key, Color.parseColor(value));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(
                        "颜色 \"" + key + "\" 的值 \"" + value
                        + "\" 不合法，应为 #RRGGBB 或 #AARRGGBB");
            }
        }
        return out;
    }

    private static String readFile(File f) throws IOException {
        final StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            final char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) >= 0) {
                sb.append(buf, 0, n);
            }
        }
        return sb.toString();
    }
}
