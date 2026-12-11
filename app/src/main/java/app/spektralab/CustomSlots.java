package app.spektralab;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Custom skin slots ("我的自定义" drawer): up to 8 user-saved
 * palettes, each {id, name, panelActive, chassis, frameLine,
 * levelLine}, stored as a JSON array in the same SharedPreferences
 * ("tactile_theme", key "custom_slots"). Slot ids are stable
 * ("c1", "c2", ...) from a monotonic counter -- never array
 * indices, so deleting a slot cannot shift the others, and a
 * deleted id is never reused. Slot names are auto-generated as
 * "自定义 N" (N = the smallest unused number) and can be renamed.
 *
 * <p>Migration: the old single custom (the four custom_* keys) is
 * turned into slot "c1" ("自定义 1") the first time the slots are
 * read; when the user never picked custom colours, no slot is
 * created. The legacy keys are removed once the migration is saved,
 * so the array is the single source of truth afterwards. A bare
 * stored skin "custom" resolves (in TactileTheme) to the first
 * slot, or Haze when there is none.
 */
public class CustomSlots {

    private static final String TAG = "CustomSlots";
    /** At most this many saved custom palettes. */
    public static final int MAX_SLOTS = 8;

    private static final String PREFS = "tactile_theme";
    private static final String KEY_SLOTS = "custom_slots";
    /** Monotonic slot-id counter (never reused, never reset). */
    private static final String KEY_NEXT_ID = "custom_slot_next";

    /** One saved custom palette. Immutable; update by replacing. */
    public static final class Slot {
        public final String id;
        public final String name;
        public final int panelActive;
        public final int chassis;
        public final int frameLine;
        public final int levelLine;

        public Slot(String id, String name, int panelActive,
                int chassis, int frameLine, int levelLine) {
            this.id = id;
            this.name = name;
            this.panelActive = panelActive;
            this.chassis = chassis;
            this.frameLine = frameLine;
            this.levelLine = levelLine;
        }

        /** The slot's four colours, in TactileTheme.CUSTOM_KEYS order. */
        public int[] colors() {
            return new int[]{panelActive, chassis, frameLine, levelLine};
        }
    }

    /** All slots, in creation order. Migrates the legacy single
     *  custom on the first read (see migrateIfNeeded). Never null. */
    public static List<Slot> list(Context ctx) {
        migrateIfNeeded(ctx);
        return readSlots(ctx);
    }

    /** One slot by id, or null when there is no such slot. */
    public static Slot get(Context ctx, String id) {
        if (id == null) return null;
        for (Slot s : list(ctx)) {
            if (s.id.equals(id)) return s;
        }
        return null;
    }

    /** The first slot, or null when the drawer is empty. */
    public static Slot first(Context ctx) {
        final List<Slot> slots = list(ctx);
        return slots.isEmpty() ? null : slots.get(0);
    }

    /** Create a slot. Returns the new slot's id, or null when the
     *  drawer is full (MAX_SLOTS). The name is auto-generated as
     *  "自定义 N" (smallest unused N); rename it afterwards with
     *  updateSlot. */
    public static String createSlot(Context ctx, int[] colors) {
        final List<Slot> slots = list(ctx);
        if (slots.size() >= MAX_SLOTS) return null;
        final SharedPreferences prefs = prefs(ctx);
        int next = prefs.getInt(KEY_NEXT_ID, 1);
        if (next < 1) next = 1;
        final String id = "c" + next;
        prefs.edit().putInt(KEY_NEXT_ID, next + 1).apply();
        final String name = "自定义 " + nextSlotNumber(ctx);
        final Slot slot = new Slot(id, name,
                colors[0], colors[1], colors[2], colors[3]);
        slots.add(slot);
        saveSlots(ctx, slots);
        return id;
    }

    /** Rename and/or recolour a slot. A null name keeps the old
     *  name; a null colours array keeps the old colours. Returns
     *  false when the slot does not exist. */
    public static boolean updateSlot(Context ctx, String id,
            String name, int[] colors) {
        final List<Slot> slots = list(ctx);
        for (int i = 0; i < slots.size(); i++) {
            final Slot s = slots.get(i);
            if (!s.id.equals(id)) continue;
            final String newName = name != null ? name : s.name;
            final int[] c = colors != null ? colors : s.colors();
            slots.set(i, new Slot(s.id, newName,
                    c[0], c[1], c[2], c[3]));
            saveSlots(ctx, slots);
            return true;
        }
        return false;
    }

