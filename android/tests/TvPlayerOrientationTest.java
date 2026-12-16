package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.view.View;
import java.util.HashMap;
import java.util.Map;

/** Unit tests for Issue #25 TV screen orientation toggle, persistence, HDMI fallback, and portrait HUD thresholds. */
public final class TvPlayerOrientationTest {
    private static int checks;
    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL [" + checks + "] " + msg);
    }

    private static final class MemPrefs implements SharedPreferences {
        final Map<String, String> data = new HashMap<>();
        final Map<String, Boolean> bools = new HashMap<>();
        @Override public String getString(String key, String fallback) {
            return data.containsKey(key) ? data.get(key) : fallback;
        }
        @Override public boolean getBoolean(String key, boolean fallback) {
            return bools.containsKey(key) ? bools.get(key) : fallback;
        }
        @Override public Editor edit() {
            return new Editor() {
                final Map<String, String> staged = new HashMap<>();
                final Map<String, Boolean> stagedBools = new HashMap<>();
                final java.util.Set<String> removed = new java.util.HashSet<>();
                @Override public Editor putString(String key, String value) { removed.remove(key); staged.put(key, value); return this; }
                @Override public Editor putBoolean(String key, boolean value) { removed.remove(key); stagedBools.put(key, value); return this; }
                @Override public Editor remove(String key) { staged.remove(key); stagedBools.remove(key); removed.add(key); return this; }
                @Override public boolean commit() {
                    for (String k : removed) { data.remove(k); bools.remove(k); }
                    data.putAll(staged);
                    bools.putAll(stagedBools);
                    return true;
                }
                @Override public void apply() { commit(); }
            };
        }
    }

    private static final class FakeActivity extends Activity {
        final MemPrefs prefs;
        final Resources res = new Resources();
        FakeActivity(MemPrefs prefs, int orientation) {
            this.prefs = prefs;
            this.res.getConfiguration().orientation = orientation;
        }
        @Override public Context getApplicationContext() { return this; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
        @Override public Resources getResources() { return res; }
    }

    public static void main(String[] args) {
        // 1. Default state: TV builds default to landscape (tvPortrait == false)
        BuildConfig.IS_TV = true;
        MemPrefs prefs = new MemPrefs();
        FakeActivity tv = new FakeActivity(prefs, Configuration.ORIENTATION_LANDSCAPE);
        View root = new View(1280, 720);
        check(!TvPlayerOrientation.isPortraitPreference(tv), "default tvPortrait is false");
        TvPlayerOrientation.applySavedOnStartup(tv);
        check(tv.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, "default startup leaves manifest landscape untouched");
        check(TvPlayerOrientation.isActivityLandscape(tv, root), "1280x720 root is landscape");
        check("竖屏".equals(TvPlayerOrientation.buttonLabel(true)), "landscape button offers 竖屏");
        check("横屏".equals(TvPlayerOrientation.buttonLabel(false)), "portrait button offers 横屏");

        // 2. Phone running TV build toggles landscape -> portrait (persisted for VOD)
        boolean toPortrait = TvPlayerOrientation.toggle(tv, root, true);
        check(toPortrait, "first toggle switches to portrait");
        check(tv.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, "Activity requested PORTRAIT");
        check(TvPlayerOrientation.isPortraitPreference(tv), "tvPortrait persisted true");
        // Phone WindowManager completes rotation to 720x1280
        root.width = 720; root.height = 1280;
        tv.getResources().getConfiguration().orientation = Configuration.ORIENTATION_PORTRAIT;
        check(!TvPlayerOrientation.isActivityLandscape(tv, root), "720x1280 root detected as portrait");

        // 3. Subsequent drama launches directly in portrait when tvPortrait is saved on TV build
        FakeActivity nextDrama = new FakeActivity(prefs, Configuration.ORIENTATION_LANDSCAPE);
        TvPlayerOrientation.applySavedOnStartup(nextDrama);
        check(nextDrama.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, "next drama restores saved portrait on TV build");

        // 4. Phone flavor (IS_TV == false) ignores tvPortrait startup override
        BuildConfig.IS_TV = false;
        FakeActivity phone = new FakeActivity(prefs, Configuration.ORIENTATION_PORTRAIT);
        TvPlayerOrientation.applySavedOnStartup(phone);
        check(phone.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, "phone build ignores TV startup override");
        BuildConfig.IS_TV = true;

        // 5. Toggling back portrait -> landscape updates Activity and clears persisted tvPortrait
        boolean backToPortrait = TvPlayerOrientation.toggle(tv, root, true);
        check(!backToPortrait, "second toggle returns to landscape");
        check(tv.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, "Activity requested SENSOR_LANDSCAPE");
        check(!TvPlayerOrientation.isPortraitPreference(tv), "tvPortrait persisted false");

        // 6. Non-persisted toggle (TvBox / IPTV) rotates Activity without mutating Hongguo tvPortrait preference
        FakeActivity iptv = new FakeActivity(prefs, Configuration.ORIENTATION_LANDSCAPE);
        View iptvRoot = new View(1920, 1080);
        check(TvPlayerOrientation.toggle(iptv, iptvRoot, false), "IPTV toggle enters portrait");
        check(iptv.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, "IPTV requested PORTRAIT");
        check(!TvPlayerOrientation.isPortraitPreference(iptv), "non-persisted toggle does not alter tvPortrait preference");

        // 7. Fixed-HDMI TV fallback: even if WindowManager ignores PORTRAIT and keeps 1920x1080,
        //    pressing the button again cleanly restores SENSOR_LANDSCAPE and clears tvPortrait.
        FakeActivity fixedHdmi = new FakeActivity(prefs, Configuration.ORIENTATION_LANDSCAPE);
        View hdmiRoot = new View(1920, 1080);
        check(TvPlayerOrientation.toggle(fixedHdmi, hdmiRoot, true), "first click requests portrait");
        check(fixedHdmi.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, "PORTRAIT requested");
        // hdmiRoot stays 1920x1080 because HDMI output is fixed landscape!
        check(!TvPlayerOrientation.toggle(fixedHdmi, hdmiRoot, true), "second click on fixed-HDMI TV recovers back to landscape");
        check(fixedHdmi.getRequestedOrientation() == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, "SENSOR_LANDSCAPE restored");
        check(!TvPlayerOrientation.isPortraitPreference(fixedHdmi), "tvPortrait reset to false");

        // 8. Fallback to Configuration when root has not been laid out yet (0x0)
        View unmeasured = new View(0, 0);
        check(TvPlayerOrientation.computeIsLandscape(0, 0, Configuration.ORIENTATION_LANDSCAPE), "0x0 landscape config");
        check(!TvPlayerOrientation.computeIsLandscape(0, 0, Configuration.ORIENTATION_PORTRAIT), "0x0 portrait config");
        check(!TvPlayerOrientation.isActivityLandscape(new FakeActivity(prefs, Configuration.ORIENTATION_PORTRAIT), unmeasured), "unmeasured view uses Configuration");

        // 9. Narrow portrait TV HUD adaptation thresholds
        check(TvPlayerOrientation.needsCompactTvPortraitHud(360, 640, 1.0f), "360x640 mdpi phone needs compact portrait HUD");
        check(TvPlayerOrientation.needsCompactTvPortraitHud(720, 1280, 2.0f), "720x1280 xhdpi phone (360dp) needs compact portrait HUD");
        check(TvPlayerOrientation.needsCompactTvPortraitHud(1080, 1920, 2.75f), "1080x1920 ~392dp phone needs compact portrait HUD");
        check(!TvPlayerOrientation.needsCompactTvPortraitHud(1280, 720, 2.0f), "1280x720 landscape keeps standard single-row TV HUD");
        check(!TvPlayerOrientation.needsCompactTvPortraitHud(1920, 1080, 2.0f), "1920x1080 TV landscape keeps standard single-row TV HUD");
        check(!TvPlayerOrientation.needsCompactTvPortraitHud(1200, 1920, 2.0f), "600dp wide portrait tablet has room for single-row HUD");

        // 10. Issue #26 TVBox startup crash-loop guard (beginTvBoxSiteLoad / finishTvBoxSiteLoad)
        check(TvNativePrefs.beginTvBoxSiteLoad(tv, "cfg1", "bad_site"), "first boot load of cfg1::bad_site is permitted");
        // Simulate process crash before finishTvBoxSiteLoad runs -> next launch of same site must return false!
        check(!TvNativePrefs.beginTvBoxSiteLoad(tv, "cfg1", "bad_site"), "second boot after crash pauses auto-load and enters Safe Recovery Mode");
        // Recovery cleared the flag, so a subsequent manual retry or next boot re-arms cleanly
        check(TvNativePrefs.beginTvBoxSiteLoad(tv, "cfg1", "bad_site"), "post-recovery load re-arms guard");
        TvNativePrefs.finishTvBoxSiteLoad(tv);
        check(TvNativePrefs.beginTvBoxSiteLoad(tv, "cfg1", "bad_site"), "clean finishTvBoxSiteLoad allows normal next boot");
        // Different site while previous site was in-flight (e.g. switched config) is permitted
        check(TvNativePrefs.beginTvBoxSiteLoad(tv, "cfg2", "good_site"), "switching to a different config/site is permitted");
        TvNativePrefs.finishTvBoxSiteLoad(tv);

        System.out.println("TV_PLAYER_ORIENTATION_OK checks=" + checks);
    }
}
