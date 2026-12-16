#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
JSON_JAR="${JSON_JAR:-$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar}"
TMP="$(mktemp -d -t hongguo-tv-orient.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$TMP/android/app" "$TMP/android/content/pm" "$TMP/android/content/res" "$TMP/android/media" "$TMP/android/os" "$TMP/android/view" "$TMP/io/github/jackotom/hongguo/android" "$TMP/classes"

cat > "$TMP/io/github/jackotom/hongguo/android/BuildConfig.java" <<'STUB'
package io.github.jackotom.hongguo.android;
public final class BuildConfig { public static boolean IS_TV = true; }
STUB

cat > "$TMP/android/os/Build.java" <<'STUB'
package android.os;
public final class Build { public static final class VERSION { public static int SDK_INT = 23; } }
STUB

cat > "$TMP/android/content/Context.java" <<'STUB'
package android.content;
import android.content.res.Resources;
public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public abstract Context getApplicationContext();
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
    public Resources getResources() { return new Resources(); }
}
STUB

cat > "$TMP/android/content/SharedPreferences.java" <<'STUB'
package android.content;
public interface SharedPreferences {
    String getString(String key, String fallback);
    boolean getBoolean(String key, boolean fallback);
    Editor edit();
    interface Editor {
        Editor putString(String key, String value);
        Editor putBoolean(String key, boolean value);
        Editor remove(String key);
        boolean commit();
        void apply();
    }
}
STUB

cat > "$TMP/android/content/pm/ActivityInfo.java" <<'STUB'
package android.content.pm;
public final class ActivityInfo {
    public static final int SCREEN_ORIENTATION_UNSPECIFIED = -1;
    public static final int SCREEN_ORIENTATION_LANDSCAPE = 0;
    public static final int SCREEN_ORIENTATION_PORTRAIT = 1;
    public static final int SCREEN_ORIENTATION_SENSOR_LANDSCAPE = 6;
    public static final int SCREEN_ORIENTATION_SENSOR_PORTRAIT = 7;
    public static final int SCREEN_ORIENTATION_REVERSE_PORTRAIT = 9;
}
STUB

cat > "$TMP/android/content/res/Configuration.java" <<'STUB'
package android.content.res;
public final class Configuration {
    public static final int ORIENTATION_PORTRAIT = 1;
    public static final int ORIENTATION_LANDSCAPE = 2;
    public int orientation = ORIENTATION_LANDSCAPE;
}
STUB

cat > "$TMP/android/content/res/Resources.java" <<'STUB'
package android.content.res;
public class Resources {
    private final Configuration cfg = new Configuration();
    public Configuration getConfiguration() { return cfg; }
}
STUB

cat > "$TMP/android/app/Activity.java" <<'STUB'
package android.app;
import android.content.Context;
import android.content.pm.ActivityInfo;
public abstract class Activity extends Context {
    private int requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    public void setRequestedOrientation(int requestedOrientation) { this.requestedOrientation = requestedOrientation; }
    public int getRequestedOrientation() { return requestedOrientation; }
}
STUB

cat > "$TMP/android/view/View.java" <<'STUB'
package android.view;
public class View {
    public int width, height;
    public View(int width, int height) { this.width = width; this.height = height; }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
}
STUB

cat > "$TMP/android/media/PlaybackParams.java" <<'STUB'
package android.media;
public final class PlaybackParams {
    private float speed = 1f;
    public PlaybackParams allowDefaults() { return this; }
    public PlaybackParams setSpeed(float s) { this.speed = s; return this; }
    public float getSpeed() { return speed; }
}
STUB

cat > "$TMP/android/media/MediaPlayer.java" <<'STUB'
package android.media;
public class MediaPlayer {
    public PlaybackParams getPlaybackParams() { return new PlaybackParams(); }
    public void setPlaybackParams(PlaybackParams p) {}
    public boolean isPlaying() { return false; }
    public void start() {}
    public void pause() {}
}
STUB

SRC="$ROOT/app/src/main/java/io/github/jackotom/hongguo/android"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 17 -target 17 -cp "$JSON_JAR" -d "$TMP/classes" \
    "$TMP/io/github/jackotom/hongguo/android/BuildConfig.java" \
    "$TMP/android/os/Build.java" \
    "$TMP/android/content/Context.java" \
    "$TMP/android/content/SharedPreferences.java" \
    "$TMP/android/content/pm/ActivityInfo.java" \
    "$TMP/android/content/res/Configuration.java" \
    "$TMP/android/content/res/Resources.java" \
    "$TMP/android/app/Activity.java" \
    "$TMP/android/view/View.java" \
    "$TMP/android/media/PlaybackParams.java" \
    "$TMP/android/media/MediaPlayer.java" \
    "$SRC/PlayerOptions.java" \
    "$SRC/TvNativePrefs.java" \
    "$SRC/TvPlayerOrientation.java" \
    "$ROOT/tests/TvPlayerOrientationTest.java"

"$JAVA_HOME/bin/java" -cp "$TMP/classes:$JSON_JAR" io.github.jackotom.hongguo.android.TvPlayerOrientationTest
