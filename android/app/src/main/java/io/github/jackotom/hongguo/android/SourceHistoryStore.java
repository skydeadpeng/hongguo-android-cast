package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.*;
import org.json.*;

/** Independent local watch history for external 21 video sources.
 *  Strictly isolated from Hongguo's LibraryStore and official cloud account sync. */
final class SourceHistoryStore {
    private static final String PREFS = "android-source-history-v1";
    private static final String KEY_ITEMS = "items";
    static final int MAX_ITEMS = 40;

    private SourceHistoryStore() { }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Parses `<sourceId>:<rawSeriesId>` into {sourceId, rawSeriesId} or null if invalid. */
    static String[] splitKey(String compositeId) {
        if (compositeId == null) return null;
        int colon = compositeId.indexOf(':');
        if (colon <= 0 || colon >= compositeId.length() - 1) return null;
        String sourceId = compositeId.substring(0, colon);
        String seriesId = compositeId.substring(colon + 1);
        if (!sourceId.matches("[a-z0-9_-]{1,32}") || seriesId.length() > 160) return null;
        return new String[]{sourceId, seriesId};
    }

    static synchronized void record(Context context, JSONObject series, JSONObject episode, long positionMs, long durationMs) {
        record(context, series, episode, positionMs, durationMs, false);
    }

    static synchronized void record(Context context, JSONObject series, JSONObject episode, long positionMs, long durationMs, boolean flush) {
        if (context == null || series == null || episode == null) return;
        String composite = series.optString("seriesId", "");
        String[] parts = splitKey(composite);
        if (parts == null) return;
        String episodeId = episode.optString("vid", "");
        int index = episode.optInt("index", 0);
        if (episodeId.isEmpty() || index <= 0) return;
        long pos = Math.max(0L, positionMs);
        long dur = Math.max(0L, durationMs);
        if (dur > 0 && pos >= dur - 1500L) pos = 0L;
        try {
            JSONArray existing = readArray(prefs(context));
            JSONArray next = new JSONArray();
            JSONObject entry = new JSONObject()
                .put("key", composite)
                .put("sourceId", parts[0])
                .put("seriesId", parts[1])
                .put("title", series.optString("title", ""))
                .put("coverUrl", series.optString("coverUrl", ""))
                .put("episodeCount", Math.max(0, series.optInt("episodeCount", 0)))
                .put("episodeId", episodeId)
                .put("episodeIndex", index)
                .put("positionMs", pos)
                .put("durationMs", dur)
                .put("updatedAt", System.currentTimeMillis());
            next.put(entry);
            for (int i = 0; i < existing.length() && next.length() < MAX_ITEMS; i++) {
                JSONObject row = existing.optJSONObject(i);
                if (row == null || composite.equals(row.optString("key", ""))) continue;
                next.put(row);
            }
            SharedPreferences.Editor editor = prefs(context).edit().putString(KEY_ITEMS, next.toString());
            if (flush) editor.commit(); else editor.apply();
        } catch (JSONException ignored) { }
    }

    static synchronized int position(Context context, String compositeId, String episodeId) {
        if (context == null || compositeId == null || episodeId == null || episodeId.isEmpty()) return 0;
        JSONArray items = readArray(prefs(context));
        for (int i = 0; i < items.length(); i++) {
            JSONObject row = items.optJSONObject(i);
            if (row != null && compositeId.equals(row.optString("key", "")) && episodeId.equals(row.optString("episodeId", ""))) {
                long pos = row.optLong("positionMs", 0L);
                long dur = row.optLong("durationMs", 0L);
                if (pos <= 0L || (dur > 0L && pos >= dur - 1500L)) return 0;
                return (int) Math.min(Integer.MAX_VALUE, pos);
            }
        }
        return 0;
    }

    static synchronized JSONArray list(Context context) {
        if (context == null) return new JSONArray();
        return readArray(prefs(context));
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

    private static JSONArray readArray(SharedPreferences sp) {
        try {
            String raw = sp.getString(KEY_ITEMS, "[]");
            JSONArray arr = new JSONArray(raw == null ? "[]" : raw);
            JSONArray clean = new JSONArray();
            for (int i = 0; i < arr.length() && clean.length() < MAX_ITEMS; i++) {
                JSONObject row = arr.optJSONObject(i);
                if (row != null && splitKey(row.optString("key", "")) != null) clean.put(row);
            }
            return clean;
        } catch (Exception ignored) {
            return new JSONArray();
        }
    }
}
