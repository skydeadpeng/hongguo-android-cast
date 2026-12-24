#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
JSON_JAR="${JSON_JAR:-$HOME/.m2/repository/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/android-json-0.0.20131108.vaadin1.jar}"
TMP="$(mktemp -d -t hongguo-player-options.XXXXXX)"
trap 'python3 -c "import shutil,sys;shutil.rmtree(sys.argv[1])" "$TMP"' EXIT
mkdir -p "$TMP/android/content" "$TMP/android/media" "$TMP/android/os" "$TMP/io/github/jackotom/hongguo/android"
cat > "$TMP/android/os/Build.java" <<'STUB'
package android.os;
public final class Build {public static final class VERSION {public static int SDK_INT=35;}}
STUB
cat > "$TMP/android/content/Context.java" <<'STUB'
package android.content;
public abstract class Context {public static final int MODE_PRIVATE=0;public abstract Context getApplicationContext();public abstract SharedPreferences getSharedPreferences(String name,int mode);}
STUB
cat > "$TMP/android/content/SharedPreferences.java" <<'STUB'
package android.content;
public interface SharedPreferences {String getString(String key,String fallback);Editor edit();interface Editor {Editor putString(String key,String value);boolean commit();void apply();}}
STUB
cat > "$TMP/android/media/PlaybackParams.java" <<'STUB'
package android.media;
public final class PlaybackParams {private float speed=1;public PlaybackParams allowDefaults(){return this;}public PlaybackParams setSpeed(float speed){this.speed=speed;return this;}public float getSpeed(){return speed;}}
STUB
cat > "$TMP/android/media/MediaPlayer.java" <<'STUB'
package android.media;
public class MediaPlayer {public float rate=1,rejectAbove=Float.POSITIVE_INFINITY,ignoreAbove=Float.POSITIVE_INFINITY;public boolean playing,readUnsupported,pausedReadsZero,ignoreAllSets,forbidPauseWhenStopped,setThrowsIllegalState;public int setCalls,pauseCalls;public PlaybackParams getPlaybackParams(){if(readUnsupported)throw new UnsupportedOperationException();return new PlaybackParams().setSpeed(pausedReadsZero&&!playing?0:rate);}public void setPlaybackParams(PlaybackParams params){setCalls++;if(setThrowsIllegalState)throw new IllegalStateException((String)null);if(ignoreAllSets)return;if(params.getSpeed()>rejectAbove)throw new IllegalArgumentException();if(params.getSpeed()<=ignoreAbove)rate=params.getSpeed();playing=true;}public boolean isPlaying(){return playing;}public void start(){playing=true;}public void pause(){pauseCalls++;if(forbidPauseWhenStopped&&!playing)throw new IllegalStateException("MiPlayer error -38 in state 8");playing=false;}}
STUB
SRC="$ROOT/app/src/main/java/io/github/jackotom/hongguo/android"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -cp "$JSON_JAR" -d "$TMP/classes" \
 "$TMP/android/os/Build.java" "$TMP/android/content/Context.java" "$TMP/android/content/SharedPreferences.java" "$TMP/android/media/PlaybackParams.java" "$TMP/android/media/MediaPlayer.java" "$SRC/PlayerOptions.java" "$ROOT/tests/PlayerOptionsTest.java"
"$JAVA_HOME/bin/java" -cp "$TMP/classes:$JSON_JAR" io.github.jackotom.hongguo.android.PlayerOptionsTest
cat > "$TMP/io/github/jackotom/hongguo/android/BuildConfig.java" <<'STUB'
package io.github.jackotom.hongguo.android;public final class BuildConfig {public static final boolean IS_TV=false,NATIVE_UI=false,DEBUG=true;public static final String VERSION_NAME="0.4.0";}
STUB
GRADLE_CACHE="${GRADLE_CACHE:-$HOME/.gradle/caches/modules-2/files-2.1}"
OKHTTP_CP=''
for module in com.squareup.okhttp3/okhttp com.squareup.okio/okio-jvm org.jetbrains.kotlin/kotlin-stdlib org.jetbrains/annotations; do
 jar="$(find "$GRADLE_CACHE/$module" -type f -name '*-[0-9]*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-metadata.jar' -print -quit 2>/dev/null || true)"
 [[ -f "$jar" ]] || { echo "Missing cached runtime dependency: $module" >&2; exit 1; }
 OKHTTP_CP="$OKHTTP_CP:$jar"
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
echo 'PASS PlayerOptions SDK35 allProductionCompile=true deviceUntouched=true'
