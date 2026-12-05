package io.github.jackotom.hongguo.android;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.util.Log;

/** Selects the on-device library before either activities or cast services start. */
public final class HongguoApplication extends Application {
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        // Core library desugaring emits secondary DEX files (j$.*); Dalvik on Android 4.x
        // only loads classes.dex unless MultiDex installs them before Application.onCreate.
        if (BuildConfig.NATIVE_UI && Build.VERSION.SDK_INT < 21) {
            try {
                Class.forName("androidx.multidex.MultiDex").getMethod("install", Context.class).invoke(null, this);
            } catch (Throwable error) {
                Log.w("HongguoApp", "MultiDex.install skipped: " + error.getClass().getSimpleName());
            }
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        // Install Conscrypt + modern public Root CAs on tvNative Android 4.2-7.1 before
        // any OkHttp, HttpsURLConnection, or raw TLS client initializes.
        if (BuildConfig.NATIVE_UI) {
            LegacyTlsCompat.install(this);
        }
        OfficialAccountVault.init(this);
        // The account chain compiles against plain JVM stubs in offline harnesses; the real sink lives here.
        AccountLog.setSink((level, tag, message) -> { if ("E".equals(level)) Log.e(tag, message); else Log.w(tag, message); });
        AccountSync.init(this);
        // The registered playback identity survives process restarts on disk, like the
        // working TV clients' device store; a served identity keeps being served.
        RegisteredPlaybackModel.identityStore(new java.io.File(getFilesDir(), "registered-identity.json"));
        // Remote hot-switch for playback channel order, version profile and Medusa mode
        // (android/playback-runtime.json); loads cached policy synchronously and refreshes async.
        PlaybackRuntimeConfig.install(new java.io.File(getFilesDir(), "playback-runtime-cache.json"));
        // The official episode page previews only its accessible episodes since 2026-11-27; the
        // complete numeric list comes from the signed App detail on the same registered identity.
        SiteCatalog.completer(AppEpisodeList::load);
        // The SDK playback route verifies and caches its inputs off the start thread; on any device
        // that cannot run it this is a no-op and playback keeps the signed-request ladder. A 32-bit
        // process reaches the arm64 adapter through the executable extracted into nativeLibraryDir.
        SdkDigestBridge.libraryDirectory(getApplicationInfo().nativeLibraryDir);
        SdkPlaybackClient.install(new java.io.File(getFilesDir(), "sdk-playback"));
        // Cast services and background downloads must resolve App episodes in pure Java without
        // routing through MainActivity's WebView, which Android pauses when switching apps.
        PlaybackSources.attachNative(RegisteredPlaybackLookup::resolve);
        if (!BuildConfig.NATIVE_UI) {
            PlaybackSources.share(SourceService.shared(this));
        }
        // Pre-register (or reload) the identity at process start so the first play tap
        // does not pay the registration round trip; a persisted identity loads locally.
        new Thread(() -> {
            try { RegisteredPlaybackModel.cachedBootstrap(); }
            catch (Throwable ignored) { }
        }, "hongguo-identity-prefetch").start();
    }
}
