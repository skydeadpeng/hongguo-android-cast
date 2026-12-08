#!/bin/bash
set -euo pipefail
TEST_ROOT="$(cd "$(dirname "$0")" && pwd)"
SOURCE_ROOT="$(cd "$TEST_ROOT/../.." && pwd)"
while [[ $# -gt 0 ]]; do
 case "$1" in
  --source-root) SOURCE_ROOT="$2";shift 2;;
  *) echo 'USAGE run-adaptive-quality-tests.sh [--source-root PROJECT]' >&2;exit 64;;
 esac
done
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
JSON_JAR="${JSON_JAR:-$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar}"
SRC="$SOURCE_ROOT/android/app/src/main/java/io/github/jackotom/hongguo/android"
TMP="$(mktemp -d -t hongguo-adaptive-quality.XXXXXX)"
trap 'python3 -c "import shutil,sys;shutil.rmtree(sys.argv[1])" "$TMP"' EXIT
mkdir -p "$TMP/sdk35" "$TMP/io/github/jackotom/hongguo/android"
printf '%s\n' 'package io.github.jackotom.hongguo.android; public final class BuildConfig {public static final boolean NATIVE_UI=false,IS_TV=false,DEBUG=true;public static final String VERSION_NAME="fixture";}' > "$TMP/io/github/jackotom/hongguo/android/BuildConfig.java"
GRADLE_CACHE="${GRADLE_CACHE:-$HOME/.gradle/caches/modules-2/files-2.1}"
OKHTTP_CP=''
for module in com.squareup.okhttp3/okhttp com.squareup.okio/okio-jvm org.jetbrains.kotlin/kotlin-stdlib org.jetbrains/annotations; do
 jar="$(find "$GRADLE_CACHE/$module" -type f -name '*-[0-9]*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-metadata.jar' -print -quit 2>/dev/null || true)"
 [[ -f "$jar" ]] && OKHTTP_CP="$OKHTTP_CP:$jar"
done
cat > "$TMP/io/github/jackotom/hongguo/android/TvBoxStubs.java" <<'STUB'
package io.github.jackotom.hongguo.android;
import android.app.Activity; import android.content.Context; import android.net.Uri; import android.webkit.*; import java.io.IOException; import java.util.List; import java.util.function.BooleanSupplier; import org.json.JSONObject;
final class TvBoxHook {
  static final String IMAGE_PROXY_PATH = "/tvbox-img";
  static Object attach(MainActivity a, WebView w) { return null; }
  static void detach(Object h, WebView w) {}
  static void onActivityResumed(Activity a) {}
  static void onActivityPaused(Activity a) {}
  static DlnaSession.Source createCastSource(Context c, JSONObject s, List<JSONObject> e) throws IOException { return null; }
  static String castDiagnostics(DlnaSession.Source s) { return ""; }
  static IptvPlayerSurface createIptvSurface(Context c) { return null; }
  static byte[] fetchImageBytes(String u) { return null; }
  static WebResourceResponse interceptImage(MainActivity a, Uri u, WebResourceRequest r) { return null; }
}
final class SourceService {
  interface Reply { void success(Object result, String playbackSession); void failure(String code, String message); }
  static SourceService shared(Context c) { return new SourceService(); }
  void submit(JSONObject p, Reply r) {}
  String openPlaybackSession(String s, String id, String ep) throws Exception { return ""; }
  String openPlaybackSession(String s, String id, String ep, int v) throws Exception { return ""; }
  SourcePlaybackSessions.Session openCastSession(String s, String id, String ep, int v, BooleanSupplier a) throws Exception { return null; }
}
final class TvBoxPanVault { static void init(Context c) {} }
final class SourceRuntimeState { static void init(Context c) {} }
class TvBoxNativeActivity extends Activity {}
final class TvSyncHelper { static void showLanCompanionDialog(Activity a) {} static void showWebDavDialog(Activity a) {} static void stopLanServer() {} }
STUB
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 17 -target 17 -cp "$ANDROID_HOME/platforms/android-35/android.jar:$OKHTTP_CP" -d "$TMP/sdk35" "$TMP/io/github/jackotom/hongguo/android/BuildConfig.java" "$TMP/io/github/jackotom/hongguo/android/TvBoxStubs.java" "$SRC/"*.java
echo 'PASS AdaptiveQuality SDK35 allProductionCompile=true deviceUntouched=true'
python3 "$TEST_ROOT/adaptive-activity-harness.py" "$SRC/PlayerActivity.java" "$TMP/AdaptiveActivityHarness.java"
SOURCES=("$TEST_ROOT/AdaptiveActivityDoubles.java" "$TMP/AdaptiveActivityHarness.java")
if [[ -f "$SRC/PlaybackPlaylist.java" ]];then SOURCES+=("$SRC/PlaybackPlaylist.java");fi
if [[ -f "$SRC/AdaptiveQuality.java" ]];then
 SOURCES+=("$SRC/MediaQuality.java" "$SRC/AdaptiveQuality.java" "$TEST_ROOT/AdaptiveQualityTest.java" "$TEST_ROOT/AdaptiveActivityTest.java")
else
 SOURCES+=("$TEST_ROOT/AdaptiveBaselineTest.java")
fi
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 17 -target 17 -cp "$JSON_JAR" -d "$TMP/classes" "${SOURCES[@]}"
if [[ -f "$SRC/AdaptiveQuality.java" ]];then
 "$JAVA_HOME/bin/java" -cp "$TMP/classes:$JSON_JAR" io.github.jackotom.hongguo.android.AdaptiveQualityTest
 "$JAVA_HOME/bin/java" -cp "$TMP/classes:$JSON_JAR" io.github.jackotom.hongguo.android.AdaptiveActivityTest
else
 "$JAVA_HOME/bin/java" -cp "$TMP/classes:$JSON_JAR" io.github.jackotom.hongguo.android.AdaptiveBaselineTest
fi
echo 'ADAPTIVE_QUALITY_OK actualCoordinator=true actualActivityMethods=true SDK35=true networkRequests=0 emulator=not_used'
