#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
JSON_JAR="${JSON_JAR:-$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar}"
TMP="$(mktemp -d -t hongguo-drama-radar.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/android/content" "$TMP/android/os" "$TMP/classes"
printf 'package android.os; public final class Build { public static final class VERSION { public static final int SDK_INT = 35; } }\n' > "$TMP/android/os/Build.java"
cat > "$TMP/android/content/Context.java" <<'STUB'
package android.content;
import java.io.File;
public class Context {
    public File getFilesDir() { return null; }
    public Context getApplicationContext() { return this; }
}
STUB
SOURCE="$ROOT/android/app/src/main/java/io/github/jackotom/hongguo/android"
"$JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$JSON_JAR" -d "$TMP/classes" \
  "$TMP/android/os/Build.java" \
  "$TMP/android/content/Context.java" \
  "$SOURCE/UpdatePolicy.java" \
  "$SOURCE/DramaRadarClient.java" \
  "$SOURCE/DramaRadarRequests.java" \
  "$ROOT/android/tests/DramaRadarClientTest.java"
"$JAVA_HOME/bin/java" -cp "$TMP/classes:$JSON_JAR" io.github.jackotom.hongguo.android.DramaRadarClientTest
