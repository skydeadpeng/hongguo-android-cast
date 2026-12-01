package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dedicated full-screen live IPTV player for Phone & TV WebView.
 *  Features: IptvMediaProxy live streaming, automatic multi-line failover, 4 aspect ratios,
 *  translucent slide-over channel drawer, TV remote zapping, phone gestures, and DLNA/Browser casting. */
public final class IptvPlayerActivity extends Activity {
    private static final AtomicInteger LIVE_INSTANCES = new AtomicInteger();
    private static final long PREPARE_TIMEOUT_MS = 10_000L;
    private static final int RATIO_FIT = 0, RATIO_FILL = 1, RATIO_16_9 = 2, RATIO_4_3 = 3;
    private static final String[] RATIO_LABELS = {"适应", "铺满", "16:9", "4:3"};

    static boolean hasLivePlayer() { return LIVE_INSTANCES.get() > 0; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService opener = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "iptv-open");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService castDiscoveryWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "iptv-cast-discover");
        t.setDaemon(true);
        return t;
    });

    private boolean registeredInstance;
    private volatile boolean destroyed;
    private boolean active;

    private IptvStore store;
    private String sourceId = "";
    private String sourceName = "电视直播";
    private IptvStore.Catalog catalog;
    private String activeGroup = "__all__";
    private final List<IptvStore.ChannelRecord> channels = new ArrayList<>();
    private int currentIndex;
    private int currentLine;
    private int triedLines;
    private int generation;
    private volatile String currentProxySession;
    private Future<?> pendingOpen;
    private Runnable prepareTimeoutTask;
    private boolean prepared;
    private int videoWidth, videoHeight;
    private int ratioMode = RATIO_FIT;

    // Views
    private FrameLayout root;
    private VideoView video;
    private LinearLayout topBar, bottomBar;
    private TextView titleView, liveBadge, statusView, osdView, gestureBadge;
    private Button backBtn, lineBtn, ratioBtn, rotateBtn, castBtn;
    private Button prevBtn, reloadBtn, nextBtn, drawerBtn, favBtn;
    private PlayerHud hud;
    private int hudDialogs;
    private Runnable hideOsdTask, hideGestureBadgeTask;
    private int safeLeft, safeTop, safeRight, safeBottom;

    // Slide-over channel drawer
    private FrameLayout drawerOverlay;
    private ListView drawerGroupList, drawerChannelList;
    private final List<String> drawerGroupKeys = new ArrayList<>();
    private final List<String> drawerGroupLabels = new ArrayList<>();
    private final List<IptvStore.ChannelRecord> drawerChannels = new ArrayList<>();
    private String drawerSelectedGroup = "__all__";
    private ArrayAdapter<String> drawerGroupAdapter;
    private ArrayAdapter<String> drawerChannelAdapter;
    private boolean drawerOpen;

    // Touch gestures (Phone)
    private final PlayerGestures gestures = new PlayerGestures();
    private boolean videoTouchActive, controlsVisibleAtDown, videoTapHideRequested;
    private float gestureStartBrightness = 0.5f, gestureStartVolume = 0.5f;

    // Casting (Phone only)
    private DlnaCastService dlnaService;
    private BrowserCastService browserService;
    private boolean dlnaBound, browserBound, browserSelected, showBrowserPairWhenReady;
    private DlnaSession.Snapshot castSnapshot;
    private volatile boolean castWasActive;
    private String castSeriesId = "";
    private final List<IptvStore.ChannelRecord> castQueueChannels = new ArrayList<>();
    private Future<?> castDiscovery;
    private volatile AtomicBoolean castDiscoveryCancelled;
    private String lastCastError = "";
    private Runnable castMetaRefreshTask;

    private final DlnaCastService.Listener dlnaListener = s -> onCastSnapshot(false, s);
    private final BrowserCastService.Listener browserListener = s -> onCastSnapshot(true, s);
    private final ServiceConnection dlnaConn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed) return;
            dlnaService = ((DlnaCastService.LocalBinder) binder).service();
            dlnaService.addListener(dlnaListener);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            dlnaService = null;
            if (!destroyed && !browserSelected && castWasActive) {
                castWasActive = false; castSnapshot = null;
                statusView.setText("DLNA 投屏服务已断开"); updateHudButtons();
            }
        }
    };
    private final ServiceConnection browserConn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed) return;
            browserService = ((BrowserCastService.LocalBinder) binder).service();
            browserService.addListener(browserListener);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            browserService = null;
            if (!destroyed && browserSelected) {
                castWasActive = false; browserSelected = false; castSnapshot = null;
                statusView.setText("浏览器投屏服务已断开"); updateHudButtons();
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LIVE_INSTANCES.incrementAndGet();
        PlayerActivity.enterLivePlayer();
        registeredInstance = true;
        if (!BuildConfig.IS_TV && savedInstanceState == null) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        getWindow().setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        store = IptvStore.shared(this);
        sourceId = getIntent().getStringExtra("sourceId");
        String channelId = getIntent().getStringExtra("channelId");
        String requestedGroup = getIntent().getStringExtra("group");
        int requestedLine = Math.max(0, getIntent().getIntExtra("lineIndex", 0));

        if (savedInstanceState != null) {
            sourceId = savedInstanceState.getString("sourceId", sourceId);
            channelId = savedInstanceState.getString("channelId", channelId);
            requestedGroup = savedInstanceState.getString("group", requestedGroup);
            requestedLine = savedInstanceState.getInt("lineIndex", requestedLine);
            ratioMode = savedInstanceState.getInt("ratioMode", RATIO_FIT);
        }

        if (sourceId == null || sourceId.isEmpty()) {
            Toast.makeText(this, "直播订阅不存在", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        catalog = store.loadCatalog(sourceId);
        sourceName = store.subscriptionName(sourceId);
        if (catalog.channels.isEmpty()) {
            Toast.makeText(this, "当前订阅没有可播放频道", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        activeGroup = (requestedGroup == null || requestedGroup.isEmpty()) ? "__all__" : requestedGroup;
        rebuildActiveChannels(activeGroup);
        int found = findIndexById(channels, channelId);
        if (found < 0) {
            activeGroup = "__all__";
            rebuildActiveChannels(activeGroup);
            found = Math.max(0, findIndexById(channels, channelId));
        }
        currentIndex = found;
        IptvStore.ChannelRecord startCh = channels.get(currentIndex);
        currentLine = startCh.lines.isEmpty() ? 0 : (requestedLine % startCh.lines.size());
        castSeriesId = "iptv:" + sourceId;

        buildViews();
        bindCastServices();
        playCurrent(BuildConfig.IS_TV);
    }

    private void rebuildActiveChannels(String groupKey) {
        channels.clear();
        if ("__fav__".equals(groupKey)) {
            Set<String> favs = store.favoriteSet();
            for (IptvStore.ChannelRecord ch : catalog.channels) {
                if (favs.contains(IptvStore.normalizeFavKey(ch.name))) channels.add(ch);
            }
        } else if ("__all__".equals(groupKey) || "__recent__".equals(groupKey)) {
            channels.addAll(catalog.channels);
        } else {
            for (IptvStore.ChannelRecord ch : catalog.channels) {
                if (groupKey.equals(ch.group)) channels.add(ch);
            }
        }
        if (channels.isEmpty()) channels.addAll(catalog.channels);
    }

    private static int findIndexById(List<IptvStore.ChannelRecord> list, String id) {
        if (id == null || id.isEmpty()) return -1;
        for (int i = 0; i < list.size(); i++) {
            if (id.equals(list.get(i).id)) return i;
        }
        return -1;
    }

    private IptvStore.ChannelRecord currentChannel() {
        if (channels.isEmpty()) return null;
        if (currentIndex < 0 || currentIndex >= channels.size()) currentIndex = 0;
        return channels.get(currentIndex);
    }

    private void buildViews() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) applyAspectRatio();
        });
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.displayCutout() | WindowInsets.Type.systemBars());
                safeLeft = bars.left; safeTop = bars.top; safeRight = bars.right; safeBottom = bars.bottom;
                applySafeInsets();
                return WindowInsets.CONSUMED;
            });
        }

        video = new VideoView(this);
        video.setFocusable(false);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        root.addView(video, vlp);

        // Video event callbacks
        video.setOnPreparedListener(mp -> {
            if (destroyed) return;
            cancelPrepareTimeout();
            prepared = true;
            triedLines = 0;
            videoWidth = mp.getVideoWidth();
            videoHeight = mp.getVideoHeight();
            mp.setOnVideoSizeChangedListener((player, w, h) -> {
                if (w > 0 && h > 0) {
                    videoWidth = w;
                    videoHeight = h;
                    applyAspectRatio();
                    if (!casting()) {
                        IptvStore.ChannelRecord ch = currentChannel();
                        if (ch != null) statusView.setText(channelSubText(ch));
                    }
                }
            });
            mp.setOnInfoListener((player, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    statusView.setText("正在缓冲直播流…");
                    updateHudEligibility();
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END || what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    IptvStore.ChannelRecord ch = currentChannel();
                    if (ch != null) statusView.setText(channelSubText(ch));
                    updateHudEligibility();
                }
                return false;
            });
            applyAspectRatio();
            if (!casting()) {
                video.start();
                IptvStore.ChannelRecord ch = currentChannel();
                if (ch != null) {
                    store.recordWatch(sourceId, ch, currentLine);
                    statusView.setText(channelSubText(ch));
                }
            }
            updateHudButtons();
            updateHudEligibility();
        });

        video.setOnErrorListener((mp, what, extra) -> {
            if (destroyed || casting()) return true;
            onStreamFailure("直播流解码或连接失败");
            return true;
        });

        video.setOnCompletionListener(mp -> {
            if (destroyed || casting()) return;
            // Live stream ended unexpectedly — reconnect or fail over.
            onStreamFailure("直播流已中断");
        });

        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) applyAspectRatio();
        });

        // Top HUD bar
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xD8000000, 0x00000000}));

        backBtn = makePillButton("返回", false, v -> finish());
        topBar.addView(backBtn);

        liveBadge = new TextView(this);
        liveBadge.setText("LIVE");
        liveBadge.setTextColor(0xFFFFFFFF);
        liveBadge.setTextSize(10);
        liveBadge.setTypeface(Typeface.DEFAULT_BOLD);
        liveBadge.setPadding(dp(6), dp(2), dp(6), dp(2));
        GradientDrawable liveBg = new GradientDrawable();
        liveBg.setColor(0xFFE8503A);
        liveBg.setCornerRadius(dp(4));
        liveBadge.setBackground(liveBg);
        LinearLayout.LayoutParams liveLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        liveLp.setMarginStart(dp(8));
        topBar.addView(liveBadge, liveLp);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(this);
        titleView.setTextColor(0xFFFFFFFF);
        titleView.setTextSize(BuildConfig.IS_TV ? 20 : 15);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        statusView = new TextView(this);
        statusView.setTextColor(0xCCFFFFFF);
        statusView.setTextSize(BuildConfig.IS_TV ? 14 : 11);
        statusView.setSingleLine(true);
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(titleView);
        titleBox.addView(statusView);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMarginStart(dp(8));
        titleLp.setMarginEnd(dp(8));
        topBar.addView(titleBox, titleLp);

        lineBtn = makePillButton("线路 1/1", false, v -> showLinePicker());
        topBar.addView(lineBtn, marginStartLp(dp(6)));

        ratioBtn = makePillButton(RATIO_LABELS[ratioMode], false, v -> cycleAspectRatio());
        topBar.addView(ratioBtn, marginStartLp(dp(6)));

        if (!BuildConfig.IS_TV) {
            rotateBtn = makePillButton("竖屏", false, v -> toggleOrientation());
            topBar.addView(rotateBtn, marginStartLp(dp(6)));

            castBtn = makePillButton("投屏", true, v -> showCastChoices());
            topBar.addView(castBtn, marginStartLp(dp(6)));
        }

        root.addView(topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom HUD bar
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER);
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xD8000000, 0x00000000}));

        prevBtn = makePillButton("上一台", false, v -> zap(-1));
        reloadBtn = makePillButton("重连", false, v -> reloadCurrent());
        nextBtn = makePillButton("下一台", false, v -> zap(1));
        drawerBtn = makePillButton("频道列表", true, v -> openChannelDrawer());
        favBtn = makePillButton("收藏", false, v -> toggleCurrentFavorite());

        bottomBar.addView(prevBtn);
        bottomBar.addView(reloadBtn, marginStartLp(dp(8)));
        bottomBar.addView(nextBtn, marginStartLp(dp(8)));
        bottomBar.addView(drawerBtn, marginStartLp(dp(8)));
        bottomBar.addView(favBtn, marginStartLp(dp(8)));

        root.addView(bottomBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        // Top-left zapper OSD pill
        osdView = new TextView(this);
        osdView.setTextColor(0xFFFFFFFF);
        osdView.setTextSize(BuildConfig.IS_TV ? 19 : 14);
        osdView.setTypeface(Typeface.DEFAULT_BOLD);
        osdView.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable osdBg = new GradientDrawable();
        osdBg.setColor(0xCC15171A);
        osdBg.setStroke(dp(1), 0x44FFFFFF);
        osdBg.setCornerRadius(dp(10));
        osdView.setBackground(osdBg);
        osdView.setVisibility(View.GONE);
        FrameLayout.LayoutParams osdLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        osdLp.setMargins(dp(18), dp(64), dp(18), 0);
        root.addView(osdView, osdLp);

        // Center gesture OSD pill (brightness / volume)
        gestureBadge = new TextView(this);
        gestureBadge.setTextColor(0xFFFFFFFF);
        gestureBadge.setTextSize(15);
        gestureBadge.setTypeface(Typeface.DEFAULT_BOLD);
        gestureBadge.setPadding(dp(16), dp(9), dp(16), dp(9));
        GradientDrawable gBg = new GradientDrawable();
        gBg.setColor(0xCC181A1E);
        gBg.setCornerRadius(dp(999));
        gestureBadge.setBackground(gBg);
        gestureBadge.setVisibility(View.GONE);
        root.addView(gestureBadge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Slide-over Channel Drawer (hidden by default)
        buildChannelDrawer();

        // Touch handling on phone video surface
        if (!BuildConfig.IS_TV) {
            root.setOnTouchListener(this::onVideoTouch);
        }

        hud = new PlayerHud(new PlayerHud.Scheduler() {
            @Override public void cancel(Runnable action) { main.removeCallbacks(action); }
            @Override public void later(Runnable action, long delay) { main.postDelayed(action, delay); }
        }, visible -> {
            int vis = visible ? View.VISIBLE : View.GONE;
            topBar.setVisibility(vis);
            bottomBar.setVisibility(vis);
            if (visible && BuildConfig.IS_TV && !drawerOpen && drawerBtn != null) {
                drawerBtn.post(() -> { if (!destroyed && !drawerOpen && topBar.getVisibility() == View.VISIBLE) drawerBtn.requestFocus(); });
            }
        });
        if (BuildConfig.IS_TV) {
            // TV starts clean fullscreen with top-left OSD; OK/Left opens drawer, Menu shows full HUD.
            hud.playback(true);
            hud.hideNow();
        }

        applySafeInsets();
        updateRotateButtonLabel();
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) root.requestApplyInsets();
    }

    private void buildChannelDrawer() {
        drawerOverlay = new FrameLayout(this);
        drawerOverlay.setBackgroundColor(0x88000000);
        drawerOverlay.setVisibility(View.GONE);
        drawerOverlay.setClickable(true);
        drawerOverlay.setOnClickListener(v -> closeChannelDrawer());

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xEB15171A);
        panel.setClickable(true);

        // Drawer header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(16), dp(14), dp(12), dp(12));
        TextView headTitle = new TextView(this);
        headTitle.setText(sourceName + " · 频道列表");
        headTitle.setTextColor(0xFFFFFFFF);
        headTitle.setTextSize(BuildConfig.IS_TV ? 19 : 15);
        headTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headTitle.setSingleLine(true);
        headTitle.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(headTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button closeBtn = makePillButton("关闭", false, v -> closeChannelDrawer());
        head.addView(closeBtn);
        panel.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(this);
        divider.setBackgroundColor(0x28FFFFFF);
        panel.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.HORIZONTAL);

        drawerGroupList = new ListView(this);
        drawerGroupList.setDivider(null);
        drawerGroupList.setBackgroundColor(0x40000000);
        drawerGroupList.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        drawerGroupAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, drawerGroupLabels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                String key = position < drawerGroupKeys.size() ? drawerGroupKeys.get(position) : "";
                boolean selected = key.equals(drawerSelectedGroup);
                tv.setTextColor(selected ? 0xFFEF5A45 : 0xDDFFFFFF);
                tv.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                tv.setTextSize(BuildConfig.IS_TV ? 16 : 13);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setPadding(dp(12), dp(10), dp(10), dp(10));
                tv.setBackgroundColor(selected ? 0x33E8503A : 0x00000000);
                return tv;
            }
        };
        drawerGroupList.setAdapter(drawerGroupAdapter);
        drawerGroupList.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < drawerGroupKeys.size()) {
                selectDrawerGroup(drawerGroupKeys.get(pos));
            }
        });

        drawerChannelList = new ListView(this);
        drawerChannelList.setDivider(null);
        drawerChannelList.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        drawerChannelAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<>()) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                IptvStore.ChannelRecord cur = currentChannel();
                IptvStore.ChannelRecord row = position < drawerChannels.size() ? drawerChannels.get(position) : null;
                boolean playing = cur != null && row != null && cur.id.equals(row.id);
                tv.setTextColor(playing ? 0xFFFFFFFF : 0xE6FFFFFF);
                tv.setTypeface(playing ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                tv.setTextSize(BuildConfig.IS_TV ? 17 : 13);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setPadding(dp(12), dp(11), dp(12), dp(11));
                tv.setBackgroundColor(playing ? 0xCCE8503A : 0x00000000);
                return tv;
            }
        };
        drawerChannelList.setAdapter(drawerChannelAdapter);
        drawerChannelList.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < drawerChannels.size()) {
                IptvStore.ChannelRecord chosen = drawerChannels.get(pos);
                activeGroup = drawerSelectedGroup;
                rebuildActiveChannels(activeGroup);
                int idx = findIndexById(channels, chosen.id);
                if (idx >= 0) currentIndex = idx;
                currentLine = 0;
                closeChannelDrawer();
                if (casting()) {
                    castSwitchToCurrent();
                } else {
                    playCurrent(true);
                }
            }
        });

        columns.addView(drawerGroupList, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.36f));
        View vDiv = new View(this);
        vDiv.setBackgroundColor(0x28FFFFFF);
        columns.addView(vDiv, new LinearLayout.LayoutParams(1, ViewGroup.LayoutParams.MATCH_PARENT));
        columns.addView(drawerChannelList, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.64f));

        panel.addView(columns, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int panelWidth = BuildConfig.IS_TV ? dp(520) : Math.min(dp(380), Math.round(getResources().getDisplayMetrics().widthPixels * 0.84f));
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(panelWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START);
        drawerOverlay.addView(panel, panelLp);
        root.addView(drawerOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void openChannelDrawer() {
        if (destroyed) return;
        drawerGroupKeys.clear();
        drawerGroupLabels.clear();
        drawerGroupKeys.add("__fav__");
        drawerGroupLabels.add("★ 收藏");
        drawerGroupKeys.add("__all__");
        drawerGroupLabels.add("全部 (" + catalog.channels.size() + ")");
        for (String g : catalog.groups) {
            drawerGroupKeys.add(g);
            drawerGroupLabels.add(g);
        }
        drawerGroupAdapter.notifyDataSetChanged();

        String initialGroup = drawerGroupKeys.contains(activeGroup) ? activeGroup : "__all__";
        selectDrawerGroup(initialGroup);

        drawerOpen = true;
        drawerOverlay.setVisibility(View.VISIBLE);
        hud.suspend();

        IptvStore.ChannelRecord cur = currentChannel();
        int idx = cur == null ? -1 : findIndexById(drawerChannels, cur.id);
        if (idx >= 0) {
            final int scrollPos = idx;
            drawerChannelList.post(() -> {
                drawerChannelList.setSelection(scrollPos);
                if (BuildConfig.IS_TV) drawerChannelList.requestFocus();
            });
        } else if (BuildConfig.IS_TV) {
            drawerChannelList.post(() -> drawerChannelList.requestFocus());
        }
    }

    private void selectDrawerGroup(String groupKey) {
        drawerSelectedGroup = groupKey;
        drawerChannels.clear();
        Set<String> favs = store.favoriteSet();
        if ("__fav__".equals(groupKey)) {
            for (IptvStore.ChannelRecord ch : catalog.channels) {
                if (favs.contains(IptvStore.normalizeFavKey(ch.name))) drawerChannels.add(ch);
            }
        } else if ("__all__".equals(groupKey)) {
            drawerChannels.addAll(catalog.channels);
        } else {
            for (IptvStore.ChannelRecord ch : catalog.channels) {
                if (groupKey.equals(ch.group)) drawerChannels.add(ch);
            }
        }
        drawerChannelAdapter.clear();
        for (int i = 0; i < drawerChannels.size(); i++) {
            IptvStore.ChannelRecord ch = drawerChannels.get(i);
            String star = favs.contains(IptvStore.normalizeFavKey(ch.name)) ? "★ " : "";
            String suffix = ch.lines.size() > 1 ? "  [" + ch.lines.size() + "源]" : "";
            drawerChannelAdapter.add(String.format("%02d  %s%s%s", i + 1, star, ch.name, suffix));
        }
        drawerGroupAdapter.notifyDataSetChanged();
        drawerChannelAdapter.notifyDataSetChanged();
    }

    private void closeChannelDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        drawerOverlay.setVisibility(View.GONE);
        updateHudEligibility();
        hud.interact();
    }

    private void playCurrent(boolean showZapperOsd) {
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null || ch.lines.isEmpty()) return;
        if (currentLine < 0 || currentLine >= ch.lines.size()) currentLine = 0;

        cancelPrepareTimeout();
        if (pendingOpen != null) { pendingOpen.cancel(true); pendingOpen = null; }
        closeActiveProxy();
        prepared = false;
        videoWidth = 0;
        videoHeight = 0;

        final int token = ++generation;
        final IptvParser.Line line = ch.lines.get(currentLine);

        titleView.setText(ch.name);
        statusView.setText("正在连接 " + channelSubText(ch) + "…");
        updateHudButtons();
        updateHudEligibility();
        if (showZapperOsd) showOsd(String.format("%03d  %s\n%s", currentIndex + 1, ch.name, channelSubText(ch)));

        try { video.stopPlayback(); } catch (Exception ignored) {}

        pendingOpen = opener.submit(() -> {
            try {
                IptvMediaProxy.Opened opened = IptvMediaProxy.open(line);
                main.post(() -> {
                    if (destroyed || token != generation) {
                        IptvMediaProxy.closeSession(opened.sessionId);
                        return;
                    }
                    currentProxySession = opened.sessionId;
                    if (casting()) return;
                    armPrepareTimeout(token);
                    video.setVideoURI(Uri.parse(opened.playbackUrl));
                });
            } catch (IOException error) {
                main.post(() -> {
                    if (destroyed || token != generation) return;
                    onStreamFailure(error.getMessage() == null ? "直播通道建立失败" : error.getMessage());
                });
            }
        });
    }

    private void armPrepareTimeout(int token) {
        cancelPrepareTimeout();
        prepareTimeoutTask = () -> {
            if (destroyed || token != generation || prepared || casting()) return;
            onStreamFailure("直播连接超时");
        };
        main.postDelayed(prepareTimeoutTask, PREPARE_TIMEOUT_MS);
    }

    private void cancelPrepareTimeout() {
        if (prepareTimeoutTask != null) {
            main.removeCallbacks(prepareTimeoutTask);
            prepareTimeoutTask = null;
        }
    }

    private void onStreamFailure(String reason) {
        cancelPrepareTimeout();
        prepared = false;
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null) return;
        triedLines++;
        if (ch.lines.size() > 1 && triedLines < ch.lines.size()) {
            int failedLine = currentLine + 1;
            currentLine = (currentLine + 1) % ch.lines.size();
            String msg = "线路 " + failedLine + " 不可用，自动切至线路 " + (currentLine + 1) + "/" + ch.lines.size();
            statusView.setText(msg);
            showOsd(ch.name + "\n" + msg);
            playCurrent(false);
            return;
        }
        statusView.setText(reason + " · 点「重连」或切换频道");
        updateHudButtons();
        updateHudEligibility();
        hud.interact();
    }

    private void reloadCurrent() {
        triedLines = 0;
        if (casting()) {
            if (browserSelected && browserService != null && castSnapshot != null) browserService.select(castSnapshot.targetCurrent);
            else if (dlnaService != null && castSnapshot != null) dlnaService.select(castSnapshot.targetCurrent);
            return;
        }
        playCurrent(true);
    }

    private void zap(int delta) {
        if (channels.isEmpty()) return;
        currentIndex = (currentIndex + delta + channels.size()) % channels.size();
        currentLine = 0;
        triedLines = 0;
        if (casting()) {
            castSwitchToCurrent();
        } else {
            playCurrent(true);
        }
    }

    private void switchNextLine() {
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null || ch.lines.size() <= 1) {
            showOsd("当前频道仅 1 条线路");
            return;
        }
        currentLine = (currentLine + 1) % ch.lines.size();
        triedLines = 0;
        if (casting()) {
            castSwitchLine(ch, currentLine);
        } else {
            playCurrent(true);
        }
    }

    private void showLinePicker() {
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null || ch.lines.isEmpty()) return;
        String[] labels = new String[ch.lines.size()];
        for (int i = 0; i < ch.lines.size(); i++) {
            IptvParser.Line l = ch.lines.get(i);
            String extra = l.label.isEmpty() ? "" : (" · " + l.label);
            labels[i] = "线路 " + (i + 1) + extra;
        }
        showDialog(new AlertDialog.Builder(this)
            .setTitle(ch.name + (casting() ? " · 投屏切换线路" : " · 选择线路"))
            .setSingleChoiceItems(labels, currentLine, (dialog, which) -> {
                currentLine = which;
                triedLines = 0;
                dialog.dismiss();
                if (casting()) {
                    castSwitchLine(ch, which);
                } else {
                    playCurrent(true);
                }
            })
            .setNegativeButton("取消", null).create());
    }

    private void toggleCurrentFavorite() {
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null) return;
        try {
            boolean nowFav = store.toggleFavorite(ch.name);
            Toast.makeText(this, nowFav ? "已收藏「" + ch.name + "」" : "已取消收藏「" + ch.name + "」", Toast.LENGTH_SHORT).show();
            updateHudButtons();
        } catch (Exception ignored) {}
    }

    private void cycleAspectRatio() {
        ratioMode = (ratioMode + 1) % RATIO_LABELS.length;
        applyAspectRatio();
        updateHudButtons();
        showGestureBadge("画面比例：" + RATIO_LABELS[ratioMode]);
    }

    private void applyAspectRatio() {
        if (video == null || root == null) return;
        int cw = root.getWidth(), ch = root.getHeight();
        if (cw <= 0 || ch <= 0) return;

        int targetW = ViewGroup.LayoutParams.MATCH_PARENT;
        int targetH = ViewGroup.LayoutParams.MATCH_PARENT;
        float scale = 1f;

        if (ratioMode == RATIO_FILL) {
            if (videoWidth > 0 && videoHeight > 0) {
                scale = PlayerGestures.fillScale(cw, ch, videoWidth, videoHeight);
            }
        } else if (ratioMode == RATIO_16_9) {
            float want = 16f / 9f;
            float container = (float) cw / (float) ch;
            if (container > want) { targetH = ch; targetW = Math.round(ch * want); }
            else { targetW = cw; targetH = Math.round(cw / want); }
        } else if (ratioMode == RATIO_4_3) {
            float want = 4f / 3f;
            float container = (float) cw / (float) ch;
            if (container > want) { targetH = ch; targetW = Math.round(ch * want); }
            else { targetW = cw; targetH = Math.round(cw / want); }
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW;
            lp.height = targetH;
            lp.gravity = Gravity.CENTER;
            video.setLayoutParams(lp);
        }
        video.setScaleX(scale);
        video.setScaleY(scale);
    }

    private void toggleOrientation() {
        if (BuildConfig.IS_TV) return;
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        setRequestedOrientation(land ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    private void updateRotateButtonLabel() {
        if (rotateBtn == null) return;
        boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        rotateBtn.setText(land ? "竖屏" : "横屏");
    }

    private String channelSubText(IptvStore.ChannelRecord ch) {
        String grp = ch.group.isEmpty() ? "直播" : ch.group;
        String base = grp + " · 线路 " + (currentLine + 1) + "/" + Math.max(1, ch.lines.size());
        if (videoWidth > 0 && videoHeight > 0) {
            return base + " · " + videoWidth + "×" + videoHeight;
        }
        return base;
    }

    private void updateHudButtons() {
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch != null) {
            titleView.setText(ch.name);
            lineBtn.setText("线路 " + (currentLine + 1) + "/" + Math.max(1, ch.lines.size()));
            lineBtn.setEnabled(ch.lines.size() > 1);
            boolean fav = store.isFavorite(ch.name);
            favBtn.setText(fav ? "★ 已收藏" : "☆ 收藏");
        }
        ratioBtn.setText(RATIO_LABELS[ratioMode]);
        if (castBtn != null) {
            castBtn.setText(casting() ? "投屏中" : "投屏");
        }
    }

    private void updateHudEligibility() {
        if (hud == null) return;
        // On TV, keep HUD hideable even while connecting so zapping channels stays crisp with top-left OSD only.
        boolean canHide = active && (prepared || BuildConfig.IS_TV) && !drawerOpen && hudDialogs == 0 && !casting();
        hud.playback(canHide);
    }

    private void showOsd(String text) {
        if (osdView == null) return;
        osdView.setText(text);
        osdView.setVisibility(View.VISIBLE);
        if (hideOsdTask != null) main.removeCallbacks(hideOsdTask);
        hideOsdTask = () -> { if (osdView != null) osdView.setVisibility(View.GONE); };
        main.postDelayed(hideOsdTask, 3200);
    }

    private void showGestureBadge(String text) {
        if (gestureBadge == null) return;
        gestureBadge.setText(text);
        gestureBadge.setVisibility(View.VISIBLE);
        if (hideGestureBadgeTask != null) main.removeCallbacks(hideGestureBadgeTask);
        hideGestureBadgeTask = () -> { if (gestureBadge != null) gestureBadge.setVisibility(View.GONE); };
        main.postDelayed(hideGestureBadgeTask, 1200);
    }

    // Touch gestures on phone
    private boolean onVideoTouch(View view, MotionEvent event) {
        if (drawerOpen) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (isTouchOnHud(event)) return false;
            videoTouchActive = true;
            controlsVisibleAtDown = hud != null && hud.isVisible();
            videoTapHideRequested = false;
            gestures.onDown(event.getX(), event.getY());
            float br = getWindow().getAttributes().screenBrightness;
            gestureStartBrightness = br >= 0f ? br : 0.5f;
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) {
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                gestureStartVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) max;
            }
            return true;
        }
        if (!videoTouchActive) return false;
        if (action == MotionEvent.ACTION_MOVE) {
            int mode = gestures.onMove(event.getX(), event.getY(), view.getWidth(), getResources().getDisplayMetrics().density);
            if (mode == PlayerGestures.MODE_BRIGHTNESS) {
                float next = PlayerGestures.levelTarget(gestureStartBrightness, gestures.deltaY(event.getY()), view.getHeight(), 0.02f);
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = next;
                getWindow().setAttributes(lp);
                showGestureBadge("亮度 " + Math.round(next * 100) + "%");
            } else if (mode == PlayerGestures.MODE_VOLUME) {
                float next = PlayerGestures.levelTarget(gestureStartVolume, gestures.deltaY(event.getY()), view.getHeight(), 0f);
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) {
                    int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(next * max), 0);
                }
                showGestureBadge("音量 " + Math.round(next * 100) + "%");
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            videoTouchActive = false;
            int up = gestures.onUp(event.getX(), event.getY(), getResources().getDisplayMetrics().density, event.getEventTime());
            if (up == PlayerGestures.UP_EPISODE_NEXT) {
                zap(1);
            } else if (up == PlayerGestures.UP_EPISODE_PREV) {
                zap(-1);
            } else if (up == PlayerGestures.UP_SINGLE_TAP || up == PlayerGestures.UP_DOUBLE_TAP) {
                if (controlsVisibleAtDown && hud != null && hud.hideNow()) {
                    videoTapHideRequested = true;
                } else if (hud != null) {
                    hud.interact();
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            videoTouchActive = false;
            gestures.onCancel();
            return true;
        }
        return false;
    }

    private boolean isTouchOnHud(MotionEvent e) {
        if (hud == null || !hud.isVisible()) return false;
        float y = e.getRawY();
        int[] loc = new int[2];
        if (topBar.getVisibility() == View.VISIBLE) {
            topBar.getLocationOnScreen(loc);
            if (y >= loc[1] && y <= loc[1] + topBar.getHeight()) return true;
        }
        if (bottomBar.getVisibility() == View.VISIBLE) {
            bottomBar.getLocationOnScreen(loc);
            if (y >= loc[1] && y <= loc[1] + bottomBar.getHeight()) return true;
        }
        return false;
    }

    // TV remote & hardware key handling
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                if (drawerOpen) { closeChannelDrawer(); return true; }
                if (BuildConfig.IS_TV && hud != null && hud.isVisible() && hud.hideNow()) return true;
                finish();
            }
            return true;
        }

        if (drawerOpen) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT && drawerChannelList.hasFocus()) {
                    drawerGroupList.requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT && drawerGroupList.hasFocus()) {
                    drawerChannelList.requestFocus();
                    return true;
                }
            }
            return super.dispatchKeyEvent(event);
        }

        if (BuildConfig.IS_TV && event.getAction() == KeyEvent.ACTION_DOWN) {
            boolean hudVisible = hud != null && hud.isVisible();
            if (code == KeyEvent.KEYCODE_CHANNEL_UP) { zap(-1); return true; }
            if (code == KeyEvent.KEYCODE_CHANNEL_DOWN) { zap(1); return true; }
            if (!hudVisible) {
                if (code == KeyEvent.KEYCODE_DPAD_UP) { zap(-1); return true; }
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) { zap(1); return true; }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    openChannelDrawer();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    switchNextLine();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MENU) {
                    hud.interact();
                    drawerBtn.requestFocus();
                    return true;
                }
            } else if (code == KeyEvent.KEYCODE_MENU) {
                cycleAspectRatio();
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && hud != null && hud.isVisible()) hud.interact();
        return super.dispatchKeyEvent(event);
    }

    // ==================== Phone Live Casting (DLNA + Browser Receiver) ====================

    private void bindCastServices() {
        if (BuildConfig.IS_TV) return;
        try { dlnaBound = bindService(new Intent(this, DlnaCastService.class), dlnaConn, BIND_AUTO_CREATE); } catch (RuntimeException ignored) {}
        try { browserBound = bindService(new Intent(this, BrowserCastService.class), browserConn, BIND_AUTO_CREATE); } catch (RuntimeException ignored) {}
    }

    private boolean casting() {
        return castSnapshot != null && castSnapshot.active && castSeriesId.equals(castSnapshot.seriesId);
    }

    private void onCastSnapshot(boolean fromBrowser, DlnaSession.Snapshot snapshot) {
        if (destroyed || snapshot == null) return;
        boolean relevant = snapshot.active && castSeriesId.equals(snapshot.seriesId);
        if (fromBrowser) {
            if (!relevant && !browserSelected) return;
            if (relevant) browserSelected = true;
            else browserSelected = false;
        } else {
            if (browserSelected && !relevant) return;
        }
        if (relevant) {
            castSnapshot = snapshot;
            if (!castWasActive) {
                castWasActive = true;
                cancelPrepareTimeout();
                closeActiveProxy();
                try { video.stopPlayback(); } catch (Exception ignored) {}
            }
            int shownQueuePos = snapshot.preparing ? snapshot.targetCurrent : snapshot.current;
            if (shownQueuePos >= 0 && shownQueuePos < castQueueChannels.size()) {
                IptvStore.ChannelRecord castCh = castQueueChannels.get(shownQueuePos);
                int idx = findIndexById(channels, castCh.id);
                if (idx >= 0) currentIndex = idx;
                String activeChId = fromBrowser && browserService != null ? browserService.activeIptvChannelId()
                    : dlnaService != null ? dlnaService.activeIptvChannelId() : "";
                int activeLine = fromBrowser && browserService != null ? browserService.activeIptvLineIndex()
                    : dlnaService != null ? dlnaService.activeIptvLineIndex() : -1;
                if (castCh.id.equals(activeChId) && activeLine >= 0 && activeLine < castCh.lines.size()) {
                    currentLine = activeLine;
                }
            }
            if (fromBrowser && showBrowserPairWhenReady && browserService != null && !browserService.landingUrl().isEmpty()) {
                showBrowserPairWhenReady = false;
                showBrowserPairing();
            }
            renderCastStatus(fromBrowser, snapshot);
            if (snapshot.error != null && !snapshot.error.isEmpty() && !snapshot.error.equals(lastCastError)) {
                lastCastError = snapshot.error;
                Toast.makeText(this, "投屏：" + safeText(snapshot.error), Toast.LENGTH_LONG).show();
            } else if ("PLAYING".equals(snapshot.state)) {
                lastCastError = "";
            }
            updateHudButtons();
            updateHudEligibility();
        } else if (castWasActive) {
            castWasActive = false;
            castSnapshot = null;
            showBrowserPairWhenReady = false;
            cancelCastMetaRefresh();
            updateHudButtons();
            playCurrent(false);
        }
    }

    private void renderCastStatus(boolean fromBrowser, DlnaSession.Snapshot snapshot) {
        if (destroyed || snapshot == null) return;
        String modeLabel = fromBrowser ? "浏览器投屏" : "DLNA 投屏";
        String detail = snapshot.preparing ? "正在准备直播流" : snapshot.playing ? "正在直播" : snapshot.state;
        int activeLine = fromBrowser && browserService != null ? browserService.activeIptvLineIndex()
            : dlnaService != null ? dlnaService.activeIptvLineIndex() : -1;
        int activeTotal = fromBrowser && browserService != null ? browserService.activeIptvLineCount()
            : dlnaService != null ? dlnaService.activeIptvLineCount() : 0;
        String res = fromBrowser && browserService != null ? browserService.activeIptvResolution()
            : dlnaService != null ? dlnaService.activeIptvResolution() : "";
        StringBuilder sb = new StringBuilder(modeLabel).append(" · ").append(safeText(snapshot.deviceName)).append(" · ").append(detail);
        if (activeLine >= 0 && activeTotal > 0) {
            sb.append(" · 线路 ").append(activeLine + 1).append('/').append(activeTotal);
        }
        if (res != null && !res.isEmpty()) {
            sb.append(" · ").append(res);
            cancelCastMetaRefresh();
        } else if (snapshot.active && (snapshot.playing || "WAITING_TV".equals(snapshot.state) || "WAITING_RECEIVER_PLAY".equals(snapshot.state))) {
            scheduleCastMetaRefresh();
        }
        if (snapshot.error != null && !snapshot.error.isEmpty()) {
            sb.append(" · ").append(safeText(snapshot.error));
        }
        statusView.setText(sb.toString());
    }

    private void scheduleCastMetaRefresh() {
        if (castMetaRefreshTask != null) return;
        castMetaRefreshTask = () -> {
            castMetaRefreshTask = null;
            if (destroyed || !casting() || castSnapshot == null) return;
            renderCastStatus(browserSelected, castSnapshot);
        };
        main.postDelayed(castMetaRefreshTask, 1500);
    }

    private void cancelCastMetaRefresh() {
        if (castMetaRefreshTask != null) {
            main.removeCallbacks(castMetaRefreshTask);
            castMetaRefreshTask = null;
        }
    }

    private void castSwitchLine(IptvStore.ChannelRecord ch, int lineIndex) {
        int pos = findIndexById(castQueueChannels, ch.id);
        if (pos < 0) {
            Toast.makeText(this, "该频道不在当前投屏分组中，请停止投屏后重新投屏", Toast.LENGTH_SHORT).show();
            return;
        }
        cancelCastMetaRefresh();
        if (browserSelected && browserService != null) browserService.selectIptvLine(pos, lineIndex);
        else if (dlnaService != null) dlnaService.selectIptvLine(pos, lineIndex);
        updateHudButtons();
        showOsd(ch.name + "\n投屏切至线路 " + (lineIndex + 1) + "/" + Math.max(1, ch.lines.size()));
    }

    private void stopLocalPlaybackForCast() {
        ++generation;
        cancelPrepareTimeout();
        if (pendingOpen != null) { pendingOpen.cancel(true); pendingOpen = null; }
        closeActiveProxy();
        prepared = false;
        try { video.stopPlayback(); } catch (Exception ignored) {}
    }

    private void castSwitchToCurrent() {
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null) return;
        int pos = findIndexById(castQueueChannels, ch.id);
        if (pos < 0) {
            Toast.makeText(this, "该频道不在当前投屏分组中，请停止投屏后重新投屏", Toast.LENGTH_SHORT).show();
            return;
        }
        cancelCastMetaRefresh();
        if (browserSelected && browserService != null) browserService.select(pos);
        else if (dlnaService != null) dlnaService.select(pos);
        showOsd("投屏切台：" + ch.name);
    }

    private void showCastChoices() {
        if (BuildConfig.IS_TV || destroyed) return;
        boolean hasBrowser = browserService != null && browserService.snapshot().active;
        boolean hasDlna = dlnaService != null && dlnaService.snapshot().active;
        if ((hasBrowser || hasDlna) && !casting()) {
            showDialog(new AlertDialog.Builder(this)
                .setTitle("其他内容正在投屏")
                .setMessage("先停止原投屏，再投屏当前直播频道。")
                .setPositiveButton("停止原投屏", (d, w) -> {
                    if (hasBrowser) browserService.stopCast();
                    if (hasDlna) dlnaService.stopCast();
                })
                .setNegativeButton("保留", null).create());
            return;
        }
        if (hasBrowser) { showBrowserCastMenu(); return; }
        if (hasDlna) { showDlnaCastMenu(); return; }
        showDialog(new AlertDialog.Builder(this)
            .setTitle("直播投屏方式")
            .setItems(new String[]{"电视／车机 · DLNA 实时直投", "Mac／iPhone／iPad／浏览器 · 网页接收"}, (d, which) -> {
                if (which == 0) searchCastDevices();
                else startBrowserCast();
            })
            .setNegativeButton("取消", null).create());
    }

    private void showDlnaCastMenu() {
        showDialog(new AlertDialog.Builder(this)
            .setTitle("投屏到 " + safeText(castSnapshot == null ? "电视" : castSnapshot.deviceName))
            .setItems(new String[]{"选择其他电视", "重试当前频道", "停止投屏，返回手机", "查看投屏诊断"}, (d, w) -> {
                if (w == 0) searchCastDevices();
                else if (w == 1 && dlnaService != null && castSnapshot != null) dlnaService.select(castSnapshot.targetCurrent);
                else if (w == 2 && dlnaService != null) dlnaService.stopCast();
                else if (w == 3) showCastDiagnostics();
            })
            .setNeutralButton(CastBackgroundGuard.buttonLabel(this), (d, w) -> openBatterySettings())
            .setNegativeButton("关闭", null).create());
    }

    private void showBrowserCastMenu() {
        showDialog(new AlertDialog.Builder(this)
            .setTitle("浏览器直播投屏")
            .setItems(new String[]{"查看接收地址／配对码", "重试当前频道", "停止投屏，返回手机", "查看投屏诊断"}, (d, w) -> {
                if (browserService == null) return;
                if (w == 0) showBrowserPairing();
                else if (w == 1 && castSnapshot != null) browserService.select(castSnapshot.targetCurrent);
                else if (w == 2) browserService.stopCast();
                else if (w == 3) showCastDiagnostics();
            })
            .setNeutralButton(CastBackgroundGuard.buttonLabel(this), (d, w) -> openBatterySettings())
            .setNegativeButton("关闭", null).create());
    }

    private void showBrowserPairing() {
        if (destroyed || browserService == null) return;
        String url = browserService.landingUrl(), code = browserService.pairCode();
        if (url.isEmpty()) { Toast.makeText(this, "接收页面正在启动", Toast.LENGTH_SHORT).show(); return; }
        String msg = "同一 Wi-Fi 下，在 Mac／iPhone／iPad 的 Safari 或 Chrome／Edge 浏览器打开：\n\n" + url
            + "\n\n配对码：" + code
            + "\n\n连接后点击「开始播放」即可实时收看直播，手机与网页均可随时换台。";
        showDialog(new AlertDialog.Builder(this)
            .setTitle("浏览器直播接收")
            .setMessage(msg)
            .setPositiveButton("复制连接信息", (d, w) -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("红果直播投屏", url + "\n配对码：" + code));
                    Toast.makeText(this, "连接信息已复制", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("关闭", null).create());
    }

    private void showCastDiagnostics() {
        String transport = browserSelected && browserService != null ? browserService.diagnostics()
            : dlnaService != null ? dlnaService.diagnostics() : "服务尚未连接";
        String detail = "IPTV 直播投屏诊断\n版本：" + BuildConfig.VERSION_NAME
            + "\n状态：" + (castSnapshot == null ? "IDLE" : castSnapshot.state)
            + "\n" + safeText(transport);
        showDialog(new AlertDialog.Builder(this)
            .setTitle("投屏诊断")
            .setMessage(detail)
            .setPositiveButton("复制", (d, w) -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("直播投屏诊断", detail));
                    Toast.makeText(this, "诊断已复制", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("关闭", null).create());
    }

    private void openBatterySettings() {
        if (!CastBackgroundGuard.openBatterySettings(this)) {
            Toast.makeText(this, "请在系统设置中将红果电池策略设为「无限制」", Toast.LENGTH_LONG).show();
        }
    }

    private void searchCastDevices() {
        cancelCastDiscovery();
        final AtomicBoolean cancelled = new AtomicBoolean();
        castDiscoveryCancelled = cancelled;
        final ArrayList<DlnaDevice> devices = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        final TextView hint = new TextView(this);
        hint.setTextSize(14);
        hint.setPadding(dp(20), dp(12), dp(20), dp(12));
        hint.setText("正在搜索同一 Wi-Fi 下的 DLNA 电视…");
        AlertDialog picker = new AlertDialog.Builder(this)
            .setTitle("选择电视 · DLNA 直播投屏")
            .setView(hint)
            .setAdapter(adapter, (d, which) -> { if (which >= 0 && which < devices.size()) connectDlnaCast(devices.get(which)); })
            .setNegativeButton("取消", null).create();
        ++hudDialogs;
        picker.setOnDismissListener(d -> {
            cancelled.set(true);
            if (castDiscovery != null) castDiscovery.cancel(true);
            hudDialogs = Math.max(0, hudDialogs - 1);
            updateHudEligibility();
        });
        picker.show();

        castDiscovery = castDiscoveryWorker.submit(() -> {
            WifiManager.MulticastLock lock = null;
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm == null) throw new IllegalStateException("请连接 Wi-Fi");
                lock = wm.createMulticastLock("hongguo-iptv-dlna");
                lock.setReferenceCounted(false);
                lock.acquire();
                DlnaDiscovery.discover(wifiIpv4Address(), 6000, device -> main.post(() -> {
                    if (destroyed || cancelled.get() || !picker.isShowing()) return;
                    devices.add(device);
                    adapter.add(device.name + " · " + device.host);
                    adapter.notifyDataSetChanged();
                }), cancelled::get);
                main.post(() -> {
                    if (!destroyed && !cancelled.get() && picker.isShowing()) {
                        hint.setText(devices.isEmpty()
                            ? "未发现 DLNA 电视，请检查同一 Wi-Fi 与电视投屏接收入口。"
                            : "请选择电视开始直播投屏（手机与通知栏均可换台）。");
                    }
                });
            } catch (Exception error) {
                main.post(() -> {
                    if (!destroyed && !cancelled.get() && picker.isShowing()) {
                        hint.setText("搜索未完成，请确认已连接同一 Wi-Fi。");
                    }
                });
            } finally {
                if (lock != null && lock.isHeld()) lock.release();
            }
        });
    }

    private int prepareCastQueue(JSONObject outSeries, JSONArray outEpisodes) throws Exception {
        castQueueChannels.clear();
        int total = channels.size();
        int start = 0, end = total;
        if (total > 1000) {
            start = Math.max(0, Math.min(total - 1000, currentIndex - 500));
            end = start + 1000;
        }
        int selectedPos = 0;
        for (int i = start; i < end; i++) {
            IptvStore.ChannelRecord ch = channels.get(i);
            int idx = castQueueChannels.size();
            if (i == currentIndex) selectedPos = idx;
            castQueueChannels.add(ch);
            outEpisodes.put(new JSONObject()
                .put("vid", ch.id)
                .put("index", idx + 1)
                .put("webAvailable", true)
                .put("availability", "available"));
        }
        outSeries.put("seriesId", castSeriesId)
            .put("title", sourceName)
            .put("coverUrl", "")
            .put("description", "")
            .put("episodeCount", castQueueChannels.size())
            .put("episodeLabel", "直播")
            .put("seasonIndex", Math.max(0, currentLine));
        return selectedPos;
    }

    private void connectDlnaCast(DlnaDevice device) {
        if (destroyed || dlnaService == null) return;
        if (browserService != null && browserService.snapshot().active) {
            Toast.makeText(this, "请先停止浏览器投屏再切换", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            requestNotificationPermissionIfNeeded();
            JSONObject seriesObj = new JSONObject();
            JSONArray episodesArr = new JSONArray();
            int pos = prepareCastQueue(seriesObj, episodesArr);
            // Release phone local stream first so single-connection HD IPTV servers don't reject the TV cast.
            stopLocalPlaybackForCast();
            dlnaService.connect(device, seriesObj, episodesArr, pos, "auto", false, false, 0, 1);
        } catch (Exception error) {
            Toast.makeText(this, "DLNA 直播投屏启动失败，请重试", Toast.LENGTH_LONG).show();
            if (!casting()) playCurrent(false);
        }
    }

    private void startBrowserCast() {
        if (destroyed || browserService == null) {
            Toast.makeText(this, "浏览器投屏服务准备中，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        if (dlnaService != null && dlnaService.snapshot().active) {
            Toast.makeText(this, "请先停止 DLNA 投屏再切换", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            String bind = wifiIpv4Address();
            requestNotificationPermissionIfNeeded();
            JSONObject seriesObj = new JSONObject();
            JSONArray episodesArr = new JSONArray();
            int pos = prepareCastQueue(seriesObj, episodesArr);
            showBrowserPairWhenReady = true;
            stopLocalPlaybackForCast();
            browserService.connect(bind, seriesObj, episodesArr, pos, "auto", false, false, 0);
        } catch (Exception error) {
            showBrowserPairWhenReady = false;
            Toast.makeText(this, "请连接同一 Wi-Fi 后重试浏览器投屏", Toast.LENGTH_LONG).show();
            if (!casting()) playCurrent(false);
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 920);
        }
    }

    private String wifiIpv4Address() throws IOException {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (cm != null) {
            for (Network net : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                LinkProperties props = cm.getLinkProperties(net);
                if (props == null) continue;
                for (LinkAddress addr : props.getLinkAddresses()) {
                    InetAddress ip = addr.getAddress();
                    if (ip instanceof Inet4Address && DlnaNetwork.isPrivateIpv4(ip.getHostAddress())) {
                        return ip.getHostAddress();
                    }
                }
            }
        }
        throw new IOException("请连接同一局域网 Wi-Fi 后重试投屏");
    }

    private void cancelCastDiscovery() {
        if (castDiscoveryCancelled != null) castDiscoveryCancelled.set(true);
        if (castDiscovery != null) { castDiscovery.cancel(true); castDiscovery = null; }
    }

    private void detachCastServices() {
        cancelCastDiscovery();
        castDiscoveryWorker.shutdownNow();
        if (dlnaService != null) dlnaService.removeListener(dlnaListener);
        if (dlnaBound) { unbindService(dlnaConn); dlnaBound = false; }
        dlnaService = null;
        if (browserService != null) browserService.removeListener(browserListener);
        if (browserBound) { unbindService(browserConn); browserBound = false; }
        browserService = null;
    }

    // ==================== Helpers & Lifecycle ====================

    private void showDialog(AlertDialog dialog) {
        if (destroyed || dialog == null) return;
        ++hudDialogs;
        if (hud != null) hud.interact();
        dialog.setOnDismissListener(d -> {
            hudDialogs = Math.max(0, hudDialogs - 1);
            updateHudEligibility();
        });
        dialog.show();
    }

    private Button makePillButton(String text, boolean accent, View.OnClickListener listener) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(0xFFFFFFFF);
        btn.setTextSize(BuildConfig.IS_TV ? 16 : 12);
        btn.setSingleLine(true);
        btn.setMinHeight(0);
        btn.setMinimumHeight(dp(BuildConfig.IS_TV ? 44 : 34));
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setPadding(dp(BuildConfig.IS_TV ? 16 : 11), dp(6), dp(BuildConfig.IS_TV ? 16 : 11), dp(6));
        GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(accent ? 0xE6E8503A : 0xB322252A);
        normalBg.setStroke(dp(1), accent ? 0xFFFF7A66 : 0x38FFFFFF);
        normalBg.setCornerRadius(dp(999));
        GradientDrawable focusedBg = new GradientDrawable();
        focusedBg.setColor(accent ? 0xFFF25C46 : 0xE6343840);
        focusedBg.setStroke(dp(3), 0xFFFFFFFF);
        focusedBg.setCornerRadius(dp(999));
        android.graphics.drawable.StateListDrawable stateBg = new android.graphics.drawable.StateListDrawable();
        stateBg.addState(new int[]{android.R.attr.state_focused}, focusedBg);
        stateBg.addState(new int[]{}, normalBg);
        btn.setBackground(stateBg);
        btn.setOnClickListener(v -> {
            if (hud != null) hud.interact();
            listener.onClick(v);
        });
        return btn;
    }

    private LinearLayout.LayoutParams marginStartLp(int marginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginStart(marginPx);
        return lp;
    }

    private void applySafeInsets() {
        if (topBar != null) {
            topBar.setPadding(dp(12) + safeLeft, dp(10) + safeTop, dp(12) + safeRight, dp(14));
        }
        if (bottomBar != null) {
            bottomBar.setPadding(dp(12) + safeLeft, dp(16), dp(12) + safeRight, dp(12) + safeBottom);
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static String safeText(String v) {
        if (v == null) return "";
        String c = v.replaceAll("https?://[^\\s\"'<>]+", "[地址]").replaceAll("[\\p{Cc}]", " ").trim();
        return c.length() > 160 ? c.substring(0, 160) + "…" : c;
    }

    private void closeActiveProxy() {
        String id = currentProxySession;
        currentProxySession = null;
        if (id != null) IptvMediaProxy.closeSession(id);
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateRotateButtonLabel();
        if (root != null) root.post(this::applyAspectRatio);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        IptvStore.ChannelRecord ch = currentChannel();
        out.putString("sourceId", sourceId);
        if (ch != null) out.putString("channelId", ch.id);
        out.putString("group", activeGroup);
        out.putInt("lineIndex", currentLine);
        out.putInt("ratioMode", ratioMode);
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        if (!casting() && prepared && video != null && !video.isPlaying()) video.start();
        updateHudEligibility();
    }

    @Override protected void onPause() {
        active = false;
        cancelPrepareTimeout();
        if (hud != null) hud.suspend();
        if (!casting() && video != null && prepared) {
            try { video.pause(); } catch (Exception ignored) {}
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        ++generation;
        cancelPrepareTimeout();
        if (pendingOpen != null) pendingOpen.cancel(true);
        if (hud != null) hud.destroy();
        main.removeCallbacksAndMessages(null);
        detachCastServices();
        try { if (video != null) video.stopPlayback(); } catch (Exception ignored) {}
        closeActiveProxy();
        IptvMediaProxy.shutdownIfIdle();
        opener.shutdownNow();
        if (registeredInstance) {
            registeredInstance = false;
            LIVE_INSTANCES.decrementAndGet();
            PlayerActivity.exitLivePlayer();
        }
        super.onDestroy();
    }
}
