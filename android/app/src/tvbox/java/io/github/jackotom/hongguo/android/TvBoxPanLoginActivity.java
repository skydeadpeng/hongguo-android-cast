package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/** Phone-friendly in-app WebView login assistant for TVBox cloud-drive (Pan) 4K credentials.
 *  Users sign in normally (SMS / account / QR) on the official HTTPS web page, and this
 *  activity automatically extracts & saves the Cookie (Quark / UC / 115 / Baidu) or
 *  localStorage refresh_token (Aliyun Drive) directly into isolated TvBoxStore files.
 *  Never logs credentials and never clears Hongguo's own cookies. */
public final class TvBoxPanLoginActivity extends Activity {
    static final String EXTRA_PROVIDER = "provider";
    private static final String DESKTOP_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final String MOBILE_UA = TvBoxHttp.BROWSER_UA;
    private static final long POLL_INTERVAL_MS = 1500L;

    static final class ProviderSpec {
        final String key;
        final String label;
        final String loginUrl;
        final String[] cookieUrls;
        final boolean preferDesktop;
        final boolean usesAliLocalStorage;

        ProviderSpec(String key, String label, String loginUrl, String[] cookieUrls,
                     boolean preferDesktop, boolean usesAliLocalStorage) {
            this.key = key;
            this.label = label;
            this.loginUrl = loginUrl;
            this.cookieUrls = cookieUrls;
            this.preferDesktop = preferDesktop;
            this.usesAliLocalStorage = usesAliLocalStorage;
        }
    }

