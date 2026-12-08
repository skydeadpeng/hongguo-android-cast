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
JSOUP_JAR="${JSOUP_JAR:-$(cached_jar org.jsoup/jsoup/1.23.2 jsoup-1.23.2.jar)}"
OKHTTP_JAR="${OKHTTP_JAR:-$(cached_jar com.squareup.okhttp3/okhttp/4.12.0 okhttp-4.12.0.jar)}"
OKIO_JAR="${OKIO_JAR:-$(cached_jar com.squareup.okio/okio-jvm 'okio-jvm-*.jar')}"
KOTLIN_JAR="${KOTLIN_JAR:-$(find "$CACHE" -name 'kotlin-stdlib-[0-9]*.jar' | grep -v sources | head -n 1)}"
QJS_JAVA_JAR="${QJS_JAVA_JAR:-$(cached_jar wang.harlon.quickjs/wrapper-java/3.2.3 wrapper-java-3.2.3.jar)}"
GSON_JAR="${GSON_JAR:-$(cached_jar com.google.code.gson/gson/2.11.0 gson-2.11.0.jar)}"
ZXING_JAR="${ZXING_JAR:-$(cached_jar com.google.zxing/core/3.5.3 core-3.5.3.jar)}"

APP_CLASSES="$ROOT/android/app/build/intermediates/javac/phoneDebug/compilePhoneDebugJavaWithJavac/classes"
MARKER_CLASS="$APP_CLASSES/io/github/jackotom/hongguo/android/TvBoxWebDavSite.class"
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

"$JAVAC" --release 17 -encoding UTF-8 -d "$TMP/classes" "$TMP/stubs/Base64.java"
"$JAVAC" --release 17 -encoding UTF-8 -cp "$TMP/classes:$APP_CLASSES:$JSON_JAR:$JSOUP_JAR:$OKHTTP_JAR:$ANDROID_JAR" -d "$TMP/classes" "$ROOT/android/tests/P3FeaturesTest.java"

RUN_CP="$TMP/classes:$JSON_JAR:$APP_CLASSES:$JSOUP_JAR:$OKHTTP_JAR:$OKIO_JAR:$KOTLIN_JAR:$QJS_JAVA_JAR:$GSON_JAR:$ZXING_JAR:$ANDROID_JAR"
"$JAVA" -cp "$RUN_CP" io.github.jackotom.hongguo.android.P3FeaturesTest
