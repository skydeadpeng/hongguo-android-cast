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
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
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
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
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
    private static final String PREFS_FILE = "iptv_player_prefs";
    private static final long PREPARE_TIMEOUT_MS = 10_000L;
    private static final long FIRST_FRAME_TIMEOUT_MS = 8_000L;
    private static final long BUFFER_STALL_TIMEOUT_MS = 14_000L;
    private static final long SINGLE_LINE_RETRY_DELAY_MS = 1_500L;
    private static final int MAX_SINGLE_LINE_RETRIES = 1;
    private static final long DIGIT_ZAP_DELAY_MS = 1_600L;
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
    private final ExecutorService epgWorker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "iptv-epg");
        t.setDaemon(true);
        return t;
    });

    private boolean registeredInstance;
    private volatile boolean destroyed;
    private boolean active;
    private boolean enteringPip;
    private boolean pausedByStopInPip;

    private IptvStore store;
    private String sourceId = "";
    private String sourceName = "电视直播";
    private IptvStore.Catalog catalog;
    private String activeGroup = "__all__";
    private final List<IptvStore.ChannelRecord> channels = new ArrayList<>();
    private int currentIndex;
    private int currentLine;
    private int triedLines;
    private int singleLineRetries;
    private int generation;
    private volatile String currentProxySession;
    private Future<?> pendingOpen;
    private Runnable prepareTimeoutTask;
    private Runnable firstFrameTimeoutTask;
    private Runnable bufferStallTask;
    private Runnable singleLineRetryTask;
    private boolean prepared;
    private boolean firstFrameRendered;
    private int videoWidth, videoHeight;
    private float videoPixelRatio = 1f;
    private int ratioMode = RATIO_FIT;
    private final StringBuilder digitBuffer = new StringBuilder();
    private Runnable digitCommitTask;

    // Views
    private FrameLayout root;
    private IptvPlayerSurface playerSurface;
    private LinearLayout topBar, bottomBar, catchupSeekRow;
    private TextView titleView, liveBadge, statusView, osdView, digitOsdView, gestureBadge, catchupPosView, catchupDurView;
    private SeekBar catchupSeekBar;
    private Button backBtn, backToLiveBtn, lineBtn, audioTrackBtn, ratioBtn, pipBtn, rotateBtn, castBtn, catchupToggleBtn;
    private Button prevBtn, reloadBtn, nextBtn, drawerBtn, epgBtn, favBtn, loudnessBtn, sleepBtn, lockBtn, deleteLineBtn, deleteBtn, unlockBtn;
    private boolean loudnessBoost;
    private volatile IptvEpgEngine.EpgSnapshot currentEpg;
    private Future<?> pendingEpg, drawerEpgTask;
    private boolean playingCatchup, catchupSeeking;
    private String catchupTitle = "";
    private String catchupTimeRange = "";
    private IptvParser.Line catchupLine;
    private Runnable catchupTickTask;
    private PlayerHud hud;
    private int hudDialogs;
    private Runnable hideOsdTask, hideGestureBadgeTask, hideUnlockTask, sleepTickTask, bufferSpeedTask;
    private final NetworkSpeedMeter speedMeter = new NetworkSpeedMeter();
    private final PlayerSleepTimer sleepTimer = new PlayerSleepTimer();
    private boolean screenLocked;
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
        PlayerFullscreen.prepareWindow(this);

        store = IptvStore.shared(this);
        int savedRatio = getSharedPreferences(PREFS_FILE, MODE_PRIVATE).getInt("ratioMode", RATIO_FIT);
        ratioMode = (savedRatio >= 0 && savedRatio < RATIO_LABELS.length) ? savedRatio : RATIO_FIT;
        sourceId = getIntent().getStringExtra("sourceId");
        String channelId = getIntent().getStringExtra("channelId");
        String requestedGroup = getIntent().getStringExtra("group");
        int requestedLine = getIntent().getIntExtra("lineIndex", -1);

        if (savedInstanceState != null) {
            sourceId = savedInstanceState.getString("sourceId", sourceId);
            channelId = savedInstanceState.getString("channelId", channelId);
            requestedGroup = savedInstanceState.getString("group", requestedGroup);
            requestedLine = savedInstanceState.getInt("lineIndex", requestedLine);
            ratioMode = savedInstanceState.getInt("ratioMode", ratioMode);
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
        int preferredLine = requestedLine >= 0 ? requestedLine : store.preferredLineIndex(sourceId, startCh);
        currentLine = startCh.lines.isEmpty() ? 0 : (preferredLine % startCh.lines.size());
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
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) {
                applyAspectRatio();
                updateRotateButtonLabel();
            }
        });
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.displayCutout() | WindowInsets.Type.systemBars());
                safeLeft = bars.left; safeTop = bars.top; safeRight = bars.right; safeBottom = bars.bottom;
                applySafeInsets();
                return WindowInsets.CONSUMED;
            });
        } else if (Build.VERSION.SDK_INT >= 28) {
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.view.DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout == null && view != null) {
                    WindowInsets rootInsets = view.getRootWindowInsets();
                    if (rootInsets != null && rootInsets != insets) cutout = rootInsets.getDisplayCutout();
                }
                safeLeft = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetLeft());
                safeTop = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetTop());
                safeRight = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetRight());
                safeBottom = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetBottom());
                applySafeInsets();
                return insets;
            });
        }
        if (Build.VERSION.SDK_INT >= 20) root.requestApplyInsets();

        playerSurface = TvBoxHook.createIptvSurface(this);
        if (playerSurface == null) {
            playerSurface = new VideoViewSurface(this);
        }
        loudnessBoost = store.loudnessBoost();
        playerSurface.setLoudnessBoost(loudnessBoost);
        View videoView = playerSurface.view();
        videoView.setFocusable(false);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        root.addView(videoView, vlp);

        // Video event callbacks
        playerSurface.setCallbacks(new IptvPlayerSurface.Callbacks() {
            @Override public void onPrepared(int w, int h, float sar) {
                if (destroyed) return;
                stopBufferSpeedTick();
                cancelPrepareTimeout();
                cancelBufferStallTimeout();
                prepared = true;
                triedLines = 0;
                singleLineRetries = 0;
                if (w > 0 && h > 0) {
                    videoWidth = w;
                    videoHeight = h;
                    videoPixelRatio = sar > 0f ? sar : 1f;
                }
                applyAspectRatio();
                if (!casting()) {
                    playerSurface.start();
                    if (!firstFrameRendered) armFirstFrameTimeout(generation);
                    IptvStore.ChannelRecord ch = currentChannel();
                    if (ch != null) {
                        store.recordWatch(sourceId, ch, currentLine);
                        statusView.setText(channelSubText(ch));
                    }
                }
                updateHudButtons();
                updateHudEligibility();
            }

            @Override public void onVideoSize(int w, int h, float sar) {
                if (destroyed || w <= 0 || h <= 0) return;
                videoWidth = w;
                videoHeight = h;
                videoPixelRatio = sar > 0f ? sar : 1f;
                applyAspectRatio();
                if (!casting()) {
                    IptvStore.ChannelRecord ch = currentChannel();
                    if (ch != null) statusView.setText(channelSubText(ch));
                }
            }

            @Override public void onBuffering(boolean buffering) {
                if (destroyed || casting()) return;
                if (buffering) {
                    statusView.setText("正在缓冲直播流…");
                    speedMeter.reset();
                    startBufferSpeedTick();
                    if (prepared) armBufferStallTimeout(generation);
                } else {
                    stopBufferSpeedTick();
                    cancelBufferStallTimeout();
                    IptvStore.ChannelRecord ch = currentChannel();
                    if (ch != null) statusView.setText(channelSubText(ch));
                }
                updateHudEligibility();
            }

            @Override public void onFirstFrame() {
                if (destroyed || casting()) return;
                stopBufferSpeedTick();
                firstFrameRendered = true;
                cancelFirstFrameTimeout();
                cancelBufferStallTimeout();
                singleLineRetries = 0;
                IptvStore.ChannelRecord ch = currentChannel();
                if (ch != null) statusView.setText(channelSubText(ch));
                updateHudButtons();
                updateHudEligibility();
            }

            @Override public void onError(String reason) {
                if (destroyed || casting()) return;
                onStreamFailure(reason == null || reason.isEmpty() ? "直播流解码或连接失败" : reason);
            }

            @Override public void onEnded() {
                if (destroyed || casting()) return;
                if (playingCatchup) {
                    Toast.makeText(IptvPlayerActivity.this, "回看节目播放结束，返回直播", Toast.LENGTH_SHORT).show();
                    returnToLive();
                    return;
                }
                // Live stream ended unexpectedly — reconnect or fail over.
                onStreamFailure("直播流已中断");
            }
        });

        // Top HUD bar
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xD8000000, 0x00000000}));

        backBtn = makePillButton("返回", false, v -> finish());
        backBtn.setId(View.generateViewId());
        backBtn.setNextFocusLeftId(backBtn.getId());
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

        backToLiveBtn = makePillButton("返回直播", true, v -> returnToLive());
        backToLiveBtn.setVisibility(View.GONE);
        topBar.addView(backToLiveBtn, marginStartLp(dp(6)));

        lineBtn = makePillButton("线路 1/1", false, v -> showLinePicker());
        topBar.addView(lineBtn, marginStartLp(dp(6)));

        audioTrackBtn = makePillButton("音轨", false, v -> showAudioTrackPicker());
        audioTrackBtn.setVisibility(View.GONE);
        topBar.addView(audioTrackBtn, marginStartLp(dp(6)));

        ratioBtn = makePillButton(RATIO_LABELS[ratioMode], false, v -> cycleAspectRatio());
        topBar.addView(ratioBtn, marginStartLp(dp(6)));

        if (!BuildConfig.IS_TV && PlayerPipHelper.isSupported(this)) {
            pipBtn = makePillButton("小窗", false, v -> enterPipMode());
            topBar.addView(pipBtn, marginStartLp(dp(6)));
        }

        rotateBtn = makePillButton("竖屏", false, v -> toggleOrientation());
        if (BuildConfig.IS_TV) {
            rotateBtn.setId(View.generateViewId());
            rotateBtn.setNextFocusRightId(rotateBtn.getId());
        }
        topBar.addView(rotateBtn, marginStartLp(dp(6)));

        if (!BuildConfig.IS_TV) {
            castBtn = makePillButton("投屏", true, v -> showCastChoices());
            topBar.addView(castBtn, marginStartLp(dp(6)));
        }

        root.addView(topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom HUD bar (stacked: optional catch-up seek bar + action pills)
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xD8000000, 0x00000000}));

        catchupSeekRow = new LinearLayout(this);
        catchupSeekRow.setOrientation(LinearLayout.HORIZONTAL);
        catchupSeekRow.setGravity(Gravity.CENTER_VERTICAL);
        catchupSeekRow.setPadding(dp(12), dp(2), dp(12), dp(6));
        catchupSeekRow.setVisibility(View.GONE);

        catchupToggleBtn = makePillButton("暂停", true, v -> toggleCatchupPlayPause());
        catchupPosView = new TextView(this);
        catchupPosView.setText("00:00");
        catchupPosView.setTextColor(0xE6FFFFFF);
        catchupPosView.setTextSize(BuildConfig.IS_TV ? 14 : 11.5f);
        catchupPosView.setPadding(dp(8), 0, dp(6), 0);

        catchupSeekBar = new SeekBar(this);
        catchupSeekBar.setMax(1000);
        catchupSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser || !playingCatchup || playerSurface == null) return;
                long dur = playerSurface.durationMs();
                if (dur > 0L) {
                    long target = (dur * progress) / 1000L;
                    if (catchupPosView != null) catchupPosView.setText(formatDurationMs(target));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                catchupSeeking = true;
                if (hud != null) hud.interact();
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                catchupSeeking = false;
                if (playingCatchup && playerSurface != null) {
                    long dur = playerSurface.durationMs();
                    if (dur > 0L) {
                        long target = (dur * bar.getProgress()) / 1000L;
                        playerSurface.seekTo(target);
                        showGestureBadge("回看跳转 " + formatDurationMs(target) + " / " + formatDurationMs(dur));
                    }
                }
                if (hud != null) hud.interact();
            }
        });

        catchupDurView = new TextView(this);
        catchupDurView.setText("00:00");
        catchupDurView.setTextColor(0xB3FFFFFF);
        catchupDurView.setTextSize(BuildConfig.IS_TV ? 14 : 11.5f);
        catchupDurView.setPadding(dp(6), 0, dp(4), 0);

        catchupSeekRow.addView(catchupToggleBtn);
        catchupSeekRow.addView(catchupPosView);
        catchupSeekRow.addView(catchupSeekBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        catchupSeekRow.addView(catchupDurView);
        bottomBar.addView(catchupSeekRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView bottomScroll = new HorizontalScrollView(this);
        bottomScroll.setHorizontalScrollBarEnabled(false);
        bottomScroll.setFillViewport(true);
        bottomScroll.setFocusable(false);
        bottomScroll.setFocusableInTouchMode(false);
        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER);

        int btnGap = dp(BuildConfig.IS_TV ? 8 : 6);
        prevBtn = makePillButton("上一台", false, v -> zap(-1));
        prevBtn.setId(View.generateViewId());
        prevBtn.setNextFocusLeftId(prevBtn.getId());
        reloadBtn = makePillButton("重连", false, v -> reloadCurrent());
        nextBtn = makePillButton("下一台", false, v -> zap(1));
        drawerBtn = makePillButton("频道列表", true, v -> openChannelDrawer());
        epgBtn = makePillButton("节目单", false, v -> showEpgScheduleDialog());
        favBtn = makePillButton("收藏", false, v -> toggleCurrentFavorite());
        loudnessBtn = makePillButton(loudnessBoost ? "音量增强·开" : "音量增强", false, v -> toggleLoudnessBoost());
        sleepBtn = makePillButton("定时", false, v -> showSleepTimerPicker());
        if (!BuildConfig.IS_TV) lockBtn = makePillButton("锁屏", false, v -> setScreenLocked(true));
        deleteLineBtn = makePillButton("删此线", false, v -> confirmDeleteLine(currentChannel(), currentLine));
        deleteBtn = makePillButton("删此台", false, v -> confirmDeleteChannel(currentChannel()));
        deleteBtn.setId(View.generateViewId());
        deleteBtn.setNextFocusRightId(deleteBtn.getId());

        bottomRow.addView(prevBtn);
        bottomRow.addView(reloadBtn, marginStartLp(btnGap));
        bottomRow.addView(nextBtn, marginStartLp(btnGap));
        bottomRow.addView(drawerBtn, marginStartLp(btnGap));
        bottomRow.addView(epgBtn, marginStartLp(btnGap));
        bottomRow.addView(favBtn, marginStartLp(btnGap));
        bottomRow.addView(loudnessBtn, marginStartLp(btnGap));
        bottomRow.addView(sleepBtn, marginStartLp(btnGap));
        if (lockBtn != null) bottomRow.addView(lockBtn, marginStartLp(btnGap));
        bottomRow.addView(deleteLineBtn, marginStartLp(btnGap));
        bottomRow.addView(deleteBtn, marginStartLp(btnGap));
        bottomScroll.addView(bottomRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bottomBar.addView(bottomScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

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

        // Top-right numeric channel zapper OSD (TV remote 0-9 direct tuning)
        digitOsdView = new TextView(this);
        digitOsdView.setTextColor(0xFFFFFFFF);
        digitOsdView.setTextSize(BuildConfig.IS_TV ? 28 : 20);
        digitOsdView.setTypeface(Typeface.DEFAULT_BOLD);
        digitOsdView.setPadding(dp(18), dp(10), dp(18), dp(10));
        GradientDrawable digitBg = new GradientDrawable();
        digitBg.setColor(0xDD15171A);
        digitBg.setStroke(dp(1), 0x66E8503A);
        digitBg.setCornerRadius(dp(12));
        digitOsdView.setBackground(digitBg);
        digitOsdView.setVisibility(View.GONE);
        FrameLayout.LayoutParams digitLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        digitLp.setMargins(dp(18), dp(64), dp(18), 0);
        root.addView(digitOsdView, digitLp);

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

        if (!BuildConfig.IS_TV) {
            unlockBtn = makePillButton("已锁屏 · 点击解锁", true, v -> setScreenLocked(false));
            unlockBtn.setVisibility(View.GONE);
            FrameLayout.LayoutParams uLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.CENTER_VERTICAL);
            uLp.setMargins(dp(18), 0, 0, 0);
            root.addView(unlockBtn, uLp);
        }

        // Slide-over Channel Drawer (hidden by default)
        buildChannelDrawer();

        // Touch handling on phone or touchscreen devices installing TV builds
        root.setOnTouchListener(this::onVideoTouch);

        hud = new PlayerHud(new PlayerHud.Scheduler() {
            @Override public void cancel(Runnable action) { main.removeCallbacks(action); }
            @Override public void later(Runnable action, long delay) { main.postDelayed(action, delay); }
        }, visible -> {
            boolean show = visible && !drawerOpen;
            boolean wasVisible = topBar.getVisibility() == View.VISIBLE;
            int vis = show ? View.VISIBLE : View.GONE;
            topBar.setVisibility(vis);
            bottomBar.setVisibility(vis);
            if (show && BuildConfig.IS_TV && drawerBtn != null && shouldRestoreTvHudFocus(wasVisible, hasHudFocus())) {
                if (!wasVisible) {
                    drawerBtn.requestFocus();
                }
                drawerBtn.post(() -> {
                    if (!destroyed && !drawerOpen && topBar.getVisibility() == View.VISIBLE && !hasHudFocus()) {
                        drawerBtn.requestFocus();
                    }
                });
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
        drawerOverlay.setFocusable(false);
        drawerOverlay.setOnClickListener(v -> closeChannelDrawer());

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xEB15171A);
        panel.setClickable(true);
        panel.setFocusable(false);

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
                tv.setTextSize(BuildConfig.IS_TV ? 16 : 13);
                tv.setMaxLines(2);
                tv.setSingleLine(false);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setPadding(dp(12), dp(9), dp(12), dp(9));
                tv.setBackgroundColor(playing ? 0xCCE8503A : 0x00000000);
                String baseLine = position < getCount() ? getItem(position) : "";
                if (row != null && store.epgEnabled()) {
                    IptvEpgEngine.EpgSnapshot snap = IptvEpgEngine.shared().peekCached(
                        row.name, row.tvgId, store.subscriptionEpgUrl(sourceId), store.customEpgUrl(), true, System.currentTimeMillis());
                    if (snap != null && snap.current != null && !snap.current.title.isEmpty()) {
                        int pct = snap.progressPercent(System.currentTimeMillis());
                        String sub = "正在播：" + snap.current.title + (pct > 0 && pct < 100 ? " (" + pct + "%)" : "");
                        SpannableString sp = new SpannableString(baseLine + "\n" + sub);
                        int start = baseLine.length() + 1;
                        sp.setSpan(new RelativeSizeSpan(0.82f), start, sp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        sp.setSpan(new ForegroundColorSpan(playing ? 0xE6FFE4DE : 0xA8FFFFFF), start, sp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        tv.setText(sp);
                    }
                }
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
                currentLine = store.preferredLineIndex(sourceId, chosen);
                triedLines = 0;
                singleLineRetries = 0;
                closeChannelDrawer();
                if (casting()) {
                    castSwitchToCurrent();
                } else {
                    playCurrent(true);
                }
            }
        });
        drawerChannelList.setOnItemLongClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < drawerChannels.size()) {
                confirmDeleteChannel(drawerChannels.get(pos));
                return true;
            }
            return false;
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
        refreshDrawerContents(activeGroup);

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

    private void refreshDrawerContents(String preferredGroup) {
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

        String initialGroup = drawerGroupKeys.contains(preferredGroup) ? preferredGroup : "__all__";
        selectDrawerGroup(initialGroup);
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
        prefetchDrawerEpg();
    }

    private void prefetchDrawerEpg() {
        if (!store.epgEnabled() || drawerChannels.isEmpty()) return;
        if (drawerEpgTask != null) { drawerEpgTask.cancel(true); drawerEpgTask = null; }
        final List<IptvStore.ChannelRecord> sample = new ArrayList<>(drawerChannels.subList(0, Math.min(18, drawerChannels.size())));
        final String srcEpg = store.subscriptionEpgUrl(sourceId);
        final String customEpg = store.customEpgUrl();
        drawerEpgTask = epgWorker.submit(() -> {
            long now = System.currentTimeMillis();
            boolean anyLoaded = false;
            for (IptvStore.ChannelRecord ch : sample) {
                if (destroyed || !drawerOpen || Thread.currentThread().isInterrupted()) return;
                if (IptvEpgEngine.shared().peekCached(ch.name, ch.tvgId, srcEpg, customEpg, true, now) != null) continue;
                IptvEpgEngine.EpgSnapshot snap = IptvEpgEngine.shared().lookup(ch.name, ch.tvgId, srcEpg, customEpg, true, now);
                if (snap != null && snap.current != null) anyLoaded = true;
            }
            if (anyLoaded && !destroyed) {
                main.post(() -> {
                    if (!destroyed && drawerOpen && drawerChannelAdapter != null) drawerChannelAdapter.notifyDataSetChanged();
                });
            }
        });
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

        cancelAllStreamTimers();
        if (pendingOpen != null) { pendingOpen.cancel(true); pendingOpen = null; }
        closeActiveProxy();
        prepared = false;
        firstFrameRendered = false;
        playingCatchup = false;
        catchupTitle = "";
        catchupTimeRange = "";
        catchupLine = null;
        videoWidth = 0;
        videoHeight = 0;

        final int token = ++generation;
        final IptvParser.Line line = ch.lines.get(currentLine);

        titleView.setText(ch.name);
        statusView.setText("正在连接 " + channelSubText(ch) + "…");
        updateHudButtons();
        updateHudEligibility();
        if (showZapperOsd) showOsd(String.format("%03d  %s\n%s", currentIndex + 1, ch.name, channelSubText(ch)));
        loadEpgForCurrent(token, ch, showZapperOsd);

        openStreamLine(token, line);
    }

    private void openStreamLine(int token, IptvParser.Line line) {
        try { playerSurface.stop(); } catch (Exception ignored) {}
        videoWidth = 0;
        videoHeight = 0;
        videoPixelRatio = 1f;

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
                    playerSurface.open(opened.playbackUrl, opened.isHls, opened.isMpd, line);
                });
            } catch (IOException error) {
                main.post(() -> {
                    if (destroyed || token != generation) return;
                    onStreamFailure(error.getMessage() == null ? "直播通道建立失败" : error.getMessage());
                });
            }
        });
    }

    private void playCatchup(IptvStore.ChannelRecord ch, IptvEpgEngine.Programme prog) {
        if (ch == null || prog == null || ch.lines.isEmpty()) return;
        if (casting()) {
            Toast.makeText(this, "投屏中暂不支持切换回看，请先停止投屏", Toast.LENGTH_SHORT).show();
            return;
        }
        int lineIdx = Math.max(0, Math.min(ch.lines.size() - 1, currentLine));
        IptvParser.Line liveLine = ch.lines.get(lineIdx);
        String url = IptvEpgEngine.buildCatchupUrl(liveLine, ch.catchup, ch.catchupSource, prog);
        if (url == null || url.isEmpty()) {
            Toast.makeText(this, "该频道回看地址不可用", Toast.LENGTH_SHORT).show();
            return;
        }
        cancelAllStreamTimers();
        if (pendingOpen != null) { pendingOpen.cancel(true); pendingOpen = null; }
        closeActiveProxy();
        prepared = false;
        firstFrameRendered = false;
        playingCatchup = true;
        catchupTitle = prog.title;
        catchupTimeRange = prog.timeRange(null);
        catchupLine = new IptvParser.Line(url, liveLine.userAgent, liveLine.referer, "回看");

        final int token = ++generation;
        titleView.setText(ch.name + " · 回看");
        statusView.setText("正在加载回看：" + catchupTitle + " (" + catchupTimeRange + ")…");
        updateHudButtons();
        updateHudEligibility();
        startCatchupTick();
        showOsd(ch.name + " · 回看\n" + catchupTimeRange + "  " + catchupTitle);
        openStreamLine(token, catchupLine);
    }

    private void toggleCatchupPlayPause() {
        if (!playingCatchup || playerSurface == null || !prepared) return;
        if (playerSurface.isPlaying()) {
            playerSurface.pause();
            showGestureBadge("回看已暂停");
        } else {
            playerSurface.start();
            showGestureBadge("继续回看");
        }
        updateCatchupSeekUi();
        if (hud != null) hud.interact();
    }

    private void seekCatchupRelative(long deltaMs) {
        if (!playingCatchup || playerSurface == null || !prepared) return;
        long dur = playerSurface.durationMs();
        long cur = playerSurface.currentPositionMs();
        long target = Math.max(0L, dur > 0L ? Math.min(dur - 1000L, cur + deltaMs) : cur + deltaMs);
        playerSurface.seekTo(target);
        updateCatchupSeekUi();
        String dir = deltaMs >= 0 ? "快进 " + (deltaMs / 1000L) + " 秒" : "快退 " + (Math.abs(deltaMs) / 1000L) + " 秒";
        showOsd("回看" + dir + "\n" + formatDurationMs(target) + (dur > 0L ? " / " + formatDurationMs(dur) : ""));
    }

    private void startCatchupTick() {
        stopCatchupTick();
        if (!playingCatchup) return;
        catchupTickTask = new Runnable() {
            @Override public void run() {
                if (destroyed || !playingCatchup) return;
                updateCatchupSeekUi();
                main.postDelayed(this, 500L);
            }
        };
        main.postDelayed(catchupTickTask, 500L);
    }

    private void startBufferSpeedTick() {
        stopBufferSpeedTick();
        bufferSpeedTask = new Runnable() {
            @Override public void run() {
                if (destroyed || casting()) return;
                String rate = speedMeter.sampleFormatted();
                if (!rate.isEmpty() && statusView != null) {
                    statusView.setText("正在缓冲直播流… · " + rate);
                }
                main.postDelayed(this, 1000L);
            }
        };
        main.postDelayed(bufferSpeedTask, 1000L);
    }

    private void stopBufferSpeedTick() {
        if (bufferSpeedTask != null) {
            main.removeCallbacks(bufferSpeedTask);
            bufferSpeedTask = null;
        }
    }

    private void stopCatchupTick() {
        if (catchupTickTask != null) {
            main.removeCallbacks(catchupTickTask);
            catchupTickTask = null;
        }
    }

    private void updateCatchupSeekUi() {
        if (catchupSeekRow == null) return;
        catchupSeekRow.setVisibility(playingCatchup && !casting() ? View.VISIBLE : View.GONE);
        if (!playingCatchup || playerSurface == null) return;
        if (catchupToggleBtn != null) {
            catchupToggleBtn.setText(playerSurface.isPlaying() ? "暂停" : "播放");
        }
        if (catchupSeeking) return;
        long pos = playerSurface.currentPositionMs();
        long dur = playerSurface.durationMs();
        if (catchupPosView != null) catchupPosView.setText(formatDurationMs(pos));
        if (catchupDurView != null) catchupDurView.setText(dur > 0L ? formatDurationMs(dur) : "--:--");
        if (catchupSeekBar != null) {
            catchupSeekBar.setEnabled(dur > 0L);
            catchupSeekBar.setProgress(dur > 0L ? (int) Math.min(1000L, (pos * 1000L) / dur) : 0);
        }
    }

    private static String formatDurationMs(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        return h > 0L
            ? String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, s)
            : String.format(java.util.Locale.ROOT, "%02d:%02d", m, s);
    }

    private void returnToLive() {
        if (!playingCatchup) return;
        triedLines = 0;
        singleLineRetries = 0;
        playCurrent(true);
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

    private void armFirstFrameTimeout(int token) {
        cancelFirstFrameTimeout();
        firstFrameTimeoutTask = () -> {
            if (destroyed || token != generation || firstFrameRendered || casting()) return;
            onStreamFailure("直播无画面，正在尝试切换线路");
        };
        main.postDelayed(firstFrameTimeoutTask, FIRST_FRAME_TIMEOUT_MS);
    }

    private void cancelFirstFrameTimeout() {
        if (firstFrameTimeoutTask != null) {
            main.removeCallbacks(firstFrameTimeoutTask);
            firstFrameTimeoutTask = null;
        }
    }

    private void armBufferStallTimeout(int token) {
        cancelBufferStallTimeout();
        bufferStallTask = () -> {
            if (destroyed || token != generation || !prepared || casting()) return;
            onStreamFailure("直播缓冲卡顿超时");
        };
        main.postDelayed(bufferStallTask, BUFFER_STALL_TIMEOUT_MS);
    }

    private void cancelBufferStallTimeout() {
        if (bufferStallTask != null) {
            main.removeCallbacks(bufferStallTask);
            bufferStallTask = null;
        }
    }

    private void cancelSingleLineRetry() {
        if (singleLineRetryTask != null) {
            main.removeCallbacks(singleLineRetryTask);
            singleLineRetryTask = null;
        }
    }

    private void cancelAllStreamTimers() {
        cancelPrepareTimeout();
        cancelFirstFrameTimeout();
        cancelBufferStallTimeout();
        cancelSingleLineRetry();
        stopCatchupTick();
    }

    private void onStreamFailure(String reason) {
        cancelAllStreamTimers();
        prepared = false;
        firstFrameRendered = false;
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null) return;
        if (playingCatchup) {
            statusView.setText("回看加载失败：" + reason + " · 点「返回直播」或重连");
            updateHudButtons();
            updateHudEligibility();
            hud.interact();
            return;
        }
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
        if (ch.lines.size() == 1 && singleLineRetries < MAX_SINGLE_LINE_RETRIES) {
            singleLineRetries++;
            int token = generation;
            String msg = reason + "，正在自动重连…";
            statusView.setText(msg);
            showOsd(ch.name + "\n" + msg);
            singleLineRetryTask = () -> {
                if (destroyed || token != generation || casting()) return;
                triedLines = 0;
                playCurrent(false);
            };
            main.postDelayed(singleLineRetryTask, SINGLE_LINE_RETRY_DELAY_MS);
            return;
        }
        statusView.setText(reason + " · 点「重连」或切换频道");
        updateHudButtons();
        updateHudEligibility();
        hud.interact();
    }

    private void reloadCurrent() {
        triedLines = 0;
        singleLineRetries = 0;
        if (casting()) {
            if (browserSelected && browserService != null && castSnapshot != null) browserService.select(castSnapshot.targetCurrent);
            else if (dlnaService != null && castSnapshot != null) dlnaService.select(castSnapshot.targetCurrent);
            return;
        }
        if (playingCatchup && catchupLine != null) {
            cancelAllStreamTimers();
            if (pendingOpen != null) { pendingOpen.cancel(true); pendingOpen = null; }
            closeActiveProxy();
            prepared = false;
            firstFrameRendered = false;
            int token = ++generation;
            statusView.setText("正在重连回看：" + catchupTitle + "…");
            openStreamLine(token, catchupLine);
            return;
        }
        playCurrent(true);
    }

    private void zap(int delta) {
        if (channels.isEmpty()) return;
        cancelDigitInput();
        currentIndex = (currentIndex + delta + channels.size()) % channels.size();
        currentLine = store.preferredLineIndex(sourceId, currentChannel());
        triedLines = 0;
        singleLineRetries = 0;
        if (casting()) {
            castSwitchToCurrent();
        } else {
            playCurrent(true);
        }
    }

    private void showAudioTrackPicker() {
        if (playerSurface == null) return;
        List<IptvPlayerSurface.AudioTrackOption> tracks = playerSurface.audioTracks();
        if (tracks.size() <= 1) {
            showGestureBadge("当前频道仅 1 条音轨");
            return;
        }
        String[] labels = new String[tracks.size()];
        int selected = 0;
        for (int i = 0; i < tracks.size(); i++) {
            labels[i] = tracks.get(i).label;
            if (tracks.get(i).selected) selected = i;
        }
        showDialog(new AlertDialog.Builder(this)
            .setTitle("选择音轨")
            .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                IptvPlayerSurface.AudioTrackOption opt = tracks.get(which);
                if (playerSurface.selectAudioTrack(opt.groupIndex, opt.trackIndex)) {
                    showGestureBadge("已切换音轨：" + opt.label);
                }
                dialog.dismiss();
            })
            .setNegativeButton("取消", null).create());
    }

    private void appendChannelDigit(int digit) {
        if (channels.isEmpty() || digit < 0 || digit > 9) return;
        if (digitBuffer.length() >= 4) digitBuffer.setLength(0);
        digitBuffer.append(digit);
        int num = 0;
        try { num = Integer.parseInt(digitBuffer.toString()); } catch (NumberFormatException ignored) {}
        String preview;
        if (num >= 1 && num <= channels.size()) {
            preview = digitBuffer + "  " + channels.get(num - 1).name;
        } else {
            preview = digitBuffer + "  (1-" + channels.size() + ")";
        }
        if (digitOsdView != null) {
            digitOsdView.setText(preview);
            digitOsdView.setVisibility(View.VISIBLE);
        }
        if (digitCommitTask != null) main.removeCallbacks(digitCommitTask);
        digitCommitTask = this::commitDigitChannel;
        main.postDelayed(digitCommitTask, DIGIT_ZAP_DELAY_MS);
    }

    private void commitDigitChannel() {
        if (digitCommitTask != null) {
            main.removeCallbacks(digitCommitTask);
            digitCommitTask = null;
        }
        String raw = digitBuffer.toString();
        digitBuffer.setLength(0);
        if (digitOsdView != null) digitOsdView.setVisibility(View.GONE);
        if (raw.isEmpty() || channels.isEmpty()) return;
        int num;
        try { num = Integer.parseInt(raw); } catch (NumberFormatException e) { return; }
        if (num < 1 || num > channels.size()) {
            showOsd("频道号 " + num + " 超出范围（共 " + channels.size() + " 台）");
            return;
        }
        currentIndex = num - 1;
        currentLine = store.preferredLineIndex(sourceId, currentChannel());
        triedLines = 0;
        singleLineRetries = 0;
        if (casting()) castSwitchToCurrent();
        else playCurrent(true);
    }

    private void cancelDigitInput() {
        if (digitCommitTask != null) {
            main.removeCallbacks(digitCommitTask);
            digitCommitTask = null;
        }
        digitBuffer.setLength(0);
        if (digitOsdView != null) digitOsdView.setVisibility(View.GONE);
    }

    private static int keyCodeToDigit(int code) {
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) return code - KeyEvent.KEYCODE_0;
        if (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9) return code - KeyEvent.KEYCODE_NUMPAD_0;
        return -1;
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
        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(14), dp(10), dp(14), dp(10));
        scroll.addView(list, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle(ch.name + (casting() ? " · 投屏切换/删除线路" : " · 线路切换与删除"))
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .create();

        for (int i = 0; i < ch.lines.size(); i++) {
            final int lineIdx = i;
            final IptvParser.Line l = ch.lines.get(i);
            final boolean selected = i == currentLine;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) rowLp.topMargin = dp(8);

            String extra = l.label.isEmpty() ? "" : (" · " + l.label);
            String host = IptvStore.summarizeLineHost(l.url);
            String text = (selected ? "✓ " : "") + "线路 " + (i + 1) + extra
                + (host.isEmpty() ? "" : ("\n" + host));

            Button selectBtn = makePillButton(text, selected, v -> {
                currentLine = lineIdx;
                triedLines = 0;
                dialog.dismiss();
                if (casting()) {
                    castSwitchLineByUrl(ch, l.url, lineIdx);
                } else {
                    playCurrent(true);
                }
            });
            selectBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            selectBtn.setSingleLine(false);
            selectBtn.setMaxLines(2);
            selectBtn.setEllipsize(TextUtils.TruncateAt.END);
            selectBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
            selectBtn.setBackground(makeLineRowBg(selected));
            row.addView(selectBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button delBtn = makePillButton("删除", false, v -> {
                dialog.dismiss();
                confirmDeleteLine(ch, lineIdx);
            });
            delBtn.setTextColor(0xFFFF8A80);
            delBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
            delBtn.setBackground(makeLineRowBg(false));
            row.addView(delBtn, marginStartLp(dp(8)));

            list.addView(row, rowLp);
        }
        showDialog(dialog);
    }

    private android.graphics.drawable.StateListDrawable makeLineRowBg(boolean accent) {
        GradientDrawable normalBg = new GradientDrawable();
        normalBg.setColor(accent ? 0xE6E8503A : 0xCC242830);
        normalBg.setStroke(dp(1), accent ? 0xFFFF7A66 : 0x44FFFFFF);
        normalBg.setCornerRadius(dp(10));
        GradientDrawable focusedBg = new GradientDrawable();
        focusedBg.setColor(accent ? 0xFFF25C46 : 0xEE353B47);
        focusedBg.setStroke(dp(3), 0xFFFFFFFF);
        focusedBg.setCornerRadius(dp(10));
        android.graphics.drawable.StateListDrawable stateBg = new android.graphics.drawable.StateListDrawable();
        stateBg.addState(new int[]{android.R.attr.state_focused}, focusedBg);
        stateBg.addState(new int[]{}, normalBg);
        return stateBg;
    }

    private void confirmDeleteLine(IptvStore.ChannelRecord target, int lineIdx) {
        if (destroyed || target == null || target.lines.isEmpty()) return;
        int safeIdx = Math.max(0, Math.min(target.lines.size() - 1, lineIdx));
        IptvParser.Line line = target.lines.get(safeIdx);
        boolean lastLine = target.lines.size() <= 1;
        String host = IptvStore.summarizeLineHost(line.url);
        String lineTitle = "线路 " + (safeIdx + 1) + (line.label.isEmpty() ? "" : ("（" + line.label + "）"));
        String msg = (lastLine
            ? "这是「" + target.name + "」的最后一条线路，删除后将屏蔽该线路并隐藏本频道；"
            : "删除后将永久屏蔽「" + target.name + "」的" + lineTitle + "（刷新订阅与重测速后仍保持屏蔽），并自动切换下一条线路；")
            + "随时可在直播页「已删」中恢复。"
            + (host.isEmpty() ? "" : ("\n\n地址：" + host));
        showDialog(new AlertDialog.Builder(this)
            .setTitle("删除" + lineTitle + "？")
            .setMessage(msg)
            .setPositiveButton("删除线路", (dialog, which) -> deleteLineNow(target, safeIdx))
            .setNegativeButton("取消", null)
            .create());
    }

    private void deleteLineNow(IptvStore.ChannelRecord target, int lineIdx) {
        if (destroyed || target == null || lineIdx < 0 || lineIdx >= target.lines.size()) return;
        IptvParser.Line removedLine = target.lines.get(lineIdx);
        try {
            store.blockLines(sourceId, Collections.singletonList(removedLine.url), target.name, removedLine.label);
        } catch (Exception error) {
            Toast.makeText(this, "删除线路失败，请重试", Toast.LENGTH_SHORT).show();
            return;
        }

        IptvStore.ChannelRecord cur = currentChannel();
        boolean affectingCurrentChannel = cur != null && cur.id.equals(target.id);
        boolean deletingPlayingLine = affectingCurrentChannel && lineIdx == currentLine;
        String keepId = cur != null ? cur.id : null;
        int prevIdx = currentIndex;

        catalog = store.loadCatalog(sourceId);
        if (catalog.channels.isEmpty()) {
            Toast.makeText(this, "已删除污染线路，当前订阅已无剩余可用频道", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (!"__all__".equals(activeGroup) && !"__fav__".equals(activeGroup) && !"__recent__".equals(activeGroup)
                && !catalog.groups.contains(activeGroup)) {
            activeGroup = "__all__";
        }
        rebuildActiveChannels(activeGroup);

        int updatedIdx = findIndexById(channels, target.id);
        if (updatedIdx >= 0) {
            // Channel still has surviving clean lines
            IptvStore.ChannelRecord updated = channels.get(updatedIdx);
            if (affectingCurrentChannel) {
                currentIndex = updatedIdx;
                if (deletingPlayingLine) {
                    currentLine = Math.max(0, Math.min(lineIdx, updated.lines.size() - 1));
                    triedLines = 0;
                    Toast.makeText(this, "已删除污染线路，切换至线路 " + (currentLine + 1) + "/" + updated.lines.size(), Toast.LENGTH_SHORT).show();
                    if (drawerOpen) refreshDrawerContents(drawerSelectedGroup);
                    if (casting()) {
                        castSwitchLineByUrl(updated, updated.lines.get(currentLine).url, currentLine);
                    } else {
                        playCurrent(true);
                    }
                } else {
                    if (lineIdx < currentLine) currentLine = Math.max(0, currentLine - 1);
                    if (currentLine >= updated.lines.size()) currentLine = updated.lines.size() - 1;
                    Toast.makeText(this, "已删除污染线路（剩余 " + updated.lines.size() + " 条）", Toast.LENGTH_SHORT).show();
                    if (drawerOpen) refreshDrawerContents(drawerSelectedGroup);
                    updateHudButtons();
                }
            } else {
                int keepFound = findIndexById(channels, keepId);
                currentIndex = keepFound >= 0 ? keepFound : Math.max(0, Math.min(prevIdx, channels.size() - 1));
                Toast.makeText(this, "已删除污染线路", Toast.LENGTH_SHORT).show();
                if (drawerOpen) refreshDrawerContents(drawerSelectedGroup);
                updateHudButtons();
            }
            return;
        }

        // Last line of the channel was deleted -> channel is now hidden; move smoothly to neighbor channel
        Toast.makeText(this, "已删除最后一条线路并隐藏「" + target.name + "」，可在直播页「已删」中恢复", Toast.LENGTH_SHORT).show();
        if (affectingCurrentChannel) {
            currentIndex = Math.max(0, Math.min(prevIdx, channels.size() - 1));
            currentLine = 0;
            triedLines = 0;
            if (drawerOpen) refreshDrawerContents(drawerSelectedGroup);
            if (casting()) {
                IptvStore.ChannelRecord next = currentChannel();
                if (next != null && findIndexById(castQueueChannels, next.id) >= 0) {
                    castSwitchToCurrent();
                } else {
                    updateHudButtons();
                }
            } else {
                playCurrent(true);
            }
        } else {
            int keepFound = findIndexById(channels, keepId);
            currentIndex = keepFound >= 0 ? keepFound : Math.max(0, Math.min(prevIdx, channels.size() - 1));
            if (drawerOpen) refreshDrawerContents(drawerSelectedGroup);
            updateHudButtons();
        }
    }

    private void castSwitchLineByUrl(IptvStore.ChannelRecord ch, String targetUrl, int fallbackIndex) {
        int pos = findIndexById(castQueueChannels, ch.id);
        int castIdx = fallbackIndex;
        if (pos >= 0 && pos < castQueueChannels.size() && targetUrl != null) {
            IptvStore.ChannelRecord snapshot = castQueueChannels.get(pos);
            for (int i = 0; i < snapshot.lines.size(); i++) {
                if (targetUrl.equals(snapshot.lines.get(i).url)) {
                    castIdx = i;
                    break;
                }
            }
        }
        castSwitchLine(ch, castIdx);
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

    private void confirmDeleteChannel(IptvStore.ChannelRecord target) {
        if (destroyed || target == null) return;
        showDialog(new AlertDialog.Builder(this)
            .setTitle("删除频道「" + target.name + "」？")
            .setMessage("删除后将从当前直播源隐藏，刷新订阅也会保持隐藏；可随时在直播页「已删」中恢复。")
            .setPositiveButton("删除", (dialog, which) -> deleteChannelNow(target))
            .setNegativeButton("取消", null)
            .create());
    }

    private void deleteChannelNow(IptvStore.ChannelRecord target) {
        if (destroyed || target == null) return;
        try {
            store.hideChannels(sourceId, Collections.singletonList(target.id), "");
        } catch (Exception error) {
            Toast.makeText(this, "删除频道失败，请重试", Toast.LENGTH_SHORT).show();
            return;
        }
        IptvStore.ChannelRecord cur = currentChannel();
        boolean deletingCurrent = cur != null && cur.id.equals(target.id);
        String keepId = (!deletingCurrent && cur != null) ? cur.id : null;
        int prevIdx = currentIndex;

        catalog = store.loadCatalog(sourceId);
        if (catalog.channels.isEmpty()) {
            Toast.makeText(this, "已删除「" + target.name + "」，当前订阅已无剩余频道", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        Toast.makeText(this, "已删除「" + target.name + "」，可在直播页「已删」中恢复", Toast.LENGTH_SHORT).show();

        if (!"__all__".equals(activeGroup) && !"__fav__".equals(activeGroup) && !"__recent__".equals(activeGroup)
                && !catalog.groups.contains(activeGroup)) {
            activeGroup = "__all__";
        }
        rebuildActiveChannels(activeGroup);

        if (deletingCurrent) {
            currentIndex = Math.max(0, Math.min(prevIdx, channels.size() - 1));
            currentLine = 0;
            triedLines = 0;
            if (drawerOpen) refreshDrawerContents(drawerSelectedGroup);
            if (casting()) {
                IptvStore.ChannelRecord next = currentChannel();
                if (next != null && findIndexById(castQueueChannels, next.id) >= 0) {
                    castSwitchToCurrent();
                } else {
                    updateHudButtons();
                }
            } else {
                playCurrent(true);
            }
        } else {
            int found = findIndexById(channels, keepId);
            currentIndex = found >= 0 ? found : Math.max(0, Math.min(prevIdx, channels.size() - 1));
            if (drawerOpen) refreshDrawerContents(drawerSelectedGroup);
            updateHudButtons();
        }
    }

    private void cycleAspectRatio() {
        ratioMode = (ratioMode + 1) % RATIO_LABELS.length;
        getSharedPreferences(PREFS_FILE, MODE_PRIVATE).edit().putInt("ratioMode", ratioMode).apply();
        applyAspectRatio();
        updateHudButtons();
        showGestureBadge("画面比例：" + RATIO_LABELS[ratioMode]);
    }

    private void applyAspectRatio() {
        if (playerSurface == null || root == null) return;
        int cw = root.getWidth(), ch = root.getHeight();
        if (cw <= 0 || ch <= 0) return;

        View view = playerSurface.view();
        if (playerSurface.usesExplicitSurfaceSizing()) {
            int[] sz = PlayerGestures.computeSurfaceSize(cw, ch, videoWidth, videoHeight, videoPixelRatio, ratioMode);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
            if (lp.width != sz[0] || lp.height != sz[1]) {
                lp.width = sz[0];
                lp.height = sz[1];
                lp.gravity = Gravity.CENTER;
                view.setLayoutParams(lp);
            }
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }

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

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW;
            lp.height = targetH;
            lp.gravity = Gravity.CENTER;
            view.setLayoutParams(lp);
        }
        view.setScaleX(scale);
        view.setScaleY(scale);
    }

    private void toggleOrientation() {
        boolean toPortrait = TvPlayerOrientation.toggle(this, root, false);
        if (rotateBtn != null) {
            rotateBtn.setText(TvPlayerOrientation.buttonLabel(!toPortrait));
            rotateBtn.setContentDescription(TvPlayerOrientation.buttonDescription(!toPortrait));
        }
        showGestureBadge(toPortrait ? "已切换竖屏" : "已切换横屏");
    }

    private void updateRotateButtonLabel() {
        if (rotateBtn == null) return;
        boolean land = TvPlayerOrientation.isActivityLandscape(this, root);
        rotateBtn.setText(TvPlayerOrientation.buttonLabel(land));
        rotateBtn.setContentDescription(TvPlayerOrientation.buttonDescription(land));
    }

    private void loadEpgForCurrent(int token, IptvStore.ChannelRecord ch, boolean updateOsd) {
        currentEpg = null;
        if (pendingEpg != null) { pendingEpg.cancel(true); pendingEpg = null; }
        if (ch == null || !store.epgEnabled()) return;
        final String chName = ch.name;
        final String chTvgId = ch.tvgId;
        final String srcEpg = store.subscriptionEpgUrl(sourceId);
        final String customEpg = store.customEpgUrl();
        pendingEpg = epgWorker.submit(() -> {
            IptvEpgEngine.EpgSnapshot snap = IptvEpgEngine.shared().lookup(
                chName, chTvgId, srcEpg, customEpg, true, System.currentTimeMillis());
            if (snap == null) return;
            main.post(() -> {
                if (destroyed || token != generation) return;
                currentEpg = snap;
                IptvStore.ChannelRecord cur = currentChannel();
                if (cur != null && !casting() && prepared) {
                    statusView.setText(channelSubText(cur));
                }
                if (updateOsd && osdView != null && osdView.getVisibility() == View.VISIBLE) {
                    String epgLine = snap.compactSummary(System.currentTimeMillis());
                    if (!epgLine.isEmpty() && cur != null) {
                        showOsd(String.format("%03d  %s\n%s", currentIndex + 1, cur.name, epgLine));
                    }
                }
            });
        });
    }

    private void showEpgScheduleDialog() {
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch == null) return;
        if (!store.epgEnabled()) {
            Toast.makeText(this, "EPG 电子节目单已在直播设置中关闭", Toast.LENGTH_SHORT).show();
            return;
        }
        IptvEpgEngine.EpgSnapshot snap = currentEpg;
        if (snap == null || snap.schedule.isEmpty()) {
            Toast.makeText(this, "当前频道暂无可用节目单（或正在加载中）", Toast.LENGTH_SHORT).show();
            loadEpgForCurrent(generation, ch, false);
            return;
        }
        long now = System.currentTimeMillis();
        String[] rows = new String[snap.schedule.size()];
        int activePos = 0;
        boolean channelHasCatchup = ch.hasCatchup();
        for (int i = 0; i < snap.schedule.size(); i++) {
            IptvEpgEngine.Programme p = snap.schedule.get(i);
            boolean isLive = now >= p.startMs && now < p.endMs;
            if (isLive) activePos = i;
            boolean catchable = !isLive && IptvEpgEngine.canCatchup(ch, p, now);
            String prefix = isLive ? "▶ " : (catchable ? "[回看] " : "   ");
            String pct = isLive ? (" (" + snap.progressPercent(now) + "%)") : "";
            rows[i] = prefix + p.timeRange(null) + "  " + p.title + pct;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle(ch.name + (channelHasCatchup ? " · 节目单（点击已播节目可回看）" : " · 今日节目单"))
            .setItems(rows, (d, which) -> {
                if (which < 0 || which >= snap.schedule.size()) return;
                IptvEpgEngine.Programme picked = snap.schedule.get(which);
                long clickNow = System.currentTimeMillis();
                if (clickNow >= picked.startMs && clickNow < picked.endMs) {
                    if (playingCatchup) returnToLive();
                    else Toast.makeText(this, "当前正在直播该节目", Toast.LENGTH_SHORT).show();
                } else if (IptvEpgEngine.canCatchup(ch, picked, clickNow)) {
                    playCatchup(ch, picked);
                } else if (picked.startMs > clickNow) {
                    Toast.makeText(this, "该节目尚未播出", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "当前频道未配置回看源", Toast.LENGTH_SHORT).show();
                }
            })
            .setNegativeButton("关闭", null);
        if (playingCatchup) {
            builder.setPositiveButton("返回直播", (d, w) -> returnToLive());
        }
        AlertDialog dialog = builder.create();
        final int scrollTo = Math.max(0, activePos - 1);
        dialog.setOnShowListener(d -> {
            if (dialog.getListView() != null) dialog.getListView().setSelection(scrollTo);
        });
        showDialog(dialog);
    }

    private String channelSubText(IptvStore.ChannelRecord ch) {
        if (playingCatchup) {
            StringBuilder cb = new StringBuilder();
            cb.append("回看");
            if (!catchupTimeRange.isEmpty()) cb.append(" ").append(catchupTimeRange);
            if (!catchupTitle.isEmpty()) cb.append(" · ").append(catchupTitle);
            if (videoWidth > 0 && videoHeight > 0) {
                cb.append(" · ").append(videoWidth).append('×').append(videoHeight);
            }
            return cb.toString();
        }
        String grp = ch.group.isEmpty() ? "直播" : ch.group;
        StringBuilder base = new StringBuilder();
        base.append(grp).append(" · 线路 ").append(currentLine + 1).append("/").append(Math.max(1, ch.lines.size()));
        if (videoWidth > 0 && videoHeight > 0) {
            base.append(" · ").append(videoWidth).append('×').append(videoHeight);
        }
        IptvEpgEngine.EpgSnapshot epg = currentEpg;
        if (epg != null && epg.current != null && !epg.current.title.isEmpty()) {
            base.append(" · 正在播出：").append(epg.current.title);
        }
        return base.toString();
    }

    private void toggleLoudnessBoost() {
        loudnessBoost = !loudnessBoost;
        store.setLoudnessBoost(loudnessBoost);
        if (playerSurface != null) playerSurface.setLoudnessBoost(loudnessBoost);
        updateHudButtons();
        showGestureBadge(loudnessBoost ? "音量均衡增强：已开启（+6 dB）" : "音量均衡增强：已关闭");
    }

    private void updateHudButtons() {
        if (loudnessBtn != null) loudnessBtn.setText(loudnessBoost ? "音量增强·开" : "音量增强");
        IptvStore.ChannelRecord ch = currentChannel();
        if (ch != null) {
            titleView.setText(playingCatchup ? (ch.name + " · 回看") : ch.name);
            lineBtn.setText("线路 " + (currentLine + 1) + "/" + Math.max(1, ch.lines.size()));
            lineBtn.setEnabled(!playingCatchup && !ch.lines.isEmpty());
            if (deleteLineBtn != null) deleteLineBtn.setEnabled(!playingCatchup && !ch.lines.isEmpty());
            boolean fav = store.isFavorite(ch.name);
            favBtn.setText(fav ? "★ 已收藏" : "☆ 收藏");
        }
        if (liveBadge != null) {
            liveBadge.setText(playingCatchup ? "回看" : "LIVE");
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(playingCatchup ? 0xFFD97706 : 0xFFE8503A);
            bg.setCornerRadius(dp(4));
            liveBadge.setBackground(bg);
        }
        if (backToLiveBtn != null) {
            backToLiveBtn.setVisibility(playingCatchup ? View.VISIBLE : View.GONE);
        }
        updateCatchupSeekUi();
        ratioBtn.setText(RATIO_LABELS[ratioMode]);
        if (audioTrackBtn != null) {
            boolean multiAudio = !casting() && playerSurface != null && playerSurface.audioTracks().size() > 1;
            audioTrackBtn.setVisibility(multiAudio ? View.VISIBLE : View.GONE);
        }
        if (castBtn != null) {
            castBtn.setText(casting() ? "投屏中" : "投屏");
        }
        if (sleepBtn != null) {
            sleepBtn.setText(sleepTimer.buttonLabel(android.os.SystemClock.elapsedRealtime()));
        }
    }

    private void showSleepTimerPicker() {
        String[] labels = sleepTimer.menuLabels(false);
        showDialog(new AlertDialog.Builder(this)
            .setTitle("定时关闭直播")
            .setItems(labels, (dialog, which) -> {
                String msg = sleepTimer.applyMenuSelection(which, false, android.os.SystemClock.elapsedRealtime());
                updateHudButtons();
                scheduleSleepTick();
                showGestureBadge(msg);
            })
            .setNegativeButton("取消", null).create());
    }

    private void scheduleSleepTick() {
        if (sleepTickTask != null) {
            main.removeCallbacks(sleepTickTask);
            sleepTickTask = null;
        }
        if (!sleepTimer.isActive() || destroyed) return;
        sleepTickTask = () -> {
            if (destroyed || !sleepTimer.isActive()) return;
            long now = android.os.SystemClock.elapsedRealtime();
            if (sleepTimer.consumeIfExpired(now)) {
                updateHudButtons();
                if (casting()) {
                    if (browserSelected && browserService != null) browserService.stopCast();
                    else if (dlnaService != null) dlnaService.stopCast();
                } else if (playerSurface != null) {
                    try { playerSurface.pause(); } catch (Exception ignored) {}
                }
                Toast.makeText(this, "定时时间到，已暂停直播", Toast.LENGTH_LONG).show();
                statusView.setText("定时时间到，已暂停 · 点「重连」恢复");
                if (hud != null) hud.interact();
                return;
            }
            updateHudButtons();
            main.postDelayed(sleepTickTask, 1000L);
        };
        main.postDelayed(sleepTickTask, 1000L);
    }

    private void setScreenLocked(boolean locked) {
        if (BuildConfig.IS_TV) return;
        screenLocked = locked;
        if (locked) {
            if (drawerOpen) closeChannelDrawer();
            if (hud != null) hud.suspend();
            topBar.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
            showUnlockButtonBriefly();
            showGestureBadge("已锁屏，点击解锁按钮恢复操控");
        } else {
            hideUnlockButton();
            if (hud != null) hud.interact();
            showGestureBadge("已解锁");
        }
    }

    private void showUnlockButtonBriefly() {
        if (unlockBtn == null) return;
        unlockBtn.setVisibility(View.VISIBLE);
        if (hideUnlockTask != null) main.removeCallbacks(hideUnlockTask);
        hideUnlockTask = () -> { if (unlockBtn != null) unlockBtn.setVisibility(View.GONE); };
        main.postDelayed(hideUnlockTask, 3000L);
    }

    private void hideUnlockButton() {
        if (hideUnlockTask != null) { main.removeCallbacks(hideUnlockTask); hideUnlockTask = null; }
        if (unlockBtn != null) unlockBtn.setVisibility(View.GONE);
    }

    private void enterPipMode() {
        if (casting()) {
            Toast.makeText(this, "投屏中无需小窗播放", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!PlayerPipHelper.isSupported(this)) {
            Toast.makeText(this, "当前设备不支持画中画", Toast.LENGTH_SHORT).show();
            return;
        }
        if (drawerOpen) closeChannelDrawer();
        hideUnlockButton();
        if (hud != null) hud.suspend();
        topBar.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        enteringPip = true;
        if (!PlayerPipHelper.enter(this, videoWidth, videoHeight)) {
            enteringPip = false;
            if (hud != null) hud.interact();
            Toast.makeText(this, "无法进入画中画模式", Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        enteringPip = false;
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (isInPictureInPictureMode) {
            if (drawerOpen) closeChannelDrawer();
            hideUnlockButton();
            if (osdView != null) osdView.setVisibility(View.GONE);
            if (digitOsdView != null) digitOsdView.setVisibility(View.GONE);
            if (hud != null) hud.suspend();
            topBar.setVisibility(View.GONE);
            bottomBar.setVisibility(View.GONE);
        } else {
            if (hud != null && !screenLocked) hud.interact();
        }
        if (root != null) root.post(this::applyAspectRatio);
    }

    private void updateHudEligibility() {
        if (hud == null) return;
        // On TV, keep HUD hideable even while connecting so zapping channels stays crisp with top-left OSD only.
        boolean canHide = active && (prepared || BuildConfig.IS_TV) && !drawerOpen && hudDialogs == 0 && !casting();
        hud.playback(canHide);
    }

    private void showOsd(String text) {
        if (osdView == null || PlayerPipHelper.isInPip(this)) return;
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
        if (drawerOpen || PlayerPipHelper.isInPip(this)) return false;
        if (screenLocked) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                if (unlockBtn != null && unlockBtn.getVisibility() == View.VISIBLE) hideUnlockButton();
                else showUnlockButtonBriefly();
            }
            return true;
        }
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
                if (screenLocked) { setScreenLocked(false); return true; }
                if (digitBuffer.length() > 0) { cancelDigitInput(); return true; }
                if (drawerOpen) { closeChannelDrawer(); return true; }
                if (BuildConfig.IS_TV && hud != null && hud.isVisible() && hud.hideNow()) return true;
                finish();
            }
            return true;
        }

        if (!drawerOpen && event.getAction() == KeyEvent.ACTION_DOWN) {
            int digit = keyCodeToDigit(code);
            if (digit >= 0) {
                appendChannelDigit(digit);
                return true;
            }
            if (digitBuffer.length() > 0 && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                commitDigitChannel();
                return true;
            }
        }

        if (drawerOpen) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (drawerChannelList.hasFocus()) {
                        drawerGroupList.requestFocus();
                        return true;
                    }
                    if (drawerGroupList.hasFocus()) return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (drawerGroupList.hasFocus()) {
                        if (!drawerChannels.isEmpty()) drawerChannelList.requestFocus();
                        return true;
                    }
                    if (drawerChannelList.hasFocus()) return true;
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
                if (playingCatchup) {
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT) { seekCatchupRelative(-15_000L); return true; }
                    if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { seekCatchupRelative(15_000L); return true; }
                    if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                        toggleCatchupPlayPause();
                        hud.interact();
                        return true;
                    }
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                    openChannelDrawer();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    switchNextLine();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_INFO || code == KeyEvent.KEYCODE_SETTINGS) {
                    hud.interact();
                    drawerBtn.requestFocus();
                    return true;
                }
            } else if (code == KeyEvent.KEYCODE_MENU) {
                hud.interact();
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
                try { if (playerSurface != null) playerSurface.stop(); } catch (Exception ignored) {}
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
        try { if (playerSurface != null) playerSurface.stop(); } catch (Exception ignored) {}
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
        final ArrayList<PeerDirectCast.PeerTarget> peerTargets = new ArrayList<>();
        final java.util.Set<String> seenPeerKeys = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        final TextView hint = new TextView(this);
        hint.setTextSize(14);
        hint.setPadding(dp(20), dp(12), dp(20), dp(12));
        hint.setText("正在搜索同一 Wi-Fi 下的红果 TV 与 DLNA 电视…");
        AlertDialog picker = new AlertDialog.Builder(this)
            .setTitle("选择电视 · 红果直播直投 / DLNA")
            .setView(hint)
            .setAdapter(adapter, (d, which) -> {
                if (which >= 0 && which < peerTargets.size()) {
                    PeerDirectCast.PeerTarget peer = peerTargets.get(which);
                    if (peer != null) connectPeerDirectLive(peer);
                    else if (which < devices.size() && devices.get(which) != null) connectDlnaCast(devices.get(which));
                }
            })
            .setNegativeButton("取消", null).create();
        ++hudDialogs;
        picker.setOnDismissListener(d -> {
            cancelled.set(true);
            if (castDiscovery != null) castDiscovery.cancel(true);
            hudDialogs = Math.max(0, hudDialogs - 1);
            updateHudEligibility();
        });
        picker.show();

        final java.util.function.Consumer<PeerDirectCast.PeerTarget> insertPeer = peer -> {
            if (peer == null || !peer.supports("iptv") || cancelled.get() || !seenPeerKeys.add(peer.dedupKey())) return;
            main.post(() -> {
                if (destroyed || cancelled.get() || !picker.isShowing()) return;
                devices.add(0, null);
                peerTargets.add(0, peer);
                adapter.insert("⚡ " + peer.name + " · 红果直播直投（免手机中转 · 电视独立拉流）", 0);
                adapter.notifyDataSetChanged();
                hint.setText("已发现红果 TV！点击带 ⚡ 项由电视独立拉流直播。");
            });
        };

        castDiscovery = castDiscoveryWorker.submit(() -> {
            WifiManager.MulticastLock lock = null;
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm == null) throw new IllegalStateException("请连接 Wi-Fi");
                lock = wm.createMulticastLock("hongguo-iptv-dlna");
                lock.setReferenceCounted(false);
                lock.acquire();
                String wifiIp = wifiIpv4Address();
                PeerDirectCast.discoverPeers(getApplicationContext(), wifiIp, 5500, "iptv", insertPeer, cancelled::get);
                DlnaDiscovery.discover(wifiIp, 6000, device -> {
                    main.post(() -> {
                        if (destroyed || cancelled.get() || !picker.isShowing()) return;
                        devices.add(device);
                        peerTargets.add(null);
                        adapter.add(device.name + " · " + device.host + " (DLNA)");
                        adapter.notifyDataSetChanged();
                    });
                    Thread probe = new Thread(() -> {
                        PeerDirectCast.PeerTarget peer = PeerDirectCast.probeFromDlnaDevice(getApplicationContext(), device, false);
                        if (peer != null) insertPeer.accept(peer);
                    }, "iptv-peer-probe");
                    probe.setDaemon(true);
                    probe.start();
                }, cancelled::get);
                main.post(() -> {
                    if (!destroyed && !cancelled.get() && picker.isShowing()) {
                        hint.setText(adapter.isEmpty()
                            ? "未发现 DLNA 或红果 TV 电视，请检查同一 Wi-Fi 与电视投屏接收入口。"
                            : "请选择电视开始直播投屏（⚡ 红果直投由电视直接拉流，免手机转发）。");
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

    private void connectPeerDirectLive(PeerDirectCast.PeerTarget peer) {
        IptvStore.ChannelRecord ch = currentChannel();
        if (destroyed || peer == null || ch == null || ch.lines.isEmpty()) return;
        final List<String> orderedUrls = new ArrayList<>();
        int startLine = Math.max(0, Math.min(ch.lines.size() - 1, currentLine));
        orderedUrls.add(ch.lines.get(startLine).url);
        for (int i = 0; i < ch.lines.size(); i++) {
            if (i != startLine) orderedUrls.add(ch.lines.get(i).url);
        }
        final String chName = ch.name;
        final String chGroup = ch.group;
        stopLocalPlaybackForCast();
        Toast.makeText(this, "正在直投直播频道到 " + peer.name + "…", Toast.LENGTH_SHORT).show();
        Thread t = new Thread(() -> {
            try {
                PeerDirectCast.sendIptvChannel(peer, chName, chGroup, orderedUrls, false);
                main.post(() -> {
                    if (!destroyed) {
                        Toast.makeText(this, "已直投「" + chName + "」到 " + peer.name + "（电视正在独立拉流播放）", Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception err) {
                main.post(() -> {
                    if (!destroyed) {
                        Toast.makeText(this, "直播直投未成功：" + (err.getMessage() == null ? "请改选下方 DLNA 投屏" : err.getMessage()), Toast.LENGTH_LONG).show();
                        if (!casting()) playCurrent(false);
                    }
                });
            }
        }, "iptv-peer-send");
        t.setDaemon(true);
        t.start();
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

    static boolean shouldRestoreTvHudFocus(boolean hudWasVisible, boolean hudAlreadyHasFocus) {
        return !hudWasVisible || !hudAlreadyHasFocus;
    }

    private boolean hasHudFocus() {
        if (root == null) return false;
        View focused = root.findFocus();
        if (focused == null || !focused.isShown() || !focused.isFocusable() || !focused.isEnabled()) return false;
        return isDescendantOf(focused, topBar) || isDescendantOf(focused, bottomBar);
    }

    private static boolean isDescendantOf(View view, View ancestor) {
        if (view == null || ancestor == null) return false;
        View current = view;
        while (current != null) {
            if (current == ancestor) return true;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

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
        PlayerFullscreen.applyImmersive(this);
        updateRotateButtonLabel();
        if (root != null) {
            root.post(this::applyAspectRatio);
            if (Build.VERSION.SDK_INT >= 28) root.requestApplyInsets();
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) PlayerFullscreen.applyImmersive(this);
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

    @Override protected void onStart() {
        super.onStart();
        if (pausedByStopInPip && PlayerPipHelper.isInPip(this) && !casting() && prepared && playerSurface != null && !playerSurface.isPlaying()) {
            pausedByStopInPip = false;
            playerSurface.start();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        PlayerFullscreen.applyImmersive(this);
        active = true;
        enteringPip = false;
        pausedByStopInPip = false;
        if (!casting() && prepared && playerSurface != null && !playerSurface.isPlaying()) playerSurface.start();
        updateHudEligibility();
    }

    @Override protected void onPause() {
        active = false;
        if (!PlayerPipHelper.isInPip(this) && !enteringPip) {
            cancelAllStreamTimers();
            cancelDigitInput();
            if (hud != null) hud.suspend();
            if (!casting() && playerSurface != null && prepared) {
                try { playerSurface.pause(); } catch (Exception ignored) {}
            }
        }
        super.onPause();
    }

    @Override protected void onStop() {
        cancelAllStreamTimers();
        WebDavAutoSync.triggerAfterPlayback(this);
        if (!casting() && playerSurface != null && prepared) {
            pausedByStopInPip = PlayerPipHelper.isInPip(this) && playerSurface.isPlaying();
            try { playerSurface.pause(); } catch (Exception ignored) {}
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        ++generation;
        cancelAllStreamTimers();
        cancelDigitInput();
        if (pendingOpen != null) pendingOpen.cancel(true);
        if (pendingEpg != null) pendingEpg.cancel(true);
        if (hud != null) hud.destroy();
        main.removeCallbacksAndMessages(null);
        detachCastServices();
        try { if (playerSurface != null) playerSurface.release(); } catch (Exception ignored) {}
        closeActiveProxy();
        IptvMediaProxy.shutdownIfIdle();
        opener.shutdownNow();
        epgWorker.shutdownNow();
        if (registeredInstance) {
            registeredInstance = false;
            LIVE_INSTANCES.decrementAndGet();
            PlayerActivity.exitLivePlayer();
        }
        super.onDestroy();
    }

    /** Lightweight VideoView fallback used only when Media3 is absent (tvNative flavor). */
    private static final class VideoViewSurface implements IptvPlayerSurface {
        private final VideoView video;
        private Callbacks callbacks;

        VideoViewSurface(Context context) {
            this.video = new VideoView(context);
            this.video.setOnPreparedListener(mp -> {
                Callbacks cb = callbacks;
                if (cb == null) return;
                mp.setOnVideoSizeChangedListener((p, w, h) -> {
                    Callbacks c = callbacks;
                    if (c != null && w > 0 && h > 0) c.onVideoSize(w, h, 1f);
                });
                mp.setOnInfoListener((p, what, extra) -> {
                    Callbacks c = callbacks;
                    if (c == null) return false;
                    if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) c.onBuffering(true);
                    else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) c.onBuffering(false);
                    else if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) c.onFirstFrame();
                    return false;
                });
                cb.onPrepared(mp.getVideoWidth(), mp.getVideoHeight(), 1f);
            });
            this.video.setOnErrorListener((mp, what, extra) -> {
                Callbacks cb = callbacks;
                if (cb != null) cb.onError("直播流解码或连接失败");
                return true;
            });
            this.video.setOnCompletionListener(mp -> {
                Callbacks cb = callbacks;
                if (cb != null) cb.onEnded();
            });
        }

        @Override public View view() { return video; }
        @Override public boolean usesExplicitSurfaceSizing() { return false; }
        @Override public void setCallbacks(Callbacks callbacks) { this.callbacks = callbacks; }
        @Override public void open(String playbackUrl, boolean isHls) { video.setVideoURI(Uri.parse(playbackUrl)); }
        @Override public void start() { video.start(); }
        @Override public void pause() { video.pause(); }
        @Override public void stop() { video.stopPlayback(); }
        @Override public void release() { callbacks = null; video.stopPlayback(); }
        @Override public boolean isPlaying() { return video.isPlaying(); }
        @Override public long currentPositionMs() { try { return Math.max(0L, video.getCurrentPosition()); } catch (Exception ignored) { return 0L; } }
        @Override public long durationMs() { try { int d = video.getDuration(); return d > 0 ? d : 0L; } catch (Exception ignored) { return 0L; } }
        @Override public void seekTo(long positionMs) { try { video.seekTo((int) Math.max(0L, positionMs)); } catch (Exception ignored) { } }
    }
}