    static ProviderSpec specFor(String key) {
        if (key == null) return null;
        switch (key.trim().toLowerCase(Locale.ROOT)) {
            case "quark":
                return new ProviderSpec("quark", "夸克网盘", "https://pan.quark.cn/",
                    new String[]{"https://pan.quark.cn/", "https://drive-pc.quark.cn/"}, true, false);
            case "uc":
                return new ProviderSpec("uc", "UC 网盘", "https://drive.uc.cn/",
                    new String[]{"https://drive.uc.cn/", "https://pc-api.uc.cn/"}, true, false);
            case "ali":
                return new ProviderSpec("ali", "阿里云盘", "https://www.alipan.com/sign/in",
                    new String[]{"https://www.alipan.com/"}, false, true);
            case "pan115":
                return new ProviderSpec("pan115", "115 网盘", "https://115.com/",
                    new String[]{"https://115.com/", "https://webapi.115.com/", "https://proapi.115.com/"}, true, false);
            case "baidu":
                return new ProviderSpec("baidu", "百度网盘", "https://pan.baidu.com/",
                    new String[]{"https://pan.baidu.com/", "https://passport.baidu.com/"}, false, false);
            default:
                return null;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private ProviderSpec spec;
    private WebView webView;
    private TextView statusView;
    private Button uaToggleBtn;
    private ProgressBar progressBar;
    private boolean desktopMode;
    private boolean captured;
    private boolean destroyed;

    private final Runnable pollTask = new Runnable() {
        @Override public void run() {
            if (destroyed || captured) return;
            probeCredentials(false);
            main.postDelayed(this, POLL_INTERVAL_MS);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String providerKey = getIntent().getStringExtra(EXTRA_PROVIDER);
        spec = specFor(providerKey);
        if (spec == null) {
            Toast.makeText(this, "暂不支持该网盘的快捷登录，请使用手动粘贴或扫码推源", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        desktopMode = spec.preferDesktop || BuildConfig.IS_TV;
        buildUi();
        loadLoginPage();
        main.postDelayed(pollTask, 2000L);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF171615);

        // Top toolbar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF22201E);
        bar.setPadding(dp(10), dp(10), dp(10), dp(10));

        Button closeBtn = topBtn("返回", false);
        closeBtn.setOnClickListener(v -> finish());
        bar.addView(closeBtn);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setPadding(dp(10), 0, dp(8), 0);
        TextView titleTv = new TextView(this);
        titleTv.setText(spec.label + " · 快捷登录");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(15f);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(titleTv);

        statusView = new TextView(this);
        statusView.setText("登录后自动提取并保存凭证");
        statusView.setTextColor(0xFFC9BFB5);
        statusView.setTextSize(11.5f);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(statusView);
        bar.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        uaToggleBtn = topBtn(desktopMode ? "手机版" : "电脑版/扫码", false);
        uaToggleBtn.setOnClickListener(v -> {
            desktopMode = !desktopMode;
            uaToggleBtn.setText(desktopMode ? "手机版" : "电脑版/扫码");
            applyUserAgent();
            loadLoginPage();
        });
        bar.addView(uaToggleBtn, marginStart(dp(6)));

        Button extractBtn = topBtn("提取凭证", true);
        extractBtn.setOnClickListener(v -> probeCredentials(true));
        bar.addView(extractBtn, marginStart(dp(6)));

        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        applyUserAgent();

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int newProgress) {
                if (progressBar == null) return;
                if (newProgress >= 100) {
                    progressBar.setVisibility(View.GONE);
                } else {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                }
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request == null ? null : request.getUrl();
                if (u == null) return true;
                String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                // Keep login strictly inside HTTPS web flow (block custom app schemes that leave WebView without returning cookies)
                return !"https".equals(scheme);
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (destroyed) return;
                if (desktopMode && !BuildConfig.IS_TV) {
                    // Ensure PC-layout login cards (Quark/UC/115) fit the phone screen cleanly without right-edge clipping
                    view.evaluateJavascript(
                        "(function(){try{"
                        + "var m=document.querySelector('meta[name=\"viewport\"]');"
                        + "if(!m){m=document.createElement('meta');m.name='viewport';document.head&&document.head.appendChild(m);}"
                        + "if(m)m.setAttribute('content','width=1280, user-scalable=yes');"
                        + "}catch(e){}})();",
                        null
                    );
                }
                if (!captured) {
                    probeCredentials(false);
                }
            }

            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
            }
        });

        root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        getWindow().setStatusBarColor(0xFF22201E);
        getWindow().setNavigationBarColor(0xFF171615);
        if (!BuildConfig.IS_TV) {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            final int baseBarH = dp(10);
            final int baseBarV = dp(10);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                int imeBottom = BuildConfig.IS_TV ? 0 : insets.getInsets(WindowInsets.Type.ime()).bottom;
                bar.setPadding(baseBarH + bars.left, baseBarV + bars.top, baseBarH + bars.right, baseBarV);
                view.setPadding(0, 0, 0, Math.max(bars.bottom, imeBottom));
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(root);
        root.requestApplyInsets();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = getWindow().getInsetsController();
            if (ctrl != null) {
                ctrl.setSystemBarsAppearance(0,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        }
    }

    private void applyUserAgent() {
        if (webView == null) return;
        webView.getSettings().setUserAgentString(desktopMode ? DESKTOP_UA : MOBILE_UA);
    }

    private void loadLoginPage() {
        if (webView == null || spec == null) return;
        webView.loadUrl(spec.loginUrl);
    }

    private void probeCredentials(boolean manual) {
        if (destroyed || captured || spec == null || webView == null) return;
        if (spec.usesAliLocalStorage) {
            String js = "(function(){try{"
                + "var raw = localStorage.getItem('token') || '';"
                + "if (!raw) return '';"
                + "var obj = JSON.parse(raw);"
                + "return (obj && obj.refresh_token) ? String(obj.refresh_token) : '';"
                + "}catch(e){return '';}})();";
            webView.evaluateJavascript(js, value -> {
                if (destroyed || captured) return;
                String clean = unquoteJsString(value);
                String valid = extractValidCredential(spec.key, "", clean);
                if (!valid.isEmpty()) {
                    commitCapturedCredential(valid);
                } else if (manual) {
                    statusView.setText("尚未检测到阿里云盘登录 Token，请先完成登录后再点提取");
                    Toast.makeText(this, "尚未检测到阿里云盘登录状态，请先完成登录", Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }

        CookieManager cm = CookieManager.getInstance();
        try { cm.flush(); } catch (Throwable ignored) {}
        String[] rawCookies = new String[spec.cookieUrls.length + 1];
        for (int i = 0; i < spec.cookieUrls.length; i++) {
            rawCookies[i] = cm.getCookie(spec.cookieUrls[i]);
        }
        String curUrl = webView.getUrl();
        rawCookies[spec.cookieUrls.length] = (curUrl != null && curUrl.startsWith("https://")) ? cm.getCookie(curUrl) : "";
        String merged = mergeCookies(rawCookies);
        String valid = extractValidCredential(spec.key, merged, "");
        if (!valid.isEmpty()) {
            commitCapturedCredential(valid);
        } else if (manual) {
            statusView.setText("尚未检测到完整登录 Cookie，请完成登录后重试");
            Toast.makeText(this, "尚未检测到 " + spec.label + " 的登录会话，请先完成登录", Toast.LENGTH_SHORT).show();
        }
    }

    private void commitCapturedCredential(String credential) {
        if (captured || credential == null || credential.trim().isEmpty()) return;
        captured = true;
        main.removeCallbacks(pollTask);
        try {
            TvBoxStore.shared(this).savePanCredentials(new JSONObject().put(spec.key, credential.trim()));
            TvBoxEngine.shared(this).resetRuntimes();
            Toast.makeText(this, spec.label + " 凭证已自动获取并保存", Toast.LENGTH_LONG).show();
            finish();
        } catch (Exception err) {
            captured = false;
            statusView.setText("保存凭证失败，请重试");
            Toast.makeText(this, "保存凭证失败：" + err.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** Merge multiple Cookie header strings into a deduplicated "k=v; k2=v2" string. */
    static String mergeCookies(String... cookieHeaders) {
        Map<String, String> map = new LinkedHashMap<>();
        if (cookieHeaders != null) {
            for (String hdr : cookieHeaders) {
                if (hdr == null || hdr.trim().isEmpty()) continue;
                for (String pair : hdr.split(";")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) continue;
                    String k = pair.substring(0, eq).trim();
                    String v = pair.substring(eq + 1).trim();
                    if (!k.isEmpty() && !v.isEmpty()) {
                        map.put(k, v);
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** Validate extracted cookie or token for each supported provider; returns empty string if not logged in. */
    static String extractValidCredential(String provider, String mergedCookie, String aliRefreshToken) {
        if (provider == null) return "";
        String p = provider.trim().toLowerCase(Locale.ROOT);
        if ("ali".equals(p)) {
            String tok = aliRefreshToken == null ? "" : aliRefreshToken.trim();
            return tok.length() >= 16 ? tok : "";
        }
        String ck = mergedCookie == null ? "" : mergedCookie.trim();
        if (ck.isEmpty()) return "";
        Map<String, String> kv = parseCookieMap(ck);
        switch (p) {
            case "quark":
            case "uc":
                return (hasNonEmpty(kv, "__pus") || hasNonEmpty(kv, "__puus")) ? ck : "";
            case "pan115":
                return (hasNonEmpty(kv, "UID") && hasNonEmpty(kv, "CID") && hasNonEmpty(kv, "SEID")) ? ck : "";
            case "baidu":
                return hasNonEmpty(kv, "BDUSS") ? ck : "";
            default:
                return "";
        }
    }

    private static Map<String, String> parseCookieMap(String cookie) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String pair : cookie.split(";")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            map.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
        }
        return map;
    }

    private static boolean hasNonEmpty(Map<String, String> map, String key) {
        String v = map.get(key);
        return v != null && !v.isEmpty();
    }

    static String unquoteJsString(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if ("null".equals(s) || "\"\"".equals(s)) return "";
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            try {
                return new JSONObject("{\"v\":" + s + "}").optString("v", "").trim();
            } catch (Exception ignored) {
                return s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }

    private Button topBtn(String text, boolean accent) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12.5f);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(11), dp(7), dp(11), dp(7));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(accent ? 0xFFBD353C : 0xFF34312E);
        gd.setCornerRadius(dp(8));
        gd.setStroke(dp(1), accent ? 0xFFE4ABA6 : 0xFF595048);
        b.setBackground(gd);
        return b;
    }

    private LinearLayout.LayoutParams marginStart(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = px;
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        main.removeCallbacks(pollTask);
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.destroy();
            } catch (Throwable ignored) {}
            webView = null;
        }
        super.onDestroy();
    }
}