    /** Delete a slot. Returns false when the slot does not exist.
     *  Callers must fall back the skin (to Haze) when the deleted
     *  slot was in use -- nothing here rewrites the stored skin. */
    public static boolean deleteSlot(Context ctx, String id) {
        final List<Slot> slots = list(ctx);
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).id.equals(id)) {
                slots.remove(i);
                saveSlots(ctx, slots);
                return true;
            }
        }
        return false;
    }

    /** The smallest N (>= 1) whose auto-name "自定义 N" is not
     *  taken by an existing slot. */
    public static int nextSlotNumber(Context ctx) {
        final List<Slot> slots = readSlots(ctx);
        for (int n = 1; ; n++) {
            final String name = "自定义 " + n;
            boolean taken = false;
            for (Slot s : slots) {
                if (s.name.equals(name)) {
                    taken = true;
                    break;
                }
            }
            if (!taken) return n;
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Read the stored array. No migration, no writes; a corrupt
     *  array reads as empty (logged, not fatal). */
    private static List<Slot> readSlots(Context ctx) {
        final List<Slot> out = new ArrayList<>();
        final String json = prefs(ctx).getString(KEY_SLOTS, null);
        if (json == null) return out;
        try {
            final JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                final JSONObject o = arr.getJSONObject(i);
                final String id = o.optString("id", "");
                if (id.isEmpty()) continue;
                out.add(new Slot(id, o.optString("name", "自定义"),
                        o.optInt("panelActive", 0xFFE58AC4),
                        o.optInt("chassis", 0xFFEFE8EC),
                        o.optInt("frameLine", 0xCCFFFFFF),
                        o.optInt("levelLine", 0xFFF3B5DC)));
            }
        } catch (Throwable t) {
            Log.w(TAG, "custom slots unreadable: " + t.getMessage());
        }
        return out;
    }

    private static void saveSlots(Context ctx, List<Slot> slots) {
        final JSONArray arr = new JSONArray();
        for (Slot s : slots) {
            try {
                final JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("name", s.name);
                o.put("panelActive", s.panelActive);
                o.put("chassis", s.chassis);
                o.put("frameLine", s.frameLine);
                o.put("levelLine", s.levelLine);
                arr.put(o);
            } catch (Throwable t) {
                Log.w(TAG, "custom slot not saved: " + t.getMessage());
            }
        }
        prefs(ctx).edit().putString(KEY_SLOTS, arr.toString()).apply();
    }

    /** One-time migration of the legacy single custom (the four
     *  custom_* keys) into slot "c1" ("自定义 1"). Runs only while
     *  the array key is absent; once the array is saved (even
     *  empty), it never runs again. */
    private static void migrateIfNeeded(Context ctx) {
        final SharedPreferences prefs = prefs(ctx);
        if (prefs.contains(KEY_SLOTS)) return;
        final List<Slot> slots = new ArrayList<>();
        boolean legacy = false;
        for (String key : TactileTheme.CUSTOM_KEYS) {
            if (prefs.contains(key)) {
                legacy = true;
                break;
            }
        }
        if (legacy) {
            final int[] colors = new int[TactileTheme.CUSTOM_KEYS.length];
            for (int i = 0; i < colors.length; i++) {
                colors[i] = TactileTheme.getCustomColor(ctx, i);
            }
            slots.add(new Slot("c1", "自定义 1",
                    colors[0], colors[1], colors[2], colors[3]));
            prefs.edit().putInt(KEY_NEXT_ID, 2).apply();
        }
        // Save first (synchronously), then drop the legacy keys, so
        // a kill mid-migration cannot lose the colours.
        if (prefs.edit().putString(KEY_SLOTS,
                toJson(slots)).commit() && legacy) {
            final SharedPreferences.Editor e = prefs.edit();
            for (String key : TactileTheme.CUSTOM_KEYS) {
                e.remove(key);
            }
            e.apply();
        }
    }

    private static String toJson(List<Slot> slots) {
        final JSONArray arr = new JSONArray();
        for (Slot s : slots) {
            try {
                final JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("name", s.name);
                o.put("panelActive", s.panelActive);
                o.put("chassis", s.chassis);
                o.put("frameLine", s.frameLine);
                o.put("levelLine", s.levelLine);
                arr.put(o);
            } catch (Throwable ignored) {
                // A slot that cannot be serialised is skipped; the
                // migration still saves the rest.
            }
        }
        return arr.toString();
    }
}
