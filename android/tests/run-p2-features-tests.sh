#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
if [[ ! -x "$JAVA_HOME/bin/javac" ]]; then JAVA_HOME="$(dirname "$(dirname "$(command -v javac)")")"; fi
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"

JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
CACHE="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
cached_jar() { find "$CACHE/$1" -name "$2" -type f -print -quit 2>/dev/null || true; }

JSON_JAR="${JSON_JAR:-$(cached_jar org.json/json/20240303 json-20240303.jar)}"
if [[ ! -f "$JSON_JAR" ]]; then
  JSON_JAR="$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar"
fi
RHINO_JAR="${RHINO_JAR:-$(cached_jar org.mozilla/rhino/1.8.1 rhino-1.8.1.jar)}"
JSOUP_JAR="${JSOUP_JAR:-$(cached_jar org.jsoup/jsoup/1.23.2 jsoup-1.23.2.jar)}"
OKHTTP_JAR="${OKHTTP_JAR:-$(cached_jar com.squareup.okhttp3/okhttp/4.12.0 okhttp-4.12.0.jar)}"
OKIO_JAR="${OKIO_JAR:-$(cached_jar com.squareup.okio/okio-jvm 'okio-jvm-*.jar')}"
KOTLIN_JAR="${KOTLIN_JAR:-$(find "$CACHE" -name 'kotlin-stdlib-[0-9]*.jar' | grep -v sources | head -n 1)}"
QJS_JAVA_JAR="${QJS_JAVA_JAR:-$(cached_jar wang.harlon.quickjs/wrapper-java/3.2.3 wrapper-java-3.2.3.jar)}"
GSON_JAR="${GSON_JAR:-$(cached_jar com.google.code.gson/gson/2.11.0 gson-2.11.0.jar)}"
ZXING_JAR="${ZXING_JAR:-$(cached_jar com.google.zxing/core/3.5.3 core-3.5.3.jar)}"

APP_CLASSES="$ROOT/android/app/build/intermediates/javac/phoneDebug/compilePhoneDebugJavaWithJavac/classes"
MARKER_CLASS="$APP_CLASSES/io/github/jackotom/hongguo/android/WebDavAutoSync.class"
if [[ ! -f "$MARKER_CLASS" ]] || [[ -n "$(find "$ROOT/android/app/src/tvbox/java" "$ROOT/android/app/src/main/java" -name '*.java' -newer "$MARKER_CLASS" 2>/dev/null | head -n 1)" ]]; then
  gradle -p "$ROOT/android" --no-daemon compilePhoneDebugJavaWithJavac
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/stubs" "$TMP/classes"

cat > "$TMP/stubs/Base64.java" <<'EOF'
package android.util;
public final class Base64 {
    public static final int DEFAULT = 0;
    public static final int NO_PADDING = 1;
    public static final int NO_WRAP = 2;
    public static final int URL_SAFE = 8;
    public static String encodeToString(byte[] input, int flags) {
        java.util.Base64.Encoder enc = (flags & URL_SAFE) != 0 ? java.util.Base64.getUrlEncoder() : java.util.Base64.getEncoder();
        if ((flags & NO_PADDING) != 0) enc = enc.withoutPadding();
        return enc.encodeToString(input);
    }
    public static byte[] decode(String str, int flags) {
        java.util.Base64.Decoder dec = (flags & URL_SAFE) != 0 ? java.util.Base64.getUrlDecoder() : java.util.Base64.getDecoder();
        return dec.decode(str.replaceAll("\\s+", ""));
    }
}
EOF

cat > "$TMP/stubs/Looper.java" <<'EOF'
package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
}
EOF

cat > "$TMP/stubs/Handler.java" <<'EOF'
package android.os;
public class Handler {
    public Handler(Looper l) {}
    public boolean post(Runnable r) { return true; }
    public boolean postDelayed(Runnable r, long d) { return true; }
}
EOF

cat > "$TMP/stubs/Context.java" <<'EOF'
package android.content;
import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public static final String WIFI_SERVICE = "wifi";
    public static final String AUDIO_SERVICE = "audio";
    public static final String CONNECTIVITY_SERVICE = "connectivity";
    public static final String DOWNLOAD_SERVICE = "download";
    public static final String ACTIVITY_SERVICE = "activity";
    public static final String CLIPBOARD_SERVICE = "clipboard";

    private final Map<String, SharedPreferences> prefsMap = new HashMap<>();

    public Context getApplicationContext() { return this; }
    public abstract File getFilesDir();
    public Object getSystemService(String name) { return null; }

    public synchronized SharedPreferences getSharedPreferences(String name, int mode) {
        return prefsMap.computeIfAbsent(name, k -> new MemPrefs());
    }

    private static final class MemPrefs implements SharedPreferences {
        private final Map<String, Object> data = new HashMap<>();
        @Override public Map<String, ?> getAll() { return new HashMap<>(data); }
        @Override public String getString(String k, String d) { Object v = data.get(k); return v instanceof String ? (String) v : d; }
        @Override public Set<String> getStringSet(String k, Set<String> d) { return d; }
        @Override public int getInt(String k, int d) { Object v = data.get(k); return v instanceof Number ? ((Number) v).intValue() : d; }
        @Override public long getLong(String k, long d) { Object v = data.get(k); return v instanceof Number ? ((Number) v).longValue() : d; }
        @Override public float getFloat(String k, float d) { Object v = data.get(k); return v instanceof Number ? ((Number) v).floatValue() : d; }
        @Override public boolean getBoolean(String k, boolean d) { Object v = data.get(k); return v instanceof Boolean ? (Boolean) v : d; }
        @Override public boolean contains(String k) { return data.containsKey(k); }
        @Override public Editor edit() {
            return new Editor() {
                @Override public Editor putString(String k, String v) { data.put(k, v); return this; }
                @Override public Editor putStringSet(String k, Set<String> v) { data.put(k, v); return this; }
                @Override public Editor putInt(String k, int v) { data.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { data.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { data.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { data.put(k, v); return this; }
                @Override public Editor remove(String k) { data.remove(k); return this; }
                @Override public Editor clear() { data.clear(); return this; }
                @Override public boolean commit() { return true; }
                @Override public void apply() {}
            };
        }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
    }
}
EOF

"$JAVAC" --release 17 -encoding UTF-8 -cp "$ANDROID_JAR" -d "$TMP/classes" \
  "$TMP/stubs/Base64.java" "$TMP/stubs/Looper.java" "$TMP/stubs/Handler.java" "$TMP/stubs/Context.java"

"$JAVAC" --release 17 -encoding UTF-8 -cp "$TMP/classes:$APP_CLASSES:$JSON_JAR:$RHINO_JAR:$JSOUP_JAR:$OKHTTP_JAR:$ANDROID_JAR" \
  -d "$TMP/classes" "$ROOT/android/tests/P2FeaturesTest.java"

RUN_CP="$TMP/classes:$JSON_JAR:$APP_CLASSES:$RHINO_JAR:$JSOUP_JAR:$OKHTTP_JAR:$OKIO_JAR:$KOTLIN_JAR:$QJS_JAVA_JAR:$GSON_JAR:$ZXING_JAR:$ANDROID_JAR"
"$JAVA" -cp "$RUN_CP" io.github.jackotom.hongguo.android.P2FeaturesTest
