package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;
import org.json.*;

/** Independent local favorites store for the 25 bundled external video sources.
 *  Strictly isolated from Hongguo's LibraryStore and official cloud account sync. */
final class SourceFavoritesStore {
    private static final String PREFS = "android-source-favorites-v1";
    private static final String KEY_ITEMS = "items";
    static final int MAX_ITEMS = 120;

    private SourceFavoritesStore() { }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static synchronized JSONArray list(Context context) {
        if (context == null) return new JSONArray();
        return readArray(prefs(context));
    }

    static synchronized boolean isFavorite(Context context, String compositeKey) {
        if (context == null || SourceHistoryStore.splitKey(compositeKey) == null) return false;
        JSONArray items = readArray(prefs(context));
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.optJSONObject(i);
            if (row != null && compositeKey.equals(row.optString("key", ""))) return true;
        }
        return false;
    }

    static synchronized JSONArray toggle(Context context, String sourceId, String rawSeriesId,
                                         String title, String coverUrl, int episodeCount) {
        if (context == null || sourceId == null || rawSeriesId == null) return list(context);
        String composite = sourceId.trim() + ":" + rawSeriesId.trim();
        String[] parts = SourceHistoryStore.splitKey(composite);
        if (parts == null) return list(context);
        JSONArray existing = readArray(prefs(context));
        JSONArray kept = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < existing.length(); i++) {
            JSONObject row = existing.optJSONObject(i);
            if (row == null) continue;
            if (composite.equals(row.optString("key", ""))) {
                removed = true;
                continue;
            }
            kept.put(row);
        }
        JSONArray next;
        if (removed) {
            next = kept;
        } else {
            next = new JSONArray();
            try {
                String cleanTitle = title == null ? "" : title.trim();
                if (cleanTitle.length() > 200) cleanTitle = cleanTitle.substring(0, 200);
                String cleanCover = coverUrl == null ? "" : coverUrl.trim();
                if (cleanCover.length() > 2048) cleanCover = "";
                JSONObject entry = new JSONObject()
                    .put("key", composite)
                    .put("sourceId", parts[0])
                    .put("seriesId", parts[1])
                    .put("title", cleanTitle)
                    .put("coverUrl", cleanCover)
                    .put("episodeCount", Math.max(0, Math.min(10000, episodeCount)))
                    .put("addedAt", System.currentTimeMillis());
                next.put(entry);
            } catch (JSONException ignored) { }
            for (int i = 0; i < kept.length() && next.length() < MAX_ITEMS; i++) {
                next.put(kept.optJSONObject(i));
            }
        }
        prefs(context).edit().putString(KEY_ITEMS, next.toString()).apply();
        return next;
    }

    static synchronized JSONArray remove(Context context, String key) {
        if (context == null || key == null || key.isEmpty()) return list(context);
        JSONArray existing = readArray(prefs(context));
        JSONArray next = new JSONArray();
        for (int i = 0; i < existing.length(); i++) {
            JSONObject row = existing.optJSONObject(i);
            if (row != null && !key.equals(row.optString("key", ""))) next.put(row);
        }
        prefs(context).edit().putString(KEY_ITEMS, next.toString()).apply();
        return next;
    }

    static synchronized JSONArray clear(Context context) {
        if (context != null) prefs(context).edit().remove(KEY_ITEMS).apply();
        return new JSONArray();
    }

    static synchronized JSONArray exportBackup(Context context) {
        return list(context);
    }

    /** Merges non-sensitive external source favorites by composite key, keeping newer addedAt. */
    static synchronized int importBackup(Context context, JSONArray incoming) {
        if (context == null || incoming == null || incoming.length() == 0) return 0;
        JSONArray existing = readArray(prefs(context));
        Map<String, JSONObject> merged = new LinkedHashMap<>();
        for (int i = 0; i < existing.length(); i++) {
            JSONObject row = existing.optJSONObject(i);
            if (row == null) continue;
            String k = row.optString("key", "");
            if (SourceHistoryStore.splitKey(k) != null) merged.put(k, row);
        }
        int imported = 0;
        for (int i = 0; i < incoming.length() && i < MAX_ITEMS * 2; i++) {
            JSONObject row = incoming.optJSONObject(i);
            if (row == null) continue;
            String k = row.optString("key", "");
            String[] parts = SourceHistoryStore.splitKey(k);
            if (parts == null) continue;
            long incomingAt = Math.max(0L, row.optLong("addedAt", 0L));
            JSONObject prev = merged.get(k);
            if (prev != null && prev.optLong("addedAt", 0L) >= incomingAt) continue;
            String title = row.optString("title", "");
            if (title.length() > 200) title = title.substring(0, 200);
            String cover = row.optString("coverUrl", "");
            if (cover.length() > 2048) cover = "";
            try {
                JSONObject clean = new JSONObject()
                    .put("key", k)
                    .put("sourceId", parts[0])
                    .put("seriesId", parts[1])
                    .put("title", title)
                    .put("coverUrl", cover)
                    .put("episodeCount", Math.max(0, Math.min(10000, row.optInt("episodeCount", 0))))
                    .put("addedAt", incomingAt);
                merged.put(k, clean);
                imported++;
            } catch (JSONException ignored) { }
        }
        if (imported <= 0) return 0;
        List<JSONObject> sorted = new ArrayList<>(merged.values());
        sorted.sort((a, b) -> Long.compare(b.optLong("addedAt", 0L), a.optLong("addedAt", 0L)));
        JSONArray out = new JSONArray();
        for (int i = 0; i < sorted.size() && out.length() < MAX_ITEMS; i++) out.put(sorted.get(i));
        prefs(context).edit().putString(KEY_ITEMS, out.toString()).commit();
        return imported;
    }

    private static JSONArray readArray(SharedPreferences sp) {
        String raw = sp.getString(KEY_ITEMS, "[]");
        try {
            return new JSONArray(raw);
        } catch (JSONException ignored) {
            return new JSONArray();
        }
    }
}
