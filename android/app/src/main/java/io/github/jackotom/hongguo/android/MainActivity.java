package io.github.jackotom.hongguo.android;

import android.app.*;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.*;
import android.net.Uri;
import android.net.http.SslError;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.util.Log;
import android.widget.*;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import java.io.*;
import java.net.URLConnection;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    static final String ORIGIN = "https://appassets.androidplatform.net";
    private WebView web;
    private FrameLayout webContainer;
    private NativeBridge bridge;
    private OfficialSeriesBridge officialSeries;
    private IptvBridge iptvBridge;
    private Object tvBoxBridgeHandle;
    private AppUpdater updates;
    private static final int REQUEST_IPTV_FILE = 4901;
    interface IptvFileCallback { void onPicked(Uri uri, String error); }
    interface TextPromptCallback { void onResult(boolean confirmed, String value); }
    private IptvFileCallback pendingIptvFileCallback;
    private Dialog activeTextPrompt;
    private Runnable activeTextPromptCancel;
    private boolean loaded;
    /** The system recreated us after a background process death; the page may restore the session. */
    private boolean processRestored;
    private final Handler startupHandler = new Handler(Looper.getMainLooper());
    private final StartupPolicy startup = new StartupPolicy();
    private Runnable startupTimeout;
    private LinearLayout startupPanel;
    private boolean softwareRendering;
    private boolean manualDiagnostics;
    private final Runnable accountChanged = () -> {
        try { script("window.__androidAccountChanged && window.__androidAccountChanged(" + new org.json.JSONObject().put("owner", AccountSync.get().ownerStamp()) + ")"); }
        catch (Exception ignored) { script("window.__androidAccountChanged && window.__androidAccountChanged()"); }
    };

    /** A share link opened before the page loaded is buffered and flushed on ready. */
    private volatile String pendingSeriesId;
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); handleSeriesIntent(intent); }
    /** Share links and official pages carry the series id in a query or the player path. */
    private void handleSeriesIntent(Intent intent) {
        Uri data = intent == null ? null : intent.getData();
        if (data == null || !"https".equalsIgnoreCase(data.getScheme())) return;
        String host = data.getHost() == null ? "" : data.getHost().toLowerCase(Locale.ROOT);
        if (!host.equals("hongguoduanju.com") && !host.equals("www.hongguoduanju.com")) return;
        String id = data.getQueryParameter("video_series_id");
        if (id == null) id = data.getQueryParameter("series_id");
        if (id == null) id = data.getQueryParameter("book_id");
        if (id == null) {
            java.util.regex.Matcher match = java.util.regex.Pattern
                    .compile("^/(?:player|detail)/(\\d{1,30})(?:/[A-Za-z0-9_-]{1,120})?/?$")
                    .matcher(data.getPath() == null ? "" : data.getPath());
            if (match.find()) id = match.group(1);
        }
        if (id == null || !id.matches("[1-9][0-9]{0,29}")) return;
        pendingSeriesId = id;
        flushSeriesLink();
    }
    private void flushSeriesLink() {
        String id = pendingSeriesId;
        if (!loaded || id == null) return;
        pendingSeriesId = null;
        script("window.__androidOpenSeries && window.__androidOpenSeries('" + id + "')");
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (!isTaskRoot() && getIntent() != null
                && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        processRestored = state != null;
        updates = new AppUpdater(this);
        handleSeriesIntent(getIntent());
        AccountSync.get().setListener(accountChanged);
        softwareRendering = BuildConfig.IS_TV && state != null && state.getBoolean("startupSoftwareRendering", false);
        FrameLayout container = new FrameLayout(this); webContainer = container;
        if (!BuildConfig.IS_TV) getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 30) {
            // Inset the native parent, not WebView padding: CSS fixed elements use its viewport.
            getWindow().setDecorFitsSystemWindows(false);
            container.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                int imeBottom = BuildConfig.IS_TV ? 0 : insets.getInsets(WindowInsets.Type.ime()).bottom;
                applyWebInsets(container, bars.left, bars.top, bars.right, bars.bottom, imeBottom);
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(container);
        applySystemBarTheme();
        container.requestApplyInsets();
        PlaybackSources.attach(this);
        startWebView(softwareRendering);
    }
    private boolean isDarkThemeActive() {
        if (BuildConfig.IS_TV) return true;
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return night == Configuration.UI_MODE_NIGHT_YES;
    }
    private void applySystemBarTheme() {
        boolean dark = isDarkThemeActive();
        int bar = dark ? 0xff14171c : 0xffffffff;
        if (webContainer != null) webContainer.setBackgroundColor(bar);
        getWindow().setStatusBarColor(bar);
        getWindow().setNavigationBarColor(bar);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = getWindow().getInsetsController();
            if (ctrl != null) {
                int lightFlags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : lightFlags, lightFlags);
            }
        } else {
            View decor = getWindow().getDecorView();
            int vis = decor.getSystemUiVisibility();
            if (dark) vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            else vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            decor.setSystemUiVisibility(vis);
        }
    }
    void showSoftKeyboard() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || web == null) return;
            web.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.restartInput(web);
                if (!imm.showSoftInput(web, InputMethodManager.SHOW_IMPLICIT)) {
                    imm.showSoftInput(web, InputMethodManager.SHOW_FORCED);
                }
            }
        });
    }
    void hideSoftKeyboard() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || web == null) return;
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(web.getWindowToken(), 0);
        });
    }
    private void dismissActiveTextPrompt() {
        Runnable cancel = activeTextPromptCancel;
        Dialog dialog = activeTextPrompt;
        activeTextPromptCancel = null;
        activeTextPrompt = null;
        if (cancel != null) cancel.run();
        if (dialog != null && dialog.isShowing()) {
            try { dialog.dismiss(); } catch (RuntimeException ignored) { }
        }
    }
    /** Native Android TV text input dialog: guarantees reliable IME, voice input and D-pad controls
     *  across all TV WebView versions where focusing an HTML <input> inside WebView fails or traps focus. */
    void promptTextInput(String title, String initialValue, String placeholder, String inputType,
                         int maxLength, String submitLabel, TextPromptCallback callback) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                if (callback != null) callback.onResult(false, null);
                return;
            }
            dismissActiveTextPrompt();
            final AtomicBoolean settled = new AtomicBoolean(false);
            final boolean multiline = "multiline".equals(inputType);
            final String confirmText = (submitLabel == null || submitLabel.trim().isEmpty())
                    ? ("search".equals(inputType) ? "搜索" : "确定") : submitLabel.trim();

            final Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_Dialog);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCancelable(true);
            dialog.setCanceledOnTouchOutside(true);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(22), dp(18), dp(22), dp(18));
            card.setBackground(promptRect(14, 0xff1b1f26, 1, 0xff363e4d));

            TextView titleView = new TextView(this);
            titleView.setText(title == null || title.isEmpty() ? "输入内容" : title);
            titleView.setTextColor(0xfff4f6fa);
            titleView.setTextSize(19);
            titleView.setTypeface(null, Typeface.BOLD);
            card.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

            TextView hintView = new TextView(this);
            hintView.setText(multiline
                    ? "输入或粘贴内容后，按「" + confirmText + "」保存，返回键取消。"
                    : "用遥控器或输入法输入，按「" + confirmText + "」生效，返回键取消。");
            hintView.setTextColor(0xff9aa3b2);
            hintView.setTextSize(13);
            LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2);
            hintLp.topMargin = dp(4);
            hintLp.bottomMargin = dp(12);
            card.addView(hintView, hintLp);

            final EditText edit = new EditText(this);
            edit.setId(View.generateViewId());
            edit.setTextColor(0xfff7f8fa);
            edit.setHintTextColor(0xff7f8a9c);
            edit.setTextSize(18);
            edit.setHint(placeholder == null ? "" : placeholder);
            edit.setPadding(dp(14), dp(12), dp(14), dp(12));
            edit.setBackground(promptFieldSurface());
            edit.setFocusable(true);
            edit.setFocusableInTouchMode(true);
            if (Build.VERSION.SDK_INT >= 26) edit.setDefaultFocusHighlightEnabled(false);
            if (maxLength > 0) edit.setFilters(new InputFilter[]{ new InputFilter.LengthFilter(maxLength) });

            int resolvedType;
            if (multiline) {
                resolvedType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
                edit.setSingleLine(false);
                edit.setMinLines(4);
                edit.setMaxLines(7);
                edit.setGravity(Gravity.TOP | Gravity.START);
                edit.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            } else {
                if ("password".equals(inputType)) {
                    resolvedType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
                } else if ("number".equals(inputType)) {
                    resolvedType = InputType.TYPE_CLASS_NUMBER;
                } else if ("url".equals(inputType)) {
                    resolvedType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
                } else if ("email".equals(inputType)) {
                    resolvedType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;
                } else {
                    resolvedType = InputType.TYPE_CLASS_TEXT;
                }
                edit.setSingleLine(true);
                int imeAction = "search".equals(inputType) ? EditorInfo.IME_ACTION_SEARCH : EditorInfo.IME_ACTION_DONE;
                edit.setImeOptions(imeAction | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            }
            edit.setInputType(resolvedType);
            String startText = initialValue == null ? "" : initialValue;
            edit.setText(startText);
            edit.setSelection(edit.getText().length());

            LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(-1, -2);
            editLp.bottomMargin = dp(14);
            card.addView(edit, editLp);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

            final Button confirmBtn = promptActionButton(confirmText, true);
            final Button clearBtn = promptActionButton("清空", false);
            final Button cancelBtn = promptActionButton("取消", false);
            confirmBtn.setId(View.generateViewId());
            clearBtn.setId(View.generateViewId());
            cancelBtn.setId(View.generateViewId());

            edit.setNextFocusDownId(confirmBtn.getId());
            confirmBtn.setNextFocusUpId(edit.getId());
            clearBtn.setNextFocusUpId(edit.getId());
            cancelBtn.setNextFocusUpId(edit.getId());
            confirmBtn.setNextFocusRightId(clearBtn.getId());
            clearBtn.setNextFocusLeftId(confirmBtn.getId());
            clearBtn.setNextFocusRightId(cancelBtn.getId());
            cancelBtn.setNextFocusLeftId(clearBtn.getId());

            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(-2, -2);
            btnLp.rightMargin = dp(10);
            actions.addView(confirmBtn, btnLp);
            actions.addView(clearBtn, btnLp);
            actions.addView(cancelBtn, new LinearLayout.LayoutParams(-2, -2));
            card.addView(actions, new LinearLayout.LayoutParams(-1, -2));

            final Runnable hideIme = () -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(edit.getWindowToken(), 0);
            };
            final Runnable restoreWebFocus = () -> {
                if (!isFinishing() && !isDestroyed() && web != null) web.requestFocus();
            };
            final Runnable finishCancel = () -> {
                if (settled.compareAndSet(false, true)) {
                    if (activeTextPrompt == dialog) {
                        activeTextPrompt = null;
                        activeTextPromptCancel = null;
                    }
                    hideIme.run();
                    if (dialog.isShowing()) {
                        try { dialog.dismiss(); } catch (RuntimeException ignored) { }
                    }
                    restoreWebFocus.run();
                    if (callback != null) callback.onResult(false, null);
                }
            };
            final Runnable finishConfirm = () -> {
                if (settled.compareAndSet(false, true)) {
                    if (activeTextPrompt == dialog) {
                        activeTextPrompt = null;
                        activeTextPromptCancel = null;
                    }
                    String text = edit.getText() == null ? "" : edit.getText().toString();
                    hideIme.run();
                    if (dialog.isShowing()) {
                        try { dialog.dismiss(); } catch (RuntimeException ignored) { }
                    }
                    restoreWebFocus.run();
                    if (callback != null) callback.onResult(true, text);
                }
            };

            confirmBtn.setOnClickListener(v -> finishConfirm.run());
            cancelBtn.setOnClickListener(v -> finishCancel.run());
            clearBtn.setOnClickListener(v -> {
                edit.setText("");
                edit.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.restartInput(edit);
                    imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT);
                }
            });

            if (!multiline) {
                edit.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId == EditorInfo.IME_ACTION_SEARCH
                            || actionId == EditorInfo.IME_ACTION_DONE
                            || actionId == EditorInfo.IME_ACTION_GO
                            || actionId == EditorInfo.IME_ACTION_SEND) {
                        finishConfirm.run();
                        return true;
                    }
                    if (actionId == EditorInfo.IME_NULL && event != null
                            && event.getAction() == KeyEvent.ACTION_DOWN
                            && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                        finishConfirm.run();
                        return true;
                    }
                    return false;
                });
            }

            dialog.setOnCancelListener(d -> finishCancel.run());
            dialog.setOnDismissListener(d -> finishCancel.run());
            dialog.setContentView(card);

            Window window = dialog.getWindow();
            if (window != null) {
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                window.setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);
                int screenWidth = getResources().getDisplayMetrics().widthPixels;
                WindowManager.LayoutParams lp = window.getAttributes();
                lp.width = Math.min(dp(640), Math.max(dp(300), screenWidth - dp(48)));
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
                lp.y = dp(24);
                window.setAttributes(lp);
            }

            dialog.setOnShowListener(d -> edit.postDelayed(() -> {
                if (isFinishing() || isDestroyed() || !dialog.isShowing()) return;
                edit.requestFocus();
                edit.setSelection(edit.getText().length());
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null && !imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)) {
                    imm.showSoftInput(edit, InputMethodManager.SHOW_FORCED);
                }
            }, 80));

            activeTextPrompt = dialog;
            activeTextPromptCancel = finishCancel;
            try {
                dialog.show();
            } catch (RuntimeException error) {
                finishCancel.run();
            }
        });
    }
    private GradientDrawable promptRect(int radiusDp, int fillColor, int strokeDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor);
        return d;
    }
    private StateListDrawable promptFieldSurface() {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, promptRect(10, 0xff101318, 2, 0xfff59e0b));
        s.addState(new int[0], promptRect(10, 0xff101318, 1, 0xff3b4454));
        return s;
    }
    private Button promptActionButton(String label, boolean primary) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(16);
        btn.setTextColor(0xffffffff);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(true);
        btn.setMinWidth(dp(84));
        btn.setMinimumWidth(dp(84));
        btn.setMinHeight(dp(44));
        btn.setMinimumHeight(dp(44));
        btn.setPadding(dp(18), dp(8), dp(18), dp(8));
        if (Build.VERSION.SDK_INT >= 21) {
            btn.setBackgroundTintList(null);
            btn.setStateListAnimator(null);
        }
        if (Build.VERSION.SDK_INT >= 26) btn.setDefaultFocusHighlightEnabled(false);
        StateListDrawable bg = new StateListDrawable();
        int fill = primary ? 0xffe5484d : 0xff2a303b;
        int focusedFill = primary ? 0xffef5b60 : 0xff3a4252;
        int border = primary ? 0xffe5484d : 0xff495366;
        bg.addState(new int[]{android.R.attr.state_focused}, promptRect(9, focusedFill, 3, 0xffffffff));
        bg.addState(new int[]{android.R.attr.state_pressed}, promptRect(9, focusedFill, 2, 0xfff59e0b));
        bg.addState(new int[0], promptRect(9, fill, 1, border));
        btn.setBackground(bg);
        return btn;
    }
    private void startWebView(boolean useSoftware) {
        cancelStartupTimeout();
        loaded = false;
        destroyWebView();
        softwareRendering = BuildConfig.IS_TV && useSoftware;
        final String token = UUID.randomUUID().toString();
        startup.begin(token);
        showStartupPanel(false);
        try {
            WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
            final WebView candidate = new WebView(this);
            web = candidate;
            if (softwareRendering) candidate.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            candidate.setBackgroundColor(0xff131516);
            candidate.setFocusable(true); candidate.setFocusableInTouchMode(true);
            webContainer.addView(candidate, 0, new FrameLayout.LayoutParams(-1, -1));
            if (BuildConfig.DEBUG) candidate.setWebChromeClient(new WebChromeClient() {
                @Override public boolean onConsoleMessage(ConsoleMessage message) {
                    if (message.messageLevel() != ConsoleMessage.MessageLevel.ERROR) return false;
                    String text = message.message().replaceAll("https?://[^\\s\"'<>]+", "[URL]");
                    text = text.replaceAll("(?i)(token|signature|authorization|cookie)=([^\\s&]+)", "$1=[REDACTED]");
                    Log.e("HongguoWebView", "line=" + message.lineNumber() + " " + text.substring(0, Math.min(300, text.length())));
                    return true;
                }
            });
            WebSettings settings = candidate.getSettings();
            settings.setJavaScriptEnabled(true); settings.setDomStorageEnabled(true);
            settings.setAllowFileAccess(false); settings.setAllowContentAccess(false);
            settings.setAllowFileAccessFromFileURLs(false); settings.setAllowUniversalAccessFromFileURLs(false);
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            settings.setJavaScriptCanOpenWindowsAutomatically(false); settings.setSupportMultipleWindows(false);
            settings.setMediaPlaybackRequiresUserGesture(true);
            CookieManager.getInstance().setAcceptCookie(false);
            CookieManager.getInstance().setAcceptThirdPartyCookies(candidate, false);
            candidate.setWebViewClient(createWebClient(candidate, token));
            bridge = new NativeBridge(this);
            candidate.addJavascriptInterface(bridge, "AndroidBridge");
            officialSeries = new OfficialSeriesBridge(this);
            candidate.addJavascriptInterface(officialSeries, "AndroidSeries");
            iptvBridge = new IptvBridge(this);
            candidate.addJavascriptInterface(iptvBridge, "AndroidIptv");
            tvBoxBridgeHandle = TvBoxHook.attach(this, candidate);
            candidate.addJavascriptInterface(updates.new Bridge(), "AndroidUpdates");
            candidate.addJavascriptInterface(new CryptoBridge(), "AndroidCrypto");
            candidate.addJavascriptInterface(new StartupBridge(candidate, token), "AndroidStartup");
            startupTimeout = () -> failStartup(candidate, token, "timeout");
            startupHandler.postDelayed(startupTimeout, StartupPolicy.TIMEOUT_MS);
            candidate.loadUrl(ORIGIN + "/index.html?startup=" + token + (processRestored ? "&restore=1" : ""));
        } catch (RuntimeException failure) {
            failStartup(web, token, "webview_unavailable");
            destroyWebView();
        }
    }
    private WebViewClient createWebClient(final WebView candidate, final String token) {
        return new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return !local(request.getUrl()); }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (!local(url)) {
                    if (url.getScheme() == null || !url.getScheme().equals("https")) return error(403);
                    if (!request.isForMainFrame() && "GET".equals(request.getMethod())) {
                        if (SourceImageLoader.handles(url)) {
                            WebResourceResponse decoded = SourceImageLoader.load(url);
                            if (decoded != null) return decoded;
                        } else if (NativeBridge.handlesCoverProxy(url)) {
                            WebResourceResponse cover = NativeBridge.loadCoverResponse(url);
                            if (cover != null) return cover;
                        }
                    }
                    return null;
                }
                if (!request.getMethod().equals("GET")) return error(405);
                String path = url.getPath();
                if (path == null || path.equals("/")) path = "/index.html";
                if ("/tvbox-img".equals(path)) {
                    WebResourceResponse img = TvBoxHook.interceptImage(MainActivity.this, url, request);
                    return img != null ? img : error(404);
                }
                if (path.contains("..") || path.contains("\\") || path.indexOf('\0') >= 0 || !path.matches("/[a-zA-Z0-9_./@-]+")) return error(403);
                String type = path.endsWith(".js") ? "text/javascript" : path.endsWith(".css") ? "text/css" : path.endsWith(".html") ? "text/html" : URLConnection.guessContentTypeFromName(path);
                if (type == null) type = "application/octet-stream";
                try {
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' https: data:; font-src 'self'; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'");
                    headers.put("X-Content-Type-Options", "nosniff"); headers.put("Cache-Control", "no-cache");
                    return new WebResourceResponse(type, "UTF-8", 200, "OK", headers, getAssets().open("web" + path));
                } catch (IOException exception) { return error(404); }
            }
            @Override public void onPageFinished(WebView view, String url) {
                // A downloaded document may still contain unsupported JavaScript. Only React's commit acknowledges startup.
                if (currentStartup(candidate, token) && local(Uri.parse(url)) && loaded) view.requestFocus();
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError failure) {
                if (request.isForMainFrame()) failStartup(candidate, token, "page_error");
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
                if (request.isForMainFrame() && response.getStatusCode() >= 400) failStartup(candidate, token, "http_error");
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError failure) {
                handler.cancel();
                if (failure != null && mainDocument(failure.getUrl(), token)) failStartup(candidate, token, "ssl_error");
            }
            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (candidate == web && startup.matches(token)) {
                    failStartup(candidate, token, "render_process_gone");
                    destroyWebView();
                }
                return true;
            }
        };
    }
    public final class StartupBridge {
        private final WebView candidate;
        private final String token;
        StartupBridge(WebView candidate, String token) { this.candidate = candidate; this.token = token; }
        @JavascriptInterface public void ready(String callbackToken) {
            startupHandler.post(() -> {
                if (!token.equals(callbackToken) || !currentStartup(candidate, token) || !startup.ready(token)) return;
                loaded = true; cancelStartupTimeout(); hideStartupPanel(); candidate.setVisibility(View.VISIBLE); candidate.requestFocus();
                updates.pageReady();
                flushSeriesLink();
            });
        }
        @JavascriptInterface public void failed(String callbackToken, String code) {
            startupHandler.post(() -> {
                if (!token.equals(callbackToken) || !currentStartup(candidate, token) || !startup.javascriptFailed(token, code)) return;
                loaded = false; cancelStartupTimeout(); showStartupPanel(true);
            });
        }
    }
    private boolean currentStartup(WebView candidate, String token) {
        return !isFinishing() && candidate != null && candidate == web && startup.matches(token) && mainDocument(candidate.getUrl(), token);
    }
    private static boolean mainDocument(String value, String token) {
        if (value == null || token == null) return false;
        Uri uri = Uri.parse(value);
        return local(uri) && "/index.html".equals(uri.getPath()) && token.equals(uri.getQueryParameter("startup"));
    }
    private void failStartup(WebView candidate, String token, String code) {
        if (isFinishing() || candidate != web || !startup.nativeFailed(token, code)) return;
        loaded = false; cancelStartupTimeout(); showStartupPanel(true);
    }
    private void cancelStartupTimeout() {
        if (startupTimeout != null) startupHandler.removeCallbacks(startupTimeout);
        startupTimeout = null;
    }
    private void showStartupPanel(boolean failed) {
        hideStartupPanel();
        if (failed && web != null) web.setVisibility(View.INVISIBLE);
        LinearLayout panel = new LinearLayout(this); startupPanel = panel;
        panel.setClickable(true); panel.setFocusable(false);
        panel.setOrientation(LinearLayout.VERTICAL); panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(24), dp(18), dp(24), dp(18)); panel.setBackgroundColor(0xff131516);
        panel.addView(startupText(failed ? "首页启动未完成" : "正在启动红果…", 22), new LinearLayout.LayoutParams(-1, -2));
        String detail = failed ? "本地首页未能完成启动。可先重试；软件渲染仅用于尝试兼容电视的网页显示。" : "正在准备本地首页，请稍候。首次启动可能需要一点时间。";
        panel.addView(startupText(detail, 16), new LinearLayout.LayoutParams(-1, -2));
        Button firstAction = null;
        if (failed) {
            panel.addView(startupText("错误代码：" + startup.failure() + "\n" + startupDiagnostics(), 14), new LinearLayout.LayoutParams(-1, -2));
            Button retry = startupButton("重新加载首页", () -> startWebView(softwareRendering));
            firstAction = retry;
            panel.addView(retry, new LinearLayout.LayoutParams(-1, dp(52)));
            if (BuildConfig.IS_TV) panel.addView(startupButton(softwareRendering ? "改用默认渲染重试" : "改用软件渲染重试", () -> startWebView(!softwareRendering)), new LinearLayout.LayoutParams(-1, dp(52)));
            panel.addView(startupButton("退出", () -> finish()), new LinearLayout.LayoutParams(-1, dp(52)));
        }
        webContainer.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        if (firstAction != null) firstAction.requestFocus();
    }
    private void showManualDiagnostics() {
        if (!BuildConfig.IS_TV || isFinishing() || webContainer == null) return;
        hideStartupPanel();
        manualDiagnostics = true;
        if (web != null) web.setVisibility(View.INVISIBLE);
        LinearLayout panel = new LinearLayout(this); startupPanel = panel;
        panel.setClickable(true); panel.setFocusable(false);
        panel.setOrientation(LinearLayout.VERTICAL); panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(24), dp(18), dp(24), dp(18)); panel.setBackgroundColor(0xff131516);
        panel.addView(startupText("启动与网页显示诊断", 22), new LinearLayout.LayoutParams(-1, -2));
        String state = startup.isReady() ? "首页已完成挂载" : startup.failed() ? "首页启动未完成 · " + startup.failure() : "正在等待首页挂载";
        panel.addView(startupText(state + "\n" + startupDiagnostics(), 14), new LinearLayout.LayoutParams(-1, -2));
        panel.addView(startupText("可尝试切换网页渲染方式；切换仅影响网页显示，收藏和下载记录保留。", 16), new LinearLayout.LayoutParams(-1, -2));
        if (startup.isReady() && web != null) panel.addView(startupButton("继续使用", () -> closeManualDiagnostics()), new LinearLayout.LayoutParams(-1, dp(52)));
        Button rendering = startupButton(softwareRendering ? "改用默认渲染重试" : "改用软件渲染重试", () -> startWebView(!softwareRendering));
        panel.addView(rendering, new LinearLayout.LayoutParams(-1, dp(52)));
        panel.addView(startupButton("重新加载首页", () -> startWebView(softwareRendering)), new LinearLayout.LayoutParams(-1, dp(52)));
        panel.addView(startupButton("退出", () -> finish()), new LinearLayout.LayoutParams(-1, dp(52)));
        webContainer.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        rendering.requestFocus();
    }
    private void closeManualDiagnostics() {
        if (!manualDiagnostics) return;
        if (startup.isReady() && web != null) {
            hideStartupPanel(); web.setVisibility(View.VISIBLE); web.requestFocus();
        } else showStartupPanel(startup.failed());
    }
    private TextView startupText(String value, int size) {
        TextView text = new TextView(this); text.setText(value); text.setTextColor(0xfff2f2f2);
        text.setTextSize(size); text.setGravity(Gravity.CENTER); text.setPadding(0, dp(4), 0, dp(8)); return text;
    }
    private Button startupButton(String label, Runnable action) {
        Button button = new Button(this); button.setText(label); button.setTextSize(16); button.setAllCaps(false);
        button.setFocusable(true); button.setFocusableInTouchMode(true); button.setOnClickListener(view -> action.run()); return button;
    }
    private String startupDiagnostics() {
        String webView = "系统未报告版本";
        try {
            PackageInfo info = Build.VERSION.SDK_INT >= 26 ? WebView.getCurrentWebViewPackage() : null;
            if (info != null) webView = diagnosticText(info.packageName) + " " + diagnosticText(info.versionName);
        } catch (RuntimeException ignored) { webView = "版本读取失败"; }
        return "Android API " + Build.VERSION.SDK_INT + " · WebView " + webView + "\n网页渲染：" + (softwareRendering ? "软件" : "系统默认") + " · App " + diagnosticText(BuildConfig.VERSION_NAME);
    }
    private static String diagnosticText(String value) {
        if (value == null) return "未知";
        String plain = value.replaceAll("[^a-zA-Z0-9._ -]", "_");
        return plain.substring(0, Math.min(90, plain.length()));
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void hideStartupPanel() { if (startupPanel != null && webContainer != null) webContainer.removeView(startupPanel); startupPanel = null; manualDiagnostics = false; }
    private void destroyWebView() {
        dismissActiveTextPrompt();
        if (updates != null) updates.pageUnavailable();
        OfficialSeriesBridge oldSeries = officialSeries; officialSeries = null;
        if (oldSeries != null) oldSeries.close();
        IptvBridge oldIptv = iptvBridge; iptvBridge = null;
        if (oldIptv != null) oldIptv.close();
        Object oldTvBox = tvBoxBridgeHandle; tvBoxBridgeHandle = null;
        pendingIptvFileCallback = null;
        NativeBridge oldBridge = bridge; bridge = null;
        if (oldBridge != null) oldBridge.close();
        WebView oldWeb = web; web = null;
        TvBoxHook.detach(oldTvBox, oldWeb);
        if (oldWeb != null) {
            try {
                oldWeb.removeJavascriptInterface("AndroidSeries"); oldWeb.removeJavascriptInterface("AndroidIptv"); oldWeb.removeJavascriptInterface("AndroidBridge"); oldWeb.removeJavascriptInterface("AndroidCrypto"); oldWeb.removeJavascriptInterface("AndroidStartup"); oldWeb.removeJavascriptInterface("AndroidUpdates");
                oldWeb.stopLoading();
            } catch (RuntimeException ignored) { /* A dead renderer may reject operations; removal and destruction still follow. */ }
            finally {
                if (webContainer != null) webContainer.removeView(oldWeb);
                try { oldWeb.destroy(); } catch (RuntimeException ignored) { }
            }
        }
    }
    private void applyWebInsets(FrameLayout container, int left, int top, int right, int bottom, int imeBottom) {
        container.setPadding(left, top, right, MobileLayoutPolicy.webBottomInset(BuildConfig.IS_TV, bottom, imeBottom));
    }
    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        applySystemBarTheme();
        if (!BuildConfig.IS_TV && webContainer != null) webContainer.requestApplyInsets();
    }
    @Override protected void onSaveInstanceState(Bundle state) { state.putBoolean("startupSoftwareRendering", softwareRendering); super.onSaveInstanceState(state); }
    private static boolean local(Uri url) { return "https".equals(url.getScheme()) && "appassets.androidplatform.net".equals(url.getHost()) && url.getPort() == -1 && url.getUserInfo() == null; }
    private static WebResourceResponse error(int status) { return new WebResourceResponse("text/plain", "UTF-8", status, "Blocked", Collections.emptyMap(), new ByteArrayInputStream(new byte[0])); }
    boolean trusted() { return web != null && web.getUrl() != null && local(Uri.parse(web.getUrl())); }
    void script(String source) { runOnUiThread(() -> { if (!isFinishing() && trusted()) web.evaluateJavascript(source, null); }); }
    @Override protected void onStart() { super.onStart(); if (web != null) web.onResume(); }
    @Override protected void onResume() { super.onResume(); TvBoxHook.onActivityResumed(this); if (officialSeries != null) officialSeries.resume(); if (updates != null) updates.resume(); AccountSync.get().setListener(accountChanged); AccountSync.get().foreground(); if (web != null) { web.onResume(); if (loaded) script("window.__androidResume && window.__androidResume()"); } }
    @Override protected void onPause() { TvBoxHook.onActivityPaused(this); if (updates != null) updates.pause(); AccountSync.get().flush(); super.onPause(); }
    @Override protected void onStop() { if (web != null) web.onPause(); super.onStop(); }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (BuildConfig.IS_TV && event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) showManualDiagnostics();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
    boolean pickIptvFile(IptvFileCallback callback) {
        if (isFinishing() || callback == null) return false;
        IptvFileCallback previous = pendingIptvFileCallback;
        pendingIptvFileCallback = callback;
        if (previous != null) previous.onPicked(null, null);
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQUEST_IPTV_FILE);
            return true;
        } catch (RuntimeException error) {
            pendingIptvFileCallback = null;
            return false;
        }
    }
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_IPTV_FILE) {
            IptvFileCallback cb = pendingIptvFileCallback;
            pendingIptvFileCallback = null;
            if (cb != null) {
                Uri uri = (resultCode == RESULT_OK && data != null) ? data.getData() : null;
                cb.onPicked(uri, null);
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }
    @Override public void onBackPressed() {
        if (manualDiagnostics) { closeManualDiagnostics(); return; }
        if (!startup.isReady() || !trusted()) { minimize(); return; }
        web.evaluateJavascript("Boolean(window.__androidBack && window.__androidBack())", result -> { if (!"true".equals(result)) minimize(); });
    }
    /** Video-app back behavior: root back minimizes to the recents stack instead of exiting. */
    private void minimize() { moveTaskToBack(true); }
    @Override public void onTrimMemory(int level) { super.onTrimMemory(level); NativeBridge.trimCoverCache(level); }
    @Override public void onLowMemory() { super.onLowMemory(); NativeBridge.trimCoverCache(TRIM_MEMORY_COMPLETE); }
    @Override protected void onDestroy() { dismissActiveTextPrompt(); if (updates != null) updates.destroy(); AccountSync.get().clearListener(accountChanged); cancelStartupTimeout(); startup.destroy(); PlaybackSources.detach(this); destroyWebView(); super.onDestroy(); }
}
