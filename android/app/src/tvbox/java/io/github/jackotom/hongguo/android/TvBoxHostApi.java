package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.content.Context;
import java.io.File;
import java.util.Map;
import okhttp3.Dns;

/** Public bridge between com.github.catvod.* host ABI classes and package-private TVBox internals. */
public final class TvBoxHostApi {
    private static volatile Context appContext;

    private TvBoxHostApi() {}

    public static void attachAppContext(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }

    public static Context getAppContext() {
        return appContext;
    }

    public static Activity currentActivity() {
        return TvBoxHook.foregroundActivity();
    }

    public static int getProxyPort() {
        return TvBoxProxyServer.shared().getPort();
    }

    public static String getProxyUrl() {
        return TvBoxProxyServer.shared().getProxyBaseUrl();
    }

    public static Dns safeDns() {
        return IptvStore.safeIptvDns();
    }

    public static File panDir() {
        Context c = appContext;
        return c == null ? null : TvBoxStore.shared(c).panDir();
    }

    public static Map<String, String> panCredentials() {
        Context c = appContext;
        return c == null ? java.util.Collections.emptyMap() : TvBoxStore.shared(c).getPanCredentials();
    }
}
