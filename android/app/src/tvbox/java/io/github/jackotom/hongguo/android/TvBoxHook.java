package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import java.io.ByteArrayInputStream;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** TVBox integration hook for phone and tv WebView flavors.
 *  Manages TvBoxBridge attachment, current foreground Activity weak reference (for cloud-drive
 *  QR dialogs invoked by spiders), and proxying HTTP/referer-protected poster images inside WebView. */
final class TvBoxHook {
    interface NativeObserver {
        void onExternalStateUpdate(org.json.JSONObject state, String noticeText);
    }

    static final String IMAGE_PROXY_PATH = "/tvbox-img";
    private static volatile WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private static volatile WeakReference<NativeObserver> nativeObserver = new WeakReference<>(null);

    private TvBoxHook() {}

    static void setNativeObserver(NativeObserver observer) {
        nativeObserver = new WeakReference<>(observer);
    }

    static void clearNativeObserver(NativeObserver observer) {
        NativeObserver current = nativeObserver.get();
        if (current == null || current == observer) {
            nativeObserver = new WeakReference<>(null);
        }
    }

    static void notifyNativeStateUpdate(org.json.JSONObject state, String noticeText) {
        NativeObserver observer = nativeObserver.get();
        if (observer != null) {
            try { observer.onExternalStateUpdate(state, noticeText); } catch (Throwable ignored) {}
        }
    }

    static Activity foregroundActivity() {
        Activity a = currentActivity.get();
        return (a != null && !a.isFinishing() && !a.isDestroyed()) ? a : null;
    }

    static Object attach(MainActivity activity, WebView webView) {
        currentActivity = new WeakReference<>(activity);
        TvBoxBridge bridge = new TvBoxBridge(activity);
        webView.addJavascriptInterface(bridge, "AndroidTvBox");
        return bridge;
    }

    static void detach(Object handle, WebView webView) {
        if (handle instanceof TvBoxBridge) {
            ((TvBoxBridge) handle).close();
        }
        if (webView != null) {
            try { webView.removeJavascriptInterface("AndroidTvBox"); } catch (RuntimeException ignored) {}
        }
    }

    static void onActivityResumed(Activity activity) {
        currentActivity = new WeakReference<>(activity);
        if (activity != null) {
            TvBoxHostApi.attachAppContext(activity);
            TvBoxJarLoader.shared(activity).syncForegroundActivity(activity);
        }
    }

    static void onActivityPaused(Activity activity) {
        Activity cur = currentActivity.get();
        if (cur == activity) currentActivity = new WeakReference<>(null);
    }

    static DlnaSession.Source createCastSource(android.content.Context context, org.json.JSONObject series, java.util.List<org.json.JSONObject> episodes) throws java.io.IOException {
        return new TvBoxCastSource(context, series, episodes);
    }

    static String castDiagnostics(DlnaSession.Source source) {
        return source instanceof TvBoxCastSource ? ((TvBoxCastSource) source).diagnostics() : "";
    }

    @androidx.media3.common.util.UnstableApi
    static IptvPlayerSurface createIptvSurface(android.content.Context context) {
        return new IptvExoSurface(context);
    }

    /** Fetch TVBox / HTTP / Referer-protected poster bytes directly for native ImageView rendering
     *  (handles both raw http(s) URLs and /tvbox-img?u=...&r=... proxy URLs). */
    static byte[] fetchImageBytes(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        String target = rawUrl.trim();
        String ref = "";
        try {
            Uri parsed = Uri.parse(target);
            if (parsed != null && IMAGE_PROXY_PATH.equals(parsed.getPath())) {
                String u = parsed.getQueryParameter("u");
                String r = parsed.getQueryParameter("r");
                if (u == null || u.trim().isEmpty()) return null;
                target = u.trim();
                ref = r == null ? "" : r.trim();
            }
        } catch (Exception ignored) {
            return null;
        }
        boolean allowLoopback = TvBoxProxyServer.shared().isOwnProxyEndpoint(target);
        URI targetUri = TvBoxHttp.validateUri(target, allowLoopback);
        if (targetUri == null) return null;
        try {
            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.allowLoopback = allowLoopback;
            opt.maxBytes = 4 * 1024 * 1024;
            opt.connectTimeoutMs = 6_000;
            opt.readTimeoutMs = 10_000;
            opt.headers.put("User-Agent", TvBoxHttp.BROWSER_UA);
            if (!ref.isEmpty()) opt.headers.put("Referer", ref);
            else if (targetUri.getHost() != null && targetUri.getHost().toLowerCase(Locale.ROOT).contains("doubanio.com")) {
                opt.headers.put("Referer", "https://movie.douban.com/");
            }
            TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(targetUri.toASCIIString(), opt, () -> true);
            if (reply.code < 200 || reply.code >= 300 || reply.bytes.length == 0) return null;
            return reply.bytes;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** Proxy non-HTTPS or Referer-requiring poster images via https://appassets.androidplatform.net/tvbox-img?u=...
     *  so the WebView CSP (img-src 'self' https: data:) stays strict while every TVBox poster renders. */
    static WebResourceResponse interceptImage(MainActivity activity, Uri url, WebResourceRequest request) {
        if (url == null || !IMAGE_PROXY_PATH.equals(url.getPath())) return null;
        if (request == null || !"GET".equals(request.getMethod())) return null;
        String target = url.getQueryParameter("u");
        String ref = url.getQueryParameter("r");
        if (target == null || target.isEmpty()) return null;
        boolean allowLoopback = TvBoxProxyServer.shared().isOwnProxyEndpoint(target);
        URI targetUri = TvBoxHttp.validateUri(target, allowLoopback);
        if (targetUri == null) return null;
        try {
            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.allowLoopback = allowLoopback;
            opt.maxBytes = 4 * 1024 * 1024;
            opt.connectTimeoutMs = 6_000;
            opt.readTimeoutMs = 10_000;
            opt.headers.put("User-Agent", TvBoxHttp.BROWSER_UA);
            if (ref != null && !ref.isEmpty()) opt.headers.put("Referer", ref);
            else if (targetUri.getHost() != null && targetUri.getHost().toLowerCase(Locale.ROOT).contains("doubanio.com")) {
                opt.headers.put("Referer", "https://movie.douban.com/");
            }
            TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(targetUri.toASCIIString(), opt, () -> true);
            if (reply.code < 200 || reply.code >= 300 || reply.bytes.length == 0) return null;
            String mime = reply.contentType;
            if (mime.contains(";")) mime = mime.substring(0, mime.indexOf(';')).trim();
            if (mime.isEmpty() || !mime.startsWith("image/")) mime = guessImageMime(targetUri.getPath());
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "public, max-age=3600");
            headers.put("X-Content-Type-Options", "nosniff");
            return new WebResourceResponse(mime, null, 200, "OK", headers, new ByteArrayInputStream(reply.bytes));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String guessImageMime(String path) {
        String p = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".gif")) return "image/gif";
        return "image/jpeg";
    }
}
