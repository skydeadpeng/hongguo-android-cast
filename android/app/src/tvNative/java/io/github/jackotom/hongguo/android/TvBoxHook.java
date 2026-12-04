package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;

/** No-op TVBox hook for the standalone tvNative flavor (zero extra dependencies). */
final class TvBoxHook {
    private TvBoxHook() {}

    static Object attach(MainActivity activity, WebView webView) {
        return null;
    }

    static void detach(Object handle, WebView webView) {}

    static void onActivityResumed(Activity activity) {}

    static void onActivityPaused(Activity activity) {}

    static DlnaSession.Source createCastSource(android.content.Context context, org.json.JSONObject series, java.util.List<org.json.JSONObject> episodes) {
        return null;
    }

    static String castDiagnostics(DlnaSession.Source source) {
        return "";
    }

    static IptvPlayerSurface createIptvSurface(android.content.Context context) {
        return null;
    }

    static WebResourceResponse interceptImage(MainActivity activity, Uri url, WebResourceRequest request) {
        return null;
    }
}
