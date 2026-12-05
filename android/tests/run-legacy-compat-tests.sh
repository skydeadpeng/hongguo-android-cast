#!/bin/bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
GRADLE_CACHE="${GRADLE_CACHE:-$HOME/.gradle/caches/modules-2/files-2.1}"
OKHTTP_JAR="$(find "$GRADLE_CACHE/com.squareup.okhttp3/okhttp" -name 'okhttp-3.12.13.jar' -o -name 'okhttp-4.12.0.jar' | head -1)"
[[ -f "$OKHTTP_JAR" ]] || { echo "missing okhttp jar in $GRADLE_CACHE" >&2; exit 1; }
TMP="$(mktemp -d -t hongguo-legacy-compat.XXXXXX)"
trap 'rm -rf "$TMP"' EXIT

mkdir -p "$TMP/stubs/android/annotation" "$TMP/stubs/android/content/res" "$TMP/stubs/android/os" "$TMP/stubs/android/security/keystore" "$TMP/stubs/android/system" "$TMP/stubs/android/util"
cat > "$TMP/stubs/android/annotation/TargetApi.java" <<'JAVA'
package android.annotation;
public @interface TargetApi { int value(); }
JAVA
cat > "$TMP/stubs/android/os/Build.java" <<'JAVA'
package android.os;
public final class Build {
  public static String CPU_ABI = "armeabi-v7a";
  public static String[] SUPPORTED_ABIS = new String[]{ "armeabi-v7a" };
  public static final class VERSION { public static int SDK_INT = 19; }
}
JAVA
cat > "$TMP/stubs/android/content/res/Resources.java" <<'JAVA'
package android.content.res;
import java.io.InputStream;
public class Resources {
  public int getIdentifier(String name, String defType, String defPackage) { return 0; }
  public InputStream openRawResource(int id) { return null; }
}
JAVA
cat > "$TMP/stubs/android/content/Context.java" <<'JAVA'
package android.content;
import android.content.res.Resources;
import java.io.File;
public abstract class Context {
  public Context getApplicationContext() { return this; }
  public abstract File getFilesDir();
  public Resources getResources() { return new Resources(); }
  public String getPackageName() { return "io.github.jackotom.hongguo.android.tvnative"; }
}
JAVA
cat > "$TMP/stubs/android/util/Log.java" <<'JAVA'
package android.util;
public final class Log { public static int w(String t, String m) { return 0; } public static int e(String t, String m) { return 0; } }
JAVA
cat > "$TMP/stubs/android/util/Base64.java" <<'JAVA'
package android.util;
public final class Base64 {
  public static final int NO_WRAP = 2;
  public static String encodeToString(byte[] data, int flags) { return java.util.Base64.getEncoder().encodeToString(data); }
  public static byte[] decode(String s, int flags) { return java.util.Base64.getMimeDecoder().decode(s); }
}
JAVA
cat > "$TMP/stubs/android/security/keystore/KeyProperties.java" <<'JAVA'
package android.security.keystore;
public final class KeyProperties {
  public static final String KEY_ALGORITHM_AES = "AES", BLOCK_MODE_GCM = "GCM", ENCRYPTION_PADDING_NONE = "NoPadding";
  public static final int PURPOSE_ENCRYPT = 1, PURPOSE_DECRYPT = 2;
}
JAVA
cat > "$TMP/stubs/android/security/keystore/KeyGenParameterSpec.java" <<'JAVA'
package android.security.keystore;
public final class KeyGenParameterSpec implements java.security.spec.AlgorithmParameterSpec {
  public static final class Builder {
    public Builder(String alias, int purposes) {}
    public Builder setBlockModes(String... modes) { return this; }
    public Builder setEncryptionPaddings(String... paddings) { return this; }
    public KeyGenParameterSpec build() { return new KeyGenParameterSpec(); }
  }
}
JAVA
cat > "$TMP/stubs/android/system/StructStat.java" <<'JAVA'
package android.system;
public final class StructStat { public final int st_mode = 0; }
JAVA
cat > "$TMP/stubs/android/system/OsConstants.java" <<'JAVA'
package android.system;
public final class OsConstants { public static final int S_IFMT = 0170000, S_IFLNK = 0120000; }
JAVA
cat > "$TMP/stubs/android/system/Os.java" <<'JAVA'
package android.system;
public final class Os { public static StructStat lstat(String path) { throw new UnsupportedOperationException(); } }
JAVA
cat > "$TMP/OfficialSessionStore.java" <<'JAVA'
package io.github.jackotom.hongguo.android;
final class OfficialSessionStore {
  interface Vault { String seal(String value) throws Exception; String open(String value) throws Exception; }
}
JAVA

# Generate an untrusted self-signed certificate to verify CompositeTrustManager strictly rejects it.
"$JAVA_HOME/bin/keytool" -genkeypair -alias untrusted -keyalg RSA -keysize 2048 -validity 30 \
  -dname "CN=evil.example,O=Untrusted" -keystore "$TMP/evil.p12" -storetype PKCS12 -storepass changeit >/dev/null 2>&1
"$JAVA_HOME/bin/keytool" -exportcert -rfc -alias untrusted -keystore "$TMP/evil.p12" -storepass changeit > "$TMP/evil.pem"

SRC="$ROOT/android/app/src/main/java/io/github/jackotom/hongguo/android"
"$JAVA_HOME/bin/javac" --release 17 -encoding UTF-8 -cp "$OKHTTP_JAR" -d "$TMP/classes" \
  $(find "$TMP/stubs" -name '*.java') \
  "$TMP/OfficialSessionStore.java" \
  "$SRC/AccountLog.java" \
  "$SRC/LegacyFiles.java" \
  "$SRC/LegacyTlsCompat.java" \
  "$SRC/OfficialAccountVault.java" \
  "$SRC/AccountTokenVault.java" \
  "$ROOT/android/tests/LegacyCompatTest.java"

"$JAVA_HOME/bin/java" -cp "$TMP/classes:$OKHTTP_JAR" io.github.jackotom.hongguo.android.LegacyCompatTest \
  "$ROOT/android/app/src/tvNative/res/raw/legacy_root_cas.pem" \
  "$TMP/evil.pem"
