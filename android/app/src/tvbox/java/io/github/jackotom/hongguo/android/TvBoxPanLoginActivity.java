package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.MediaStore;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** Phone & TV friendly cloud-drive (Pan) 4K credential login assistant.
 *  1. Default mode: Official HTTPS QR-code authentication (Quark, UC, Aliyun Drive, 115, Baidu).
 *     - On a single phone: one-tap "Save QR to Gallery + Open Official App" while background polling
 *       keeps running so returning from the cloud-drive App automatically saves complete credentials.
 *     - On TV / two devices: scan directly with the official cloud-drive App.
 *  2. Fallback mode: Upgraded HTTPS WebView login (SMS / password) with multi-domain cookie capture,
 *     popup window support, and automatic __puus / STOKEN cookie enrichment.
 *  Never logs credentials and never clears Hongguo's own cookies. */
public final class TvBoxPanLoginActivity extends Activity {
    static final String EXTRA_PROVIDER = "provider";
    private static final String DESKTOP_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final String MOBILE_UA = TvBoxHttp.BROWSER_UA;
    private static final long WEB_POLL_INTERVAL_MS = 1800L;
    private static final long QR_SESSION_MAX_MS = 3L * 60L * 1000L;

    static final class ProviderSpec {
        final String key;
        final String label;
        final String appLabel;
        final String[] appPackages;
        final String loginUrl;
        final String[] cookieUrls;
        final boolean usesAliLocalStorage;

        ProviderSpec(String key, String label, String appLabel, String[] appPackages,
                     String loginUrl, String[] cookieUrls, boolean usesAliLocalStorage) {
            this.key = key;
            this.label = label;
            this.appLabel = appLabel;
            this.appPackages = appPackages;
            this.loginUrl = loginUrl;
            this.cookieUrls = cookieUrls;
            this.usesAliLocalStorage = usesAliLocalStorage;
        }
    }

