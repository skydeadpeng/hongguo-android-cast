package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** Single-instance headless WebView media sniffer with strict lifecycle & memory cleanup.
 *  Blocks ad hosts and static assets, intercepts real media streams (.m3u8/.mp4/.flv/.mkv/.mpd
 *  or custom sniff regexes), captures UA/Referer/Cookie, and immediately destroys the WebView. */
final class TvBoxSniffer {
    static final class Result {
        final String url;
        final Map<String, String> headers;
        Result(String url, Map<String, String> headers) {
            this.url = url;
            this.headers = headers == null ? Collections.emptyMap() : headers;
        }
    }

    private static final long DEFAULT_TIMEOUT_MS = 12_000L;
    private static final Pattern DEFAULT_VIDEO_PATTERN = Pattern.compile(
        "(?:\\.m3u8|\\.mp4|\\.flv|\\.mkv|\\.mpd|\\.ts|\\.webm)(?:[?#]|$)|/hls/|/m3u8|/playlist\\.m3u8|mime_type=video",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern STATIC_NOISE = Pattern.compile(
        "\\.(?:png|jpe?g|gif|webp|ico|svg|woff2?|ttf|eot|css)(?:[?#]|$)",
        Pattern.CASE_INSENSITIVE
    );
    private static final Object SNIFF_LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private TvBoxSniffer() {}

    static Result sniff(Context context, String pageUrl, Map<String, String> initialHeaders,
                        List<String> adHosts, String customMatch, String customExclude,
                        String clickJs, long timeoutMs) throws IOException {
        if (context == null || pageUrl == null || pageUrl.trim().isEmpty()) {
            throw new IOException("嗅探地址为空");
        }
        java.net.URI validPage = TvBoxHttp.validateUri(pageUrl, false);
        if (validPage == null) {
            throw new IOException("嗅探地址无效或被安全策略拦截");
        }
        final String safePageUrl = validPage.toASCIIString();
        long budget = timeoutMs > 1000 ? Math.min(timeoutMs, 25_000L) : DEFAULT_TIMEOUT_MS;
        Pattern matchPat = compileOptional(customMatch);
        Pattern excludePat = compileOptional(customExclude);

        synchronized (SNIFF_LOCK) {
            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicReference<Result> found = new AtomicReference<>();
            final AtomicBoolean done = new AtomicBoolean(false);
            final AtomicReference<WebView> viewRef = new AtomicReference<>();

            Runnable destroyTask = () -> {
                WebView wv = viewRef.getAndSet(null);
                if (wv != null) {
                    try {
                        wv.stopLoading();
                        wv.loadUrl("about:blank");
                        wv.setWebViewClient(new WebViewClient());
                        wv.destroy();
                    } catch (Throwable ignored) {}
                }
            };

            MAIN.post(() -> {
                if (done.get()) return;
                try {
                    WebView wv = new WebView(context.getApplicationContext());
                    viewRef.set(wv);
                    WebSettings s = wv.getSettings();
                    s.setJavaScriptEnabled(true);
                    s.setDomStorageEnabled(true);
                    s.setLoadsImagesAutomatically(false);
                    s.setBlockNetworkImage(true);
                    s.setMediaPlaybackRequiresUserGesture(false);
                    s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
                    s.setAllowFileAccess(false);
                    s.setAllowContentAccess(false);
                    String ua = initialHeaders != null ? findIgnoreCase(initialHeaders, "User-Agent") : "";
                    s.setUserAgentString(ua.isEmpty() ? TvBoxHttp.BROWSER_UA : ua);

                    wv.setWebViewClient(new WebViewClient() {
                        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                            if (done.get() || request == null || request.getUrl() == null) return null;
                            Uri uri = request.getUrl();
                            String urlStr = uri.toString();
                            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
                            if ((!"http".equals(scheme) && !"https".equals(scheme)) || TvBoxHttp.isLoopbackHost(host)) {
                                return emptyResponse();
                            }
                            if (isAdHost(host, adHosts)) {
                                return emptyResponse();
                            }
                            if (isVideoCandidate(urlStr, matchPat, excludePat)) {
                                Map<String, String> captured = new LinkedHashMap<>();
                                Map<String, String> reqHdrs = request.getRequestHeaders();
                                if (reqHdrs != null) {
                                    for (Map.Entry<String, String> e : reqHdrs.entrySet()) {
                                        if (e.getKey() != null && e.getValue() != null) {
                                            captured.put(e.getKey(), e.getValue());
                                        }
                                    }
                                }
                                if (!captured.containsKey("Referer") && !captured.containsKey("referer")) {
                                    captured.put("Referer", safePageUrl);
                                }
                                try {
                                    String cookie = CookieManager.getInstance().getCookie(urlStr);
                                    if (cookie != null && !cookie.isEmpty()) captured.put("Cookie", cookie);
                                } catch (Throwable ignored) {}
                                if (done.compareAndSet(false, true)) {
                                    found.set(new Result(urlStr, captured));
                                    latch.countDown();
                                    MAIN.post(destroyTask);
                                }
                                return emptyResponse();
                            }
                            if (STATIC_NOISE.matcher(urlStr).find()) {
                                return emptyResponse();
                            }
                            return null;
                        }

                        @Override public void onPageFinished(WebView view, String url) {
                            if (!done.get() && clickJs != null && !clickJs.trim().isEmpty()) {
                                try { view.evaluateJavascript(clickJs, null); } catch (Throwable ignored) {}
                            }
                        }

                        @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                            handler.cancel();
                        }
                    });

                    Map<String, String> loadHdrs = new HashMap<>();
                    if (initialHeaders != null) loadHdrs.putAll(initialHeaders);
                    wv.loadUrl(safePageUrl, loadHdrs);
                } catch (Throwable err) {
                    if (done.compareAndSet(false, true)) latch.countDown();
                    destroyTask.run();
                }
            });

            try {
                latch.await(budget, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                done.set(true);
                MAIN.post(destroyTask);
            }

            Result res = found.get();
            if (res == null || res.url == null || res.url.isEmpty()) {
                throw new IOException("网页嗅探超时，未捕获到可播视频流");
            }
            return res;
        }
    }

