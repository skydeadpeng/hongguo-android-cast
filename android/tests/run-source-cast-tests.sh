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
TMP="$(mktemp -d -t hongguo-source-cast-test.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$TMP/android/os"
cat > "$TMP/android/os/Build.java" <<'EOF'
package android.os;
public final class Build { public static final class VERSION { public static final int SDK_INT = 35; } }
EOF

cat > "$TMP/LegacyFiles.java" <<'EOF'
package io.github.jackotom.hongguo.android;
import java.io.*;import java.nio.file.*;
final class LegacyFiles {
  static boolean isSymbolicLink(File f) { return f != null && Files.isSymbolicLink(f.toPath()); }
  static byte[] readAllBytes(File f) throws IOException { return Files.readAllBytes(f.toPath()); }
  static void move(File from, File to, boolean atomic) throws IOException {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
  }
}
EOF

"$JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$CP" -d "$TMP" \
  "$TMP/android/os/Build.java" \
  "$TMP/LegacyFiles.java" \
  "$SRC/LegacyText.java" \
  "$SRC/MediaQuality.java" \
  "$SRC/NetworkGuard.java" \
  "$SRC/HlsVariantSelector.java" \
  "$SRC/SourcePlaybackSessions.java" \
  "$SRC/DlnaSession.java" \
  "$SRC/DlnaNetwork.java" \
  "$SRC/DlnaXml.java" \
  "$SRC/DlnaDevice.java" \
  "$SRC/DlnaControl.java" \
  "$SRC/DlnaMediaServer.java" \
  "$SRC/BrowserCastServer.java" \
  "$SRC/SourceCastProxy.java" \
  "$HERE/SourceCastProxyTest.java"

"$JAVA_HOME/bin/java" -cp "$TMP:$CP" io.github.jackotom.hongguo.android.SourceCastProxyTest

# Verify external queue acceptance in actual DlnaCastService.connect() via dlna-service-harness.py
python3 "$HERE/dlna-service-harness.py" "$SRC" "$TMP/DlnaServiceHarness.java"
cat > "$TMP/ExternalQueueConnectTest.java" <<'EOF'
package io.github.jackotom.hongguo.android;
import java.net.URI;
import org.json.*;
public final class ExternalQueueConnectTest {
  public static void main(String[] args) throws Exception {
    DlnaServiceHarness h = new DlnaServiceHarness();
    DlnaDevice dev = new DlnaDevice("uuid:ext", "测试电视", "192.168.1.8", new URI("http://192.168.1.8/ctrl"), "urn:schemas-upnp-org:service:AVTransport:1");
    JSONObject series = new JSONObject().put("seriesId", "modu:98765").put("title", "魔都测试剧");
    String ep1 = "ep_" + "a".repeat(64);
    String ep2 = "ep_" + "b".repeat(64);
    JSONArray eps = new JSONArray()
      .put(new JSONObject().put("vid", ep1).put("index", 1))
      .put(new JSONObject().put("vid", ep2).put("index", 2));
    h.connect(dev, series, eps, 1, "1080p", true, true, 12000, 3);
    if (h.begins != 1) throw new AssertionError("connect did not start external cast: " + h.snapshot.error);
    if (h.lastRequest.current != 1) throw new AssertionError("wrong selected position");
    if (!"auto".equals(h.lastRequest.quality)) throw new AssertionError("external quality must normalize to auto");
    if (h.lastRequest.mergeWindow != 1) throw new AssertionError("external mergeWindow must be forced to 1");
    if (!"modu:98765".equals(h.lastRequest.identity)) throw new AssertionError("identity mismatch");
    System.out.println("PASS ExternalQueueConnectTest checks=5 externalQueueAccepted=true mergeDisabled=true");
  }
}
EOF
"$JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$TMP:$JSON_JAR" -d "$TMP" \
  "$HERE/DlnaSessionTest.java" "$HERE/DlnaServiceLifecycleTest.java" "$TMP/DlnaServiceHarness.java" "$TMP/ExternalQueueConnectTest.java"
"$JAVA_HOME/bin/java" -cp "$TMP:$JSON_JAR" io.github.jackotom.hongguo.android.ExternalQueueConnectTest