    static ProviderSpec specFor(String key) {
        if (key == null) return null;
        switch (key.trim().toLowerCase(Locale.ROOT)) {
            case "quark":
                return new ProviderSpec(
                    "quark", "夸克网盘", "夸克 App",
                    new String[]{"com.quark.browser"},
                    "https://pan.quark.cn/",
                    new String[]{"https://pan.quark.cn/", "https://drive-pc.quark.cn/", "https://drive-m.quark.cn/", "https://uop.quark.cn/", "https://quark.cn/"},
                    false);
            case "uc":
                return new ProviderSpec(
                    "uc", "UC 网盘", "UC 浏览器",
                    new String[]{"com.UCMobile", "com.uc.browser"},
                    "https://drive.uc.cn/",
                    new String[]{"https://drive.uc.cn/", "https://pc-api.uc.cn/", "https://api.open.uc.cn/", "https://uc.cn/"},
                    false);
            case "ali":
                return new ProviderSpec(
                    "ali", "阿里云盘", "阿里云盘 App",
                    new String[]{"com.alicloud.databox"},
                    "https://www.alipan.com/sign/in",
                    new String[]{"https://www.alipan.com/", "https://auth.alipan.com/"},
                    true);
            case "pan115":
                return new ProviderSpec(
                    "pan115", "115 网盘", "115 App",
                    new String[]{"com.ylmf.androidclient"},
                    "https://115.com/",
                    new String[]{"https://115.com/", "https://webapi.115.com/", "https://proapi.115.com/", "https://passportapi.115.com/"},
                    false);
            case "baidu":
                return new ProviderSpec(
                    "baidu", "百度网盘", "百度网盘 App",
                    new String[]{"com.baidu.netdisk", "com.baidu.searchbox"},
                    "https://pan.baidu.com/",
                    new String[]{"https://pan.baidu.com/", "https://passport.baidu.com/", "https://www.baidu.com/", "https://baidu.com/"},
                    false);
            default:
                return null;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "tvbox-pan-auth");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger qrGeneration = new AtomicInteger(0);

    private ProviderSpec spec;
    private TextView statusView;
    private Button modeToggleBtn;
    private Button uaToggleBtn;
    private Button extractBtn;
    private ProgressBar progressBar;

    private ScrollView qrPane;
    private ImageView qrImageView;
    private TextView qrStateView;
    private Button saveAndOpenBtn;
    private Button saveOnlyBtn;
    private Button refreshQrBtn;

    private FrameLayout webContainer;
    private WebView webView;

    private volatile TvBoxPanQrAuth.Session qrSession;
    private volatile Bitmap currentQrBitmap;
    private boolean qrMode = true;
    private boolean desktopMode;
    private boolean webEnriching;
    private volatile boolean captured;
    private volatile boolean destroyed;

    private final Runnable webPollTask = new Runnable() {
        @Override public void run() {
            if (destroyed || captured || qrMode) return;
            probeWebCredentials(false);
            main.postDelayed(this, WEB_POLL_INTERVAL_MS);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String providerKey = getIntent().getStringExtra(EXTRA_PROVIDER);
        spec = specFor(providerKey);
        if (spec == null) {
            Toast.makeText(this, "暂不支持该网盘的快捷认证，请使用手动粘贴或扫码推源", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        qrMode = TvBoxPanQrAuth.supportsQr(spec.key);
        desktopMode = BuildConfig.IS_TV;
        buildUi();
        applyModeUi();
        if (qrMode) {
            startQrAuth();
        } else {
            ensureWebViewLoaded();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (captured && !isFinishing()) {
            finish();
        }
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
        titleTv.setText(spec.label + " · 快捷认证");
        titleTv.setTextColor(Color.WHITE);
        titleTv.setTextSize(15f);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(titleTv);

        statusView = new TextView(this);
        statusView.setText("认证完成后自动保存凭证");
        statusView.setTextColor(0xFFC9BFB5);
        statusView.setTextSize(11.5f);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(statusView);
        bar.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        modeToggleBtn = topBtn("网页登录", false);
        if (BuildConfig.NATIVE_UI) {
            modeToggleBtn.setVisibility(View.GONE);
        }
        modeToggleBtn.setOnClickListener(v -> {
            qrMode = !qrMode;
            applyModeUi();
            if (qrMode) {
                main.removeCallbacks(webPollTask);
                if (qrSession == null) startQrAuth();
            } else {
                qrGeneration.incrementAndGet();
                ensureWebViewLoaded();
                main.removeCallbacks(webPollTask);
                main.postDelayed(webPollTask, WEB_POLL_INTERVAL_MS);
            }
        });
        bar.addView(modeToggleBtn, marginStart(dp(6)));

        uaToggleBtn = topBtn(desktopMode ? "手机版" : "电脑版", false);
        uaToggleBtn.setOnClickListener(v -> {
            desktopMode = !desktopMode;
            uaToggleBtn.setText(desktopMode ? "手机版" : "电脑版");
            applyUserAgent();
            if (webView != null) webView.loadUrl(spec.loginUrl);
        });
        bar.addView(uaToggleBtn, marginStart(dp(6)));

        extractBtn = topBtn("提取凭证", true);
        extractBtn.setOnClickListener(v -> probeWebCredentials(true));
        bar.addView(extractBtn, marginStart(dp(6)));

        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        root.addView(progressBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        FrameLayout contentHost = new FrameLayout(this);

        // ---- 1. Official QR Auth Pane ----
        qrPane = new ScrollView(this);
        qrPane.setFillViewport(true);
        LinearLayout qrCenter = new LinearLayout(this);
        qrCenter.setOrientation(LinearLayout.VERTICAL);
        qrCenter.setGravity(Gravity.CENTER_HORIZONTAL);
        qrCenter.setPadding(dp(20), dp(20), dp(20), dp(28));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(20), dp(22), dp(20), dp(22));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF23201E);
        cardBg.setCornerRadius(dp(16));
        cardBg.setStroke(dp(1), 0xFF3A342F);
        card.setBackground(cardBg);

        TextView cardTitle = new TextView(this);
        cardTitle.setText(spec.label + "官方扫码认证");
        cardTitle.setTextColor(Color.WHITE);
        cardTitle.setTextSize(17f);
        cardTitle.setGravity(Gravity.CENTER);
        card.addView(cardTitle);

        qrStateView = new TextView(this);
        qrStateView.setText("正在获取官方认证二维码…");
        qrStateView.setTextColor(0xFFE6B980);
        qrStateView.setTextSize(13f);
        qrStateView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stateLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stateLp.topMargin = dp(8);
        card.addView(qrStateView, stateLp);

        int qrBoxSize = dp(BuildConfig.IS_TV ? 220 : 240);
        FrameLayout qrFrame = new FrameLayout(this);
        GradientDrawable qrBg = new GradientDrawable();
        qrBg.setColor(Color.WHITE);
        qrBg.setCornerRadius(dp(12));
        qrFrame.setBackground(qrBg);
        qrFrame.setPadding(dp(10), dp(10), dp(10), dp(10));

        qrImageView = new ImageView(this);
        qrImageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrFrame.addView(qrImageView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(qrBoxSize, qrBoxSize);
        qrLp.topMargin = dp(16);
        card.addView(qrFrame, qrLp);

        if (!BuildConfig.IS_TV) {
            saveAndOpenBtn = actionBtn("保存二维码并打开 " + spec.appLabel, true);
            saveAndOpenBtn.setOnClickListener(v -> saveQrAndOpenApp(true));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.topMargin = dp(18);
            card.addView(saveAndOpenBtn, pLp);

            LinearLayout subRow = new LinearLayout(this);
            subRow.setOrientation(LinearLayout.HORIZONTAL);
            subRow.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(10);

            saveOnlyBtn = actionBtn("仅存相册", false);
            saveOnlyBtn.setOnClickListener(v -> saveQrAndOpenApp(false));
            subRow.addView(saveOnlyBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            refreshQrBtn = actionBtn("刷新二维码", false);
            refreshQrBtn.setOnClickListener(v -> startQrAuth());
            LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            refLp.leftMargin = dp(10);
            subRow.addView(refreshQrBtn, refLp);
            card.addView(subRow, rowLp);

            TextView guide = new TextView(this);
            guide.setText(
                "单手机认证三步：\n"
                + "1. 点上方红色按钮，自动保存二维码到相册并打开 " + spec.appLabel + "\n"
                + "2. 在 " + spec.appLabel + " 里点「扫一扫」→ 右下角「相册」选最新图片并点「确认登录」\n"
                + "3. 切回红果，后台已自动保存完整凭证（也可直接用另一台手机扫码，或点右上角改用「网页登录」）"
            );
            guide.setTextColor(0xFFB5ACA3);
            guide.setTextSize(12.5f);
            guide.setLineSpacing(dp(4), 1f);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.topMargin = dp(14);
            card.addView(guide, gLp);
        } else {
            refreshQrBtn = actionBtn("刷新二维码", true);
            refreshQrBtn.setOnClickListener(v -> startQrAuth());
            LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            refLp.topMargin = dp(16);
            card.addView(refreshQrBtn, refLp);

            TextView tvGuide = new TextView(this);
            tvGuide.setText("请使用手机上的 " + spec.appLabel + " 扫描上方二维码并点击「确认登录」，完成后电视端自动保存。");
            tvGuide.setTextColor(0xFFB5ACA3);
            tvGuide.setTextSize(13f);
            tvGuide.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.topMargin = dp(12);
            card.addView(tvGuide, gLp);
        }

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            BuildConfig.IS_TV ? dp(460) : ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        qrCenter.addView(card, cardLp);
        qrPane.addView(qrCenter);
        contentHost.addView(qrPane, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 2. Upgraded WebView Container (lazy initialized) ----
        webContainer = new FrameLayout(this);
        contentHost.addView(webContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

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

    private void applyModeUi() {
        boolean showQr = qrMode && TvBoxPanQrAuth.supportsQr(spec.key);
        qrPane.setVisibility(showQr ? View.VISIBLE : View.GONE);
        webContainer.setVisibility(showQr ? View.GONE : View.VISIBLE);
        modeToggleBtn.setVisibility(!BuildConfig.NATIVE_UI && TvBoxPanQrAuth.supportsQr(spec.key) ? View.VISIBLE : View.GONE);
        modeToggleBtn.setText(showQr ? "网页登录" : "官方扫码");
        uaToggleBtn.setVisibility(showQr ? View.GONE : View.VISIBLE);
        extractBtn.setVisibility(showQr ? View.GONE : View.VISIBLE);
        statusView.setText(showQr ? "官方扫码模式 · 确认后自动保存" : "网页登录模式 · 登录后自动提取凭证");
    }

    // ---- Official QR Auth Flow ----

    private void startQrAuth() {
        final int gen = qrGeneration.incrementAndGet();
        qrSession = null;
        setQrActionsEnabled(false);
        qrStateView.setTextColor(0xFFE6B980);
        qrStateView.setText("正在获取 " + spec.label + " 官方二维码…");
        statusView.setText("正在连接官方认证服务…");

        io.execute(() -> {
            try {
                TvBoxPanQrAuth.Session session = TvBoxPanQrAuth.startSession(spec.key);
                Bitmap bmp = buildShareableQrBitmap(session);
                if (bmp == null) throw new Exception("二维码图像生成失败");
                if (destroyed || captured || gen != qrGeneration.get()) {
                    bmp.recycle();
                    return;
                }
                qrSession = session;
                Bitmap prev = currentQrBitmap;
                currentQrBitmap = bmp;
                main.post(() -> {
                    if (destroyed || gen != qrGeneration.get()) return;
                    qrImageView.setImageBitmap(bmp);
                    if (prev != null && !prev.isRecycled()) prev.recycle();
                    setQrActionsEnabled(true);
                    qrStateView.setTextColor(0xFF9EE493);
                    qrStateView.setText("二维码已就绪，等待 " + spec.appLabel + " 扫码确认…");
                    statusView.setText("后台自动轮询中 · 确认后立即保存");
                });
                pollQrLoop(session, gen);
            } catch (Exception err) {
                if (destroyed || gen != qrGeneration.get()) return;
                String msg = err.getMessage() == null ? "二维码获取失败" : err.getMessage();
                main.post(() -> {
                    if (destroyed || gen != qrGeneration.get()) return;
                    setQrActionsEnabled(false);
                    if (refreshQrBtn != null) refreshQrBtn.setEnabled(true);
                    qrStateView.setTextColor(0xFFF09A9A);
                    qrStateView.setText(msg + "（可点「刷新二维码」或切换右上角「网页登录」）");
                    statusView.setText("官方二维码获取失败");
                });
            }
        });
    }

    private void pollQrLoop(TvBoxPanQrAuth.Session session, int gen) {
        long deadline = session.createdAtMs + QR_SESSION_MAX_MS;
        int consecutiveErrors = 0;
        while (!destroyed && !captured && gen == qrGeneration.get() && System.currentTimeMillis() < deadline) {
            try {
                TvBoxPanQrAuth.PollResult res = TvBoxPanQrAuth.poll(session);
                consecutiveErrors = 0;
                if (destroyed || captured || gen != qrGeneration.get()) return;

                if (res.state == TvBoxPanQrAuth.PollState.CONFIRMED && !res.credential.isEmpty()) {
                    main.post(() -> commitCapturedCredential(res.credential));
                    return;
                }
                if (res.state == TvBoxPanQrAuth.PollState.EXPIRED) {
                    main.post(() -> {
                        if (destroyed || gen != qrGeneration.get()) return;
                        qrStateView.setTextColor(0xFFF09A9A);
                        qrStateView.setText(res.message.isEmpty() ? "二维码已过期，请点击「刷新二维码」" : res.message);
                        statusView.setText("二维码已过期");
                    });
                    return;
                }
                if (res.state == TvBoxPanQrAuth.PollState.SCANNED) {
                    main.post(() -> {
                        if (destroyed || gen != qrGeneration.get()) return;
                        qrStateView.setTextColor(0xFF8CD3FF);
                        qrStateView.setText(res.message.isEmpty() ? "已扫码，请在网盘 App 点「确认登录」" : res.message);
                        statusView.setText("已扫码，等待 App 内点击确认…");
                    });
                }
            } catch (Exception err) {
                consecutiveErrors++;
                if (consecutiveErrors >= 8) {
                    String msg = err.getMessage() == null ? "认证状态查询异常" : err.getMessage();
                    main.post(() -> {
                        if (destroyed || gen != qrGeneration.get()) return;
                        qrStateView.setTextColor(0xFFF09A9A);
                        qrStateView.setText("轮询中断：" + msg + "，请刷新重试");
                    });
                    return;
                }
            }
            // Fast poll for short-poll APIs (Quark/UC/Ali); long-poll APIs (115/Baidu) already waited server-side
            long delay = ("pan115".equals(session.provider) || "baidu".equals(session.provider)) ? 400L : 1800L;
            try { Thread.sleep(delay); } catch (InterruptedException ignored) { return; }
        }
        if (!destroyed && !captured && gen == qrGeneration.get()) {
            main.post(() -> {
                if (destroyed || gen != qrGeneration.get()) return;
                qrStateView.setTextColor(0xFFF09A9A);
                qrStateView.setText("二维码已超时，请点击「刷新二维码」");
                statusView.setText("二维码已超时");
            });
        }
    }

    /** Create a crisp 720x720 QR bitmap with generous pure-white quiet-zone padding for Gallery scanners. */
    private static Bitmap buildShareableQrBitmap(TvBoxPanQrAuth.Session session) {
        Bitmap raw;
        if (session.qrImageBytes != null && session.qrImageBytes.length > 0) {
            raw = BitmapFactory.decodeByteArray(session.qrImageBytes, 0, session.qrImageBytes.length);
        } else {
            raw = TvBoxQr.renderBitmap(session.qrContent, 600);
        }
        if (raw == null) return null;
        int outSize = 720;
        int pad = 60;
        Bitmap out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(Color.WHITE);
        canvas.drawBitmap(raw, null, new Rect(pad, pad, outSize - pad, outSize - pad), null);
        raw.recycle();
        return out;
    }

    private void setQrActionsEnabled(boolean enabled) {
        if (saveAndOpenBtn != null) saveAndOpenBtn.setEnabled(enabled);
        if (saveOnlyBtn != null) saveOnlyBtn.setEnabled(enabled);
        if (refreshQrBtn != null) refreshQrBtn.setEnabled(true);
    }

    private void saveQrAndOpenApp(boolean openApp) {
        Bitmap bmp = currentQrBitmap;
        if (bmp == null || bmp.isRecycled()) {
            Toast.makeText(this, "二维码尚未生成完成，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        // Snapshot immutable copy for background IO so recycling cannot race
        Bitmap copy = bmp.copy(Bitmap.Config.ARGB_8888, false);
        if (copy == null) return;
        io.execute(() -> {
            boolean saved = false;
            try {
                saved = saveQrBitmapToGallery(copy, spec.key);
            } finally {
                copy.recycle();
            }
            final boolean ok = saved;
            main.post(() -> {
                if (destroyed) return;
                if (!ok) {
                    Toast.makeText(this, "保存二维码到相册失败，请直接截图后用 " + spec.appLabel + " 扫码", Toast.LENGTH_LONG).show();
                } else if (!openApp) {
                    Toast.makeText(this, "二维码已保存到相册（Pictures/Hongguo），打开 " + spec.appLabel + " 扫一扫选相册即可", Toast.LENGTH_LONG).show();
                }
                if (openApp) {
                    Intent launch = findInstalledProviderApp(spec);
                    if (launch != null) {
                        Toast.makeText(this,
                            ok ? ("二维码已存至相册，请在 " + spec.appLabel + " 点「扫一扫 → 相册」确认登录")
                               : ("正在打开 " + spec.appLabel + "，请扫一扫确认登录"),
                            Toast.LENGTH_LONG).show();
                        try {
                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(launch);
                        } catch (Exception e) {
                            Toast.makeText(this, "未能拉起 " + spec.appLabel + "，请手动切换打开并从相册扫码", Toast.LENGTH_LONG).show();
                        }
                    } else {
                        Toast.makeText(this,
                            (ok ? "二维码已存至相册；" : "") + "未检测到本机安装 " + spec.appLabel + "，可用另一台设备扫码或切到右上角「网页登录」",
                            Toast.LENGTH_LONG).show();
                    }
                }
            });
        });
    }

    private boolean saveQrBitmapToGallery(Bitmap bmp, String providerKey) {
        String filename = "hongguo_" + providerKey + "_qr_" + System.currentTimeMillis() + ".png";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Hongguo");
                values.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return false;
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) return false;
                    if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) return false;
                    out.flush();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
                return true;
            }
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Hongguo");
            if (!dir.exists()) dir.mkdirs();
            File target = new File(dir, filename);
            try (FileOutputStream out = new FileOutputStream(target)) {
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) return false;
                out.flush();
            }
            MediaScannerConnection.scanFile(this, new String[]{target.getAbsolutePath()}, new String[]{"image/png"}, null);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Intent findInstalledProviderApp(ProviderSpec s) {
        if (s == null || s.appPackages == null) return null;
        for (String pkg : s.appPackages) {
            try {
                Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
                if (intent != null) return intent;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    // ---- Upgraded WebView Fallback Flow ----

    private void ensureWebViewLoaded() {
        if (webView != null) return;
        try {
            webView = new WebView(this);
        } catch (Throwable err) {
            Toast.makeText(this, "当前设备不支持内置网页，请使用上方二维码或局域网伴侣推送网盘凭证", Toast.LENGTH_LONG).show();
            qrMode = true;
            applyModeUi();
            if (qrSession == null && TvBoxPanQrAuth.supportsQr(spec.key)) startQrAuth();
            return;
        }
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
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

            @Override public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                // Keep OAuth / SMS popup windows inside the same WebView instead of silently dropping them
                WebView transport = new WebView(TvBoxPanLoginActivity.this);
                transport.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        Uri u = req == null ? null : req.getUrl();
                        if (u != null && "https".equalsIgnoreCase(u.getScheme()) && webView != null) {
                            webView.loadUrl(u.toString());
                        }
                        try { transport.destroy(); } catch (Throwable ignored) {}
                        return true;
                    }
                });
                WebView.WebViewTransport wt = (WebView.WebViewTransport) resultMsg.obj;
                wt.setWebView(transport);
                resultMsg.sendToTarget();
                return true;
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request == null ? null : request.getUrl();
                if (u == null) return true;
                String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                return !"https".equals(scheme);
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (destroyed) return;
                if (!captured && !qrMode) {
                    probeWebCredentials(false);
                }
            }

            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
            }
        });

        webContainer.addView(webView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.loadUrl(spec.loginUrl);
    }

    private void applyUserAgent() {
        if (webView == null) return;
        webView.getSettings().setUserAgentString(desktopMode ? DESKTOP_UA : MOBILE_UA);
    }

    private void probeWebCredentials(boolean manual) {
        if (destroyed || captured || spec == null || webView == null) return;
        if (spec.usesAliLocalStorage) {
            String js = "(function(){try{"
                + "var raw = localStorage.getItem('token') || sessionStorage.getItem('token') || '';"
                + "if (!raw) return '';"
                + "var obj = JSON.parse(raw);"
                + "return (obj && (obj.refresh_token || obj.refreshToken)) ? String(obj.refresh_token || obj.refreshToken) : '';"
                + "}catch(e){return '';}})();";
            webView.evaluateJavascript(js, value -> {
                if (destroyed || captured) return;
                String clean = unquoteJsString(value);
                String valid = extractValidCredential(spec.key, "", clean);
                if (!valid.isEmpty()) {
                    commitCapturedCredential(valid);
                } else if (manual) {
                    statusView.setText("阿里云盘网页版已隐藏 Refresh Token，请点右上角切回「官方扫码」一键获取");
                    Toast.makeText(this, "阿里云盘网页版不提供 Refresh Token，请切回右上角「官方扫码」获取", Toast.LENGTH_LONG).show();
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
            // For Quark/UC/Baidu, enrich missing __puus / STOKEN in background before committing
            boolean needsEnrich = ("quark".equals(spec.key) || "uc".equals(spec.key)) && !parseCookieMap(valid).containsKey("__puus")
                || ("baidu".equals(spec.key) && !parseCookieMap(valid).containsKey("STOKEN"));
            if (needsEnrich && !webEnriching) {
                webEnriching = true;
                statusView.setText("检测到登录会话，正在补全 4K 凭证…");
                final String baseCk = valid;
                io.execute(() -> {
                    String finalCk = baseCk;
                    try {
                        if ("quark".equals(spec.key)) {
                            String enriched = TvBoxPanQrAuth.enrichQuarkCookie(baseCk);
                            if (!enriched.isEmpty()) finalCk = enriched;
                        } else if ("uc".equals(spec.key)) {
                            String enriched = TvBoxPanQrAuth.enrichUcCookie(baseCk);
                            if (!enriched.isEmpty()) finalCk = enriched;
                        } else if ("baidu".equals(spec.key)) {
                            String enriched = TvBoxPanQrAuth.enrichBaiduCookie(baseCk);
                            if (!enriched.isEmpty()) finalCk = enriched;
                        }
                    } catch (Throwable ignored) {}
                    final String ready = finalCk;
                    main.post(() -> {
                        webEnriching = false;
                        commitCapturedCredential(ready);
                    });
                });
                return;
            }
            if (!webEnriching) commitCapturedCredential(valid);
        } else if (manual) {
            statusView.setText("尚未检测到完整登录 Cookie，完成登录后再点提取，或切回「官方扫码」");
            Toast.makeText(this, "尚未检测到 " + spec.label + " 的登录会话，请先完成登录", Toast.LENGTH_SHORT).show();
        }
    }

    private void commitCapturedCredential(String credential) {
        if (captured || credential == null || credential.trim().isEmpty()) return;
        captured = true;
        qrGeneration.incrementAndGet();
        main.removeCallbacks(webPollTask);
        try {
            JSONObject nextState = TvBoxStore.shared(this).savePanCredentials(new JSONObject().put(spec.key, credential.trim()));
            TvBoxEngine.shared(this).resetRuntimes();
            TvBoxBridge.notifyExternalStateUpdate(nextState, spec.label + " 凭证已自动获取并保存");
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
        b.setPadding(dp(10), dp(7), dp(10), dp(7));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(accent ? 0xFFBD353C : 0xFF34312E);
        gd.setCornerRadius(dp(8));
        gd.setStroke(dp(1), accent ? 0xFFE4ABA6 : 0xFF595048);
        b.setBackground(gd);
        return b;
    }

    private Button actionBtn(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14f);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(primary ? 0xFFBD353C : 0xFF34312E);
        gd.setCornerRadius(dp(10));
        gd.setStroke(dp(1), primary ? 0xFFE4ABA6 : 0xFF595048);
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
        if (!qrMode && webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        qrGeneration.incrementAndGet();
        main.removeCallbacks(webPollTask);
        io.shutdownNow();
        Bitmap bmp = currentQrBitmap;
        currentQrBitmap = null;
        if (bmp != null && !bmp.isRecycled()) {
            bmp.recycle();
        }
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
