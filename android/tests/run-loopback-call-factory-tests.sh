#!/bin/bash
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
JSON_JAR="${JSON_JAR:-$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar}"
OKHTTP_JAR="$(find "$HOME/.gradle/caches" -name 'okhttp-4.12.0.jar' | head -1)"
OKIO_JAR="$(find "$HOME/.gradle/caches" -name 'okio-jvm-3.*.jar' | head -1)"
KOTLIN_JAR="$(find "$HOME/.gradle/caches" -name 'kotlin-stdlib-1.*.jar' | head -1)"
if [[ -z "$OKHTTP_JAR" || -z "$OKIO_JAR" ]]; then
  echo "Missing cached OkHttp/Okio jars in ~/.gradle/caches" >&2
  exit 1
fi
CP="$JSON_JAR:$OKHTTP_JAR:$OKIO_JAR${KOTLIN_JAR:+:$KOTLIN_JAR}"
SRC="$ROOT/android/app/src/main/java/io/github/jackotom/hongguo/android"
TMP="$(mktemp -d -t hongguo-loopback-call-test.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$TMP/android/annotation" "$TMP/android/content" "$TMP/android/os" "$TMP/android/security"
cat > "$TMP/android/annotation/TargetApi.java" <<'EOF'
package android.annotation;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
@Retention(RetentionPolicy.CLASS)
public @interface TargetApi { int value(); }
EOF
cat > "$TMP/android/content/Context.java" <<'EOF'
package android.content;
import java.io.File;
public class Context {
  public Context getApplicationContext() { return this; }
  public File getFilesDir() { return new File(System.getProperty("java.io.tmpdir")); }
}
EOF
cat > "$TMP/android/os/Build.java" <<'EOF'
package android.os;
public final class Build {
  public static final class VERSION { public static int SDK_INT = 23; }
}
EOF
cat > "$TMP/android/security/NetworkSecurityPolicy.java" <<'EOF'
package android.security;
import java.util.function.Predicate;
public final class NetworkSecurityPolicy {
  private static final NetworkSecurityPolicy INSTANCE = new NetworkSecurityPolicy();
  private static volatile boolean globalAllowed = false;
  private static volatile Predicate<String> hostAllowed = host -> false;
  public static NetworkSecurityPolicy getInstance() { return INSTANCE; }
  public static void setTestState(boolean global, Predicate<String> perHost) {
    globalAllowed = global;
    hostAllowed = perHost == null ? host -> false : perHost;
  }
  public boolean isCleartextTrafficPermitted() { return globalAllowed; }
  public boolean isCleartextTrafficPermitted(String hostname) { return hostAllowed.test(hostname); }
}
EOF
cat > "$TMP/LegacyTlsCompat.java" <<'EOF'
package io.github.jackotom.hongguo.android;
final class LegacyTlsCompat {
  static void configure(okhttp3.OkHttpClient.Builder b) {}
}
EOF

"$JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$CP" -d "$TMP" \
  "$TMP/android/annotation/TargetApi.java" \
  "$TMP/android/content/Context.java" \
  "$TMP/android/os/Build.java" \
  "$TMP/android/security/NetworkSecurityPolicy.java" \
  "$TMP/LegacyTlsCompat.java" \
  "$SRC/LegacyText.java" \
  "$SRC/MediaQuality.java" \
  "$SRC/UpdatePolicy.java" \
  "$SRC/NetworkGuard.java" \
  "$SRC/DlnaSession.java" \
  "$SRC/DlnaNetwork.java" \
  "$SRC/DlnaXml.java" \
  "$SRC/DlnaDevice.java" \
  "$SRC/DlnaControl.java" \
  "$SRC/IptvDrmHelper.java" \
  "$SRC/IptvParser.java" \
  "$SRC/IptvLogoResolver.java" \
  "$SRC/IptvDefaults.java" \
  "$SRC/IptvHttp.java" \
  "$SRC/IptvEpgEngine.java" \
  "$SRC/IptvAutoEngine.java" \
  "$SRC/IptvStore.java" \
  "$SRC/IptvMediaProxy.java" \
  "$SRC/MpegTsVideoProbe.java" \
  "$SRC/IptvCastProxy.java" \
  "$SRC/LoopbackCallFactory.java" \
  "$HERE/LoopbackCallFactoryTest.java"

"$JAVA_HOME/bin/java" -cp "$TMP:$CP" io.github.jackotom.hongguo.android.LoopbackCallFactoryTest
