#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"

JAVAC="$JAVA_HOME/bin/javac"
JAVA="$JAVA_HOME/bin/java"
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
JSON_JAR="${JSON_JAR:-$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar}"
APP_CLASSES="$ROOT/android/app/build/intermediates/javac/phoneDebug/compilePhoneDebugJavaWithJavac/classes"

if [[ ! -d "$APP_CLASSES" ]] || [[ -n "$(find "$ROOT/android/app/src/tvbox/java" "$ROOT/android/app/src/main/java" -name '*.java' -newer "$APP_CLASSES" 2>/dev/null | head -n 1)" ]]; then
  gradle -p "$ROOT/android" --no-daemon compilePhoneDebugJavaWithJavac
fi

JSOUP_JAR=$(find "$HOME/.gradle/caches/modules-2" -name "jsoup-1.23.2.jar" | head -n 1)
OKHTTP_JAR=$(find "$HOME/.gradle/caches/modules-2" -name "okhttp-4.12.0.jar" | head -n 1)
OKIO_JAR=$(find "$HOME/.gradle/caches/modules-2" -name "okio-jvm-*.jar" | head -n 1)
KOTLIN_JAR=$(find "$HOME/.gradle/caches/modules-2" -name "kotlin-stdlib-[0-9]*.jar" | grep -v sources | head -n 1)
QJS_JAVA_JAR=$(find "$HOME/.gradle/caches/modules-2" -name "wrapper-java-3.2.3.jar" | head -n 1)
GSON_JAR=$(find "$HOME/.gradle/caches/modules-2" -name "gson-2.11.0.jar" | head -n 1)
ZXING_JAR=$(find "$HOME/.gradle/caches/modules-2" -name "core-3.5.3.jar" | head -n 1)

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
}
EOF

"$JAVAC" --release 17 -encoding UTF-8 -d "$TMP/classes" "$TMP/stubs/Base64.java" "$TMP/stubs/Looper.java" "$TMP/stubs/Handler.java"
"$JAVAC" --release 17 -encoding UTF-8 -cp "$TMP/classes:$APP_CLASSES:$JSON_JAR:$JSOUP_JAR:$OKHTTP_JAR:$ANDROID_JAR" -d "$TMP/classes" "$ROOT/android/tests/TvBoxCoreTest.java"

RUN_CP="$TMP/classes:$JSON_JAR:$APP_CLASSES:$JSOUP_JAR:$OKHTTP_JAR:$OKIO_JAR:$KOTLIN_JAR:$QJS_JAVA_JAR:$GSON_JAR:$ZXING_JAR:$ANDROID_JAR"
"$JAVA" -cp "$RUN_CP" io.github.jackotom.hongguo.android.TvBoxCoreTest