    static boolean isVideoCandidate(String url, Pattern customMatch, Pattern customExclude) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        if (lower.contains("url=http") || lower.contains("v=http")) return false; // skip parser wrapper URL itself
        if (customExclude != null && customExclude.matcher(url).find()) return false;
        if (customMatch != null && customMatch.matcher(url).find()) return true;
        return DEFAULT_VIDEO_PATTERN.matcher(url).find();
    }

    private static boolean isAdHost(String host, List<String> adHosts) {
        if (host.isEmpty() || adHosts == null || adHosts.isEmpty()) return false;
        for (String ad : adHosts) {
            if (ad == null || ad.isEmpty()) continue;
            String a = ad.toLowerCase(Locale.ROOT).trim();
            if (host.equals(a) || host.endsWith("." + a)) return true;
        }
        return false;
    }

    private static Pattern compileOptional(String expr) {
        if (expr == null || expr.trim().isEmpty()) return null;
        // XBPQ uses '#' separated keywords for 嗅探词 / 过滤词
        String s = expr.trim();
        if (s.contains("#") && !s.contains("|")) {
            String[] parts = s.split("#");
            StringBuilder sb = new StringBuilder();
            for (String p : parts) {
                if (p.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append('|');
                sb.append(Pattern.quote(p.trim()));
            }
            s = sb.toString();
        }
        try { return Pattern.compile(s, Pattern.CASE_INSENSITIVE); } catch (Exception ignored) { return null; }
    }

    private static WebResourceResponse emptyResponse() {
        return new WebResourceResponse("text/plain", "UTF-8", 204, "No Content", Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    private static String findIgnoreCase(Map<String, String> map, String key) {
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key) && e.getValue() != null) return e.getValue();
        }
        return "";
    }
}
