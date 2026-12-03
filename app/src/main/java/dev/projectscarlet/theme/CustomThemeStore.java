package dev.projectscarlet.theme;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Local storage for user-created custom Netflix themes.
 *
 * <p>Persists custom theme drafts as JSON in private app {@link SharedPreferences}
 * and never mutates built-in {@link ScarletTheme#presets()} definitions.
 */
public final class CustomThemeStore {

    private static final String PREFS_NAME = "scarlet_custom_themes";
    private static final String KEY_SAVED_THEMES_JSON = "saved_themes_v1";

    private static final String FIELD_ID = "id";
    private static final String FIELD_NAME = "name";
    private static final String FIELD_BASE_PRESET_ID = "basePresetId";
    private static final String FIELD_CSS = "css";
    private static final String FIELD_UPDATED_AT = "updatedAtMs";

    private final SharedPreferences prefs;

    public CustomThemeStore(Context context) {
        Objects.requireNonNull(context, "context");
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public synchronized List<SavedTheme> listAll() {
        String raw = prefs.getString(KEY_SAVED_THEMES_JSON, "[]");
        List<SavedTheme> items = parseJson(raw);
        items.sort(Comparator.comparingLong((SavedTheme t) -> t.updatedAtMs).reversed());
        return Collections.unmodifiableList(items);
    }

    public synchronized SavedTheme findById(String id) {
        if (id == null || id.isEmpty()) {
            return null;
        }
        for (SavedTheme item : listAll()) {
            if (id.equals(item.id)) {
                return item;
            }
        }
        return null;
    }

    public synchronized SavedTheme createNew(String name, String basePresetId, String css) {
        String cleanName = sanitizeName(name);
        String cleanBase = basePresetId != null ? basePresetId : "";
        String cleanCss = css != null ? css : "";
        SavedTheme created = new SavedTheme(
                UUID.randomUUID().toString(),
                cleanName,
                cleanBase,
                cleanCss,
                System.currentTimeMillis()
        );
        save(created);
        return created;
    }

    public synchronized void save(SavedTheme theme) {
        Objects.requireNonNull(theme, "theme");
        List<SavedTheme> existing = new ArrayList<>(parseJson(
                prefs.getString(KEY_SAVED_THEMES_JSON, "[]")));
        boolean replaced = false;
        for (int i = 0; i < existing.size(); i++) {
            if (existing.get(i).id.equals(theme.id)) {
                existing.set(i, theme);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            existing.add(theme);
        }
        writeJson(existing);
    }

    public synchronized boolean delete(String id) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        List<SavedTheme> existing = new ArrayList<>(parseJson(
                prefs.getString(KEY_SAVED_THEMES_JSON, "[]")));
        boolean removed = false;
        for (int i = existing.size() - 1; i >= 0; i--) {
            if (id.equals(existing.get(i).id)) {
                existing.remove(i);
                removed = true;
            }
        }
        if (removed) {
            writeJson(existing);
        }
        return removed;
    }

    private static String sanitizeName(String raw) {
        String trimmed = raw != null ? raw.trim() : "";
        return trimmed.isEmpty() ? "Custom Theme" : trimmed;
    }

    private static List<SavedTheme> parseJson(String raw) {
        List<SavedTheme> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return out;
        }
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) {
                    continue;
                }
                String id = obj.optString(FIELD_ID, "");
                String name = obj.optString(FIELD_NAME, "");
                if (id.isEmpty() || name.isEmpty()) {
                    continue;
                }
                String basePresetId = obj.optString(FIELD_BASE_PRESET_ID, "");
                String css = obj.optString(FIELD_CSS, "");
                long updatedAtMs = obj.optLong(FIELD_UPDATED_AT, 0L);
                out.add(new SavedTheme(id, name, basePresetId, css, updatedAtMs));
            }
        } catch (JSONException ignored) {
            // Return empty list if stored JSON is corrupted.
        }
        return out;
    }

    private void writeJson(List<SavedTheme> themes) {
        JSONArray array = new JSONArray();
        for (SavedTheme theme : themes) {
            JSONObject obj = new JSONObject();
            try {
                obj.put(FIELD_ID, theme.id);
                obj.put(FIELD_NAME, theme.name);
                obj.put(FIELD_BASE_PRESET_ID, theme.basePresetId);
                obj.put(FIELD_CSS, theme.css);
                obj.put(FIELD_UPDATED_AT, theme.updatedAtMs);
                array.put(obj);
            } catch (JSONException ignored) {
                // Skip unserializable entries.
            }
        }
        prefs.edit().putString(KEY_SAVED_THEMES_JSON, array.toString()).apply();
    }

    public static final class SavedTheme {
        public final String id;
        public final String name;
        public final String basePresetId;
        public final String css;
        public final long updatedAtMs;

        public SavedTheme(String id, String name, String basePresetId, String css, long updatedAtMs) {
            this.id = Objects.requireNonNull(id, "id");
            this.name = Objects.requireNonNull(name, "name");
            this.basePresetId = basePresetId != null ? basePresetId : "";
            this.css = css != null ? css : "";
            this.updatedAtMs = updatedAtMs;
        }
    }
}
