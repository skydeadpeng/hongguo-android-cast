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
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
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
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dedicated full-screen Media3 (ExoPlayer) player for TVBox VOD & cloud-drive streams.
 *  Supports HLS/DASH/RTSP/FLV/MKV/MP4, multi-audio/subtitle tracks, custom speed, 4 aspect ratios,
 *  intro/outro skip memory, line & parser switching, phone gestures, TV D-pad remote, external
 *  player fallback, and Phone DLNA / Browser casting. */
@UnstableApi
public final class TvBoxPlayerActivity extends Activity {
    private static final Map<String, JSONObject> LAUNCH_PAYLOADS = new ConcurrentHashMap<>();
    private static final String PREFS_FILE = "tvbox_player_prefs";
    private static final float[] SPEEDS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f};
    private static final String[] RATIO_LABELS = {"适应", "铺满", "16:9", "4:3"};
    private static final float[] SUBTITLE_SIZES_PHONE = {13f, 16f, 20f, 24f};
    private static final float[] SUBTITLE_SIZES_TV = {18f, 22f, 27f, 32f};
    private static final String[] SUBTITLE_SIZE_LABELS = {"小", "中", "大", "超大"};
    private static final int[] SUBTITLE_POS_DP = {36, 76, 118, 164};
    private static final String[] SUBTITLE_POS_LABELS = {"偏低", "标准", "偏高", "高位"};
    private static final int REQUEST_LOCAL_SUBTITLE = 9102;
    private static final int MAX_LOCAL_SUBTITLE_BYTES = 2 * 1024 * 1024;
    private static final float[] DANMAKU_SIZES_PHONE = {15f, 18f, 22f};
    private static final float[] DANMAKU_SIZES_TV = {20f, 24f, 28f};
    private static final String[] DANMAKU_SIZE_LABELS = {"小", "中", "大"};
    private static final int[] DANMAKU_ALPHAS = {150, 210, 250};
    private static final String[] DANMAKU_ALPHA_LABELS = {"淡", "适中", "清晰"};
    private static final long HUD_HIDE_DELAY_MS = 4500L;
    private static final long PERIODIC_SAVE_MS = 10_000L;
    private static volatile java.lang.ref.WeakReference<TvBoxPlayerActivity> activePlayerRef = new java.lang.ref.WeakReference<>(null);
    private static volatile DmrSnapshot latestDmrSnapshot = new DmrSnapshot("NO_MEDIA_PRESENT", "", "", 0L, 0L);

    static final class DmrSnapshot {
        final String state;
        final String uri;
        final String meta;
        final long positionMs;
        final long durationMs;

        DmrSnapshot(String state, String uri, String meta, long positionMs, long durationMs) {
            this.state = state;
            this.uri = uri == null ? "" : uri;
            this.meta = meta == null ? "" : meta;
            this.positionMs = Math.max(0L, positionMs);
            this.durationMs = Math.max(0L, durationMs);
        }
    }

    static DmrSnapshot dmrSnapshot() {
        return latestDmrSnapshot;
    }

    static void launchOrUpdateDmr(Context context, String title, String streamUrl, String didlMeta) {
        String cleanTitle = (title == null || title.trim().isEmpty()) ? "局域网 DLNA 投屏" : title.trim();
        latestDmrSnapshot = new DmrSnapshot("TRANSITIONING", streamUrl, didlMeta, 0L, 0L);
        TvBoxPlayerActivity act = activePlayerRef.get();
        if (act != null && !act.destroyed && !act.isFinishing() && "__dmr__".equals(act.siteKey)) {
            act.applyDmrNewStream(cleanTitle, streamUrl, didlMeta);
            return;
        }
        try {
            JSONObject payload = new JSONObject()
                .put("siteKey", "__dmr__")
                .put("siteName", "DLNA 投屏接收")
                .put("vodId", "")
                .put("vodName", cleanTitle)
                .put("dmrRawUri", streamUrl)
                .put("dmrMeta", didlMeta == null ? "" : didlMeta)
                .put("lines", new JSONArray().put(new JSONObject()
                    .put("flag", "DLNA")
                    .put("episodes", new JSONArray().put(new JSONObject().put("name", cleanTitle).put("url", streamUrl)))))
                .put("lineIndex", 0)
                .put("epIndex", 0);
            String launchId = stashLaunchPayload(payload);
            Intent intent = new Intent(context, TvBoxPlayerActivity.class)
                .putExtra("launchId", launchId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            UpdateInstallCheckpoint.playerLaunching();
            context.startActivity(intent);
        } catch (Exception ignored) {}
    }

    static void dmrPlay() {
        TvBoxPlayerActivity act = activePlayerRef.get();
        if (act != null && !act.destroyed && "__dmr__".equals(act.siteKey) && act.player != null) {
            act.player.play();
            act.updatePlayPauseLabel();
            act.publishDmrSnapshot(null);
        }
    }

    static void dmrPause() {
        TvBoxPlayerActivity act = activePlayerRef.get();
        if (act != null && !act.destroyed && "__dmr__".equals(act.siteKey) && act.player != null) {
            act.player.pause();
            act.updatePlayPauseLabel();
            act.publishDmrSnapshot("PAUSED_PLAYBACK");
        }
    }

    static void dmrStop() {
        DmrSnapshot prev = latestDmrSnapshot;
        latestDmrSnapshot = new DmrSnapshot("STOPPED", prev.uri, prev.meta, 0L, prev.durationMs);
        TvBoxPlayerActivity act = activePlayerRef.get();
        if (act != null && !act.destroyed && "__dmr__".equals(act.siteKey)) {
            if (act.player != null) act.player.stop();
            act.finish();
        }
    }

    static void dmrSeek(long positionMs) {
        TvBoxPlayerActivity act = activePlayerRef.get();
        if (act != null && !act.destroyed && "__dmr__".equals(act.siteKey) && act.player != null) {
            act.player.seekTo(Math.max(0L, positionMs));
            act.publishDmrSnapshot(null);
        }
    }

    static boolean pushLiveDanmaku(String url, String rawContent) {
        TvBoxPlayerActivity act = activePlayerRef.get();
        if (act == null || act.destroyed || act.isFinishing()) return false;
        act.receiveExternalDanmaku(url, rawContent);
        return true;
    }

    static String stashLaunchPayload(JSONObject payload) {
        if (LAUNCH_PAYLOADS.size() > 8) LAUNCH_PAYLOADS.clear();
        String id = UUID.randomUUID().toString();
        LAUNCH_PAYLOADS.put(id, payload);
        return id;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService resolverPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvbox-player-resolve");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService castDiscoverPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvbox-cast-discover");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService danmakuPool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvbox-danmaku");
        t.setDaemon(true);
        return t;
    });

    private TvBoxStore store;
    private TvBoxEngine engine;
    private ExoPlayer player;
    private SurfaceView surfaceView;
    private FrameLayout rootLayout;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout drawerPanel;
    private ListView drawerList;
    private TextView titleView;
    private TextView metaChip;
    private TextView summaryChip;
    private TextView subtitleView;
    private TextView osdToastView;
    private TextView timeView;
    private TextView statusHintView;
    private ProgressBar loadingSpinner;
    private SeekBar seekBar;
    private Button playPauseBtn;
    private Button speedBtn;
    private Button ratioBtn;
    private Button lineBtn;
    private Button parseBtn;
    private Button trackBtn;
    private Button danmakuBtn;
    private Button skipBtn;
    private Button sleepBtn;
    private Button lockBtn;
    private Button unlockBtn;
    private Button pipBtn;
    private Button infoBtn;
    private Button castBtn;
    private Button orientBtn;
    private DanmakuOverlay danmakuOverlay;
    private boolean danmakuEnabled = true;
    private int danmakuSizeIndex = 1;
    private int danmakuAlphaIndex = 1;
    private long danmakuOffsetMs = 0L;
    private List<DanmakuClient.Item> danmakuItems = new ArrayList<>();
    private Future<?> pendingDanmaku;
    private final PlayerSleepTimer sleepTimer = new PlayerSleepTimer();
    private boolean screenLocked = false;
    private boolean started = false;
    private boolean resumedActive = false;
    private boolean enteringPip = false;
    private Runnable hideUnlockTask;
    private LinearLayout castStatusBar;
    private TextView castStatusText;
    private Button castToggleBtn;
    private Button castPairBtn;

    private final PlayerGestures gestures = new PlayerGestures();
    private final NetworkSpeedMeter speedMeter = new NetworkSpeedMeter();
    private String loadingBaseMsg = "";
    private Runnable loadingSpeedTask;
    private Runnable longPressTask;
    private Runnable hudHideTask;
    private Runnable progressTickTask;

    private String siteKey = "";
    private String siteName = "";
    private String vodId = "";
    private String vodName = "TVBox 播放";
    private String vodPic = "";
    private String vodTypeName = "";
    private String vodYear = "";
    private String vodArea = "";
    private String vodRemarks = "";
    private String vodDirector = "";
    private String vodActor = "";
    private String vodContent = "";
    private JSONArray lines = new JSONArray();
    private int currentLineIdx = 0;
    private int currentEpIdx = 0;
    private String activeParseName = "";
    private int speedIndex = 2; // 1.0x
    private boolean boostActive = false;
    private int ratioMode = 0;
    private int subtitleSizeIndex = 1;
    private int subtitlePosIndex = 1;
    private long subtitleOffsetMs = 0L;
    private String localSubtitleRaw = "";
    private String localSubtitleFormat = "srt";
    private String localSubtitleName = "";
    private Runnable pendingCueTask; // 中
    private int videoWidth = 0;
    private int videoHeight = 0;
    private float videoPixelRatio = 1f;
    private boolean userForcedOrientation = false;
    private int safeLeft, safeTop, safeRight, safeBottom;
    private long pendingSeekMs = 0L;
    private long introSkipMs = 0L;
    private long outroSkipMs = 0L;
    private boolean outroTriggeredForCurrent = false;
    private boolean hudVisible = true;
    private boolean seekingByUser = false;
    private boolean destroyed = false;
    private boolean registeredLivePlayer = false;
    private boolean wasPlayingBeforePause = false;
    private long lastPeriodicSaveMs = 0L;
    private String rawLaunchPayloadJson = "";
    private String dmrRawUri = "";
    private String dmrMeta = "";
    private final Set<Integer> failedLineIndices = new HashSet<>();
    private int openGeneration = 0;
    private Future<?> pendingResolve;
    private TvBoxParserResolver.ResolvedStream currentStream;

    // Gesture state
    private long gestureSeekBaseMs = 0L;
    private long gestureSeekTargetMs = 0L;
    private float gestureStartBrightness = 0.5f;
    private int gestureStartVolume = 0;
    private int gestureMaxVolume = 15;

    // Phone casting services
    private DlnaCastService dlnaService;
    private BrowserCastService browserService;
    private boolean dlnaBound, browserBound;
    private boolean showBrowserPairWhenReady;
    private String lastCastErrorShown = "";
    private final DlnaCastService.Listener dlnaCastListener = snap -> main.post(() -> handleCastSnapshot(snap));
    private final BrowserCastService.Listener browserCastListener = snap -> main.post(() -> handleCastSnapshot(snap));
    private final ServiceConnection dlnaConn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed || !(binder instanceof DlnaCastService.LocalBinder)) return;
            dlnaService = ((DlnaCastService.LocalBinder) binder).service();
            dlnaService.addListener(dlnaCastListener);
            refreshCastBanner();
        }
        @Override public void onServiceDisconnected(ComponentName name) { dlnaService = null; }
    };
    private final ServiceConnection browserConn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed || !(binder instanceof BrowserCastService.LocalBinder)) return;
            browserService = ((BrowserCastService.LocalBinder) binder).service();
            browserService.addListener(browserCastListener);
            refreshCastBanner();
        }
        @Override public void onServiceDisconnected(ComponentName name) { browserService = null; }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PlayerActivity.enterLivePlayer();
        registeredLivePlayer = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        if (BuildConfig.IS_TV) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        }
        store = TvBoxStore.shared(this);
        engine = TvBoxEngine.shared(this);

        android.content.SharedPreferences prefs = getSharedPreferences(PREFS_FILE, MODE_PRIVATE);
        int savedSpeed = prefs.getInt("speedIndex", 2);
        speedIndex = (savedSpeed >= 0 && savedSpeed < SPEEDS.length) ? savedSpeed : 2;
        int savedRatio = prefs.getInt("ratioMode", 0);
        ratioMode = (savedRatio >= 0 && savedRatio < RATIO_LABELS.length) ? savedRatio : 0;
        int savedSub = prefs.getInt("subtitleSizeIndex", 1);
        subtitleSizeIndex = (savedSub >= 0 && savedSub < SUBTITLE_SIZE_LABELS.length) ? savedSub : 1;
        int savedSubPos = prefs.getInt("subtitlePosIndex", 1);
        subtitlePosIndex = (savedSubPos >= 0 && savedSubPos < SUBTITLE_POS_LABELS.length) ? savedSubPos : 1;
        danmakuEnabled = prefs.getBoolean("danmakuEnabled", true);
        int savedDmSize = prefs.getInt("danmakuSizeIndex", 1);
        danmakuSizeIndex = (savedDmSize >= 0 && savedDmSize < DANMAKU_SIZE_LABELS.length) ? savedDmSize : 1;
        int savedDmAlpha = prefs.getInt("danmakuAlphaIndex", 1);
        danmakuAlphaIndex = (savedDmAlpha >= 0 && savedDmAlpha < DANMAKU_ALPHA_LABELS.length) ? savedDmAlpha : 1;
        activePlayerRef = new java.lang.ref.WeakReference<>(this);

        if (!loadLaunchPayload(savedInstanceState)) {
            Toast.makeText(this, "播放参数已失效，请重新选择剧集", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        buildUi();
        enterFullscreen();
        initPlayer();
        if (!BuildConfig.IS_TV) bindCastServices();
        startCurrentEpisode(pendingSeekMs);
    }

    private boolean loadLaunchPayload(Bundle savedInstanceState) {
        JSONObject data = null;
        if (savedInstanceState != null) {
            String savedJson = savedInstanceState.getString("launchPayload", "");
            if (savedJson != null && !savedJson.isEmpty()) {
                try { data = new JSONObject(savedJson); } catch (Exception ignored) {}
            }
        }
        if (data == null) {
            String launchId = getIntent().getStringExtra("launchId");
            data = launchId == null ? null : LAUNCH_PAYLOADS.remove(launchId);
        }
        if (data == null) return false;
        rawLaunchPayloadJson = data.toString();
        siteKey = data.optString("siteKey", "");
        siteName = data.optString("siteName", siteKey);
        dmrRawUri = data.optString("dmrRawUri", "");
        dmrMeta = data.optString("dmrMeta", "");
        vodId = data.optString("vodId", "");
        vodName = data.optString("vodName", "TVBox 播放");
        vodPic = data.optString("vodPic", "");
        vodTypeName = data.optString("typeName", data.optString("type_name", "")).trim();
        vodYear = data.optString("vodYear", data.optString("vod_year", "")).trim();
        vodArea = data.optString("vodArea", data.optString("vod_area", "")).trim();
        vodRemarks = data.optString("vodRemarks", data.optString("vod_remarks", "")).trim();
        vodDirector = data.optString("vodDirector", data.optString("vod_director", "")).trim();
        vodActor = data.optString("vodActor", data.optString("vod_actor", "")).trim();
        vodContent = data.optString("vodContent", data.optString("vod_content", "")).trim();
        lines = data.optJSONArray("lines");
        if (lines == null) lines = new JSONArray();
        currentLineIdx = Math.max(0, Math.min(Math.max(0, lines.length() - 1), data.optInt("lineIndex", 0)));
        currentEpIdx = Math.max(0, data.optInt("epIndex", 0));
        activeParseName = data.optString("parseName", "");
        pendingSeekMs = Math.max(0L, data.optLong("resumeMs", 0L));
        if (savedInstanceState != null) {
            int savedLine = savedInstanceState.getInt("currentLineIdx", currentLineIdx);
            if (savedLine >= 0 && savedLine < lines.length()) currentLineIdx = savedLine;
            currentEpIdx = Math.max(0, savedInstanceState.getInt("currentEpIdx", currentEpIdx));
            activeParseName = savedInstanceState.getString("activeParseName", activeParseName);
            long savedResume = savedInstanceState.getLong("resumeMs", -1L);
            if (savedResume >= 0L) pendingSeekMs = savedResume;
        }

        // Restore intro/outro skip & resume position from isolated TvBoxStore history
        JSONObject hist = store.getHistoryItem(siteKey, vodId);
        if (hist != null) {
            introSkipMs = Math.max(0L, hist.optLong("introSkipMs", 0L));
            outroSkipMs = Math.max(0L, hist.optLong("outroSkipMs", 0L));
            if (pendingSeekMs == 0L && hist.optInt("epIndex", -1) == currentEpIdx
                && currentFlag().equals(hist.optString("flag", currentFlag()))) {
                long saved = hist.optLong("positionMs", 0L);
                long dur = hist.optLong("durationMs", 0L);
                if (saved > 3000L && (dur <= 0L || saved < dur - 8000L)) {
                    pendingSeekMs = saved;
                }
            }
        }
        return lines.length() > 0 && currentEpisodes().length() > 0;
    }

    private void buildUi() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.BLACK);
        rootLayout.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) {
                applyAspectRatio();
                updateOrientButtonLabel();
            }
        });
        if (Build.VERSION.SDK_INT >= 30) {
            rootLayout.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                safeLeft = Math.max(0, bars.left);
                safeTop = Math.max(0, bars.top);
                safeRight = Math.max(0, bars.right);
                safeBottom = Math.max(0, bars.bottom);
                applySafeInsets();
                return WindowInsets.CONSUMED;
            });
        } else if (Build.VERSION.SDK_INT >= 28) {
            rootLayout.setOnApplyWindowInsetsListener((view, insets) -> {
                DisplayCutout cutout = insets.getDisplayCutout();
                safeLeft = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetLeft());
                safeTop = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetTop());
                safeRight = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetRight());
                safeBottom = cutout == null ? 0 : Math.max(0, cutout.getSafeInsetBottom());
                applySafeInsets();
                return insets;
            });
        }

        surfaceView = new SurfaceView(this);
        FrameLayout.LayoutParams surfLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        surfLp.gravity = Gravity.CENTER;
        rootLayout.addView(surfaceView, surfLp);

        // Touch layer for phone gestures (tap to toggle HUD, double-tap pause, long-press 2x, swipe seek/bright/vol)
        View gestureOverlay = new View(this);
        gestureOverlay.setClickable(true);
        gestureOverlay.setFocusable(false);
        gestureOverlay.setOnTouchListener(this::handleTouch);
        rootLayout.addView(gestureOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Danmaku overlay (reuses native zero-dependency DanmakuOverlay)
        danmakuOverlay = new DanmakuOverlay(this, new DanmakuOverlay.Clock() {
            @Override public long position() {
                if (player == null) return 0L;
                return Math.max(0L, player.getCurrentPosition() + danmakuOffsetMs);
            }
            @Override public boolean playing() {
                return player != null && player.isPlaying() && !isCastingActive();
            }
        });
        applyDanmakuStyle();
        danmakuOverlay.enabled(danmakuEnabled);
        rootLayout.addView(danmakuOverlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Subtitle overlay
        subtitleView = new TextView(this);
        subtitleView.setTextColor(Color.WHITE);
        subtitleView.setTextSize(currentSubtitleTextSizeSp());
        subtitleView.setGravity(Gravity.CENTER);
        subtitleView.setPadding(dp(12), dp(5), dp(12), dp(5));
        subtitleView.setBackground(pillDrawable(0x99000000, dp(8)));
        subtitleView.setVisibility(View.GONE);
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        subLp.bottomMargin = dp(SUBTITLE_POS_DP[subtitlePosIndex]);
        subLp.leftMargin = dp(24);
        subLp.rightMargin = dp(24);
        rootLayout.addView(subtitleView, subLp);

        // Center loading & status box
        LinearLayout centerBox = new LinearLayout(this);
        centerBox.setOrientation(LinearLayout.VERTICAL);
        centerBox.setGravity(Gravity.CENTER);
        loadingSpinner = new ProgressBar(this);
        loadingSpinner.setIndeterminate(true);
        centerBox.addView(loadingSpinner);
        statusHintView = new TextView(this);
        statusHintView.setTextColor(0xFFEAECEF);
        statusHintView.setTextSize(14f);
        statusHintView.setPadding(dp(14), dp(8), dp(14), dp(8));
        statusHintView.setBackground(pillDrawable(0xAA101318, dp(10)));
        statusHintView.setGravity(Gravity.CENTER);
        centerBox.addView(statusHintView);
        FrameLayout.LayoutParams centerLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        centerLp.gravity = Gravity.CENTER;
        rootLayout.addView(centerBox, centerLp);

        // Center OSD toast (for brightness/volume/seek/2x boost feedback)
        osdToastView = new TextView(this);
        osdToastView.setTextColor(Color.WHITE);
        osdToastView.setTextSize(15f);
        osdToastView.setTypeface(null, Typeface.BOLD);
        osdToastView.setPadding(dp(16), dp(8), dp(16), dp(8));
        osdToastView.setBackground(pillDrawable(0xCC11141B, dp(18)));
        osdToastView.setVisibility(View.GONE);
        FrameLayout.LayoutParams osdLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        osdLp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
        osdLp.topMargin = dp(76);
        rootLayout.addView(osdToastView, osdLp);

        // Top HUD bar (soft gradient, roomy 2-tier layout so video title & info stay crisp even in portrait)
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setClickable(true);
        topBar.setPadding(dp(12), dp(12), dp(12), dp(16));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xE0000000, 0x88000000, 0x00000000}));

        LinearLayout topHeaderRow = new LinearLayout(this);
        topHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        topHeaderRow.setGravity(Gravity.CENTER_VERTICAL);

        Button backBtn = chipButton("返回", false);
        backBtn.setOnClickListener(v -> finish());
        topHeaderRow.addView(backBtn);

        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(BuildConfig.IS_TV ? 18f : 15f);
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(dp(10), 0, dp(8), 0);
        titleView.setOnClickListener(v -> showVideoInfoDialog());
        topHeaderRow.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        infoBtn = chipButton("详情", false);
        infoBtn.setOnClickListener(v -> showVideoInfoDialog());
        topHeaderRow.addView(infoBtn, marginStart(dp(6)));

        if (!BuildConfig.IS_TV) {
            if (PlayerPipHelper.isSupported(this)) {
                pipBtn = chipButton("小窗", false);
                pipBtn.setOnClickListener(v -> enterPipMode());
                topHeaderRow.addView(pipBtn, marginStart(dp(6)));
            }
            castBtn = chipButton("投屏", false);
            castBtn.setOnClickListener(v -> showCastMenu());
            topHeaderRow.addView(castBtn, marginStart(dp(6)));
        }
        topBar.addView(topHeaderRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Clickable video info strip right under the title row (stream resolution/codec + film metadata)
        LinearLayout infoStrip = new LinearLayout(this);
        infoStrip.setOrientation(LinearLayout.VERTICAL);
        infoStrip.setPadding(dp(4), dp(6), dp(4), 0);
        infoStrip.setOnClickListener(v -> showVideoInfoDialog());

        metaChip = new TextView(this);
        metaChip.setTextColor(0xFFD6DCE6);
        metaChip.setTextSize(BuildConfig.IS_TV ? 13.5f : 12f);
        metaChip.setSingleLine(true);
        metaChip.setEllipsize(TextUtils.TruncateAt.END);
        infoStrip.addView(metaChip);

        summaryChip = new TextView(this);
        summaryChip.setTextColor(0xFFAAB4C4);
        summaryChip.setTextSize(BuildConfig.IS_TV ? 13f : 11.5f);
        summaryChip.setSingleLine(true);
        summaryChip.setEllipsize(TextUtils.TruncateAt.END);
        summaryChip.setPadding(0, dp(2), 0, 0);
        summaryChip.setVisibility(View.GONE);
        infoStrip.addView(summaryChip);

        topBar.addView(infoStrip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP;
        rootLayout.addView(topBar, topLp);

        // Phone cast status bar
        castStatusBar = new LinearLayout(this);
        castStatusBar.setOrientation(LinearLayout.HORIZONTAL);
        castStatusBar.setGravity(Gravity.CENTER_VERTICAL);
        castStatusBar.setPadding(dp(10), dp(7), dp(10), dp(7));
        castStatusBar.setBackground(pillDrawable(0xEC161B26, dp(12)));
        castStatusBar.setVisibility(View.GONE);
        castStatusText = new TextView(this);
        castStatusText.setTextColor(Color.WHITE);
        castStatusText.setTextSize(12.5f);
        castStatusText.setMaxLines(2);
        castStatusText.setEllipsize(TextUtils.TruncateAt.END);
        castStatusBar.addView(castStatusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        castToggleBtn = chipButton("暂停", false);
        castToggleBtn.setOnClickListener(v -> toggleActiveCastPlayPause());
        castStatusBar.addView(castToggleBtn, marginStart(dp(6)));
        castPairBtn = chipButton("配对码", false);
        castPairBtn.setVisibility(View.GONE);
        castPairBtn.setOnClickListener(v -> showBrowserPairDialog());
        castStatusBar.addView(castPairBtn, marginStart(dp(6)));
        Button diagCastBtn = chipButton("诊断", false);
        diagCastBtn.setOnClickListener(v -> showCastDiagnostics());
        castStatusBar.addView(diagCastBtn, marginStart(dp(6)));
        Button stopCastBtn = chipButton("停止", true);
        stopCastBtn.setOnClickListener(v -> stopActiveCast());
        castStatusBar.addView(stopCastBtn, marginStart(dp(6)));
        FrameLayout.LayoutParams castLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        castLp.gravity = Gravity.TOP;
        castLp.topMargin = dp(64);
        castLp.leftMargin = dp(12);
        castLp.rightMargin = dp(12);
        rootLayout.addView(castStatusBar, castLp);

        // Bottom HUD bar (compact dark glass capsules matching Hongguo 0.12.96 style)
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setClickable(true);
        bottomBar.setPadding(dp(12), dp(16), dp(12), dp(12));
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xE8000000, 0x88000000, 0x00000000}));

        // Single-row progress bar + time + direct Fullscreen/Portrait button on phone
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seekBar = new SeekBar(this);
        seekBar.setMax(1000);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser) return;
                long dur = activeDurationMs();
                long target = (dur * progress) / 1000L;
                timeView.setText(formatTime(target) + " / " + formatTime(dur));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { seekingByUser = true; cancelHudHide(); }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                seekingByUser = false;
                long dur = activeDurationMs();
                if (dur > 0) {
                    long target = (dur * sb.getProgress()) / 1000L;
                    if (isCastingActive()) seekActiveCast(target);
                    else if (player != null) player.seekTo(target);
                }
                scheduleHudHide();
            }
        });
        seekRow.addView(seekBar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        timeView = new TextView(this);
        timeView.setText("00:00 / 00:00");
        timeView.setTextColor(0xFFE5E7EB);
        timeView.setTextSize(12f);
        timeView.setPadding(dp(8), 0, 0, 0);
        seekRow.addView(timeView);
        orientBtn = chipButton(BuildConfig.IS_TV ? "竖屏" : "全屏", false);
        orientBtn.setOnClickListener(v -> toggleOrientation());
        seekRow.addView(orientBtn, marginStart(dp(8)));
        bottomBar.addView(seekRow);

        // Primary controls row
        LinearLayout primaryRow = new LinearLayout(this);
        primaryRow.setOrientation(LinearLayout.HORIZONTAL);
        primaryRow.setGravity(Gravity.CENTER_VERTICAL);
        primaryRow.setPadding(0, dp(6), 0, dp(6));

        Button prevBtn = chipButton("上一集", false);
        prevBtn.setOnClickListener(v -> playPrevEpisode());
        primaryRow.addView(prevBtn);

        playPauseBtn = chipButton("暂停", true);
        playPauseBtn.setOnClickListener(v -> togglePlayPause());
        primaryRow.addView(playPauseBtn, marginStart(dp(6)));

        Button nextBtn = chipButton("下一集", false);
        nextBtn.setOnClickListener(v -> playNextEpisode());
        primaryRow.addView(nextBtn, marginStart(dp(6)));

        Button epBtn = chipButton("选集", false);
        epBtn.setOnClickListener(v -> toggleDrawer(true));
        primaryRow.addView(epBtn, marginStart(dp(6)));

        lineBtn = chipButton("线路", false);
        lineBtn.setOnClickListener(v -> showLinePicker());
        primaryRow.addView(lineBtn, marginStart(dp(6)));

        HorizontalScrollView primaryScroll = new HorizontalScrollView(this);
        primaryScroll.setHorizontalScrollBarEnabled(false);
        primaryScroll.addView(primaryRow);
        bottomBar.addView(primaryScroll);

        // Secondary feature chips row
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);

        speedBtn = chipButton(SPEEDS[speedIndex] + "x", false);
        speedBtn.setOnClickListener(v -> cycleSpeed());
        chipRow.addView(speedBtn);

        ratioBtn = chipButton(RATIO_LABELS[ratioMode], false);
        ratioBtn.setOnClickListener(v -> cycleRatio());
        chipRow.addView(ratioBtn, marginStart(dp(6)));

        trackBtn = chipButton("音轨/字幕", false);
        trackBtn.setOnClickListener(v -> showTrackPicker());
        chipRow.addView(trackBtn, marginStart(dp(6)));

        danmakuBtn = chipButton(danmakuEnabled ? "弹幕 开" : "弹幕 关", false);
        danmakuBtn.setOnClickListener(v -> showDanmakuDialog());
        chipRow.addView(danmakuBtn, marginStart(dp(6)));

        parseBtn = chipButton("解析", false);
        parseBtn.setOnClickListener(v -> showParsePicker());
        chipRow.addView(parseBtn, marginStart(dp(6)));

        skipBtn = chipButton("片头/尾", false);
        skipBtn.setOnClickListener(v -> showSkipDialog());
        chipRow.addView(skipBtn, marginStart(dp(6)));

        sleepBtn = chipButton("定时", false);
        sleepBtn.setOnClickListener(v -> showSleepDialog());
        chipRow.addView(sleepBtn, marginStart(dp(6)));

        if (!BuildConfig.IS_TV) {
            lockBtn = chipButton("锁屏", false);
            lockBtn.setOnClickListener(v -> setScreenLocked(true));
            chipRow.addView(lockBtn, marginStart(dp(6)));
        }

        Button extBtn = chipButton("外播", false);
        extBtn.setOnClickListener(v -> openInExternalPlayer());
        chipRow.addView(extBtn, marginStart(dp(6)));

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.addView(chipRow);
        bottomBar.addView(chipScroll);

        FrameLayout.LayoutParams botLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        botLp.gravity = Gravity.BOTTOM;
        rootLayout.addView(bottomBar, botLp);

        // Right-side translucent episode drawer
        drawerPanel = new LinearLayout(this);
        drawerPanel.setOrientation(LinearLayout.VERTICAL);
        drawerPanel.setBackgroundColor(0xEB14171F);
        drawerPanel.setPadding(dp(12), dp(14), dp(12), dp(14));
        drawerPanel.setVisibility(View.GONE);
        LinearLayout drawerHeader = new LinearLayout(this);
        drawerHeader.setOrientation(LinearLayout.HORIZONTAL);
        drawerHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView drawerTitle = new TextView(this);
        drawerTitle.setText("选集列表");
        drawerTitle.setTextColor(Color.WHITE);
        drawerTitle.setTextSize(16f);
        drawerTitle.setTypeface(null, Typeface.BOLD);
        drawerHeader.addView(drawerTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button closeDrawerBtn = chipButton("关闭", false);
        closeDrawerBtn.setOnClickListener(v -> toggleDrawer(false));
        drawerHeader.addView(closeDrawerBtn);
        drawerPanel.addView(drawerHeader);

        drawerList = new ListView(this);
        drawerList.setDividerHeight(dp(4));
        drawerList.setOnItemClickListener((parent, view, pos, id) -> {
            toggleDrawer(false);
            if (pos != currentEpIdx) {
                failedLineIndices.clear();
                currentEpIdx = pos;
                startCurrentEpisode(0L);
            }
        });
        drawerPanel.addView(drawerList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        FrameLayout.LayoutParams drLp = new FrameLayout.LayoutParams(dp(280), ViewGroup.LayoutParams.MATCH_PARENT);
        drLp.gravity = Gravity.END;
        rootLayout.addView(drawerPanel, drLp);

        if (!BuildConfig.IS_TV) {
            unlockBtn = chipButton("已锁屏 · 点击解锁", true);
            unlockBtn.setVisibility(View.GONE);
            unlockBtn.setOnClickListener(v -> setScreenLocked(false));
            FrameLayout.LayoutParams uLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            uLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
            uLp.leftMargin = dp(18);
            rootLayout.addView(unlockBtn, uLp);
        }

        setContentView(rootLayout);
        applySafeInsets();
        updateOrientButtonLabel();
        refreshHeaderLabels();
        if (Build.VERSION.SDK_INT >= 28) rootLayout.requestApplyInsets();
    }

    private void initPlayer() {
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
        DefaultTrackSelector trackSelector = new DefaultTrackSelector(this);
        trackSelector.setParameters(
            trackSelector.buildUponParameters()
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setExceedAudioConstraintsIfNecessary(true)
                .setExceedVideoConstraintsIfNecessary(true)
        );
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 45_000, 1_200, 2_500)
            .build();
        OkHttpDataSource.Factory httpFactory = new OkHttpDataSource.Factory(TvBoxHttp.playerHttpClient())
            .setUserAgent(TvBoxHttp.BROWSER_UA);
        DefaultDataSource.Factory dataSourceFactory = new DefaultDataSource.Factory(this, httpFactory);
        DefaultMediaSourceFactory msFactory = new DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory);
        player = new ExoPlayer.Builder(this, renderers)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(msFactory)
            .build();
        player.setVideoSurfaceView(surfaceView);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (destroyed) return;
                if (state == Player.STATE_BUFFERING) {
                    showLoading("正在缓冲…");
                } else if (state == Player.STATE_READY) {
                    hideLoading();
                    if (introSkipMs > 0 && player.getCurrentPosition() < introSkipMs - 1000L && player.getDuration() > introSkipMs + 10_000L) {
                        player.seekTo(introSkipMs);
                        showOsd("已跳过片头 " + formatTime(introSkipMs));
                    }
                    updatePlayPauseLabel();
                    scheduleHudHide();
                } else if (state == Player.STATE_ENDED) {
                    saveCurrentProgress(true);
                    if (sleepTimer.consumeEndOfEpisode()) {
                        updateSleepButton();
                        setHudVisible(true);
                        updatePlayPauseLabel();
                        showOsd("本集已播完，定时暂停生效");
                        Toast.makeText(TvBoxPlayerActivity.this, "本集已播完，已按定时暂停", Toast.LENGTH_LONG).show();
                    } else if (currentEpIdx + 1 < currentEpisodes().length()) {
                        showOsd("即将连播下一集");
                        playNextEpisode();
                    } else {
                        setHudVisible(true);
                        updatePlayPauseLabel();
                    }
                    publishDmrSnapshot("STOPPED");
                }
            }

            @Override public void onIsPlayingChanged(boolean isPlaying) {
                updatePlayPauseLabel();
                if (isPlaying) scheduleHudHide();
                else cancelHudHide();
                publishDmrSnapshot(null);
            }

            @Override public void onVideoSizeChanged(VideoSize videoSize) {
                videoWidth = videoSize.width;
                videoHeight = videoSize.height;
                videoPixelRatio = (videoSize.pixelWidthHeightRatio > 0f && Float.isFinite(videoSize.pixelWidthHeightRatio))
                    ? videoSize.pixelWidthHeightRatio : 1f;
                if (!BuildConfig.IS_TV && !userForcedOrientation
                        && !PlayerPipHelper.isInPip(TvBoxPlayerActivity.this) && !enteringPip
                        && videoWidth > 0 && videoHeight > 0) {
                    float effW = videoWidth * videoPixelRatio;
                    if (effW > videoHeight * 1.12f && !isLandscape()) {
                        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    }
                }
                applyAspectRatio();
                PlayerPipHelper.updateAspectRatio(TvBoxPlayerActivity.this, videoWidth, videoHeight);
                refreshHeaderLabels();
            }

            @Override public void onTracksChanged(Tracks tracks) {
                refreshHeaderLabels();
            }

            @Override public void onCues(CueGroup cueGroup) {
                if (pendingCueTask != null) {
                    main.removeCallbacks(pendingCueTask);
                    pendingCueTask = null;
                }
                final StringBuilder sb = new StringBuilder();
                if (cueGroup != null && !cueGroup.cues.isEmpty()) {
                    for (Cue c : cueGroup.cues) {
                        if (c.text != null && c.text.length() > 0) {
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(c.text);
                        }
                    }
                }
                final String cueText = sb.toString();
                Runnable applyCue = () -> {
                    if (destroyed || subtitleView == null) return;
                    if (cueText.isEmpty()) {
                        subtitleView.setVisibility(View.GONE);
                    } else {
                        subtitleView.setText(cueText);
                        subtitleView.setVisibility(View.VISIBLE);
                    }
                };
                // Local external subtitles already bake subtitleOffsetMs into shifted timestamps.
                if (localSubtitleRaw.isEmpty() && subtitleOffsetMs > 0L && !cueText.isEmpty()) {
                    pendingCueTask = applyCue;
                    main.postDelayed(applyCue, subtitleOffsetMs);
                } else {
                    applyCue.run();
                }
            }

            @Override public void onPlayerError(PlaybackException error) {
                if (destroyed) return;
                hideLoading();
                String errText = error.getMessage() == null ? error.getErrorCodeName() : error.getMessage();
                long keepPos = player == null ? pendingSeekMs : Math.max(pendingSeekMs, Math.max(0L, player.getCurrentPosition()));
                if (tryAutoFailoverLine("播放出错", keepPos)) return;
                setHudVisible(true);
                String msg = "Media3 播放出错：" + errText;
                statusHintView.setText(msg + "\n可尝试底栏切换「线路」「解析」或点击「外播」");
                statusHintView.setVisibility(View.VISIBLE);
            }
        });

        progressTickTask = new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                updateProgressUi();
                main.postDelayed(this, 500L);
            }
        };
        main.post(progressTickTask);
    }

    private void startCurrentEpisode(long seekMs) {
        JSONArray eps = currentEpisodes();
        if (eps.length() == 0) return;
        currentEpIdx = Math.max(0, Math.min(eps.length() - 1, currentEpIdx));
        JSONObject ep = eps.optJSONObject(currentEpIdx);
        if (ep == null) return;
        String flag = currentFlag();
        String epUrl = ep.optString("url", "");
        outroTriggeredForCurrent = false;
        currentStream = null;
        localSubtitleRaw = "";
        localSubtitleName = "";
        subtitleOffsetMs = 0L;
        if (pendingCueTask != null) {
            main.removeCallbacks(pendingCueTask);
            pendingCueTask = null;
        }
        if (subtitleView != null) subtitleView.setVisibility(View.GONE);
        videoWidth = 0;
        videoHeight = 0;
        videoPixelRatio = 1f;
        if (surfaceView != null) {
            FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
            if (slp != null) {
                slp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                slp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                slp.gravity = Gravity.CENTER;
                surfaceView.setLayoutParams(slp);
            }
        }
        refreshHeaderLabels();
        refreshDrawerList();
        showLoading("正在解析播放地址…");

        if (player != null) {
            player.stop();
            player.clearMediaItems();
        }
        if (pendingResolve != null) pendingResolve.cancel(true);
        final int gen = ++openGeneration;
        pendingResolve = resolverPool.submit(() -> {
            try {
                TvBoxParserResolver.ResolvedStream resolved = engine.resolvePlay(siteKey, flag, epUrl, activeParseName);
                main.post(() -> {
                    if (destroyed || gen != openGeneration) return;
                    currentStream = resolved;
                    refreshHeaderLabels();
                    startExoMedia(resolved, seekMs);
                    loadDanmakuForCurrent(gen, resolved);
                });
            } catch (Throwable err) {
                if (err instanceof OutOfMemoryError) throw (OutOfMemoryError) err;
                final String reason = TvUi.message(err);
                main.post(() -> {
                    if (destroyed || gen != openGeneration) return;
                    hideLoading();
                    if (tryAutoFailoverLine("解析失败", seekMs)) return;
                    setHudVisible(true);
                    statusHintView.setText("解析失败：" + (reason.isEmpty() ? "无法获取流地址" : reason)
                        + "\n可点击底栏「线路」「解析」或「外播」切换重试");
                    statusHintView.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    private void startExoMedia(TvBoxParserResolver.ResolvedStream resolved, long seekMs) {
        if (player == null || resolved == null) return;
        MediaItem.Builder mb = new MediaItem.Builder().setUri(Uri.parse(resolved.playbackUrl));
        String lowerUrl = resolved.playbackUrl == null ? "" : resolved.playbackUrl.toLowerCase(Locale.ROOT);
        if (lowerUrl.endsWith(".m3u8")) {
            mb.setMimeType(MimeTypes.APPLICATION_M3U8);
        } else if (lowerUrl.endsWith(".mpd")) {
            mb.setMimeType(MimeTypes.APPLICATION_MPD);
        }
        List<MediaItem.SubtitleConfiguration> subs = new ArrayList<>();
        if (localSubtitleRaw != null && !localSubtitleRaw.isEmpty()) {
            File localFile = writeShiftedLocalSubtitle();
            if (localFile != null) {
                String mime = guessSubtitleMime(localFile.getName(), localSubtitleFormat);
                subs.add(new MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(localFile))
                    .setMimeType(mime)
                    .setLanguage("zh")
                    .setLabel(localSubtitleName.isEmpty() ? "本地外挂字幕" : ("本地：" + localSubtitleName))
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT | C.SELECTION_FLAG_FORCED)
                    .build());
            }
        }
        if (resolved.subtitles != null && !resolved.subtitles.isEmpty()) {
            for (TvBoxParserResolver.SubtitleTrack t : resolved.subtitles) {
                String mime = guessSubtitleMime(t.url, t.format);
                subs.add(new MediaItem.SubtitleConfiguration.Builder(Uri.parse(t.url))
                    .setMimeType(mime)
                    .setLanguage(t.lang)
                    .setLabel(t.name)
                    .setSelectionFlags(localSubtitleRaw.isEmpty() ? C.SELECTION_FLAG_DEFAULT : 0)
                    .build());
            }
        }
        if (!subs.isEmpty()) {
            mb.setSubtitleConfigurations(subs);
        }
        player.setMediaItem(mb.build());
        player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
        player.prepare();
        if (seekMs > 0L) player.seekTo(seekMs);
        boolean shouldPlay = PlayerPipHelper.isVideoPlaybackForeground(
            resumedActive, started, PlayerPipHelper.isInPip(this), enteringPip);
        if (!shouldPlay) wasPlayingBeforePause = true;
        player.setPlayWhenReady(shouldPlay);
    }

    private static String guessSubtitleMime(String url, String fmt) {
        String s = ((fmt == null ? "" : fmt) + " " + (url == null ? "" : url)).toLowerCase(Locale.ROOT);
        if (s.contains("vtt")) return MimeTypes.TEXT_VTT;
        if (s.contains("ass") || s.contains("ssa")) return MimeTypes.TEXT_SSA;
        return MimeTypes.APPLICATION_SUBRIP;
    }

    private boolean tryAutoFailoverLine(String reason, long keepPosMs) {
        if (destroyed || isCastingActive() || lines == null || lines.length() <= 1) return false;
        failedLineIndices.add(currentLineIdx);
        for (int step = 1; step < lines.length(); step++) {
            int candidate = (currentLineIdx + step) % lines.length();
            if (failedLineIndices.contains(candidate)) continue;
            JSONObject ln = lines.optJSONObject(candidate);
            JSONArray eps = ln == null ? null : ln.optJSONArray("episodes");
            if (eps == null || eps.length() == 0) continue;
            String oldFlag = currentFlag();
            currentLineIdx = candidate;
            if (currentEpIdx >= eps.length()) currentEpIdx = eps.length() - 1;
            String newFlag = currentFlag();
            showOsd(reason + "（" + (oldFlag.isEmpty() ? ("线路" + (candidate)) : oldFlag) + "），自动切至 " + (newFlag.isEmpty() ? ("线路" + (candidate + 1)) : newFlag));
            startCurrentEpisode(Math.max(0L, keepPosMs));
            return true;
        }
        return false;
    }

    private void updateProgressUi() {
        long now = SystemClock.elapsedRealtime();
        if (sleepTimer.isActive()) {
            if (sleepTimer.consumeIfExpired(now)) {
                updateSleepButton();
                saveCurrentProgress(false);
                if (isCastingActive()) {
                    if (dlnaService != null && dlnaService.snapshot().active) dlnaService.pause();
                    else if (browserService != null && browserService.snapshot().active) browserService.pause();
                } else if (player != null) {
                    player.pause();
                }
                setHudVisible(true);
                updatePlayPauseLabel();
                showOsd("定时时间到，已自动暂停");
                Toast.makeText(this, "定时时间到，已自动暂停", Toast.LENGTH_LONG).show();
            } else {
                updateSleepButton();
            }
        }
        if (isCastingActive()) {
            DlnaSession.Snapshot snap = activeCastSnapshot();
            if (snap != null && !seekingByUser) {
                long pos = Math.max(0L, snap.positionMs);
                long dur = Math.max(0L, snap.durationMs);
                if (dur > 0) seekBar.setProgress((int) Math.min(1000L, (pos * 1000L) / dur));
                timeView.setText(formatTime(pos) + " / " + formatTime(dur));
            }
            return;
        }
        if (player == null) return;
        long pos = Math.max(0L, player.getCurrentPosition());
        long dur = Math.max(0L, player.getDuration());
        if (!seekingByUser) {
            if (dur > 0) seekBar.setProgress((int) Math.min(1000L, (pos * 1000L) / dur));
            timeView.setText(formatTime(pos) + " / " + formatTime(dur));
        }
        publishDmrSnapshot(null);
        if (player.isPlaying() && pos > 0L) {
            if (danmakuOverlay != null && danmakuEnabled && !danmakuItems.isEmpty()) {
                danmakuOverlay.pulse();
            }
            if (now - lastPeriodicSaveMs >= PERIODIC_SAVE_MS) {
                lastPeriodicSaveMs = now;
                saveCurrentProgress(false);
            }
        }
        // Auto skip outro into next episode
        if (!outroTriggeredForCurrent && outroSkipMs > 0L && dur > outroSkipMs + 15_000L
            && pos >= dur - outroSkipMs && player.isPlaying() && currentEpIdx + 1 < currentEpisodes().length()) {
            outroTriggeredForCurrent = true;
            if (sleepTimer.consumeEndOfEpisode()) {
                updateSleepButton();
                saveCurrentProgress(true);
                player.pause();
                setHudVisible(true);
                updatePlayPauseLabel();
                showOsd("到达片尾，已按定时暂停");
            } else {
                showOsd("已跳过片尾，自动连播下一集");
                playNextEpisode();
            }
        }
    }

    private void applyDmrNewStream(String cleanTitle, String streamUrl, String didlMeta) {
        try {
            this.vodName = cleanTitle;
            this.dmrRawUri = streamUrl == null ? "" : streamUrl;
            this.dmrMeta = didlMeta == null ? "" : didlMeta;
            this.lines = new JSONArray().put(new JSONObject()
                .put("flag", "DLNA")
                .put("episodes", new JSONArray().put(new JSONObject().put("name", cleanTitle).put("url", streamUrl))));
            this.currentLineIdx = 0;
            this.currentEpIdx = 0;
            this.pendingSeekMs = 0L;
            setHudVisible(false);
            startCurrentEpisode(0L);
        } catch (Exception ignored) {}
    }

    private void publishDmrSnapshot(String forcedState) {
        if (!"__dmr__".equals(siteKey) || dmrRawUri.isEmpty()) return;
        long pos = 0L;
        long dur = 0L;
        String st = forcedState;
        if (player != null) {
            pos = Math.max(0L, player.getCurrentPosition());
            long rawDur = player.getDuration();
            dur = rawDur == C.TIME_UNSET ? 0L : Math.max(0L, rawDur);
            if ("STOPPED".equals(forcedState) && dur > 0L) {
                pos = dur;
            }
            if (st == null) {
                int ps = player.getPlaybackState();
                if (ps == Player.STATE_ENDED) {
                    st = "STOPPED";
                    if (dur > 0L) pos = dur;
                } else if (ps == Player.STATE_BUFFERING && pos == 0L) {
                    st = "TRANSITIONING";
                } else if (player.isPlaying()) {
                    st = "PLAYING";
                } else if (ps == Player.STATE_READY) {
                    st = "PAUSED_PLAYBACK";
                } else {
                    st = "TRANSITIONING";
                }
            }
        } else if (st == null) {
            st = "STOPPED";
        }
        latestDmrSnapshot = new DmrSnapshot(st, dmrRawUri, dmrMeta, pos, dur);
    }

    private void saveCurrentProgress(boolean finished) {
        if ("__dmr__".equals(siteKey) || vodId.isEmpty() || siteKey.isEmpty() || player == null) return;
        long pos = finished ? 0L : Math.max(0L, player.getCurrentPosition());
        long rawDur = player.getDuration();
        long dur = rawDur == C.TIME_UNSET ? 0L : Math.max(0L, rawDur);
        if (!finished) {
            // Do not wipe saved resume progress to 0 if paused/exited before stream preparation completes.
            if (pos <= 0L && pendingSeekMs > 0L) pos = pendingSeekMs;
            if (pos <= 0L && dur <= 0L && player.getPlaybackState() == Player.STATE_IDLE) return;
        }
        JSONObject ep = currentEpisodes().optJSONObject(currentEpIdx);
        String epName = ep == null ? ("第" + (currentEpIdx + 1) + "集") : ep.optString("name", "第" + (currentEpIdx + 1) + "集");
        try {
            store.recordHistory(new JSONObject()
                .put("siteKey", siteKey)
                .put("siteName", siteName)
                .put("vodId", vodId)
                .put("vodName", vodName)
                .put("vodPic", vodPic)
                .put("flag", currentFlag())
                .put("epName", epName)
                .put("epIndex", currentEpIdx)
                .put("positionMs", pos)
                .put("durationMs", dur)
                .put("introSkipMs", introSkipMs)
                .put("outroSkipMs", outroSkipMs));
        } catch (Exception ignored) {}
    }

    // ---- Gestures & Remote Keys ----

    private boolean handleTouch(View view, MotionEvent ev) {
        if (PlayerPipHelper.isInPip(this)) return false;
        if (screenLocked) {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                if (unlockBtn != null && unlockBtn.getVisibility() == View.VISIBLE) hideUnlockButton();
                else showUnlockButtonBriefly();
            }
            return true;
        }
        if (drawerPanel.getVisibility() == View.VISIBLE) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) toggleDrawer(false);
            return true;
        }
        if (BuildConfig.IS_TV) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) return true;
            if (act == MotionEvent.ACTION_UP) {
                setHudVisible(!hudVisible);
                return true;
            }
            return false;
        }
        int action = ev.getActionMasked();
        float density = getResources().getDisplayMetrics().density;
        float width = view.getWidth();
        float height = Math.max(1f, view.getHeight());

        if (action == MotionEvent.ACTION_DOWN) {
            gestures.onDown(ev.getX(), ev.getY());
            gestureSeekBaseMs = player == null ? 0L : Math.max(0L, player.getCurrentPosition());
            gestureSeekTargetMs = gestureSeekBaseMs;
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            gestureStartBrightness = lp.screenBrightness >= 0f ? lp.screenBrightness : 0.5f;
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) {
                gestureMaxVolume = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                gestureStartVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            }
            cancelLongPress();
            longPressTask = () -> {
                if (gestures.tryStartBoost() && player != null && player.isPlaying()) {
                    boostActive = true;
                    player.setPlaybackParameters(new PlaybackParameters(2.0f));
                    showOsd("2.0× 倍速播放中");
                }
            };
            main.postDelayed(longPressTask, PlayerGestures.LONG_PRESS_MS);
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            int mode = gestures.onMove(ev.getX(), ev.getY(), width, density);
            if (mode != PlayerGestures.MODE_NONE && mode != PlayerGestures.MODE_BOOST) cancelLongPress();
            if (mode == PlayerGestures.MODE_SEEK && player != null) {
                long dur = Math.max(0L, player.getDuration());
                long delta = (long) ((gestures.deltaX(ev.getX()) / Math.max(1f, width)) * Math.min(180_000L, Math.max(60_000L, dur / 3)));
                gestureSeekTargetMs = Math.max(0L, Math.min(dur > 0 ? dur : Long.MAX_VALUE, gestureSeekBaseMs + delta));
                showOsd("进度 " + formatTime(gestureSeekTargetMs) + (dur > 0 ? " / " + formatTime(dur) : ""));
            } else if (mode == PlayerGestures.MODE_BRIGHTNESS) {
                float delta = -gestures.deltaY(ev.getY()) / (height * 0.7f);
                float next = Math.max(0.05f, Math.min(1.0f, gestureStartBrightness + delta));
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = next;
                getWindow().setAttributes(lp);
                showOsd("亮度 " + Math.round(next * 100) + "%");
            } else if (mode == PlayerGestures.MODE_VOLUME) {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null) {
                    float delta = -gestures.deltaY(ev.getY()) / (height * 0.65f);
                    int next = Math.max(0, Math.min(gestureMaxVolume, Math.round(gestureStartVolume + delta * gestureMaxVolume)));
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
                    showOsd("音量 " + Math.round((next * 100f) / gestureMaxVolume) + "%");
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            cancelLongPress();
            int up = action == MotionEvent.ACTION_UP
                ? gestures.onUp(ev.getX(), ev.getY(), density, SystemClock.uptimeMillis())
                : gestures.onCancel();
            if (up == PlayerGestures.UP_BOOST_END && boostActive) {
                boostActive = false;
                if (player != null) player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
                hideOsd();
            } else if (up == PlayerGestures.UP_SEEK_COMMIT) {
                if (player != null) player.seekTo(gestureSeekTargetMs);
                hideOsdDelayed();
            } else if (up == PlayerGestures.UP_LEVEL_END) {
                hideOsdDelayed();
            } else if (up == PlayerGestures.UP_SINGLE_TAP) {
                setHudVisible(!hudVisible);
            } else if (up == PlayerGestures.UP_DOUBLE_TAP) {
                togglePlayPause();
                showOsd(player != null && player.isPlaying() ? "继续播放" : "已暂停");
            } else if (up == PlayerGestures.UP_EPISODE_NEXT) {
                playNextEpisode();
            } else if (up == PlayerGestures.UP_EPISODE_PREV) {
                playPrevEpisode();
            }
            return true;
        }
        return false;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (screenLocked) { setScreenLocked(false); return true; }
                if (drawerPanel.getVisibility() == View.VISIBLE) { toggleDrawer(false); return true; }
                if (hudVisible) { setHudVisible(false); return true; }
                finish();
                return true;
            }
            if (drawerPanel.getVisibility() == View.VISIBLE) {
                return super.dispatchKeyEvent(event);
            }
            if (!hudVisible) {
                if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    togglePlayPause();
                    setHudVisible(true);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                    seekRelative(10_000L);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                    seekRelative(-10_000L);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_INFO) {
                    setHudVisible(true);
                    playPauseBtn.requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MENU) {
                    toggleDrawer(true);
                    return true;
                }
            } else {
                scheduleHudHide();
                if (code == KeyEvent.KEYCODE_MENU) {
                    showTrackPicker();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ---- Controls & Pickers ----

    private void togglePlayPause() {
        if (isCastingActive()) {
            toggleActiveCastPlayPause();
            return;
        }
        if (player == null) return;
        if (player.isPlaying()) player.pause();
        else player.play();
        updatePlayPauseLabel();
    }

    private DlnaSession.Snapshot activeCastSnapshot() {
        if (dlnaService != null && dlnaService.snapshot().active) return dlnaService.snapshot();
        if (browserService != null && browserService.snapshot().active) return browserService.snapshot();
        return null;
    }

    private long activeDurationMs() {
        if (isCastingActive()) {
            DlnaSession.Snapshot snap = activeCastSnapshot();
            return snap == null ? 0L : Math.max(0L, snap.durationMs);
        }
        return player == null ? 0L : Math.max(0L, player.getDuration());
    }

    private long activePositionMs() {
        if (isCastingActive()) {
            DlnaSession.Snapshot snap = activeCastSnapshot();
            return snap == null ? 0L : Math.max(0L, snap.positionMs);
        }
        return player == null ? 0L : Math.max(0L, player.getCurrentPosition());
    }

    private void seekActiveCast(long targetMs) {
        long clamped = Math.max(0L, targetMs);
        if (dlnaService != null && dlnaService.snapshot().active) {
            dlnaService.seek(clamped);
        } else if (browserService != null && browserService.snapshot().active) {
            browserService.seek(clamped);
        }
    }

    private void seekRelative(long deltaMs) {
        if (isCastingActive()) {
            long dur = activeDurationMs();
            long target = Math.max(0L, Math.min(dur > 0 ? dur : Long.MAX_VALUE, activePositionMs() + deltaMs));
            seekActiveCast(target);
            showOsd((deltaMs > 0 ? "投屏快进 " : "投屏快退 ") + formatTime(target));
            return;
        }
        if (player == null) return;
        long dur = Math.max(0L, player.getDuration());
        long target = Math.max(0L, Math.min(dur > 0 ? dur : Long.MAX_VALUE, player.getCurrentPosition() + deltaMs));
        player.seekTo(target);
        showOsd((deltaMs > 0 ? "快进 " : "快退 ") + formatTime(target));
    }

    private void playNextEpisode() {
        if (dlnaService != null && dlnaService.snapshot().active) {
            dlnaService.select(dlnaService.snapshot().current + 1);
            return;
        }
        if (browserService != null && browserService.snapshot().active) {
            browserService.select(browserService.snapshot().current + 1);
            return;
        }
        if (currentEpIdx + 1 >= currentEpisodes().length()) {
            showOsd("已是最后一集");
            return;
        }
        saveCurrentProgress(false);
        failedLineIndices.clear();
        currentEpIdx++;
        startCurrentEpisode(0L);
    }

    private void playPrevEpisode() {
        if (dlnaService != null && dlnaService.snapshot().active) {
            dlnaService.select(dlnaService.snapshot().current - 1);
            return;
        }
        if (browserService != null && browserService.snapshot().active) {
            browserService.select(browserService.snapshot().current - 1);
            return;
        }
        if (currentEpIdx <= 0) {
            showOsd("已是第一集");
            return;
        }
        saveCurrentProgress(false);
        failedLineIndices.clear();
        currentEpIdx--;
        startCurrentEpisode(0L);
    }

    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.length;
        getSharedPreferences(PREFS_FILE, MODE_PRIVATE).edit().putInt("speedIndex", speedIndex).apply();
        float spd = SPEEDS[speedIndex];
        speedBtn.setText(spd + "x");
        if (player != null) player.setPlaybackParameters(new PlaybackParameters(spd));
        showOsd("倍速 " + spd + "x");
        scheduleHudHide();
    }

    private void cycleRatio() {
        ratioMode = (ratioMode + 1) % RATIO_LABELS.length;
        getSharedPreferences(PREFS_FILE, MODE_PRIVATE).edit().putInt("ratioMode", ratioMode).apply();
        ratioBtn.setText(RATIO_LABELS[ratioMode]);
        applyAspectRatio();
        showOsd("画面比例：" + RATIO_LABELS[ratioMode]);
        scheduleHudHide();
    }

    private void applyAspectRatio() {
        if (rootLayout == null || surfaceView == null) return;
        int rw = rootLayout.getWidth();
        int rh = rootLayout.getHeight();
        if (rw <= 0 || rh <= 0) return;
        int[] sz = PlayerGestures.computeSurfaceSize(rw, rh, videoWidth, videoHeight, videoPixelRatio, ratioMode);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp.width != sz[0] || lp.height != sz[1] || lp.gravity != Gravity.CENTER) {
            lp.width = sz[0];
            lp.height = sz[1];
            lp.gravity = Gravity.CENTER;
            surfaceView.setLayoutParams(lp);
        }
    }

    private void showLinePicker() {
        if (lines.length() <= 1) { showOsd("当前仅 1 条播放线路"); return; }
        String[] labels = new String[lines.length()];
        for (int i = 0; i < lines.length(); i++) {
            JSONObject ln = lines.optJSONObject(i);
            String f = ln == null ? ("线路" + (i + 1)) : ln.optString("flag", "线路" + (i + 1));
            int c = ln == null || ln.optJSONArray("episodes") == null ? 0 : ln.optJSONArray("episodes").length();
            labels[i] = (i == currentLineIdx ? "✓ " : "") + f + " (" + c + "集)";
        }
        cancelHudHide();
        new AlertDialog.Builder(this)
            .setTitle("切换播放线路")
            .setItems(labels, (d, which) -> {
                if (which != currentLineIdx) {
                    long keepPos = player == null ? 0L : Math.max(0L, player.getCurrentPosition());
                    failedLineIndices.clear();
                    currentLineIdx = which;
                    startCurrentEpisode(keepPos);
                }
                scheduleHudHide();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void showParsePicker() {
        JSONObject cfg = store.getActiveConfigPayload();
        JSONArray parses = cfg.optJSONArray("parses");
        List<String> names = new ArrayList<>();
        names.add("自动选择解析");
        if (parses != null) {
            for (int i = 0; i < parses.length(); i++) {
                JSONObject p = parses.optJSONObject(i);
                if (p != null && !p.optString("name", "").isEmpty()) names.add(p.optString("name"));
            }
        }
        String[] items = new String[names.size()];
        for (int i = 0; i < names.size(); i++) {
            String n = names.get(i);
            boolean sel = (i == 0 && activeParseName.isEmpty()) || n.equals(activeParseName);
            items[i] = (sel ? "✓ " : "") + n;
        }
        cancelHudHide();
        new AlertDialog.Builder(this)
            .setTitle("切换官源解析接口")
            .setItems(items, (d, which) -> {
                activeParseName = which == 0 ? "" : names.get(which);
                try { store.selectParse(activeParseName); } catch (Exception ignored) {}
                long keepPos = player == null ? 0L : Math.max(0L, player.getCurrentPosition());
                failedLineIndices.clear();
                startCurrentEpisode(keepPos);
                scheduleHudHide();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void showTrackPicker() {
        if (player == null) return;
        Tracks tracks = player.getCurrentTracks();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        for (Tracks.Group g : tracks.getGroups()) {
            int type = g.getType();
            if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_TEXT) continue;
            TrackGroup tg = g.getMediaTrackGroup();
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                boolean sel = g.isTrackSelected(i);
                String prefix = (type == C.TRACK_TYPE_AUDIO ? "[音轨] " : "[字幕] ");
                String desc = (f.label != null && !f.label.isEmpty()) ? f.label : (f.language != null ? f.language : ("轨道 " + (i + 1)));
                if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 0) desc += " · " + f.channelCount + "ch";
                final String finalDesc = desc;
                labels.add((sel ? "✓ " : "") + prefix + finalDesc);
                final int trackIdx = i;
                actions.add(() -> {
                    player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(new TrackSelectionOverride(tg, trackIdx))
                        .build());
                    showOsd("已切换 " + prefix + finalDesc);
                });
            }
        }
        labels.add("关闭字幕");
        actions.add(() -> {
            player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build());
            subtitleView.setVisibility(View.GONE);
            showOsd("已关闭字幕");
        });
        int nextSubIdx = (subtitleSizeIndex + 1) % SUBTITLE_SIZE_LABELS.length;
        labels.add("字幕字号：" + SUBTITLE_SIZE_LABELS[subtitleSizeIndex] + "（点击切换为 " + SUBTITLE_SIZE_LABELS[nextSubIdx] + "）");
        actions.add(() -> {
            subtitleSizeIndex = nextSubIdx;
            getSharedPreferences(PREFS_FILE, MODE_PRIVATE).edit().putInt("subtitleSizeIndex", subtitleSizeIndex).apply();
            applySubtitleStyle();
            showOsd("字幕字号：" + SUBTITLE_SIZE_LABELS[subtitleSizeIndex]);
        });
        int nextPosIdx = (subtitlePosIndex + 1) % SUBTITLE_POS_LABELS.length;
        labels.add("字幕位置：" + SUBTITLE_POS_LABELS[subtitlePosIndex] + "（点击切换为 " + SUBTITLE_POS_LABELS[nextPosIdx] + "）");
        actions.add(() -> {
            subtitlePosIndex = nextPosIdx;
            getSharedPreferences(PREFS_FILE, MODE_PRIVATE).edit().putInt("subtitlePosIndex", subtitlePosIndex).apply();
            applySubtitleStyle();
            showOsd("字幕位置：" + SUBTITLE_POS_LABELS[subtitlePosIndex]);
        });
        labels.add("字幕时间偏移：" + TvBoxSubtitleHelper.formatOffsetLabel(subtitleOffsetMs));
        actions.add(this::showSubtitleOffsetDialog);
        labels.add(localSubtitleRaw.isEmpty() ? "加载本地外挂字幕 (.srt / .vtt / .ass)" : ("更换本地字幕（当前：" + localSubtitleName + "）"));
        actions.add(this::pickLocalSubtitleFile);

        cancelHudHide();
        new AlertDialog.Builder(this)
            .setTitle("音轨与字幕")
            .setItems(labels.toArray(new String[0]), (d, which) -> {
                actions.get(which).run();
                scheduleHudHide();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void applySubtitleStyle() {
        if (subtitleView == null) return;
        subtitleView.setTextSize(currentSubtitleTextSizeSp());
        ViewGroup.LayoutParams rawLp = subtitleView.getLayoutParams();
        if (rawLp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rawLp;
            lp.bottomMargin = dp(SUBTITLE_POS_DP[Math.max(0, Math.min(SUBTITLE_POS_DP.length - 1, subtitlePosIndex))]);
            subtitleView.setLayoutParams(lp);
        }
    }

    private void showSubtitleOffsetDialog() {
        String[] opts = {
            "提前 1.0 秒 (-1.0s)",
            "提前 0.5 秒 (-0.5s)",
            "延迟 0.5 秒 (+0.5s)",
            "延迟 1.0 秒 (+1.0s)",
            "恢复同步 (0.0s)"
        };
        long[] deltas = {-1000L, -500L, 500L, 1000L, 0L};
        cancelHudHide();
        new AlertDialog.Builder(this)
            .setTitle("字幕时间偏移（当前：" + TvBoxSubtitleHelper.formatOffsetLabel(subtitleOffsetMs) + "）")
            .setItems(opts, (d, which) -> {
                long next = (which == 4) ? 0L : Math.max(-10_000L, Math.min(10_000L, subtitleOffsetMs + deltas[which]));
                if (localSubtitleRaw.isEmpty() && next < 0L) {
                    Toast.makeText(this, "内封字幕仅支持延迟显示；如需提前请加载本地外挂字幕", Toast.LENGTH_SHORT).show();
                    scheduleHudHide();
                    return;
                }
                subtitleOffsetMs = next;
                showOsd("字幕时间偏移：" + TvBoxSubtitleHelper.formatOffsetLabel(subtitleOffsetMs));
                if (!localSubtitleRaw.isEmpty() && currentStream != null && player != null) {
                    long keepPos = Math.max(0L, player.getCurrentPosition());
                    startExoMedia(currentStream, keepPos);
                }
                scheduleHudHide();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void pickLocalSubtitleFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQUEST_LOCAL_SUBTITLE);
        } catch (Exception err) {
            Toast.makeText(this, "当前设备未找到可用的系统文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private File writeShiftedLocalSubtitle() {
        if (localSubtitleRaw == null || localSubtitleRaw.isEmpty()) return null;
        try {
            File dir = new File(getCacheDir(), "tvbox-sub");
            if (!dir.exists()) dir.mkdirs();
            String ext = localSubtitleFormat == null || localSubtitleFormat.isEmpty() ? "srt" : localSubtitleFormat;
            File out = new File(dir, "local_sub_" + openGeneration + "_" + subtitleOffsetMs + "." + ext);
            String body = TvBoxSubtitleHelper.shiftSubtitleTimestamps(localSubtitleRaw, ext, subtitleOffsetMs);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(body.getBytes(StandardCharsets.UTF_8));
            }
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_LOCAL_SUBTITLE || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        String name = "外挂字幕";
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) {
                name = c.getString(0).trim();
            }
        } catch (Exception ignored) {}
        final String displayName = name;
        resolverPool.execute(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("无法读取字幕文件");
                ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
                byte[] buf = new byte[8192];
                int total = 0, n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_LOCAL_SUBTITLE_BYTES) throw new java.io.IOException("字幕文件超过 2 MB 上限");
                    out.write(buf, 0, n);
                }
                String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
                if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
                String ext = TvBoxSubtitleHelper.detectExtension(displayName, text);
                final String finalText = text;
                main.post(() -> {
                    if (destroyed) return;
                    localSubtitleRaw = finalText;
                    localSubtitleFormat = ext;
                    localSubtitleName = displayName;
                    showOsd("已加载本地字幕：" + displayName);
                    if (currentStream != null && player != null) {
                        long keepPos = Math.max(0L, player.getCurrentPosition());
                        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .build());
                        startExoMedia(currentStream, keepPos);
                    }
                });
            } catch (Exception err) {
                main.post(() -> {
                    if (!destroyed) Toast.makeText(this, "加载字幕失败：" + (err.getMessage() == null ? "格式不支持" : err.getMessage()), Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void showSkipDialog() {
        long cur = player == null ? 0L : Math.max(0L, player.getCurrentPosition());
        long dur = player == null ? 0L : Math.max(0L, player.getDuration());
        String[] opts = {
            "设当前位置为片头（" + formatTime(cur) + "）",
            "设剩余时长为片尾（" + (dur > cur ? formatTime(dur - cur) : "00:00") + "）",
            "清除片头跳过（当前：" + formatTime(introSkipMs) + "）",
            "清除片尾跳过（当前：" + formatTime(outroSkipMs) + "）"
        };
        cancelHudHide();
        new AlertDialog.Builder(this)
            .setTitle("跳过片头 / 片尾")
            .setItems(opts, (d, which) -> {
                if (which == 0) { introSkipMs = cur; showOsd("片头跳过已设为 " + formatTime(introSkipMs)); }
                else if (which == 1 && dur > cur) { outroSkipMs = dur - cur; showOsd("片尾跳过已设为 " + formatTime(outroSkipMs)); }
                else if (which == 2) { introSkipMs = 0L; showOsd("已清除片头跳过"); }
                else if (which == 3) { outroSkipMs = 0L; showOsd("已清除片尾跳过"); }
                saveCurrentProgress(false);
                scheduleHudHide();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void applyDanmakuStyle() {
        if (danmakuOverlay == null) return;
        float[] sizes = BuildConfig.IS_TV ? DANMAKU_SIZES_TV : DANMAKU_SIZES_PHONE;
        float sp = sizes[Math.max(0, Math.min(sizes.length - 1, danmakuSizeIndex))];
        int alpha = DANMAKU_ALPHAS[Math.max(0, Math.min(DANMAKU_ALPHAS.length - 1, danmakuAlphaIndex))];
        danmakuOverlay.setStyle(sp, alpha, 0.08f);
    }

    private void updateDanmakuButtonLabel() {
        if (danmakuBtn == null) return;
        if (!danmakuEnabled) danmakuBtn.setText("弹幕 关");
        else if (!danmakuItems.isEmpty()) danmakuBtn.setText("弹幕 " + danmakuItems.size());
        else danmakuBtn.setText("弹幕 开");
    }

    private void loadDanmakuForCurrent(int gen, TvBoxParserResolver.ResolvedStream resolved) {
        if (pendingDanmaku != null) { pendingDanmaku.cancel(true); pendingDanmaku = null; }
        danmakuItems = new ArrayList<>();
        danmakuOffsetMs = 0L;
        if (danmakuOverlay != null) danmakuOverlay.clear();
        updateDanmakuButtonLabel();
        if (!danmakuEnabled) return;

        String targetUrl = resolved != null ? resolved.danmakuUrl : "";
        if (targetUrl.isEmpty()) {
            String apiTpl = store.getDanmakuApi();
            if (!apiTpl.isEmpty()) {
                JSONObject ep = currentEpisodes().optJSONObject(currentEpIdx);
                String epName = ep == null ? String.valueOf(currentEpIdx + 1) : ep.optString("name", String.valueOf(currentEpIdx + 1));
                try {
                    targetUrl = TvBoxDanmakuClient.buildApiUrl(apiTpl, vodName, epName, resolved == null ? "" : resolved.originalUrl);
                } catch (Exception ignored) {}
            }
        }
        if (targetUrl.isEmpty()) return;
        final String fetchUrl = targetUrl;
        pendingDanmaku = danmakuPool.submit(() -> {
            try {
                List<DanmakuClient.Item> loaded = TvBoxDanmakuClient.fetch(fetchUrl);
                main.post(() -> {
                    if (destroyed || gen != openGeneration) return;
                    applyLoadedDanmaku(loaded, false);
                });
            } catch (Exception ignored) {}
        });
    }

    private void receiveExternalDanmaku(String url, String rawContent) {
        final int gen = openGeneration;
        if (pendingDanmaku != null) { pendingDanmaku.cancel(true); pendingDanmaku = null; }
        pendingDanmaku = danmakuPool.submit(() -> {
            try {
                List<DanmakuClient.Item> loaded = (rawContent != null && !rawContent.trim().isEmpty())
                    ? TvBoxDanmakuClient.parseAny(rawContent)
                    : TvBoxDanmakuClient.fetch(url);
                main.post(() -> {
                    if (destroyed || gen != openGeneration) return;
                    if (!danmakuEnabled) {
                        danmakuEnabled = true;
                        getSharedPreferences(PREFS_FILE, MODE_PRIVATE).edit().putBoolean("danmakuEnabled", true).apply();
                    }
                    applyLoadedDanmaku(loaded, true);
                });
            } catch (Exception err) {
                main.post(() -> {
                    if (!destroyed) showOsd("弹幕加载失败：" + (err.getMessage() == null ? "格式或网络错误" : err.getMessage()));
                });
            }
        });
    }

    private void applyLoadedDanmaku(List<DanmakuClient.Item> loaded, boolean notifyUser) {
        danmakuItems = loaded == null ? new ArrayList<>() : new ArrayList<>(loaded);
        if (danmakuOverlay != null) {
            danmakuOverlay.enabled(danmakuEnabled);
            if (danmakuEnabled && !danmakuItems.isEmpty()) {
                long pos = player == null ? 0L : Math.max(0L, player.getCurrentPosition() + danmakuOffsetMs);
                danmakuOverlay.items(danmakuItems, pos);
                danmakuOverlay.pulse();
            } else {
                danmakuOverlay.clear();
            }
        }
        updateDanmakuButtonLabel();
        if (notifyUser) {
            showOsd(danmakuItems.isEmpty() ? "未解析到有效弹幕" : ("已载入 " + danmakuItems.size() + " 条弹幕"));
        }
    }

    private void showDanmakuDialog() {
        String offsetText = danmakuOffsetMs == 0L ? "0秒" : ((danmakuOffsetMs > 0 ? "+" : "") + (danmakuOffsetMs / 1000L) + "秒");
        int nextSize = (danmakuSizeIndex + 1) % DANMAKU_SIZE_LABELS.length;
        int nextAlpha = (danmakuAlphaIndex + 1) % DANMAKU_ALPHA_LABELS.length;
        String[] opts = {
            danmakuEnabled ? "关闭弹幕" : "开启弹幕",
            "弹幕提前 5 秒（当前偏移：" + offsetText + "）",
            "弹幕延后 5 秒（当前偏移：" + offsetText + "）",
            "重置时间轴偏移",
            "字号：" + DANMAKU_SIZE_LABELS[danmakuSizeIndex] + "（切至 " + DANMAKU_SIZE_LABELS[nextSize] + "）",
            "透明度：" + DANMAKU_ALPHA_LABELS[danmakuAlphaIndex] + "（切至 " + DANMAKU_ALPHA_LABELS[nextAlpha] + "）",
            "重新加载弹幕（当前 " + danmakuItems.size() + " 条）"
        };
        cancelHudHide();
        new AlertDialog.Builder(this)
            .setTitle("TVBox 弹幕设置")
            .setItems(opts, (d, which) -> {
                android.content.SharedPreferences.Editor ed = getSharedPreferences(PREFS_FILE, MODE_PRIVATE).edit();
                if (which == 0) {
                    danmakuEnabled = !danmakuEnabled;
                    ed.putBoolean("danmakuEnabled", danmakuEnabled).apply();
                    if (danmakuOverlay != null) {
                        danmakuOverlay.enabled(danmakuEnabled);
                        if (danmakuEnabled && !danmakuItems.isEmpty()) {
                            long pos = player == null ? 0L : Math.max(0L, player.getCurrentPosition() + danmakuOffsetMs);
                            danmakuOverlay.items(danmakuItems, pos);
                            danmakuOverlay.pulse();
                        }
                    }
                    if (danmakuEnabled && danmakuItems.isEmpty() && currentStream != null) {
                        loadDanmakuForCurrent(openGeneration, currentStream);
                    }
                    updateDanmakuButtonLabel();
                    showOsd(danmakuEnabled ? "弹幕已开启" : "弹幕已关闭");
                } else if (which == 1) {
                    danmakuOffsetMs = Math.min(600_000L, danmakuOffsetMs + 5000L);
                    if (danmakuOverlay != null && player != null) danmakuOverlay.seek(Math.max(0L, player.getCurrentPosition() + danmakuOffsetMs));
                    showOsd("弹幕提前 5 秒（偏移 " + (danmakuOffsetMs / 1000L) + "秒）");
                } else if (which == 2) {
                    danmakuOffsetMs = Math.max(-600_000L, danmakuOffsetMs - 5000L);
                    if (danmakuOverlay != null && player != null) danmakuOverlay.seek(Math.max(0L, player.getCurrentPosition() + danmakuOffsetMs));
                    showOsd("弹幕延后 5 秒（偏移 " + (danmakuOffsetMs / 1000L) + "秒）");
                } else if (which == 3) {
                    danmakuOffsetMs = 0L;
                    if (danmakuOverlay != null && player != null) danmakuOverlay.seek(Math.max(0L, player.getCurrentPosition()));
                    showOsd("已重置弹幕时间轴偏移");
                } else if (which == 4) {
                    danmakuSizeIndex = nextSize;
                    ed.putInt("danmakuSizeIndex", danmakuSizeIndex).apply();
                    applyDanmakuStyle();
                    showOsd("弹幕字号：" + DANMAKU_SIZE_LABELS[danmakuSizeIndex]);
                } else if (which == 5) {
                    danmakuAlphaIndex = nextAlpha;
                    ed.putInt("danmakuAlphaIndex", danmakuAlphaIndex).apply();
                    applyDanmakuStyle();
                    showOsd("弹幕透明度：" + DANMAKU_ALPHA_LABELS[danmakuAlphaIndex]);
                } else if (which == 6) {
                    danmakuEnabled = true;
                    ed.putBoolean("danmakuEnabled", true).apply();
                    loadDanmakuForCurrent(openGeneration, currentStream);
                    showOsd(store.getDanmakuApi().isEmpty() && (currentStream == null || currentStream.danmakuUrl.isEmpty())
                        ? "当前片源无自带弹幕，可在配置页设弹幕接口或扫码推弹幕"
                        : "正在重新加载弹幕…");
                }
                scheduleHudHide();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void showSleepDialog() {
        String[] opts = sleepTimer.menuLabels(true);
        cancelHudHide();
        new AlertDialog.Builder(this)
            .setTitle("定时暂停播放")
            .setItems(opts, (d, which) -> {
                String msg = sleepTimer.applyMenuSelection(which, true, SystemClock.elapsedRealtime());
                updateSleepButton();
                showOsd(msg);
                scheduleHudHide();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void updateSleepButton() {
        if (sleepBtn != null) sleepBtn.setText(sleepTimer.buttonLabel(SystemClock.elapsedRealtime()));
    }

    private void setScreenLocked(boolean locked) {
        if (BuildConfig.IS_TV) return;
        screenLocked = locked;
        if (locked) {
            toggleDrawer(false);
            setHudVisible(false);
            showUnlockButtonBriefly();
            showOsd("已锁屏，点击解锁按钮恢复操控");
        } else {
            hideUnlockButton();
            setHudVisible(true);
            showOsd("已解锁");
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
        if (isCastingActive()) {
            Toast.makeText(this, "投屏中无需小窗播放", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!PlayerPipHelper.isSupported(this)) {
            Toast.makeText(this, "当前设备不支持画中画", Toast.LENGTH_SHORT).show();
            return;
        }
        toggleDrawer(false);
        hideUnlockButton();
        setHudVisible(false);
        enteringPip = true;
        if (!PlayerPipHelper.enter(this, videoWidth, videoHeight)) {
            enteringPip = false;
            setHudVisible(true);
            Toast.makeText(this, "无法进入画中画模式", Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        enteringPip = false;
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (isInPictureInPictureMode) {
            toggleDrawer(false);
            hideUnlockButton();
            setHudVisible(false);
            if (osdToastView != null) osdToastView.setVisibility(View.GONE);
            if (danmakuOverlay != null) danmakuOverlay.setVisibility(View.GONE);
        } else {
            if (danmakuOverlay != null) danmakuOverlay.setVisibility(View.VISIBLE);
            if (!screenLocked) setHudVisible(true);
        }
        if (rootLayout != null) rootLayout.post(this::applyAspectRatio);
    }

    private void openInExternalPlayer() {
        if (currentStream == null || currentStream.playbackUrl.isEmpty()) {
            Toast.makeText(this, "流地址尚未解析完成", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (player != null) player.pause();
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse(currentStream.playbackUrl), "video/*");
            intent.putExtra("title", vodName);
            startActivity(Intent.createChooser(intent, "选择外部播放器（VLC / MX Player / Kodi）"));
        } catch (Exception e) {
            Toast.makeText(this, "未找到可用的外部播放器", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean isLandscape() {
        if (rootLayout != null && rootLayout.getWidth() > 0 && rootLayout.getHeight() > 0) {
            return rootLayout.getWidth() > rootLayout.getHeight();
        }
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private void toggleOrientation() {
        userForcedOrientation = true;
        boolean goPortrait = TvPlayerOrientation.toggle(this, rootLayout, false);
        showOsd(goPortrait ? "已切换竖屏" : "已切换横屏全屏");
        if (orientBtn != null) {
            boolean previewLandscape = !goPortrait;
            orientBtn.setText(previewLandscape ? "竖屏" : (BuildConfig.IS_TV ? "横屏" : "全屏"));
            orientBtn.setContentDescription(previewLandscape ? "切换竖屏播放" : "切换横屏全屏播放");
        }
        scheduleHudHide();
    }

    private void updateOrientButtonLabel() {
        if (orientBtn == null) return;
        boolean land = isLandscape();
        orientBtn.setText(land ? "竖屏" : (BuildConfig.IS_TV ? "横屏" : "全屏"));
        orientBtn.setContentDescription(land ? "切换竖屏播放" : "切换横屏全屏播放");
    }

    private void applySafeInsets() {
        if (topBar != null) {
            topBar.setPadding(dp(12) + safeLeft, dp(10) + safeTop, dp(12) + safeRight, dp(14));
        }
        if (bottomBar != null) {
            bottomBar.setPadding(dp(12) + safeLeft, dp(14), dp(12) + safeRight, dp(10) + safeBottom);
        }
        if (castStatusBar != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) castStatusBar.getLayoutParams();
            if (lp != null) {
                lp.topMargin = safeTop + dp(72);
                lp.leftMargin = safeLeft + dp(12);
                lp.rightMargin = safeRight + dp(12);
                castStatusBar.setLayoutParams(lp);
            }
        }
        if (drawerPanel != null) {
            drawerPanel.setPadding(dp(12), dp(14) + safeTop, dp(12) + safeRight, dp(14) + safeBottom);
        }
    }

    // ---- Phone DLNA & Browser Casting ----

    private void bindCastServices() {
        try {
            dlnaBound = bindService(new Intent(this, DlnaCastService.class), dlnaConn, Context.BIND_AUTO_CREATE);
            browserBound = bindService(new Intent(this, BrowserCastService.class), browserConn, Context.BIND_AUTO_CREATE);
        } catch (Exception ignored) {}
    }

    private void showCastMenu() {
        if (BuildConfig.IS_TV) return;
        cancelHudHide();
        String modeLabel = SourceCastSource.MODE_MP4.equals(SourceCastSource.readMode(this)) ? "转 MP4 兼容" : "代理直投（推荐）";
        List<String> items = new ArrayList<>();
        items.add("DLNA 电视投屏（搜索局域网电视）");
        items.add("浏览器接收投屏（电视/电脑/手机浏览器）");
        items.add("投屏模式：" + modeLabel);
        items.add("投屏诊断与后台保活");
        new AlertDialog.Builder(this)
            .setTitle("TVBox 手机投屏")
            .setItems(items.toArray(new String[0]), (d, which) -> {
                if (which == 0) showDlnaDevicePicker();
                else if (which == 1) startBrowserCast();
                else if (which == 2) showCastModeDialog();
                else showCastDiagnostics();
            })
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void showCastModeDialog() {
        String current = SourceCastSource.readMode(this);
        String[] values = {SourceCastSource.MODE_PROXY, SourceCastSource.MODE_MP4};
        String[] labels = {
            "代理直投（推荐）\n局域网实时解密转发，秒开、不占缓存",
            "转 MP4 兼容模式\n整集转封装 MP4，适配不支持 HLS 的老电视（256/96MB）"
        };
        int selected = SourceCastSource.MODE_MP4.equals(current) ? 1 : 0;
        new AlertDialog.Builder(this)
            .setTitle("TVBox 投屏模式")
            .setSingleChoiceItems(labels, selected, (d, which) -> {
                SourceCastSource.saveMode(this, values[which]);
                Toast.makeText(this, "已设为：" + (which == 1 ? "转 MP4 兼容" : "代理直投") + "，下次投屏生效", Toast.LENGTH_LONG).show();
                d.dismiss();
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void showDlnaDevicePicker() {
        if (dlnaService == null) { Toast.makeText(this, "投屏服务准备中，请稍候", Toast.LENGTH_SHORT).show(); return; }
        String localIp;
        try {
            localIp = wifiIpv4();
        } catch (Exception err) {
            Toast.makeText(this, err.getMessage() == null ? "请连接同一局域网 Wi-Fi 后重试" : err.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        List<DlnaDevice> found = new ArrayList<>();
        List<PeerDirectCast.PeerTarget> foundPeers = new ArrayList<>();
        java.util.Set<String> seenPeerKeys = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(10));
        TextView hint = new TextView(this);
        hint.setText("正在搜索同一 Wi-Fi（" + localIp + "）下的红果 TV 与 DLNA 电视…");
        box.addView(hint);
        ListView lv = new ListView(this);
        lv.setAdapter(adapter);
        box.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("选择投屏电视（支持红果直投 / DLNA）")
            .setView(box)
            .setNegativeButton("取消", null)
            .create();
        lv.setOnItemClickListener((p, v, pos, id) -> {
            if (pos >= 0 && pos < foundPeers.size()) {
                cancelled.set(true);
                dialog.dismiss();
                PeerDirectCast.PeerTarget peer = foundPeers.get(pos);
                if (peer != null) {
                    connectPeerDirectStream(peer);
                } else if (pos < found.size() && found.get(pos) != null) {
                    connectDlna(found.get(pos));
                }
            }
        });
        dialog.setOnDismissListener(d -> cancelled.set(true));
        dialog.show();

        final boolean canDirectPushStream = currentStream != null
            && currentStream.originalUrl != null
            && TvBoxHttp.validateUri(currentStream.originalUrl, false) != null;

        final java.util.function.Consumer<PeerDirectCast.PeerTarget> insertPeer = peer -> {
            if (!canDirectPushStream || peer == null || !peer.supports("stream") || cancelled.get() || !seenPeerKeys.add(peer.dedupKey())) return;
            main.post(() -> {
                if (destroyed || cancelled.get() || !dialog.isShowing()) return;
                found.add(0, null);
                foundPeers.add(0, peer);
                adapter.insert("⚡ " + peer.name + " · 红果直投（免手机中转 · 电视原画解码）", 0);
                adapter.notifyDataSetChanged();
                hint.setText("已发现红果 TV！点击带 ⚡ 项免手机中转原画直投：");
            });
        };

        castDiscoverPool.submit(() -> {
            WifiManager.MulticastLock lock = null;
            try {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm != null) {
                    lock = wm.createMulticastLock("hongguo-tvbox-dlna");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                }
                if (canDirectPushStream) {
                    PeerDirectCast.discoverPeers(getApplicationContext(), localIp, 5500, "stream", insertPeer, cancelled::get);
                }
                DlnaDiscovery.discover(localIp, 6000, dev -> {
                    main.post(() -> {
                        if (destroyed || cancelled.get() || !dialog.isShowing()) return;
                        found.add(dev);
                        foundPeers.add(null);
                        adapter.add(dev.name + " · " + dev.host + " (DLNA)");
                        adapter.notifyDataSetChanged();
                    });
                    if (canDirectPushStream) {
                        Thread probe = new Thread(() -> {
                            PeerDirectCast.PeerTarget peer = PeerDirectCast.probeFromDlnaDevice(getApplicationContext(), dev, false);
                            if (peer != null) insertPeer.accept(peer);
                        }, "tvbox-peer-probe");
                        probe.setDaemon(true);
                        probe.start();
                    }
                }, cancelled::get);
                main.post(() -> {
                    if (!destroyed && !cancelled.get() && dialog.isShowing()) {
                        hint.setText(adapter.isEmpty() ? "未发现 DLNA 或红果 TV 设备，请检查同一 Wi-Fi 或改用浏览器投屏。" : "点击设备开始投屏（红果直投无需手机持续转发）：");
                    }
                });
            } catch (Exception e) {
                main.post(() -> { if (!destroyed && dialog.isShowing()) hint.setText("搜索未完成，请确认已连接 Wi-Fi"); });
            } finally {
                if (lock != null && lock.isHeld()) lock.release();
            }
        });
    }

    private void connectPeerDirectStream(PeerDirectCast.PeerTarget peer) {
        if (currentStream == null || currentStream.originalUrl == null) {
            Toast.makeText(this, "当前流尚未就绪，请稍候重试", Toast.LENGTH_SHORT).show();
            return;
        }
        final String streamUrl = currentStream.originalUrl;
        final long resumeMs = stopLocalPlaybackForCast();
        JSONObject ep = currentEpisodes().optJSONObject(currentEpIdx);
        final String epName = ep == null ? ("第" + (currentEpIdx + 1) + "集") : ep.optString("name", "第" + (currentEpIdx + 1) + "集");
        final String title = vodName + " · " + epName;
        showOsd("正在直投到 " + peer.name + "…");
        Thread t = new Thread(() -> {
            try {
                PeerDirectCast.sendDirectStream(peer, title, epName, streamUrl, resumeMs, false);
                main.post(() -> {
                    if (destroyed) return;
                    showOsd("已直投到 " + peer.name);
                    Toast.makeText(this, "已直投到 " + peer.name + "，电视正在独立播放", Toast.LENGTH_LONG).show();
                });
            } catch (Exception err) {
                main.post(() -> {
                    if (destroyed) return;
                    Toast.makeText(this, "直投未成功：" + (err.getMessage() == null ? "请改用下方 DLNA 投屏" : err.getMessage()), Toast.LENGTH_LONG).show();
                    startCurrentEpisode(resumeMs);
                });
            }
        }, "tvbox-peer-cast");
        t.setDaemon(true);
        t.start();
    }

    private int buildCastQueue(boolean dlna, JSONObject outSeries, JSONArray outEpisodes) throws Exception {
        String flag = currentFlag();
        JSONArray allEps = currentEpisodes();
        int total = allEps.length();
        if (total == 0) throw new IllegalStateException("当前剧集列表为空");
        int clampedCur = Math.max(0, Math.min(total - 1, currentEpIdx));
        // LibraryStore.episodes() enforces a 1000-episode cap; slice a bounded window for mega-series.
        int start = 0;
        int end = total;
        if (total > 1000) {
            start = Math.max(0, Math.min(total - 1000, clampedCur - 200));
            end = start + 1000;
        }
        JSONArray windowedEps = new JSONArray();
        for (int i = start; i < end; i++) {
            windowedEps.put(allEps.getJSONObject(i));
            int localPos = i - start;
            outEpisodes.put(new JSONObject()
                .put("vid", "ep_" + i)
                .put("index", localPos + 1)
                .put("webAvailable", true)
                .put("availability", "available"));
        }
        int selectedInWindow = clampedCur - start;
        String safeTitle = vodName == null || vodName.trim().isEmpty() ? "TVBox 播放" : vodName.trim();
        if (safeTitle.length() > 200) safeTitle = safeTitle.substring(0, 200);
        String safePic = vodPic == null ? "" : (vodPic.length() > 4096 ? vodPic.substring(0, 4096) : vodPic);
        String safeFlag = flag.isEmpty() ? "TVBox" : (flag.length() > 100 ? flag.substring(0, 100) : flag);

        String castSid = TvBoxCastSource.registerQueue(new TvBoxCastSource.QueueSpec(
            siteKey, siteName, vodId, safeTitle, safePic, flag, activeParseName, windowedEps,
            start, dlna, SourceCastSource.readMode(this), selectedInWindow, currentStream));
        outSeries.put("seriesId", castSid)
            .put("title", safeTitle)
            .put("coverUrl", safePic)
            .put("description", "")
            .put("episodeCount", outEpisodes.length())
            .put("episodeLabel", safeFlag);
        return selectedInWindow;
    }

    private long stopLocalPlaybackForCast() {
        long resume = 0L;
        if (player != null) {
            try {
                resume = Math.max(0L, player.getCurrentPosition());
                player.stop();
                player.clearMediaItems();
            } catch (Exception ignored) {}
            updatePlayPauseLabel();
        }
        hideLoading();
        return resume;
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 921);
        }
    }

    private void connectDlna(DlnaDevice device) {
        if (dlnaService == null) return;
        if (browserService != null && browserService.snapshot().active) {
            browserService.stopCast();
        }
        try {
            requestNotificationPermissionIfNeeded();
            JSONObject s = new JSONObject();
            JSONArray e = new JSONArray();
            int pos = buildCastQueue(true, s, e);
            long resume = stopLocalPlaybackForCast();
            lastCastErrorShown = "";
            dlnaService.connect(device, s, e, pos, "auto", true, false, resume, 1);
            showOsd("正在投屏到 " + device.name);
        } catch (Exception err) {
            Toast.makeText(this, "DLNA 投屏启动失败：" + (err.getMessage() == null ? "请重试" : err.getMessage()), Toast.LENGTH_LONG).show();
            if (!isCastingActive()) startCurrentEpisode(0L);
        }
    }

    private void startBrowserCast() {
        if (browserService == null) { Toast.makeText(this, "浏览器投屏服务准备中", Toast.LENGTH_SHORT).show(); return; }
        if (dlnaService != null && dlnaService.snapshot().active) {
            dlnaService.stopCast();
        }
        try {
            String bindIp = wifiIpv4();
            requestNotificationPermissionIfNeeded();
            JSONObject s = new JSONObject();
            JSONArray e = new JSONArray();
            int pos = buildCastQueue(false, s, e);
            long resume = stopLocalPlaybackForCast();
            lastCastErrorShown = "";
            showBrowserPairWhenReady = true;
            browserService.connect(bindIp, s, e, pos, "auto", true, false, resume);
            showOsd("正在启动浏览器接收投屏…");
        } catch (Exception err) {
            showBrowserPairWhenReady = false;
            Toast.makeText(this, "浏览器投屏启动失败：" + (err.getMessage() == null ? "请确认 Wi-Fi 连接" : err.getMessage()), Toast.LENGTH_LONG).show();
            if (!isCastingActive()) startCurrentEpisode(0L);
        }
    }

    private boolean isCastingActive() {
        return (dlnaService != null && dlnaService.snapshot().active)
            || (browserService != null && browserService.snapshot().active);
    }

    private void toggleActiveCastPlayPause() {
        if (dlnaService != null && dlnaService.snapshot().active) {
            if (dlnaService.snapshot().playing) dlnaService.pause();
            else dlnaService.play();
        } else if (browserService != null && browserService.snapshot().active) {
            if (browserService.snapshot().playing) browserService.pause();
            else browserService.play();
        }
    }

    private void stopActiveCast() {
        showBrowserPairWhenReady = false;
        long resumeMs = 0L;
        if (dlnaService != null && dlnaService.snapshot().active) {
            resumeMs = Math.max(0L, dlnaService.snapshot().positionMs);
            dlnaService.stopCast();
        }
        if (browserService != null && browserService.snapshot().active) {
            resumeMs = Math.max(resumeMs, Math.max(0L, browserService.snapshot().positionMs));
            browserService.stopCast();
        }
        castStatusBar.setVisibility(View.GONE);
        if (!destroyed) startCurrentEpisode(resumeMs);
    }

    private void showBrowserPairDialog() {
        if (browserService == null || !browserService.snapshot().active) {
            Toast.makeText(this, "当前未开启浏览器投屏", Toast.LENGTH_SHORT).show();
            return;
        }
        String url = browserService.landingUrl();
        String code = browserService.pairCode();
        if (url == null || url.isEmpty()) {
            Toast.makeText(this, "接收地址准备中，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("浏览器接收投屏")
            .setMessage("在电视／电脑／另一台手机浏览器打开以下地址并输入配对码：\n\n" + url + "\n\n配对码：" + code)
            .setPositiveButton("复制地址", (d, w) -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("cast", url));
                Toast.makeText(this, "已复制接收地址", Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("关闭", null)
            .show();
    }

    private void showCastDiagnostics() {
        StringBuilder sb = new StringBuilder();
        if (dlnaService != null && dlnaService.snapshot().active) {
            sb.append("【DLNA 投屏】\n").append(dlnaService.diagnostics());
        } else if (browserService != null && browserService.snapshot().active) {
            sb.append("【浏览器投屏】\n").append(browserService.diagnostics());
        } else {
            if (dlnaService != null) sb.append("【DLNA 最近状态】\n").append(dlnaService.diagnostics()).append("\n\n");
            if (browserService != null) sb.append("【浏览器投屏最近状态】\n").append(browserService.diagnostics());
        }
        if (sb.length() == 0) sb.append("当前未建立投屏会话。");
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle("TVBox 投屏诊断")
            .setMessage(sb.toString())
            .setPositiveButton("关闭", null);
        if (!CastBackgroundGuard.isIgnoringBatteryOptimizations(this)) {
            builder.setNeutralButton("关闭电池优化", (d, w) -> CastBackgroundGuard.openBatterySettings(this));
        }
        builder.show();
    }

    private void handleCastSnapshot(DlnaSession.Snapshot snap) {
        if (destroyed) return;
        if (snap != null && !snap.active && snap.error != null && !snap.error.isEmpty()
                && !snap.error.equals(lastCastErrorShown)) {
            lastCastErrorShown = snap.error;
            showBrowserPairWhenReady = false;
            Toast.makeText(this, snap.error, Toast.LENGTH_LONG).show();
            showOsd(snap.error);
        }
        refreshCastBanner();
    }

    private void refreshCastBanner() {
        if (destroyed) return;
        DlnaSession.Snapshot activeSnap = null;
        boolean isBrowser = false;
        if (dlnaService != null && dlnaService.snapshot().active) {
            activeSnap = dlnaService.snapshot();
        } else if (browserService != null && browserService.snapshot().active) {
            activeSnap = browserService.snapshot();
            isBrowser = true;
        }
        if (activeSnap == null) {
            castStatusBar.setVisibility(View.GONE);
            return;
        }
        castStatusBar.setVisibility(View.VISIBLE);
        String stateText = activeSnap.error != null && !activeSnap.error.isEmpty()
            ? activeSnap.error
            : activeSnap.state;
        castStatusText.setText("投屏中：" + activeSnap.deviceName + " · " + stateText);
        if (castToggleBtn != null) castToggleBtn.setText(activeSnap.playing ? "暂停" : "播放");
        if (castPairBtn != null) castPairBtn.setVisibility(isBrowser ? View.VISIBLE : View.GONE);
        if (showBrowserPairWhenReady && isBrowser && browserService != null) {
            String url = browserService.landingUrl();
            if (url != null && !url.isEmpty()) {
                showBrowserPairWhenReady = false;
                showBrowserPairDialog();
            }
        }
    }

    private String wifiIpv4() throws java.io.IOException {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) {
                String ethFallback = "";
                for (Network net : cm.getAllNetworks()) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                    if (caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                    boolean isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                    boolean isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                    if (!isWifi && !isEth) continue;
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp == null) continue;
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress a = la.getAddress();
                        if (a instanceof Inet4Address && DlnaNetwork.isPrivateIpv4(a.getHostAddress())) {
                            if (isWifi) return a.getHostAddress();
                            if (ethFallback.isEmpty()) ethFallback = a.getHostAddress();
                        }
                    }
                }
                if (!ethFallback.isEmpty()) return ethFallback;
            }
        } catch (Exception ignored) {}
        String lan = TvBoxLanPushServer.detectLanIpv4();
        if (!lan.isEmpty() && DlnaNetwork.isPrivateIpv4(lan)) return lan;
        throw new java.io.IOException("请连接同一局域网 Wi-Fi 后重试投屏");
    }

    // ---- UI Helpers ----

    private void refreshHeaderLabels() {
        JSONObject ep = currentEpisodes().optJSONObject(currentEpIdx);
        String epName = ep == null ? ("第" + (currentEpIdx + 1) + "集") : ep.optString("name", "第" + (currentEpIdx + 1) + "集");
        titleView.setText(vodName + " · " + epName);
        StringBuilder meta = new StringBuilder();
        if (!siteName.isEmpty()) meta.append(siteName);
        String flag = currentFlag();
        if (!flag.isEmpty()) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append(flag);
        }
        if (currentStream != null && !currentStream.usedParseName.isEmpty()) {
            meta.append(" · ").append(currentStream.usedParseName);
        }
        if (videoWidth > 0 && videoHeight > 0) {
            meta.append(" · ").append(videoWidth).append('×').append(videoHeight);
        }
        String streamSpec = liveStreamSpecSummary();
        if (!streamSpec.isEmpty()) {
            meta.append(" · ").append(streamSpec);
        }
        metaChip.setText(meta.toString());

        if (summaryChip != null) {
            StringBuilder sum = new StringBuilder();
            appendDot(sum, vodYear);
            appendDot(sum, vodArea);
            appendDot(sum, vodTypeName);
            appendDot(sum, vodRemarks);
            if (!vodActor.isEmpty()) {
                String shortActors = vodActor.length() > 28 ? vodActor.substring(0, 28) + "…" : vodActor;
                appendDot(sum, "主演：" + shortActors);
            } else if (!vodContent.isEmpty()) {
                String shortDesc = vodContent.length() > 36 ? vodContent.substring(0, 36) + "…" : vodContent;
                appendDot(sum, shortDesc);
            }
            if (sum.length() > 0) {
                summaryChip.setText(sum.toString());
                summaryChip.setVisibility(View.VISIBLE);
            } else {
                summaryChip.setVisibility(View.GONE);
            }
        }
        lineBtn.setText(flag.isEmpty() ? "线路" : ("线路:" + (flag.length() > 6 ? flag.substring(0, 6) : flag)));
    }

    private String liveStreamSpecSummary() {
        if (player == null) return "";
        StringBuilder sb = new StringBuilder();
        Format vf = player.getVideoFormat();
        if (vf != null) {
            String vc = friendlyCodecName(vf.sampleMimeType, vf.codecs);
            if (!vc.isEmpty()) sb.append(vc);
            if (vf.frameRate > 1f && Float.isFinite(vf.frameRate)) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(Math.round(vf.frameRate)).append("fps");
            }
        }
        Format af = player.getAudioFormat();
        if (af != null) {
            String ac = friendlyCodecName(af.sampleMimeType, af.codecs);
            if (!ac.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(ac);
            }
        }
        return sb.toString();
    }

    private static String friendlyCodecName(String mime, String codecs) {
        String s = ((mime == null ? "" : mime) + " " + (codecs == null ? "" : codecs)).toLowerCase(Locale.ROOT);
        if (s.contains("avc") || s.contains("h264")) return "H.264";
        if (s.contains("hevc") || s.contains("hvc1") || s.contains("hev1") || s.contains("h265")) return "HEVC";
        if (s.contains("av01") || s.contains("av1")) return "AV1";
        if (s.contains("vp9")) return "VP9";
        if (s.contains("mp4a") || s.contains("aac")) return "AAC";
        if (s.contains("eac3")) return "E-AC3";
        if (s.contains("ac3")) return "AC3";
        if (s.contains("opus")) return "Opus";
        if (s.contains("flac")) return "FLAC";
        if (s.contains("mpeg")) return "MP3";
        return "";
    }

    private static void appendDot(StringBuilder sb, String part) {
        if (part == null || part.trim().isEmpty()) return;
        if (sb.length() > 0) sb.append(" · ");
        sb.append(part.trim());
    }

    private void showVideoInfoDialog() {
        cancelHudHide();
        JSONObject ep = currentEpisodes().optJSONObject(currentEpIdx);
        String epName = ep == null ? ("第" + (currentEpIdx + 1) + "集") : ep.optString("name", "第" + (currentEpIdx + 1) + "集");
        StringBuilder body = new StringBuilder();
        body.append("片名：").append(vodName).append('\n');
        body.append("当前剧集：").append(epName)
            .append("（第 ").append(currentEpIdx + 1).append(" / ").append(Math.max(1, currentEpisodes().length())).append(" 集）\n");

        StringBuilder tags = new StringBuilder();
        appendDot(tags, vodYear);
        appendDot(tags, vodArea);
        appendDot(tags, vodTypeName);
        appendDot(tags, vodRemarks);
        if (tags.length() > 0) body.append("分类状态：").append(tags).append('\n');
        if (!vodDirector.isEmpty()) body.append("导演：").append(vodDirector).append('\n');
        if (!vodActor.isEmpty()) body.append("主演：").append(vodActor).append('\n');

        body.append("\n—— 实时播放参数 ——\n");
        body.append("来源站：").append(siteName.isEmpty() ? siteKey : siteName);
        if (!currentFlag().isEmpty()) body.append(" · 线路：").append(currentFlag());
        if (currentStream != null && !currentStream.usedParseName.isEmpty()) {
            body.append(" · 解析：").append(currentStream.usedParseName);
        }
        body.append('\n');
        if (videoWidth > 0 && videoHeight > 0) {
            body.append("分辨率：").append(videoWidth).append('×').append(videoHeight);
            if (Math.abs(videoPixelRatio - 1f) > 0.02f) {
                body.append(String.format(Locale.ROOT, "（SAR %.2f）", videoPixelRatio));
            }
            body.append('\n');
        }
        Format vf = player == null ? null : player.getVideoFormat();
        if (vf != null) {
            String vc = friendlyCodecName(vf.sampleMimeType, vf.codecs);
            body.append("视频轨：").append(vc.isEmpty() ? (vf.sampleMimeType == null ? "未知" : vf.sampleMimeType) : vc);
            if (vf.frameRate > 1f && Float.isFinite(vf.frameRate)) {
                body.append(String.format(Locale.ROOT, " · %.1f fps", vf.frameRate));
            }
            if (vf.bitrate > 0) {
                body.append(String.format(Locale.ROOT, " · %.2f Mbps", vf.bitrate / 1_000_000f));
            }
            body.append('\n');
        }
        Format af = player == null ? null : player.getAudioFormat();
        if (af != null) {
            String ac = friendlyCodecName(af.sampleMimeType, af.codecs);
            body.append("音频轨：").append(ac.isEmpty() ? (af.sampleMimeType == null ? "未知" : af.sampleMimeType) : ac);
            if (af.channelCount > 0) body.append(" · ").append(af.channelCount).append("ch");
            if (af.sampleRate > 0) body.append(" · ").append(af.sampleRate / 1000).append("kHz");
            body.append('\n');
        }
        body.append("画面比例：").append(RATIO_LABELS[ratioMode]);
        if (player != null && player.getDuration() > 0) {
            body.append(" · 进度：").append(formatTime(player.getCurrentPosition())).append(" / ").append(formatTime(player.getDuration()));
        }

        if (!vodContent.isEmpty()) {
            body.append("\n\n—— 剧情简介 ——\n").append(vodContent);
        }

        ScrollView scroll = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(body.toString());
        tv.setTextSize(13.5f);
        tv.setLineSpacing(dp(3), 1f);
        tv.setPadding(dp(20), dp(14), dp(20), dp(14));
        tv.setTextIsSelectable(true);
        scroll.addView(tv);

        new AlertDialog.Builder(this)
            .setTitle("影片与播放信息")
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .setNeutralButton("切换比例 (" + RATIO_LABELS[(ratioMode + 1) % RATIO_LABELS.length] + ")", (d, w) -> cycleRatio())
            .setOnDismissListener(d -> scheduleHudHide())
            .show();
    }

    private void refreshDrawerList() {
        JSONArray eps = currentEpisodes();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < eps.length(); i++) {
            JSONObject ep = eps.optJSONObject(i);
            String n = ep == null ? ("第" + (i + 1) + "集") : ep.optString("name", "第" + (i + 1) + "集");
            labels.add((i == currentEpIdx ? "▶ " : "") + n);
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(position == currentEpIdx ? 0xFFFF6B5B : Color.WHITE);
                tv.setTextSize(14f);
                return tv;
            }
        };
        drawerList.setAdapter(adapter);
        drawerList.setSelection(Math.max(0, currentEpIdx - 2));
    }

    private void toggleDrawer(boolean show) {
        drawerPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            cancelHudHide();
            drawerList.requestFocus();
        } else {
            scheduleHudHide();
        }
    }

    private void setHudVisible(boolean visible) {
        if (visible && PlayerPipHelper.isInPip(this)) visible = false;
        hudVisible = visible;
        int vis = visible ? View.VISIBLE : View.GONE;
        topBar.setVisibility(vis);
        bottomBar.setVisibility(vis);
        if (visible) scheduleHudHide();
        else cancelHudHide();
    }

    private void scheduleHudHide() {
        cancelHudHide();
        if (player != null && !player.isPlaying()) return;
        if (drawerPanel.getVisibility() == View.VISIBLE) return;
        hudHideTask = () -> {
            if (!destroyed && player != null && player.isPlaying() && !seekingByUser && drawerPanel.getVisibility() != View.VISIBLE) {
                setHudVisible(false);
            }
        };
        main.postDelayed(hudHideTask, HUD_HIDE_DELAY_MS);
    }

    private void cancelHudHide() {
        if (hudHideTask != null) main.removeCallbacks(hudHideTask);
        hudHideTask = null;
    }

    private void cancelLongPress() {
        if (longPressTask != null) main.removeCallbacks(longPressTask);
        longPressTask = null;
    }

    private void updatePlayPauseLabel() {
        boolean playing = player != null && player.isPlaying();
        playPauseBtn.setText(playing ? "暂停" : "播放");
    }

    private void showLoading(String msg) {
        loadingBaseMsg = msg == null ? "正在缓冲…" : msg;
        loadingSpinner.setVisibility(View.VISIBLE);
        statusHintView.setText(loadingBaseMsg);
        statusHintView.setVisibility(View.VISIBLE);
        speedMeter.reset();
        startLoadingSpeedTick();
    }

    private void hideLoading() {
        stopLoadingSpeedTick();
        loadingSpinner.setVisibility(View.GONE);
        statusHintView.setVisibility(View.GONE);
    }

    private void startLoadingSpeedTick() {
        stopLoadingSpeedTick();
        loadingSpeedTask = new Runnable() {
            @Override public void run() {
                if (destroyed || loadingSpinner == null || loadingSpinner.getVisibility() != View.VISIBLE) return;
                String rate = speedMeter.sampleFormatted();
                if (!rate.isEmpty() && statusHintView != null) {
                    statusHintView.setText(loadingBaseMsg + " · " + rate);
                }
                main.postDelayed(this, 1000L);
            }
        };
        main.postDelayed(loadingSpeedTask, 1000L);
    }

    private void stopLoadingSpeedTick() {
        if (loadingSpeedTask != null) {
            main.removeCallbacks(loadingSpeedTask);
            loadingSpeedTask = null;
        }
    }

    private void showOsd(String text) {
        if (PlayerPipHelper.isInPip(this)) return;
        osdToastView.setText(text);
        osdToastView.setVisibility(View.VISIBLE);
        main.removeCallbacks(osdHideRunnable);
        main.postDelayed(osdHideRunnable, 1600L);
    }

    private void hideOsd() {
        main.removeCallbacks(osdHideRunnable);
        osdToastView.setVisibility(View.GONE);
    }

    private void hideOsdDelayed() {
        main.removeCallbacks(osdHideRunnable);
        main.postDelayed(osdHideRunnable, 900L);
    }

    private final Runnable osdHideRunnable = () -> osdToastView.setVisibility(View.GONE);

    private String currentFlag() {
        JSONObject ln = lines.optJSONObject(currentLineIdx);
        return ln == null ? "" : ln.optString("flag", "");
    }

    private JSONArray currentEpisodes() {
        JSONObject ln = lines.optJSONObject(currentLineIdx);
        JSONArray eps = ln == null ? null : ln.optJSONArray("episodes");
        return eps == null ? new JSONArray() : eps;
    }

    private Button chipButton(String text, boolean accent) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(BuildConfig.IS_TV ? 14f : 12.5f);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setBackground(chipDrawable(accent, dp(16)));
        b.setFocusable(true);
        return b;
    }

    private StateListDrawable chipDrawable(boolean accent, int radiusPx) {
        StateListDrawable states = new StateListDrawable();
        GradientDrawable focused = pillDrawable(accent ? 0xFFF25546 : 0xE6343A4A, radiusPx, dp(2), 0xFFFFD166);
        GradientDrawable pressed = pillDrawable(accent ? 0xFFC73B2D : 0xE62A303E, radiusPx, dp(1), 0x88FFFFFF);
        GradientDrawable normal = pillDrawable(accent ? 0xFFE04637 : 0xB820242E, radiusPx, dp(1), 0x33FFFFFF);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, normal);
        return states;
    }

    private GradientDrawable pillDrawable(int color, int radiusPx) {
        return pillDrawable(color, radiusPx, dp(1), 0x33FFFFFF);
    }

    private GradientDrawable pillDrawable(int color, int radiusPx, int strokePx, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radiusPx);
        gd.setStroke(strokePx, strokeColor);
        return gd;
    }

    private LinearLayout.LayoutParams marginStart(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = px;
        return lp;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static String formatTime(long ms) {
        long s = Math.max(0L, ms / 1000L);
        long h = s / 3600L;
        long m = (s % 3600L) / 60L;
        long sec = s % 60L;
        if (h > 0) return String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec);
        return String.format(Locale.ROOT, "%02d:%02d", m, sec);
    }

    private void enterFullscreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
        }
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        enterFullscreen();
        updateOrientButtonLabel();
        applySafeInsets();
        if (rootLayout != null) {
            rootLayout.post(() -> {
                applyAspectRatio();
                updateOrientButtonLabel();
            });
            if (Build.VERSION.SDK_INT >= 28) rootLayout.requestApplyInsets();
        }
    }

    private float currentSubtitleTextSizeSp() {
        float[] sizes = BuildConfig.IS_TV ? SUBTITLE_SIZES_TV : SUBTITLE_SIZES_PHONE;
        int idx = Math.max(0, Math.min(sizes.length - 1, subtitleSizeIndex));
        return sizes[idx];
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (rawLaunchPayloadJson != null && !rawLaunchPayloadJson.isEmpty()) {
            outState.putString("launchPayload", rawLaunchPayloadJson);
        }
        outState.putInt("currentLineIdx", currentLineIdx);
        outState.putInt("currentEpIdx", currentEpIdx);
        outState.putString("activeParseName", activeParseName);
        long pos = player != null ? Math.max(0L, player.getCurrentPosition()) : pendingSeekMs;
        outState.putLong("resumeMs", pos > 0L ? pos : pendingSeekMs);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (PlayerPipHelper.isInPip(this) && wasPlayingBeforePause && !isCastingActive() && player != null) {
            wasPlayingBeforePause = false;
            player.play();
            updatePlayPauseLabel();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        started = true;
        resumedActive = true;
        enteringPip = false;
        TvBoxHook.onActivityResumed(this);
        enterFullscreen();
        if (wasPlayingBeforePause && !isCastingActive() && player != null) {
            wasPlayingBeforePause = false;
            player.play();
            updatePlayPauseLabel();
        }
    }

    @Override protected void onPause() {
        resumedActive = false;
        saveCurrentProgress(false);
        if (!PlayerPipHelper.isInPip(this) && !enteringPip) {
            wasPlayingBeforePause = !isCastingActive() && player != null && player.isPlaying();
            if (player != null) player.pause();
        }
        TvBoxHook.onActivityPaused(this);
        super.onPause();
    }

    @Override protected void onStop() {
        started = false;
        saveCurrentProgress(false);
        WebDavAutoSync.triggerAfterPlayback(this);
        if (!isCastingActive() && player != null && player.isPlaying()) {
            wasPlayingBeforePause = true;
            player.pause();
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        cancelHudHide();
        cancelLongPress();
        stopLoadingSpeedTick();
        if (progressTickTask != null) main.removeCallbacks(progressTickTask);
        if (pendingResolve != null) pendingResolve.cancel(true);
        if (pendingDanmaku != null) pendingDanmaku.cancel(true);
        if (activePlayerRef.get() == this) {
            if ("__dmr__".equals(siteKey)) {
                latestDmrSnapshot = new DmrSnapshot("STOPPED", dmrRawUri, dmrMeta, 0L, latestDmrSnapshot.durationMs);
            }
            activePlayerRef.clear();
        }
        if (player != null) {
            try { player.release(); } catch (Throwable ignored) {}
            player = null;
        }
        if (dlnaService != null) dlnaService.removeListener(dlnaCastListener);
        if (browserService != null) browserService.removeListener(browserCastListener);
        if (dlnaBound) { try { unbindService(dlnaConn); } catch (Exception ignored) {} dlnaBound = false; }
        if (browserBound) { try { unbindService(browserConn); } catch (Exception ignored) {} browserBound = false; }
        resolverPool.shutdownNow();
        castDiscoverPool.shutdownNow();
        danmakuPool.shutdownNow();
        if (registeredLivePlayer) {
            registeredLivePlayer = false;
            PlayerActivity.exitLivePlayer();
        }
        super.onDestroy();
    }
}
