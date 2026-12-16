package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;

/** Isolated UI preferences for the native TV flavor (never mixed into Hongguo LibraryStore or cloud sync). */
final class TvNativePrefs {
    private static final String FILE = "tv_native_prefs_v1";
    private static final int MAX_TVBOX_SEARCH_HISTORY = 12;

    private TvNativePrefs() {}

    private static SharedPreferences prefs(Context context) {
        Context app = context.getApplicationContext();
        return (app == null ? context : app).getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static boolean showSources(Context context) {
        return prefs(context).getBoolean("showSources", false);
    }

    static void setShowSources(Context context, boolean show) {
        prefs(context).edit().putBoolean("showSources", show).apply();
    }

    static boolean showTvBox(Context context) {
        return prefs(context).getBoolean("showTvBox", false);
    }

    static void setShowTvBox(Context context, boolean show) {
        prefs(context).edit().putBoolean("showTvBox", show).apply();
    }

    static String lastSourceId(Context context) {
        return prefs(context).getString("lastSourceId", "");
    }

    static void setLastSourceId(Context context, String sourceId) {
        prefs(context).edit().putString("lastSourceId", sourceId == null ? "" : sourceId).apply();
    }

    static boolean adultSourcesConfirmed(Context context) {
        return prefs(context).getBoolean("adultSourcesConfirmed", false);
    }

    static void setAdultSourcesConfirmed(Context context, boolean confirmed) {
        prefs(context).edit().putBoolean("adultSourcesConfirmed", confirmed).apply();
    }

    static boolean tvBoxOnlyAvailable(Context context) {
        return prefs(context).getBoolean("tvBoxOnlyAvailable", false);
    }

    static void setTvBoxOnlyAvailable(Context context, boolean only) {
        prefs(context).edit().putBoolean("tvBoxOnlyAvailable", only).apply();
    }

    static List<String> tvBoxSearchHistory(Context context) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs(context).getString("tvBoxSearchHistory", "[]"));
            for (int i = 0; i < arr.length() && out.size() < MAX_TVBOX_SEARCH_HISTORY; i++) {
                String kw = arr.optString(i, "").trim();
                if (!kw.isEmpty() && !out.contains(kw)) out.add(kw);
            }
        } catch (Exception ignored) {}
        return out;
    }

    static void pushTvBoxSearchHistory(Context context, String keyword) {
        String clean = keyword == null ? "" : keyword.trim();
        if (clean.isEmpty()) return;
        List<String> list = tvBoxSearchHistory(context);
        list.remove(clean);
        list.add(0, clean);
        JSONArray arr = new JSONArray();
        for (int i = 0; i < Math.min(list.size(), MAX_TVBOX_SEARCH_HISTORY); i++) {
            arr.put(list.get(i));
        }
        prefs(context).edit().putString("tvBoxSearchHistory", arr.toString()).apply();
    }

    static void clearTvBoxSearchHistory(Context context) {
        prefs(context).edit().remove("tvBoxSearchHistory").apply();
    }

    /** Records an in-progress TVBox site auto-load on startup; returns false if the same site crashed
     *  on the previous launch so TvBoxNativeActivity enters safe recovery mode instead of crash-looping. */
    static boolean beginTvBoxSiteLoad(Context context, String configId, String siteKey) {
        String stamp = (configId == null ? "" : configId) + "::" + (siteKey == null ? "" : siteKey);
        if ("::".equals(stamp)) return true;
        SharedPreferences sp = prefs(context);
        String prev = sp.getString("tvBoxInFlightSite", "");
        if (stamp.equals(prev)) {
            sp.edit().remove("tvBoxInFlightSite").commit();
            return false;
        }
        sp.edit().putString("tvBoxInFlightSite", stamp).commit();
        return true;
    }

    static void finishTvBoxSiteLoad(Context context) {
        prefs(context).edit().remove("tvBoxInFlightSite").commit();
    }
}
