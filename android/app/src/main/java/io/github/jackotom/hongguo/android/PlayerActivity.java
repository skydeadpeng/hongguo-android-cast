package io.github.jackotom.hongguo.android;

import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.File;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** A single native player owns the whole queue; Back never dismisses a media popup first. */
public final class PlayerActivity extends Activity {
    private static final java.util.concurrent.atomic.AtomicInteger LIVE_PLAYERS = new java.util.concurrent.atomic.AtomicInteger();
    // A stuck native lookup must not occupy the ordinary resolver or build a queue of retry threads.
    private static final ExecutorService RETRY_LOOKUP = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
        new SynchronousQueue<>(), task -> { Thread thread = new Thread(task, "hongguo-source-retry"); thread.setDaemon(true); return thread; });
    private static final long RETRY_LOOKUP_TIMEOUT_MS = 30_000L;
    private static final int MEDIA_INFO_VIDEO_NOT_PLAYING = 805;
    private boolean registeredPlayer;
    static boolean hasLivePlayer() { return LIVE_PLAYERS.get() > 0; }
    static void enterLivePlayer() { LIVE_PLAYERS.incrementAndGet(); }
    static void exitLivePlayer() { LIVE_PLAYERS.decrementAndGet(); }
    private DanmakuController danmaku;
    private DanmakuOverlay danmakuOverlay;
    private Button danmakuButton;
    private boolean danmakuEnabled;
    private String danmakuNotice = "弹幕默认关闭，开启后只读匿名时间轴弹幕";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService resolver = Executors.newFixedThreadPool(2);
    private Future<?> resolution;
    private final ExecutorService cacheWorker = Executors.newFixedThreadPool(2);
    private final Set<String> caching = Collections.newSetFromMap(new ConcurrentHashMap<String,Boolean>());
    private VideoView video;
    private Object softLayer; private boolean softActive, sessionSoftFallback, episodeVlcFallback; private PreparedMedia adoptedMedia; private int softToken;
    private FrameLayout playerRoot;
    private MediaPlayer mediaPlayer;
    private String quality = "auto", actualQuality = "auto", protectedQuality = "auto";
    private boolean externalSource;
    private volatile SourcePlaybackSessions.Session activeExternalSession;
    private volatile int externalModuleVariant = -1;
    private int externalHlsVariant = -1;
    private int externalPreferredHlsHeight;
    private int externalHlsReloadSerial;
    private final Set<PreparedMedia> pendingMedia = new HashSet<>();
    private float requestedSpeed = 1f, actualSpeed = Float.NaN;
    private boolean systemSpeedUnsupported;
    private int videoWidth, videoHeight, qualitySerial;
    private volatile QualitySwitch qualitySwitch;
    private static final class PrewarmJob {
        final int generation, targetIndex;
        final JSONObject episode;
        final PreparedMedia media;
        VideoView view;
        MediaPlayer player;
        int videoWidth, videoHeight;
        boolean ready;
        Runnable timeout;
        PrewarmJob(int generation, int targetIndex, JSONObject episode, PreparedMedia media) {
            this.generation = generation; this.targetIndex = targetIndex; this.episode = episode; this.media = media;
        }
    }
    private PrewarmJob prewarm;
    private VideoView retiringVideo;
    private Runnable retireVideoTask;
    private Runnable prewarmRenderWatchdog;
    private boolean prewarmDisabled;
    private boolean deviceEmitsRenderStart;
    private boolean promotedAwaitingRenderStart;
    private long currentPreparedAtMs;
    private volatile boolean prewarmLookupBusy;
    private PreparedMedia queuedSoftMedia;
    private int queuedSoftIndex = -1;
    private String queuedSoftVid;
    private int lookaheadStartedGen = -1;
    private TextView title, status, time;
    private LinearLayout top, bottom;
    private LinearLayout phoneContent, phoneActions, phoneOptions, heading;
    private LinearLayout tvActionsRow, tvOptionsBox;
    private List<Button> tvOptionButtons;
    private ScrollView phoneScroller;
    private Button[] episodeActions;
    private int safeLeft, safeTop, safeRight, safeBottom;
    private Button back, rotateButton, ratioButton, pipButton, lockButton, unlockButton;
    private boolean fillScreen;
    private boolean screenLocked;
    private final PlayerSleepTimer sleepTimer = new PlayerSleepTimer();
    private TextView gestureBadge;
    private final PlayerGestures gestures = new PlayerGestures();
    private boolean speedBoostActive;
    private float speedBeforeBoost = 1f, gestureStartBrightness = 0.5f, gestureStartVolume = 0.5f;
    private int gestureScrubStartMs, gestureScrubTargetMs;
    private Runnable longPressBoostTask, hideGestureBadgeTask, hideUnlockButtonTask;
    private PlayerHud controlsHud;
    private boolean buffering, touchingControls, controlsVisibleAtDown, videoTouchActive, videoTapHideRequested, quietEpisodeSwitch, silentEpisodeTransition, suppressActivityBarsOnSoftSwitch;
    private int hudDialogs, wakeKey = KeyEvent.KEYCODE_UNKNOWN;
    private SeekBar seek;
    private Button previous, toggle, next, autoplayButton, qualityButton, speedButton, sleepButton, listenButton, commentsButton;
    private boolean listenMode, autoBackgroundAudioEnabled, autoListenActivated, enteringPip, screenOffReceiverRegistered;
    private MediaPlayer audioOnlyPlayer;
    private boolean audioOnlyActive, audioOnlyPrepared, softPausedByLifecycle;
    private int audioOnlyToken, audioOnlyPendingSeek = -1;
    private float audioDuckScale = BackgroundAudioPolicy.VOLUME_FULL;
    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                onSystemBackgroundTrigger(BackgroundAudioPolicy.Trigger.SCREEN_OFF);
            }
        }
    };
    private Button castButton;
    private DlnaCastService castService;
    private BrowserCastService browserCastService;
    private boolean browserCastBound, browserCastSelected, showBrowserPairWhenReady;
    private DlnaSession.Snapshot castSnapshot;
    private boolean castBound;
    private volatile boolean castWasActive;
    private String lastCastError = "";
    private final ExecutorService castDiscoveryWorker = Executors.newSingleThreadExecutor();
    private Future<?> castDiscovery;
    private volatile java.util.concurrent.atomic.AtomicBoolean castDiscoveryCancelled;
    private final DlnaCastService.Listener castListener = value -> onProtocolCastSnapshot(false, value);
    private final BrowserCastService.Listener browserCastListener = value -> onProtocolCastSnapshot(true, value);
    private final ServiceConnection browserCastConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed) return;
            browserCastService = ((BrowserCastService.LocalBinder) binder).service();
            browserCastService.addListener(browserCastListener);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            browserCastService = null;
            if (destroyed || !browserCastSelected) return;
            castWasActive = false; prepared = false; castSnapshot = null; browserCastSelected = false;
            status.setText("浏览器投屏服务已断开，请重新连接"); updateButtons(); showControls();
        }
    };
    private final ServiceConnection castConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (destroyed) return;
            castService = ((DlnaCastService.LocalBinder) binder).service();
            castService.addListener(castListener);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            castService = null;
            if (destroyed || browserCastSelected) return;
            if (castWasActive) { castWasActive = false; prepared = false; status.setText("投屏服务已断开，请重新连接电视"); }
            castSnapshot = null; updateButtons(); showControls();
        }
    };
    private LibraryStore store;
    private PlaybackCache cache;
    private JSONObject series, episode, queueSeries, protectedEpisode;
    private String queueIdentity = "", protectedSeriesId = "";
    private volatile PlaybackCache.QueueWindow localWindow;
    private PlaybackCache.QueueWindow protectedWindow;
    private final List<JSONObject> queue = new ArrayList<>();
    private volatile int current, generation;
    private int resumeAt;
    private boolean prepared, completed, active, started, userPaused, dragging, protectedCurrent;
    private String pendingPipErrorMessage;
    private volatile boolean destroyed, autoplay;
    private boolean cleanup, offline;
    private String currentKind = "正在连接片源", lastMediaError;
    private boolean currentManual, currentCache, currentWeb;
    private int lastGoodPosition, sourceShortEdge, automaticCeiling, protectedCeiling;
    private int pendingSeekTarget = -1;
    private long lastKnownDuration;
    private Runnable playbackPrepareTimeout, bufferingTimeout;
    private boolean decoderPreparing;
    private long lastProgressSavedAt;
    private final RecoveryBudget recoveryBudget = new RecoveryBudget();
    static final class RecoveryBudget {
        private int generation; private boolean used;
        synchronized void reset(int token) { generation = token; used = false; }
        synchronized void carry(int previous, int next) { if (generation == previous) generation = next; }
        synchronized boolean take(int token, boolean offline, boolean manual, boolean unsupported) {
            if (token != generation || used || offline || manual || unsupported) return false;
            used = true; return true;
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LIVE_PLAYERS.incrementAndGet(); registeredPlayer = true;
        PlayerFullscreen.prepareWindow(this);
        TvPlayerOrientation.applySavedOnStartup(this);
        try {
            store = new LibraryStore(this); cache = PlaybackCache.get(this);
            series = LibraryStore.series(new JSONObject(getIntent().getStringExtra("series"))); queueSeries = series;
            // Restored sources play through the loopback proxy with one fixed address;
            // Hongguo-only features (history, danmaku, quality ladder, cast) stay off.
            externalSource = !series.optString("seriesId").matches("[0-9]{6,30}");
            JSONObject selected = LibraryStore.episode(new JSONObject(getIntent().getStringExtra("episode")));
            String descriptor = getIntent().getStringExtra("playlist");
            if (descriptor != null && !descriptor.isEmpty()) {
                JSONArray episodes = PlaybackPlaylist.parse(new JSONObject(descriptor), series, selected);
                for (int i = 0; i < episodes.length(); i++) queue.add(episodes.getJSONObject(i));
            } else {
                JSONArray episodes = new JSONArray(getIntent().getStringExtra("episodes"));
                if (episodes.length() == 0 || episodes.length() > 1000) throw new Exception("分集队列无效");
                Set<String> ids = new HashSet<>(); Set<Integer> indexes = new HashSet<>();
                for (int i = 0; i < episodes.length(); i++) {
                    JSONObject item = LibraryStore.episode(episodes.getJSONObject(i));
                    if (!ids.add(item.getString("vid")) || !indexes.add(item.getInt("index"))) throw new Exception("分集队列重复");
                    queue.add(item);
                }
                queue.sort(Comparator.comparingInt(item -> item.optInt("index")));
            }
            current = PlaybackPlaylist.find(queue, series.getString("seriesId"), selected.getString("vid"), selected.getInt("index"), queueSeries);
            if (current < 0) throw new Exception("分集不在队列中");
            autoplay = state == null ? getIntent().getBooleanExtra("autoplay", true) : state.getBoolean("autoplay", true);
            cleanup = getIntent().getBooleanExtra("cleanupPlaybackCache", true);
            offline = getIntent().getBooleanExtra("download", false);
            JSONObject defaults = PlayerOptions.read(this);
            danmakuEnabled = state == null && getIntent().hasExtra("danmaku")
                ? getIntent().getBooleanExtra("danmaku", defaults.optBoolean("danmaku", false))
                : defaults.optBoolean("danmaku", false);
            autoBackgroundAudioEnabled = !BuildConfig.IS_TV && defaults.optBoolean("autoBackgroundAudio", false);
            quality = PlayerOptions.quality(state == null ? getIntent().getStringExtra("quality") == null ? defaults.getString("quality") : getIntent().getStringExtra("quality") : state.getString("quality", defaults.getString("quality")));
            actualQuality = state == null ? quality : MediaQuality.normalize(state.getString("actualQuality", quality));
            automaticCeiling = restoreAutomaticCeiling(state);
            requestedSpeed = PlayerOptions.speed(state == null ? getIntent().getDoubleExtra("speed", defaults.getDouble("speed")) : state.getDouble("speed", defaults.getDouble("speed")));
            boolean restored = restoreSelection(state);
            series = owner(queue.get(current));
            buildViews();
            int intentStart = state == null ? getIntent().getIntExtra("startPositionMs", -1) : -1;
            int position = restored ? Math.max(0, state.getInt("position"))
                : intentStart >= 0 ? intentStart
                : externalSource ? SourceHistoryStore.position(this, series.optString("seriesId", ""), queue.get(current).optString("vid", ""))
                : store.position(series, queue.get(current));
            String initial = state == null ? getIntent().getStringExtra("url") : null;
            loadAt(current, initial, position, restored && state.getBoolean("userPaused", false));
            main.post(tick);
            main.postDelayed(nextTransitionPulse, 1500);
            if (!BuildConfig.IS_TV) {
                castBound = bindService(new Intent(this, DlnaCastService.class), castConnection, BIND_AUTO_CREATE);
                browserCastBound = bindService(new Intent(this, BrowserCastService.class), browserCastConnection, BIND_AUTO_CREATE);
                registerScreenOffReceiver();
            }
        } catch (Exception error) {
            android.util.Log.e("HongguoPlayer", "播放信息无效", error);
            Toast.makeText(this, "播放信息无效：" + error.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }
    private void applyImmersiveUi() {
        PlayerFullscreen.applyImmersive(this);
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private Button button(String text, Runnable action) {
        Button b = new Button(this); b.setText(text); b.setTextColor(0xffffffff); b.setTextSize(BuildConfig.IS_TV ? 17 : 12);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(dp(BuildConfig.IS_TV ? 48 : 32)); b.setPadding(dp(BuildConfig.IS_TV ? 8 : 6), 0, dp(BuildConfig.IS_TV ? 8 : 6), 0);
        if (!BuildConfig.IS_TV) {
            b.setAllCaps(false); b.setIncludeFontPadding(false);
            if (Build.VERSION.SDK_INT >= 21) { b.setStateListAnimator(null); b.setElevation(0f); }
        }
        b.setContentDescription(text); b.setOnClickListener(view -> { showControls(); action.run(); }); return b;
    }
    private TextView label(int size) { TextView v = new TextView(this); v.setTextColor(0xffffffff); v.setTextSize(size); return v; }
    private GradientDrawable verticalScrim(int[] colors) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
    }
    private GradientDrawable pillShape(int fill, int strokeColor, int strokeWidth, float radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.RECTANGLE);
        shape.setCornerRadius(radius);
        shape.setColor(fill);
        if (strokeWidth > 0 && strokeColor != 0) shape.setStroke(strokeWidth, strokeColor);
        return shape;
    }
    private void stylePhonePill(Button button, int normalFill, int pressedFill, int disabledFill, int strokeColor, int disabledStroke, int radiusDp, int enabledText, int disabledText, boolean bold) {
        int stroke = strokeColor == 0 ? 0 : Math.max(1, Math.round(getResources().getDisplayMetrics().density * 0.75f));
        float radius = dp(radiusDp);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{-android.R.attr.state_enabled}, pillShape(disabledFill, disabledStroke, stroke, radius));
        bg.addState(new int[]{android.R.attr.state_pressed}, pillShape(pressedFill, strokeColor, stroke, radius));
        bg.addState(new int[0], pillShape(normalFill, strokeColor, stroke, radius));
        button.setBackground(bg);
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]}, new int[]{disabledText, enabledText}));
        button.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        button.setGravity(Gravity.CENTER);
    }
    private void stylePhoneControls() {
        top.setClickable(true);
        top.setBackground(verticalScrim(new int[]{0xd0080a0f, 0x6e080a0f, 0x00080a0f}));
        bottom.setClickable(true);
        bottom.setBackground(verticalScrim(new int[]{0x00080a0f, 0x68080a0f, 0xc4080a0f, 0xeb080a0f}));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setShadowLayer(2f, 0f, 1f, 0xaa000000);
        status.setTextColor(0xb8e6eaf2); status.setShadowLayer(2f, 0f, 1f, 0x99000000);
        time.setTextColor(0xdbe8ecf2); time.setShadowLayer(2f, 0f, 1f, 0x99000000);
        stylePhonePill(back, 0x5914171f, 0x8c282e3d, 0x2614171f, 0x2effffff, 0x12ffffff, 16, 0xfff5f7fa, 0x66ffffff, false);
        back.setPadding(dp(8), 0, dp(8), 0);
        if (rotateButton != null) {
            stylePhonePill(rotateButton, 0x5914171f, 0x8c282e3d, 0x2614171f, 0x2effffff, 0x12ffffff, 16, 0xfff5f7fa, 0x66ffffff, false);
            rotateButton.setPadding(dp(8), 0, dp(8), 0);
        }
        if (ratioButton != null) {
            stylePhonePill(ratioButton, 0x5914171f, 0x8c282e3d, 0x2614171f, 0x2effffff, 0x12ffffff, 16, 0xfff5f7fa, 0x66ffffff, false);
            ratioButton.setPadding(dp(8), 0, dp(8), 0);
        }
        if (pipButton != null) {
            stylePhonePill(pipButton, 0x5914171f, 0x8c282e3d, 0x2614171f, 0x2effffff, 0x12ffffff, 16, 0xfff5f7fa, 0x66ffffff, false);
            pipButton.setPadding(dp(8), 0, dp(8), 0);
        }
        if (lockButton != null) {
            stylePhonePill(lockButton, 0x5914171f, 0x8c282e3d, 0x2614171f, 0x2effffff, 0x12ffffff, 16, 0xfff5f7fa, 0x66ffffff, false);
            lockButton.setPadding(dp(8), 0, dp(8), 0);
        }
        if (unlockButton != null) {
            stylePhonePill(unlockButton, 0xe6e8503a, 0xffc93e2a, 0x4de8503a, 0x33ffffff, 0x12ffffff, 18, 0xffffffff, 0x80ffffff, true);
            unlockButton.setPadding(dp(14), dp(8), dp(14), dp(8));
        }
        for (Button item : episodeActions) {
            item.setPadding(dp(3), 0, dp(3), 0);
            if (item == toggle) stylePhonePill(item, 0xe6e8503a, 0xffc93e2a, 0x4de8503a, 0, 0, 10, 0xffffffff, 0x80ffffff, true);
            else stylePhonePill(item, 0x26ffffff, 0x4dffffff, 0x10ffffff, 0x24ffffff, 0x10ffffff, 10, 0xfff5f7fa, 0x55ffffff, false);
        }
        stylePhonePill(qualityButton, 0x18ffffff, 0x38ffffff, 0x0cffffff, 0x1affffff, 0x0dffffff, 14, 0xdce8ecf2, 0x50ffffff, false);
        stylePhonePill(speedButton, 0x18ffffff, 0x38ffffff, 0x0cffffff, 0x1affffff, 0x0dffffff, 14, 0xdce8ecf2, 0x50ffffff, false);
        if (danmakuButton != null) stylePhonePill(danmakuButton, 0x18ffffff, 0x38ffffff, 0x0cffffff, 0x1affffff, 0x0dffffff, 14, 0xdce8ecf2, 0x50ffffff, false);
        if (commentsButton != null) stylePhonePill(commentsButton, 0x18ffffff, 0x38ffffff, 0x0cffffff, 0x1affffff, 0x0dffffff, 14, 0xdce8ecf2, 0x50ffffff, false);
        if (listenButton != null) stylePhonePill(listenButton, 0x18ffffff, 0x38ffffff, 0x0cffffff, 0x1affffff, 0x0dffffff, 14, 0xdce8ecf2, 0x50ffffff, false);
        if (sleepButton != null) stylePhonePill(sleepButton, 0x18ffffff, 0x38ffffff, 0x0cffffff, 0x1affffff, 0x0dffffff, 14, 0xdce8ecf2, 0x50ffffff, false);
        if (Build.VERSION.SDK_INT >= 21) {
            seek.setSplitTrack(false);
            seek.setProgressTintList(ColorStateList.valueOf(0xffe8503a));
            seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x4dffffff));
            seek.setSecondaryProgressTintList(ColorStateList.valueOf(0x66ffffff));
        }
        seek.setPadding(dp(8), dp(4), dp(8), dp(4));
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setSize(dp(12), dp(12));
        thumb.setColor(0xffffffff);
        thumb.setStroke(dp(1), 0x33000000);
        seek.setThumb(thumb);
        seek.setThumbOffset(dp(6));
    }
    private void buildViews() {
        FrameLayout root = new FrameLayout(this); playerRoot = root; root.setBackgroundColor(0xff000000);
        video = new VideoView(this); video.setFocusable(true); video.setFocusableInTouchMode(true);
        if (prefersDirectSoftDecoder(decoderMode())) {
            // Avoid allocating a redundant base SurfaceView overlay when launching Media3/libVLC directly.
            video.setVisibility(View.GONE);
        }
        root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) {
                applyAspectRatio();
                if (BuildConfig.IS_TV) adaptTvOrientationLayout();
            }
        });
        installVideoTouch(video);
        // Forward touches on letterbox margins around aspect-fitted video to the same tap/swipe handler.
        root.setOnTouchListener((target, event) -> video != null && video.dispatchTouchEvent(event));
        danmakuOverlay = new DanmakuOverlay(this, new DanmakuOverlay.Clock() {
            public long position() { return prepared && video != null ? Math.max(0, video.getCurrentPosition()) : Math.max(0, resumeAt); }
            public boolean playing() { return active && prepared && !completed && !userPaused && !buffering && !dragging && !casting() && !castWasActive && video != null && video.isPlaying(); }
        });
        root.addView(danmakuOverlay, new FrameLayout.LayoutParams(-1, -1));
        if (!externalSource) danmaku = new DanmakuController(this, main, danmakuOverlay, value -> { danmakuNotice = value; updateDanmakuButton(); });
        gestureBadge = new TextView(this);
        gestureBadge.setTextColor(0xffffffff);
        gestureBadge.setTextSize(BuildConfig.IS_TV ? 18 : 13);
        gestureBadge.setTypeface(Typeface.DEFAULT_BOLD);
        gestureBadge.setPadding(dp(16), dp(8), dp(16), dp(8));
        gestureBadge.setBackground(pillShape(0xd912151e, 0x38ffffff, Math.max(1, dp(1)), dp(20)));
        gestureBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        root.addView(gestureBadge, badgeLp);
        if (!BuildConfig.IS_TV) {
            unlockButton = button("已锁屏 · 解锁", this::unlockScreen);
            unlockButton.setVisibility(View.GONE);
            FrameLayout.LayoutParams unlockLp = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL);
            unlockLp.leftMargin = dp(18);
            root.addView(unlockButton, unlockLp);
        }
        top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL); top.setPadding(dp(8), dp(8), dp(8), dp(8)); top.setBackgroundColor(0xbb101014);
        back = button("‹ 返回", this::exitPlayer);
        top.addView(back, new LinearLayout.LayoutParams(dp(BuildConfig.IS_TV ? 86 : 60), dp(BuildConfig.IS_TV ? 48 : 32)));
        heading = new LinearLayout(this); heading.setOrientation(LinearLayout.VERTICAL); heading.setPadding(dp(8), 0, dp(8), 0);
        title = label(BuildConfig.IS_TV ? 20 : 14); title.setMaxLines(1); status = label(BuildConfig.IS_TV ? 12 : 11); status.setMaxLines(BuildConfig.IS_TV ? 2 : 1);
        heading.addView(title); heading.addView(status); top.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (!BuildConfig.IS_TV) {
            lockButton = button("锁屏", () -> setScreenLocked(true));
            LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(dp(48), dp(32));
            lockLp.rightMargin = dp(6);
            top.addView(lockButton, lockLp);
            if (PlayerPipHelper.isSupported(this)) {
                pipButton = button("小窗", this::enterPipMode);
                LinearLayout.LayoutParams pipLp = new LinearLayout.LayoutParams(dp(48), dp(32));
                pipLp.rightMargin = dp(6);
                top.addView(pipButton, pipLp);
            }
            ratioButton = button("适应", this::toggleAspectRatio);
            LinearLayout.LayoutParams ratioLp = new LinearLayout.LayoutParams(dp(54), dp(32));
            ratioLp.rightMargin = dp(6);
            top.addView(ratioButton, ratioLp);
            rotateButton = button("横屏", this::toggleOrientation);
            top.addView(rotateButton, new LinearLayout.LayoutParams(dp(58), dp(32)));
            updateRotateButton();
            updateRatioButton();
        } else {
            rotateButton = button("竖屏", this::toggleOrientation);
            top.addView(rotateButton, new LinearLayout.LayoutParams(dp(78), dp(48)));
            updateRotateButton();
        }
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        bottom = new LinearLayout(this); bottom.setOrientation(LinearLayout.VERTICAL); bottom.setBackgroundColor(0xcc101014);
        LinearLayout content = bottom;
        if (BuildConfig.IS_TV) bottom.setPadding(dp(10), dp(8), dp(10), dp(12));
        else {
            phoneContent = new LinearLayout(this); phoneContent.setOrientation(LinearLayout.VERTICAL); content = phoneContent;
            phoneScroller = new ScrollView(this); phoneScroller.setFillViewport(false); phoneScroller.setClipToPadding(false);
            phoneScroller.addView(content, new ScrollView.LayoutParams(-1, -2));
            bottom.addView(phoneScroller, new LinearLayout.LayoutParams(-1, -2));
            back.setContentDescription("返回上一页");
            title.setEllipsize(android.text.TextUtils.TruncateAt.END); status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        if (BuildConfig.IS_TV) {
            time = label(12); content.addView(time);
            seek = new SeekBar(this); seek.setContentDescription("播放进度"); content.addView(seek, new LinearLayout.LayoutParams(-1, dp(40)));
        } else {
            LinearLayout progressRow = new LinearLayout(this); progressRow.setGravity(Gravity.CENTER_VERTICAL);
            seek = new SeekBar(this); seek.setContentDescription("播放进度");
            progressRow.addView(seek, new LinearLayout.LayoutParams(0, dp(26), 1));
            time = label(11); time.setMaxLines(1); time.setPadding(dp(8), 0, dp(2), 0);
            progressRow.addView(time, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(-1, -2);
            progressLp.bottomMargin = dp(4);
            content.addView(progressRow, progressLp);
        }
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) { dragging = true; showControls(); }
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    time.setText(format(progress) + " / " + format(playbackDuration()));
                    // DPAD adjusts a SeekBar without touch-start/touch-stop callbacks.
                    if (!dragging && prepared && !castCommand("seek", progress)) {
                        pendingSeekTarget = -1; lastGoodPosition = Math.max(0, progress); video.seekTo(progress);
                    }
                }
            }
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (prepared && !castCommand("seek", bar.getProgress())) {
                    pendingSeekTarget = -1; lastGoodPosition = Math.max(0, bar.getProgress()); video.seekTo(bar.getProgress());
                }
                showControls();
            }
        });
        LinearLayout actions = new LinearLayout(this); actions.setGravity(Gravity.CENTER_VERTICAL);
        previous = button("上一集", () -> move(-1)); toggle = button("暂停", this::togglePlayback); next = button("下一集", () -> move(1));
        Button select = button("选集", this::selectEpisode);
        autoplayButton = button("连播 开", () -> {
            autoplay = !autoplay;
            if (!castCommand("autoplay", autoplay ? 1 : 0)) {
                if (autoplay) {
                    if ((prepared || softActive) && !offline) {
                        schedulePrefetch(generation);
                        maybePrepareNextTransition();
                    }
                } else {
                    cancelPrewarm();
                    clearQueuedSoftNext();
                }
            }
            updateButtons();
        });
        castButton = BuildConfig.IS_TV ? null : button("投屏", this::showCastChoices);
        episodeActions = BuildConfig.IS_TV ? new Button[]{previous, toggle, next, select, autoplayButton} : new Button[]{previous, toggle, next, select, autoplayButton, castButton};
        for (Button b : episodeActions) actions.addView(b, new LinearLayout.LayoutParams(0, dp(BuildConfig.IS_TV ? 50 : 34), 1));
        content.addView(actions); phoneActions = BuildConfig.IS_TV ? null : actions; tvActionsRow = BuildConfig.IS_TV ? actions : null;
        LinearLayout options = new LinearLayout(this);
        qualityButton = button("清晰度 自动", this::selectQuality); speedButton = button("倍速 1×", this::selectSpeed);
        options.addView(qualityButton, new LinearLayout.LayoutParams(0, dp(BuildConfig.IS_TV ? 46 : 28), 1));
        options.addView(speedButton, new LinearLayout.LayoutParams(0, dp(BuildConfig.IS_TV ? 46 : 28), 1));
        danmakuButton = externalSource ? null : button("弹幕 关", this::toggleDanmaku);
        if (danmakuButton != null) { options.addView(danmakuButton, new LinearLayout.LayoutParams(0, dp(BuildConfig.IS_TV ? 46 : 28), 1)); updateDanmakuButton(); }
        commentsButton = externalSource ? null : button("热评", this::showReviewsDialog);
        if (commentsButton != null) options.addView(commentsButton, new LinearLayout.LayoutParams(0, dp(BuildConfig.IS_TV ? 46 : 28), 1));
        listenButton = BuildConfig.IS_TV ? null : button("听剧", this::toggleListenMode);
        if (listenButton != null) {
            listenButton.setOnLongClickListener(v -> { showControls(); showListenModeDialog(); return true; });
            options.addView(listenButton, new LinearLayout.LayoutParams(0, dp(28), 1));
        }
        sleepButton = button("定时", this::selectSleepTimer);
        options.addView(sleepButton, new LinearLayout.LayoutParams(0, dp(BuildConfig.IS_TV ? 46 : 28), 1));
        if (BuildConfig.IS_TV) {
            ratioButton = button("画面 自适应", this::toggleAspectRatio);
            options.addView(ratioButton, new LinearLayout.LayoutParams(0, dp(46), 1));
            updateRatioButton();
            tvOptionButtons = new ArrayList<>();
            tvOptionButtons.add(qualityButton);
            tvOptionButtons.add(speedButton);
            if (danmakuButton != null) tvOptionButtons.add(danmakuButton);
            if (commentsButton != null) tvOptionButtons.add(commentsButton);
            tvOptionButtons.add(sleepButton);
            tvOptionButtons.add(ratioButton);
            tvOptionsBox = new LinearLayout(this);
            tvOptionsBox.setOrientation(LinearLayout.VERTICAL);
            tvOptionsBox.addView(options, new LinearLayout.LayoutParams(-1, -2));
            content.addView(tvOptionsBox);
        } else {
            content.addView(options);
        }
        phoneOptions = BuildConfig.IS_TV ? null : options;
        if (!BuildConfig.IS_TV) stylePhoneControls();
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);
        if (!BuildConfig.IS_TV) installPhoneLayout();
        else adaptTvOrientationLayout();
        controlsHud = new PlayerHud(new PlayerHud.Scheduler() {
            public void cancel(Runnable action) { main.removeCallbacks(action); }
            public void later(Runnable action, long delay) { main.postDelayed(action, delay); }
        }, visible -> {
            top.setVisibility(visible ? View.VISIBLE : View.GONE);
            bottom.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (!visible && video != null && !softActive) video.requestFocus();
        });
        video.requestFocus(); showControls();
    }
    private void installPhoneLayout() {
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams attributes = getWindow().getAttributes();
            attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(attributes);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            playerRoot.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                setPhoneSafeArea(safe.left, safe.top, safe.right, safe.bottom);
                return WindowInsets.CONSUMED;
            });
        } else if (Build.VERSION.SDK_INT >= 28) {
            playerRoot.setOnApplyWindowInsetsListener((view, insets) -> {
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout == null && view != null) {
                    WindowInsets root = view.getRootWindowInsets();
                    if (root != null && root != insets) cutout = root.getDisplayCutout();
                }
                setPhoneSafeArea(cutout == null ? 0 : cutout.getSafeInsetLeft(), cutout == null ? 0 : cutout.getSafeInsetTop(),
                    cutout == null ? 0 : cutout.getSafeInsetRight(), cutout == null ? 0 : cutout.getSafeInsetBottom());
                return insets;
            });
        }
        playerRoot.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) applyPhoneLayout();
        });
        top.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom - top != oldBottom - oldTop) applyPhoneLayout();
        });
        applyPhoneLayout();
        if (Build.VERSION.SDK_INT >= 20) playerRoot.requestApplyInsets();
    }
    private void setPhoneSafeArea(int left, int top, int right, int bottom) {
        safeLeft = Math.max(0, left); safeTop = Math.max(0, top); safeRight = Math.max(0, right); safeBottom = Math.max(0, bottom);
        applyPhoneLayout();
    }
    private void applyPhoneLayout() {
        if (BuildConfig.IS_TV || playerRoot == null || phoneContent == null) return;
        float density = getResources().getDisplayMetrics().density;
        int width = playerRoot.getWidth() > 0 ? playerRoot.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int height = playerRoot.getHeight() > 0 ? playerRoot.getHeight() : getResources().getDisplayMetrics().heightPixels;
        int contentWidth = Math.max(1, width - safeLeft - safeRight);
        int availableHeight = Math.max(1, Math.round((height - safeTop - safeBottom) / density));
        MobileLayoutPolicy.Layout layout = MobileLayoutPolicy.phone(Math.round(contentWidth / density), availableHeight, getResources().getConfiguration().fontScale);
        int gap = dp(layout.gap);
        View focused = playerRoot.findFocus();
        top.setPadding(dp(10) + safeLeft, dp(layout.padding) + safeTop, dp(10) + safeRight, dp(layout.padding + 4));
        back.setMinHeight(dp(layout.buttonHeight)); back.setMinimumHeight(dp(layout.buttonHeight));
        back.setTextSize(layout.actionTextSize);
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(layout.backWidth), -2));
        if (lockButton != null) {
            lockButton.setMinHeight(dp(layout.buttonHeight)); lockButton.setMinimumHeight(dp(layout.buttonHeight));
            lockButton.setTextSize(layout.actionTextSize);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(Math.max(44, layout.backWidth - 10)), -2);
            llp.rightMargin = dp(6);
            lockButton.setLayoutParams(llp);
        }
        if (pipButton != null) {
            pipButton.setMinHeight(dp(layout.buttonHeight)); pipButton.setMinimumHeight(dp(layout.buttonHeight));
            pipButton.setTextSize(layout.actionTextSize);
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(Math.max(44, layout.backWidth - 10)), -2);
            plp.rightMargin = dp(6);
            pipButton.setLayoutParams(plp);
        }
        if (ratioButton != null) {
            ratioButton.setMinHeight(dp(layout.buttonHeight)); ratioButton.setMinimumHeight(dp(layout.buttonHeight));
            ratioButton.setTextSize(layout.actionTextSize);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(Math.max(48, layout.backWidth - 6)), -2);
            rlp.rightMargin = dp(6);
            ratioButton.setLayoutParams(rlp);
            updateRatioButton();
        }
        if (rotateButton != null) {
            rotateButton.setMinHeight(dp(layout.buttonHeight)); rotateButton.setMinimumHeight(dp(layout.buttonHeight));
            rotateButton.setTextSize(layout.actionTextSize);
            rotateButton.setLayoutParams(new LinearLayout.LayoutParams(dp(layout.backWidth), -2));
            updateRotateButton();
        }
        title.setTextSize(layout.titleSize); status.setTextSize(layout.statusSize); status.setMaxLines(1);
        phoneContent.setPadding(dp(10), dp(2), dp(10), dp(layout.padding + 2));
        bottom.setPadding(safeLeft, dp(layout.compact ? 8 : 12), safeRight, safeBottom);
        phoneActions.removeAllViews(); phoneActions.setOrientation(LinearLayout.VERTICAL);
        for (int start = 0; start < episodeActions.length; start += layout.columns) {
            LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = start; i < Math.min(episodeActions.length, start + layout.columns); i++)
                addPhoneButton(row, episodeActions[i], layout.buttonHeight, layout.actionTextSize, true, 1f, i == start ? 0 : gap);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, -2);
            rowParams.topMargin = start == 0 ? 0 : gap;
            phoneActions.addView(row, rowParams);
        }
        phoneOptions.removeAllViews(); phoneOptions.setOrientation(LinearLayout.VERTICAL);
        phoneOptions.setPadding(0, gap, 0, 0);
        if (layout.optionColumns == 3) {
            LinearLayout mediaOptions = new LinearLayout(this);
            mediaOptions.setOrientation(LinearLayout.HORIZONTAL); mediaOptions.setGravity(Gravity.CENTER_VERTICAL);
            addPhoneButton(mediaOptions, qualityButton, layout.optionHeight, layout.optionTextSize, true, 1.25f, 0);
            addPhoneButton(mediaOptions, speedButton, layout.optionHeight, layout.optionTextSize, true, 1f, gap);
            if (danmakuButton != null) addPhoneButton(mediaOptions, danmakuButton, layout.optionHeight, layout.optionTextSize, true, .95f, gap);
            if (commentsButton != null) addPhoneButton(mediaOptions, commentsButton, layout.optionHeight, layout.optionTextSize, true, .78f, gap);
            if (listenButton != null) addPhoneButton(mediaOptions, listenButton, layout.optionHeight, layout.optionTextSize, true, .82f, gap);
            if (sleepButton != null) addPhoneButton(mediaOptions, sleepButton, layout.optionHeight, layout.optionTextSize, true, .78f, gap);
            phoneOptions.addView(mediaOptions, new LinearLayout.LayoutParams(-1, -2));
        } else if (layout.optionColumns == 2) {
            LinearLayout mediaOptions = new LinearLayout(this);
            mediaOptions.setOrientation(LinearLayout.HORIZONTAL); mediaOptions.setGravity(Gravity.CENTER_VERTICAL);
            addPhoneButton(mediaOptions, qualityButton, layout.optionHeight, layout.optionTextSize, true, 1.2f, 0);
            addPhoneButton(mediaOptions, speedButton, layout.optionHeight, layout.optionTextSize, true, 1f, gap);
            phoneOptions.addView(mediaOptions, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout extraOptions = new LinearLayout(this);
            extraOptions.setOrientation(LinearLayout.HORIZONTAL); extraOptions.setGravity(Gravity.CENTER_VERTICAL);
            int extraCount = 0;
            if (danmakuButton != null) { addPhoneButton(extraOptions, danmakuButton, layout.optionHeight, layout.optionTextSize, true, 1f, 0); extraCount++; }
            if (commentsButton != null) { addPhoneButton(extraOptions, commentsButton, layout.optionHeight, layout.optionTextSize, true, .9f, extraCount > 0 ? gap : 0); extraCount++; }
            if (listenButton != null) { addPhoneButton(extraOptions, listenButton, layout.optionHeight, layout.optionTextSize, true, .9f, extraCount > 0 ? gap : 0); extraCount++; }
            if (sleepButton != null) { addPhoneButton(extraOptions, sleepButton, layout.optionHeight, layout.optionTextSize, true, .9f, extraCount > 0 ? gap : 0); }
            LinearLayout.LayoutParams extraLp = new LinearLayout.LayoutParams(-1, -2);
            extraLp.topMargin = gap;
            phoneOptions.addView(extraOptions, extraLp);
        } else {
            addPhoneButton(phoneOptions, qualityButton, layout.optionHeight, layout.optionTextSize, false, 0f, 0);
            addPhoneButton(phoneOptions, speedButton, layout.optionHeight, layout.optionTextSize, false, 0f, gap);
            if (danmakuButton != null) addPhoneButton(phoneOptions, danmakuButton, layout.optionHeight, layout.optionTextSize, false, 0f, gap);
            if (commentsButton != null) addPhoneButton(phoneOptions, commentsButton, layout.optionHeight, layout.optionTextSize, false, 0f, gap);
            if (listenButton != null) addPhoneButton(phoneOptions, listenButton, layout.optionHeight, layout.optionTextSize, false, 0f, gap);
            if (sleepButton != null) addPhoneButton(phoneOptions, sleepButton, layout.optionHeight, layout.optionTextSize, false, 0f, gap);
        }
        top.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        phoneContent.measure(View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int maxHeight = layout.controlsHeight(availableHeight, (int) Math.ceil(phoneContent.getMeasuredHeight() / density),
            (int) Math.ceil((top.getMeasuredHeight() - safeTop) / density));
        phoneScroller.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(maxHeight)));
        if (focused != null) focused.requestFocus();
    }
    private void addPhoneButton(LinearLayout parent, Button item, int minimumHeight, int textSize, boolean weighted, float weight, int leadingGap) {
        if (item.getParent() instanceof ViewGroup) ((ViewGroup) item.getParent()).removeView(item);
        item.setMinHeight(dp(minimumHeight)); item.setMinimumHeight(dp(minimumHeight));
        item.setTextSize(textSize);
        item.setMaxLines(getResources().getConfiguration().fontScale > 1.3f ? 2 : 1);
        item.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams params = weighted ? new LinearLayout.LayoutParams(0, -2, weight) : new LinearLayout.LayoutParams(-1, -2);
        if (weighted) params.leftMargin = leadingGap; else params.topMargin = leadingGap;
        parent.addView(item, params);
    }
    private boolean isLandscape() {
        return TvPlayerOrientation.isActivityLandscape(this, playerRoot);
    }
    private void toggleOrientation() {
        boolean toPortrait = TvPlayerOrientation.toggle(this, playerRoot, true);
        if (rotateButton != null) {
            boolean previewLandscape = !toPortrait;
            rotateButton.setText(TvPlayerOrientation.buttonLabel(previewLandscape));
            rotateButton.setContentDescription(TvPlayerOrientation.buttonDescription(previewLandscape));
        }
        showGestureBadge(toPortrait ? "画面：竖屏播放" : "画面：横屏播放", false, 900L);
    }
    private void updateRotateButton() {
        if (rotateButton == null) return;
        boolean land = isLandscape();
        rotateButton.setText(TvPlayerOrientation.buttonLabel(land));
        rotateButton.setContentDescription(TvPlayerOrientation.buttonDescription(land));
    }
    private void adaptTvOrientationLayout() {
        if (!BuildConfig.IS_TV || playerRoot == null) return;
        updateRotateButton();
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = playerRoot.getWidth() > 0 ? playerRoot.getWidth() : dm.widthPixels;
        int h = playerRoot.getHeight() > 0 ? playerRoot.getHeight() : dm.heightPixels;
        boolean compact = TvPlayerOrientation.needsCompactTvPortraitHud(w, h, dm.density);
        View focused = playerRoot.findFocus();
        if (back != null) {
            back.setTextSize(compact ? 13.5f : 17f);
            back.setSingleLine(true);
            back.setPadding(dp(compact ? 4 : 8), 0, dp(compact ? 4 : 8), 0);
            back.setMinHeight(dp(compact ? 38 : 48));
            back.setLayoutParams(new LinearLayout.LayoutParams(dp(compact ? 66 : 86), dp(compact ? 38 : 48)));
        }
        if (rotateButton != null) {
            rotateButton.setTextSize(compact ? 13.5f : 17f);
            rotateButton.setSingleLine(true);
            rotateButton.setPadding(dp(compact ? 4 : 8), 0, dp(compact ? 4 : 8), 0);
            rotateButton.setMinHeight(dp(compact ? 38 : 48));
            rotateButton.setLayoutParams(new LinearLayout.LayoutParams(dp(compact ? 62 : 78), dp(compact ? 38 : 48)));
        }
        if (title != null) {
            title.setTextSize(compact ? 15f : 20f);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        if (status != null) {
            status.setTextSize(compact ? 11f : 12f);
            status.setMaxLines(compact ? 1 : 2);
            status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        if (tvActionsRow != null && episodeActions != null) {
            int actionH = dp(compact ? 40 : 50);
            int padX = dp(compact ? 3 : 8);
            for (Button b : episodeActions) {
                if (b == null) continue;
                b.setTextSize(compact ? 13f : 17f);
                b.setMinHeight(actionH);
                b.setPadding(padX, 0, padX, 0);
                b.setSingleLine(compact);
                b.setEllipsize(android.text.TextUtils.TruncateAt.END);
                ViewGroup.LayoutParams lp = b.getLayoutParams();
                if (lp != null) { lp.height = actionH; b.setLayoutParams(lp); }
            }
        }
        if (tvOptionsBox != null && tvOptionButtons != null && !tvOptionButtons.isEmpty()) {
            for (Button b : tvOptionButtons) {
                if (b.getParent() instanceof ViewGroup) ((ViewGroup) b.getParent()).removeView(b);
            }
            tvOptionsBox.removeAllViews();
            int optH = dp(compact ? 38 : 46);
            int padX = dp(compact ? 3 : 8);
            for (Button b : tvOptionButtons) {
                b.setTextSize(compact ? 12.5f : 17f);
                b.setMinHeight(optH);
                b.setPadding(padX, 0, padX, 0);
                b.setSingleLine(compact);
                b.setEllipsize(android.text.TextUtils.TruncateAt.END);
            }
            if (!compact) {
                LinearLayout row = new LinearLayout(this);
                for (Button b : tvOptionButtons) row.addView(b, new LinearLayout.LayoutParams(0, optH, 1f));
                tvOptionsBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
            } else {
                int split = (tvOptionButtons.size() + 1) / 2;
                LinearLayout row1 = new LinearLayout(this);
                for (int i = 0; i < split; i++) row1.addView(tvOptionButtons.get(i), new LinearLayout.LayoutParams(0, optH, 1f));
                tvOptionsBox.addView(row1, new LinearLayout.LayoutParams(-1, -2));
                LinearLayout row2 = new LinearLayout(this);
                for (int i = split; i < tvOptionButtons.size(); i++) row2.addView(tvOptionButtons.get(i), new LinearLayout.LayoutParams(0, optH, 1f));
                tvOptionsBox.addView(row2, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        if (focused != null) focused.requestFocus();
    }
    private void toggleAspectRatio() {
        fillScreen = !fillScreen;
        updateRatioButton();
        applyAspectRatio();
        showGestureBadge(fillScreen ? "画面：铺满屏幕" : "画面：自适应比例", false, 900L);
    }
    private void updateRatioButton() {
        if (ratioButton == null) return;
        ratioButton.setText(BuildConfig.IS_TV ? (fillScreen ? "画面 铺满" : "画面 自适应") : (fillScreen ? "铺满" : "适应"));
        ratioButton.setContentDescription(fillScreen ? "当前铺满屏幕，点击切换自适应比例" : "当前自适应比例，点击切换铺满屏幕");
    }
    private void applyAspectRatio() {
        if (video == null || playerRoot == null) return;
        float scale = fillScreen ? PlayerGestures.fillScale(playerRoot.getWidth(), playerRoot.getHeight(), videoWidth, videoHeight) : 1f;
        video.setScaleX(scale);
        video.setScaleY(scale);
    }
    private void showGestureBadge(String text, boolean boostStyle, long autoHideMs) {
        if (gestureBadge == null || destroyed) return;
        if (hideGestureBadgeTask != null) { main.removeCallbacks(hideGestureBadgeTask); hideGestureBadgeTask = null; }
        gestureBadge.setText(text);
        gestureBadge.setBackground(pillShape(boostStyle ? 0xe6e8503a : 0xd912151e, boostStyle ? 0 : 0x38ffffff, boostStyle ? 0 : Math.max(1, dp(1)), dp(20)));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) gestureBadge.getLayoutParams();
        if (lp != null) {
            lp.gravity = boostStyle ? (Gravity.TOP | Gravity.CENTER_HORIZONTAL) : Gravity.CENTER;
            lp.topMargin = boostStyle ? dp(58) : 0;
            gestureBadge.setLayoutParams(lp);
        }
        gestureBadge.setVisibility(View.VISIBLE);
        if (autoHideMs > 0) {
            hideGestureBadgeTask = () -> { if (!destroyed && gestureBadge != null && !speedBoostActive) gestureBadge.setVisibility(View.GONE); };
            main.postDelayed(hideGestureBadgeTask, autoHideMs);
        }
    }
    private void hideGestureBadgeNow() {
        if (hideGestureBadgeTask != null) { main.removeCallbacks(hideGestureBadgeTask); hideGestureBadgeTask = null; }
        if (gestureBadge != null) gestureBadge.setVisibility(View.GONE);
    }
    private void cancelLongPressBoostTimer() {
        if (longPressBoostTask != null) { main.removeCallbacks(longPressBoostTask); longPressBoostTask = null; }
    }
    private void startSpeedBoost() {
        if (destroyed || !active || !prepared || casting() || softActive || systemSpeedUnsupported || mediaPlayer == null || video == null || !video.isPlaying()) return;
        if (!gestures.tryStartBoost()) return;
        float base = Float.isFinite(actualSpeed) && actualSpeed > 0f ? actualSpeed : requestedSpeed;
        speedBeforeBoost = base;
        try {
            float applied = PlayerOptions.setVerifiedSpeed(mediaPlayer, 2.0f, true);
            speedBoostActive = true;
            actualSpeed = applied;
            if (controlsHud != null && controlsHud.isVisible()) controlsHud.hideNow();
            showGestureBadge("» " + rateLabel(applied) + " 倍速播放中", true, 0L);
        } catch (PlayerOptions.SpeedUnsupportedException unsupported) {
            systemSpeedUnsupported = true;
            speedBoostActive = false;
            updateButtons();
        } catch (Exception ignored) {
            speedBoostActive = false;
        }
    }
    private void endSpeedBoost() {
        cancelLongPressBoostTimer();
        if (!speedBoostActive) return;
        speedBoostActive = false;
        if (mediaPlayer != null && prepared && !destroyed) {
            try { actualSpeed = PlayerOptions.setVerifiedSpeed(mediaPlayer, speedBeforeBoost, video != null && video.isPlaying()); }
            catch (Exception ignored) { actualSpeed = PlayerOptions.observedSpeed(mediaPlayer); }
            updateButtons();
        }
        hideGestureBadgeNow();
    }
    private void cancelRichGestures() {
        endSpeedBoost();
        gestures.onCancel();
        hideGestureBadgeNow();
    }
    private boolean handleRichTouch(View target, MotionEvent event) {
        if (gestureBadge == null || playerRoot == null || isInPipMode()) return false;
        if (screenLocked) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                if (unlockButton != null && unlockButton.getVisibility() == View.VISIBLE) hideUnlockButton();
                else showUnlockButtonBriefly();
            }
            return true;
        }
        int action = event.getActionMasked();
        float x = event.getRawX(), y = event.getRawY();
        float density = getResources().getDisplayMetrics().density;
        int rootW = playerRoot.getWidth(), rootH = playerRoot.getHeight();
        if (action == MotionEvent.ACTION_DOWN) {
            videoTouchActive = true;
            gestures.onDown(x, y);
            gestureScrubStartMs = prepared && video != null ? Math.max(0, video.getCurrentPosition()) : 0;
            gestureScrubTargetMs = gestureScrubStartMs;
            float wb = getWindow().getAttributes().screenBrightness;
            gestureStartBrightness = wb >= 0f ? wb : 0.5f;
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            int maxVol = am != null ? Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) : 15;
            int curVol = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 0;
            gestureStartVolume = (float) curVol / (float) maxVol;
            cancelLongPressBoostTimer();
            longPressBoostTask = this::startSpeedBoost;
            main.postDelayed(longPressBoostTask, PlayerGestures.LONG_PRESS_MS);
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            int prevMode = gestures.mode();
            int mode = gestures.onMove(x, y, rootW, density);
            if (mode != PlayerGestures.MODE_NONE) cancelLongPressBoostTimer();
            if (mode == PlayerGestures.MODE_SEEK) {
                int duration = playbackDuration();
                if (prepared && duration > 500) {
                    if (prevMode != PlayerGestures.MODE_SEEK && !controlsVisibleAtDown && controlsHud != null) controlsHud.hideNow();
                    gestureScrubTargetMs = PlayerGestures.seekTarget(gestureScrubStartMs, duration, gestures.deltaX(x), rootW);
                    int diffSec = Math.round((gestureScrubTargetMs - gestureScrubStartMs) / 1000f);
                    String sign = diffSec >= 0 ? "+" : "";
                    showGestureBadge(format(gestureScrubTargetMs) + " / " + format(duration) + "  (" + sign + diffSec + "s)", false, 0L);
                }
            } else if (mode == PlayerGestures.MODE_BRIGHTNESS) {
                if (prevMode != PlayerGestures.MODE_BRIGHTNESS && !controlsVisibleAtDown && controlsHud != null) controlsHud.hideNow();
                float nextB = PlayerGestures.levelTarget(gestureStartBrightness, gestures.deltaY(y), rootH, 0.05f);
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = nextB;
                getWindow().setAttributes(lp);
                showGestureBadge("亮度 " + Math.round(nextB * 100f) + "%", false, 0L);
            } else if (mode == PlayerGestures.MODE_VOLUME) {
                if (prevMode != PlayerGestures.MODE_VOLUME && !controlsVisibleAtDown && controlsHud != null) controlsHud.hideNow();
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int maxVol = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                    float nextV = PlayerGestures.levelTarget(gestureStartVolume, gestures.deltaY(y), rootH, 0f);
                    int volIndex = Math.round(nextV * maxVol);
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, volIndex, 0);
                    showGestureBadge("音量 " + Math.round(nextV * 100f) + "%", false, 0L);
                }
            } else if (mode == PlayerGestures.MODE_EPISODE) {
                if (prevMode != PlayerGestures.MODE_EPISODE && !controlsVisibleAtDown && controlsHud != null) controlsHud.hideNow();
                float dy = gestures.deltaY(y);
                if (Math.abs(dy) >= dp(48)) showGestureBadge(dy < 0 ? "松手切换下一集" : "松手切换上一集", false, 0L);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            videoTouchActive = false;
            cancelRichGestures();
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            boolean activeTouch = videoTouchActive;
            videoTouchActive = false;
            cancelLongPressBoostTimer();
            int outcome = gestures.onUp(x, y, density, SystemClock.elapsedRealtime());
            if (outcome == PlayerGestures.UP_BOOST_END) {
                endSpeedBoost();
                if (!controlsVisibleAtDown) videoTapHideRequested = true;
                return true;
            }
            if (outcome == PlayerGestures.UP_SEEK_COMMIT) {
                if (prepared && !castCommand("seek", gestureScrubTargetMs) && video != null) {
                    pendingSeekTarget = gestureScrubTargetMs;
                    lastGoodPosition = Math.max(0, gestureScrubTargetMs);
                    video.seekTo(gestureScrubTargetMs);
                    saveProgress();
                }
                showGestureBadge(format(gestureScrubTargetMs) + " / " + format(playbackDuration()), false, 700L);
                if (!controlsVisibleAtDown) videoTapHideRequested = true;
                return true;
            }
            if (outcome == PlayerGestures.UP_LEVEL_END) {
                showGestureBadge(gestureBadge.getText().toString(), false, 700L);
                if (!controlsVisibleAtDown) videoTapHideRequested = true;
                return true;
            }
            hideGestureBadgeNow();
            if (outcome == PlayerGestures.UP_EPISODE_NEXT) {
                if (current + 1 < queue.size()) {
                    if (!controlsVisibleAtDown) quietEpisodeSwitch = true;
                    move(1);
                } else {
                    if (!controlsVisibleAtDown) videoTapHideRequested = true;
                    Toast.makeText(this, "已经是最后一集", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            if (outcome == PlayerGestures.UP_EPISODE_PREV) {
                if (current > 0) {
                    if (!controlsVisibleAtDown) quietEpisodeSwitch = true;
                    move(-1);
                } else {
                    if (!controlsVisibleAtDown) videoTapHideRequested = true;
                    Toast.makeText(this, "已经是第一集", Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            if (outcome == PlayerGestures.UP_DOUBLE_TAP) {
                if (prepared) {
                    togglePlayback();
                    showGestureBadge(userPaused ? "❚❚ 已暂停" : "▶ 继续播放", false, 850L);
                    if (!userPaused) videoTapHideRequested = true;
                }
                return true;
            }
            if (outcome == PlayerGestures.UP_SINGLE_TAP && activeTouch && controlsVisibleAtDown) {
                videoTapHideRequested = true;
            }
            return true;
        }
        return true;
    }
    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        applyImmersiveUi();
        if (!BuildConfig.IS_TV && playerRoot != null) { applyPhoneLayout(); if (Build.VERSION.SDK_INT >= 20) playerRoot.requestApplyInsets(); }
    }
    private void installVideoTouch(VideoView view) {
        // Consume the reveal tap so it never also pauses/seeks or activates a newly shown button.
        // A crisp tap on the video while controls are visible hides them immediately; a vertical swipe switches episodes.
        final float[] down = new float[2];
        view.setOnTouchListener((target, event) -> {
            if (handleRichTouch(target, event)) return true;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                down[0] = event.getX(); down[1] = event.getY();
                videoTouchActive = true;
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                videoTouchActive = false;
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                boolean activeTouch = videoTouchActive;
                videoTouchActive = false;
                float dx = event.getX() - down[0], dy = event.getY() - down[1];
                if (Math.abs(dy) >= dp(72) && Math.abs(dy) >= Math.abs(dx) * 2) {
                    if (dy < 0 && current + 1 < queue.size()) { if (!controlsVisibleAtDown) quietEpisodeSwitch = true; move(1); return true; }
                    if (dy > 0 && current > 0) { if (!controlsVisibleAtDown) quietEpisodeSwitch = true; move(-1); return true; }
                    Toast.makeText(this, dy < 0 ? "已经是最后一集" : "已经是第一集", Toast.LENGTH_SHORT).show();
                    return true;
                }
                int slop = dp(18);
                if (activeTouch && controlsVisibleAtDown && Math.abs(dx) <= slop && Math.abs(dy) <= slop) {
                    videoTapHideRequested = true;
                }
            }
            return true;
        });
    }
    private boolean canHideControls() {
        if (casting()) return false;
        if (!active || destroyed || isFinishing() || !prepared || completed || userPaused || buffering || dragging || touchingControls || hudDialogs > 0 || qualitySwitch != null || video == null) return false;
        try { return video.isPlaying(); } catch (RuntimeException ignored) { return false; }
    }
    private boolean isQuietHudActive() {
        return (silentEpisodeTransition || suppressActivityBarsOnSoftSwitch)
            && !casting()
            && !userPaused
            && !completed
            && !dragging
            && !touchingControls
            && hudDialogs == 0
            && qualitySwitch == null;
    }
    private void hideControlsQuietly() {
        if (controlsHud == null) return;
        if (softActive && softLayer != null) {
            controlsHud.suspend();
            top.setVisibility(View.GONE);
            bottom.setVisibility(View.GONE);
            return;
        }
        controlsHud.quiet();
    }
    private void showControlsUnlessQuiet() {
        if (silentEpisodeTransition || suppressActivityBarsOnSoftSwitch) {
            updateControlsState();
            return;
        }
        showControls();
    }
    private void updateControlsState() {
        if (controlsHud == null) return;
        if (softActive && softLayer != null) {
            controlsHud.suspend();
            top.setVisibility(View.GONE);
            bottom.setVisibility(View.GONE);
            return;
        }
        if (screenLocked || isInPipMode()) {
            controlsHud.quiet();
            return;
        }
        boolean canHide = canHideControls();
        if (isQuietHudActive()) {
            if (canHide) {
                if (lastGoodPosition > 500) {
                    silentEpisodeTransition = false;
                    suppressActivityBarsOnSoftSwitch = false;
                }
                controlsHud.playback(true);
            } else {
                controlsHud.quiet();
            }
            return;
        }
        controlsHud.playback(canHide);
    }
    private void showControls() {
        if (controlsHud == null) return;
        if (softActive && softLayer != null) {
            controlsHud.suspend();
            top.setVisibility(View.GONE);
            bottom.setVisibility(View.GONE);
            return;
        }
        if (screenLocked || isInPipMode()) {
            controlsHud.quiet();
            return;
        }
        silentEpisodeTransition = false;
        suppressActivityBarsOnSoftSwitch = false;
        controlsHud.interact(); updateControlsState();
    }
    private void showPlayerDialog(AlertDialog dialog) {
        ++hudDialogs; showControls();
        dialog.setOnDismissListener(ignored -> { hudDialogs = Math.max(0, hudDialogs - 1); showControls(); });
        dialog.show();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (screenLocked || (softActive && softLayer != null)) return super.dispatchTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            touchingControls = true;
            controlsVisibleAtDown = controlsHud != null && controlsHud.isVisible();
            videoTouchActive = false;
            videoTapHideRequested = false;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touchingControls = false;
        }
        // Dispatch before revealing: a tap on hidden controls is only a reveal, never a click.
        boolean handled = super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP) {
            boolean hide = videoTapHideRequested;
            videoTapHideRequested = false;
            controlsVisibleAtDown = false;
            if (silentEpisodeTransition) return handled;
            if (hide) {
                updateControlsState();
                if (controlsHud != null && controlsHud.hideNow()) return handled;
            }
            showControls();
        } else if (action == MotionEvent.ACTION_DOWN) {
            showControls();
        } else if (action == MotionEvent.ACTION_CANCEL) {
            videoTouchActive = false;
            videoTapHideRequested = false;
            controlsVisibleAtDown = false;
            showControls();
        }
        return handled;
    }
    private void updateButtons() {
        if (renderCastControls()) return;
        seek.setEnabled(prepared);
        if (castButton != null) { castButton.setText("投屏"); castButton.setContentDescription("选择 DLNA 电视投屏"); }
        previous.setEnabled(current > 0); next.setEnabled(current + 1 < queue.size());
        toggle.setEnabled(prepared); toggle.setText(prepared && video.isPlaying() ? "暂停" : completed ? "重播" : "播放");
        if (externalSource) {
            updateExternalQualityButton();
        } else {
            qualityButton.setEnabled(prepared && !offline && !softActive);
            qualityButton.setText(offline ? "本地 · 清晰度不可切" : softActive ? "软解播放 · 清晰度不可切" : "清晰度 " + qualityLabel(quality) + (quality.equals(actualQuality) ? "" : " · 当前 " + qualityLabel(actualQuality)) + (qualitySwitch == null ? "" : " · 准备中"));
        }
        qualityButton.setContentDescription(qualityButton.getText());
        speedButton.setEnabled(prepared && !softActive && !systemSpeedUnsupported);
        speedButton.setText(systemSpeedUnsupported ? "倍速 不支持" : Float.isNaN(actualSpeed) ? prepared ? "倍速 设备未确认" : "倍速 待确认" : "倍速 " + rateLabel(actualSpeed));
        speedButton.setContentDescription(systemSpeedUnsupported ? "本机系统播放器不支持倍速，可在设置切换 Media3 解码" : speedButton.getText());
        autoplayButton.setText(autoplay ? "连播 开" : "连播 关"); autoplayButton.setContentDescription(autoplay ? "自动连播已开启" : "自动连播已关闭");
        updateControlsState();
    }
    private void persistProgress(JSONObject selectedSeries, JSONObject selectedEpisode, long position, long duration, boolean flush) {
        long dur = Math.max(0L, duration);
        if (externalSource) {
            SourceHistoryStore.record(this, selectedSeries, selectedEpisode, position, dur, flush);
            lastProgressSavedAt = SystemClock.elapsedRealtime();
            return;
        }
        store.history(selectedSeries, selectedEpisode, position, dur, flush);
        lastProgressSavedAt = SystemClock.elapsedRealtime();
    }
    private int safeCurrentPosition() {
        int rawPos = video.getCurrentPosition();
        int rawDur = video.getDuration();
        if (rawDur > 0) lastKnownDuration = rawDur;
        if (!completed) {
            // After surfaceDestroyed(), VideoView returns pos=0 and dur=-1 without throwing.
            // Also guard against saving 0 while an initial resume seek is still in flight.
            if (rawDur <= 0 && lastGoodPosition > 0) rawPos = lastGoodPosition;
            else if (rawPos <= 0 && pendingSeekTarget > 0) rawPos = pendingSeekTarget;
            else if (rawPos <= 0 && lastGoodPosition > 0 && !video.isPlaying()) rawPos = lastGoodPosition;
        }
        return Math.max(0, rawPos);
    }
    private long safeDuration() {
        long rawDur = video == null ? 0L : Math.max(0L, video.getDuration());
        if (rawDur > 0L) lastKnownDuration = rawDur;
        return rawDur > 0L ? rawDur : lastKnownDuration;
    }
    private void recordProgress(JSONObject selectedSeries, JSONObject selectedEpisode, long position) {
        persistProgress(selectedSeries, selectedEpisode, position, safeDuration(), false);
    }
    private void saveProgress() {
        if (casting()) return; // The service persists the TV position, never the stopped local VideoView.
        if (audioOnlyActive && episode != null) {
            long dur = audioOnlyDuration();
            boolean seriesEnd = completed && queue != null && !queue.isEmpty() && current + 1 == queue.size() && dur > 0;
            resumeAt = completed ? 0 : audioOnlyPosition();
            persistProgress(owner(episode), episode, seriesEnd ? dur : resumeAt, dur, false);
            return;
        }
        if (prepared && episode != null && video != null) try {
            long dur = safeDuration();
            boolean seriesEnd = completed && queue != null && !queue.isEmpty() && current + 1 == queue.size() && dur > 0;
            resumeAt = completed ? 0 : safeCurrentPosition();
            persistProgress(owner(episode), episode, seriesEnd ? dur : resumeAt, dur, false);
        } catch (RuntimeException transition) { /* A decoder transition is retried at the next checkpoint. */ }
    }
    private void flushProgress() {
        if (casting()) return;
        if (softActive && softLayer != null) { SoftDecoder.flushProgress(softLayer); return; }
        if (audioOnlyActive && episode != null) {
            long dur = audioOnlyDuration();
            boolean seriesEnd = completed && queue != null && !queue.isEmpty() && current + 1 == queue.size() && dur > 0;
            resumeAt = completed ? 0 : audioOnlyPosition();
            persistProgress(owner(episode), episode, seriesEnd ? dur : resumeAt, dur, true);
            return;
        }
        if (prepared && episode != null && video != null) try {
            long dur = safeDuration();
            boolean seriesEnd = completed && queue != null && !queue.isEmpty() && current + 1 == queue.size() && dur > 0;
            resumeAt = completed ? 0 : safeCurrentPosition();
            persistProgress(owner(episode), episode, seriesEnd ? dur : resumeAt, dur, true);
        } catch (RuntimeException transition) { /* A decoder transition is retried at the next checkpoint. */ }
    }
    private void periodicProgress() {
        if (!isVideoForeground() || destroyed || !prepared || casting() || dragging || buffering || qualitySwitch != null || video == null || !video.isPlaying()) return;
        long now = SystemClock.elapsedRealtime();
        if (now < lastProgressSavedAt || now - lastProgressSavedAt >= 15000) saveProgress();
    }
    private void watchProgressSeeks(MediaPlayer player, int token, VideoView targetView) {
        player.setOnSeekCompleteListener(mp -> {
            if (destroyed || token != generation || video != targetView || mediaPlayer != mp || !prepared || casting()) return;
            pendingSeekTarget = -1;
            saveProgress();
        });
    }
    private boolean restoreSelection(Bundle state) {
        boolean restored = false;
        if (state != null) {
            String vid = state.getString("vid", ""), sid = state.getString("seriesId", queueSeries.optString("seriesId"));
            int savedIndex = state.getInt("episodeIndex", -1), found = -1;
            if (savedIndex > 0) found = PlaybackPlaylist.find(queue, sid, vid, savedIndex, queueSeries);
            else for (int i = 0; i < queue.size(); i++) {
                JSONObject row = queue.get(i);
                if (row.optString("vid").equals(vid) && owner(row).optString("seriesId").equals(sid)) found = i;
            }
            if (found >= 0) { current = found; restored = true; }
        }
        // Restore against the full legacy descriptor first: a saved later-season
        // selection must not jump back to the Intent's original first season.
        JSONObject selected = queue.get(current), selectedOwner = owner(selected);
        List<JSONObject> sameSeason = PlaybackPlaylist.selectedSeason(queueSeries, queue, selected);
        queue.clear(); queue.addAll(sameSeason); queueSeries = selectedOwner;
        current = PlaybackPlaylist.find(queue, selectedOwner.optString("seriesId"), selected.optString("vid"), selected.optInt("index"), queueSeries);
        queueIdentity = PlaybackPlaylist.identity(queueSeries, queue);
        return restored;
    }
    private void savePlaybackState(Bundle state) {
        flushProgress(); state.putInt("position", resumeAt); state.putBoolean("autoplay", autoplay);
        state.putString("quality", quality); state.putString("actualQuality", actualQuality); state.putInt("automaticCeiling", automaticCeiling); state.putDouble("speed", requestedSpeed); state.putBoolean("userPaused", userPaused);
        if (episode != null) { state.putString("vid", episode.optString("vid")); state.putString("seriesId", owner(episode).optString("seriesId")); state.putInt("episodeIndex", episode.optInt("index")); }
    }
    private static int restoreAutomaticCeiling(Bundle state) {
        int value = state == null ? 0 : state.getInt("automaticCeiling", 0);
        return value > 0 && value <= 16384 ? value : 0;
    }
    private JSONObject owner(JSONObject target) { return PlaybackPlaylist.owner(queueSeries == null ? series : queueSeries, target); }
    private String mediaKey(JSONObject target, String stageQuality) { return owner(target).optString("seriesId") + ":" + target.optString("vid") + ":" + target.optInt("index") + ":" + stageQuality; }
    private void closeLocalWindow() { PlaybackCache.QueueWindow window = localWindow; localWindow = null; if (window != null) window.close(); }
    private void pruneReleasedWindow(PlaybackCache.QueueWindow captured) {
        // The originating window remains useful after close for a late source/decoder release.
        // A newly opened window protects its own entries and then cleans older retained neighbors.
        if (captured != null) captured.prune();
        PlaybackCache.QueueWindow activeWindow = localWindow;
        if (activeWindow != null && activeWindow != captured) activeWindow.prune();
    }
    private synchronized void releaseCurrent() {
        if (protectedCurrent && protectedEpisode != null) {
            cache.release(protectedSeriesId, protectedEpisode.optString("vid"), protectedEpisode.optInt("index"), protectedQuality, protectedCeiling);
            protectedCurrent = false; protectedEpisode = null; protectedSeriesId = "";
            PlaybackCache.QueueWindow releasedWindow = protectedWindow; protectedWindow = null; pruneReleasedWindow(releasedWindow);
        }
    }
    /** A successful stage owns its exact-quality reservation until UI adoption/cancellation. */
    private static final class PreparedMedia {
        final JSONObject episode, series; final String quality, seriesId; final int ceiling; final PlaybackCache.QueueWindow window; boolean protectedKey;
        Uri uri; String kind; PlaybackSources.Plan plan; boolean manual, cached;
        PreparedMedia(JSONObject series, JSONObject episode, String quality, int ceiling, PlaybackCache.QueueWindow window) { this.ceiling=ceiling; this.series = series; this.seriesId = series.optString("seriesId"); this.episode = episode; this.quality = quality; this.window = window; }
    }
    private synchronized PreparedMedia reserveMedia(JSONObject target, String stageQuality, int ceiling, PlaybackCache.QueueWindow window) throws Exception {
        if (destroyed || Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("播放准备已取消");
        PreparedMedia media = new PreparedMedia(owner(target), target, stageQuality, ceiling, window);
        cache.protect(media.seriesId, target.optString("vid"), target.optInt("index"), stageQuality, ceiling);
        media.protectedKey = true; pendingMedia.add(media); return media;
    }
    private synchronized void releasePrepared(PreparedMedia media) {
        if (media == null) return;
        pendingMedia.remove(media);
        if (media.protectedKey) {
            cache.release(media.seriesId, media.episode.optString("vid"), media.episode.optInt("index"), media.quality, media.ceiling);
            media.protectedKey = false;
            pruneReleasedWindow(media.window);
        }
    }
    private synchronized void discardPendingMedia() {
        for (PreparedMedia media : new ArrayList<>(pendingMedia)) releasePrepared(media);
    }
    private synchronized void adoptMedia(PreparedMedia media) {
        releaseCurrent(); pendingMedia.remove(media);
        protectedQuality = media.quality; protectedCeiling = media.ceiling; protectedCurrent = media.protectedKey;
        protectedEpisode = media.episode; protectedSeriesId = media.seriesId; protectedWindow = media.window; media.protectedKey = false;
        actualQuality = media.quality; automaticCeiling = media.ceiling;
        adoptedMedia = media;
    }
    private PreparedMedia prepareMedia(JSONObject target, String stageQuality, String initialUrl, boolean recovering, boolean failedWeb, boolean allowDownloads, int maximumEdge, PlaybackCache.QueueWindow window, int token, boolean boundedRefetch) throws Exception {
        int ceiling=stageCeiling(stageQuality, maximumEdge);
        PreparedMedia media = reserveMedia(target, stageQuality, ceiling, window);
        boolean success = false;
        try {
            Uri local = allowDownloads && offline && initialUrl != null ? Uri.parse(initialUrl) : allowDownloads && (offline || "auto".equals(stageQuality)) ? downloaded(target) : null;
            if (recovering) local = null;
            if (offline && local == null) throw new Exception("这集的手动下载文件已被移除，请返回下载页检查");
            File cached = !recovering && local == null ? cache.find(media.seriesId, target.optString("vid"), target.optInt("index"), stageQuality, ceiling) : null;
            if (cached == null && !recovering && local == null && !externalSource) {
                cached = cache.awaitInFlight(media.seriesId, target.optString("vid"), target.optInt("index"), stageQuality, ceiling);
            }
            if (local != null) { media.uri = local; media.kind = "手动下载 · 本地播放"; media.manual = true; }
            else if (cached != null) { media.uri = Uri.fromFile(cached); media.kind = "播放缓存 · 本地播放"; media.cached = true; }
            else {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("播放准备已取消");
                PlaybackSources.requireCurrentSource(media.seriesId, target.optString("vid"));
                if (recovering) {
                    final String sid = media.seriesId, vid = target.optString("vid");
                    final int extVar = externalModuleVariant;
                    if (boundedRefetch) {
                        media.plan = resolveRetry(() -> PlaybackSources.resolvePlayback(sid, vid, stageQuality, ceiling, true, failedWeb, RegisteredPlaybackLookup::resolve, extVar));
                    } else {
                        cache.invalidate(sid, vid, target.optInt("index"), stageQuality, ceiling);
                        media.plan = PlaybackSources.resolvePlayback(sid, vid, stageQuality, ceiling, true, failedWeb, RegisteredPlaybackLookup::resolve, extVar);
                    }
                } else if (initialUrl != null && ceiling == 0) {
                    media.plan = PlaybackSources.find(initialUrl, stageQuality);
                    if (media.plan == null) {
                        String saved = getIntent().getStringExtra("playInfo");
                        JSONObject info = saved == null || saved.isEmpty() ? new JSONObject().put("url", initialUrl).put("source", "web").put("vid", target.optString("vid")) : new JSONObject(saved);
                        info.put("requestedQuality", stageQuality);
                        media.plan = PlaybackSources.register(info, target.optString("vid"), false);
                    }
                } else media.plan = PlaybackSources.resolvePlayback(media.seriesId, target.optString("vid"), stageQuality, ceiling, false, failedWeb, RegisteredPlaybackLookup::resolve, externalModuleVariant);
                if (destroyed || token != generation || Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("播放准备已取消");
                if (media.plan.playbackCeiling != ceiling) throw new java.io.IOException("播放片源清晰度边界不匹配");
                if ("source".equals(media.plan.source)) {
                    // Restored sources stream through the loopback proxy session; the
                    // whole-file playback cache pipeline only accepts Hongguo media hosts.
                    media.uri = Uri.parse(media.plan.url);
                    media.kind = "来源播放 · 在线";
                    success = true;
                    return media;
                }
                if (boundedRefetch) main.post(() -> {
                    if (!destroyed && token == generation) {
                        status.setText("片源已取得 · 正在准备本集下载");
                        showControlsUnlessQuiet();
                    }
                });
                // Do not invalidate a cache entry until a bounded fresh lookup has succeeded.
                if (boundedRefetch) cache.invalidate(media.seriesId, target.optString("vid"), target.optInt("index"), stageQuality, ceiling);
                resetDownloadMarks();
                PlaybackSources.ACTIVE_PROGRESS.set((bytes, totalBytes) -> reportDownloadProgress(token, bytes, totalBytes));
                File ready;
                try { ready = cache.fetchForeground(media.seriesId, target.optString("vid"), target.optInt("index"), media.plan, stageQuality); }
                finally { PlaybackSources.ACTIVE_PROGRESS.remove(); }
                media.uri = Uri.fromFile(ready); media.kind = "片源已准备 · 缓存播放"; media.cached = true;
            }
            success = true; return media;
        } finally { if (!success) releasePrepared(media); }
    }
    /** Whole-file foreground download reporting: percentage, transferred MB and current speed. */
    private long downloadMarkNano, downloadMarkBytes;
    private void resetDownloadMarks() { downloadMarkNano = System.nanoTime(); downloadMarkBytes = 0; }
    private void reportDownloadProgress(int token, long bytes, long totalBytes) {
        if (destroyed) return;
        long now = System.nanoTime(), elapsed = now - downloadMarkNano;
        double mbps = 0;
        if (elapsed > 0 && downloadMarkBytes > 0 && bytes >= downloadMarkBytes) mbps = (bytes - downloadMarkBytes) * 1e9 / elapsed / (1024.0 * 1024.0);
        downloadMarkNano = now; downloadMarkBytes = bytes;
        final String text;
        if (totalBytes > 0) {
            int percent = (int) Math.min(100, bytes * 100 / totalBytes);
            text = percent >= 100 ? "本集下载完成 · 正在准备播放"
                : "正在下载本集 " + percent + "% · " + String.format(java.util.Locale.US, "%.1f/%.1f MB", bytes / 1048576.0, totalBytes / 1048576.0)
                    + (mbps > 0 ? String.format(java.util.Locale.US, " · %.1f MB/s", mbps) : "");
        } else {
            text = "正在下载本集 · 已下 " + String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
                + (mbps > 0 ? String.format(java.util.Locale.US, " · %.1f MB/s", mbps) : "");
        }
        main.post(() -> { if (!destroyed && token == generation) { status.setText(text); showControlsUnlessQuiet(); } });
    }
    private static int stageCeiling(String quality, int maximumEdge) {
        int fixed = AdaptiveQuality.ceiling(quality);
        // Public 720p/1080p preferences retain their established minimum semantics.
        // A ceiling is introduced only by automatic descent or an internal low stage.
        if (maximumEdge <= 0 && !"480p".equals(quality) && !"360p".equals(quality)) return 0;
        return maximumEdge <= 0 ? fixed : fixed <= 0 ? maximumEdge : Math.min(fixed, maximumEdge);
    }
    private static final class RetryLookupFailure extends java.io.IOException {
        RetryLookupFailure(String message) { super(message); }
    }
    private static PlaybackSources.Plan resolveRetry(Callable<PlaybackSources.Plan> lookup) throws Exception {
        final Future<PlaybackSources.Plan> task;
        try { task = RETRY_LOOKUP.submit(lookup); }
        catch (RejectedExecutionException busy) { throw new RetryLookupFailure("上一次重新取源尚未结束，请稍后重试或选择其他分集"); }
        try { return task.get(RETRY_LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS); }
        catch (TimeoutException expired) { throw new RetryLookupFailure("自动重新取源超时（30 秒），可重试或选择其他分集"); }
        catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("播放准备已取消"); }
        catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new RetryLookupFailure("自动重新取源未完成，可重试或选择其他分集");
        } finally { task.cancel(true); }
    }
    private static void logRefetch(Throwable first, Throwable last) {
        // Messages, URLs and raw response/throwable objects can contain signed or identifying data.
        android.util.Log.w("HongguoPlayer", "sourceRefetch previous=" + first.getClass().getSimpleName()
            + " final=" + last.getClass().getSimpleName());
    }
    /** One fresh reconnect belongs to a logical selection, never to every lower stage. */
    private PreparedMedia prepareStage(JSONObject target, String stageQuality, String initialUrl, boolean fresh, boolean failedWeb, int token, int maximumEdge, PlaybackCache.QueueWindow window) throws Exception {
        try { return prepareMedia(target, stageQuality, initialUrl, fresh, failedWeb, true, maximumEdge, window, token, false); }
        catch (Exception first) {
            if (offline || fresh || PlaybackSources.isQualityUnavailable(first) || !PlaybackSources.canRecoverPlayback(first)
                    || destroyed || token != generation || Thread.currentThread().isInterrupted()
                    || !recoveryBudget.take(token, false, false, false)) throw first;
            main.post(() -> { if (!destroyed && token == generation) { status.setText("片源暂未取得 · 正在自动重新取源 " + qualityLabel(stageQuality)); showControlsUnlessQuiet(); } });
            try { return prepareMedia(target, stageQuality, null, true, failedWeb, true, maximumEdge, window, token, true); }
            catch (Exception retry) { if (retry != first) retry.addSuppressed(first); logRefetch(first, retry); throw retry; }
            catch (LinkageError | AssertionError retry) { logRefetch(first, retry); throw retry; }
        }
    }
    private void cancelPlaybackWatchdogs() {
        if (playbackPrepareTimeout != null) { main.removeCallbacks(playbackPrepareTimeout); playbackPrepareTimeout = null; }
        if (bufferingTimeout != null) { main.removeCallbacks(bufferingTimeout); bufferingTimeout = null; }
        if (prewarmRenderWatchdog != null) { main.removeCallbacks(prewarmRenderWatchdog); prewarmRenderWatchdog = null; }
        promotedAwaitingRenderStart = false;
    }
    private boolean validPlaybackCallback(int token, VideoView view) {
        return !destroyed && token == generation && view == video && !casting() && !castWasActive;
    }
    private void setBaseVideoVisible(boolean visible) {
        if (video != null) video.setVisibility(visible ? View.VISIBLE : View.GONE);
    }
    private void detachStuckNuPlayer(VideoView view, MediaPlayer player) {
        SoftDecoder.detachBrokenNuPlayer(view, player);
    }
    private boolean prefersDirectSoftDecoder(String mode) {
        return "sw".equals(mode)
            || SoftDecoder.isMedia3Mode(mode)
            || (BuildConfig.NATIVE_UI && Build.VERSION.SDK_INT < 26 && "auto".equals(mode) && SoftDecoder.hasMedia3());
    }
    private boolean shouldLowerBeforeCpuSoftDecode() {
        return Build.VERSION.SDK_INT <= 23 && "auto".equals(decoderMode())
            && !offline && !currentManual && !externalSource
            && observedShortEdge() >= 1080 && HardwareCodecGuard.hasHardwareHevc();
    }
    private void armPreparationTimeout(int token, VideoView view) {
        if (playbackPrepareTimeout != null) main.removeCallbacks(playbackPrepareTimeout);
        decoderPreparing = true;
        final Runnable[] captured = new Runnable[1];
        playbackPrepareTimeout = captured[0] = () -> {
            if (playbackPrepareTimeout != captured[0]) return;
            playbackPrepareTimeout = null;
            if (!validPlaybackCallback(token, view) || !decoderPreparing || prepared || !isVideoForeground()) return;
            detachStuckNuPlayer(view, mediaPlayer);
            failCurrentMedia(token, "设备准备视频超时，正在尝试其他片源", false);
        };
        main.postDelayed(playbackPrepareTimeout, 20000);
    }
    private void updateBufferingWatchdog(int token, VideoView view) {
        boolean needed = validPlaybackCallback(token, view) && isVideoForeground() && prepared && !completed && !userPaused && buffering && qualitySwitch == null;
        if (!needed) { if (bufferingTimeout != null) { main.removeCallbacks(bufferingTimeout); bufferingTimeout = null; } return; }
        if (bufferingTimeout != null) return;
        final Runnable[] captured = new Runnable[1];
        bufferingTimeout = captured[0] = () -> {
            if (bufferingTimeout != captured[0]) return;
            bufferingTimeout = null;
            if (!validPlaybackCallback(token, view) || !isVideoForeground() || !prepared || completed || userPaused || !buffering || qualitySwitch != null) return;
            detachStuckNuPlayer(view, mediaPlayer);
            failCurrentMedia(token, "视频持续缓冲超时，正在自动重新取源", false);
        };
        main.postDelayed(bufferingTimeout, 30000);
    }
    private int observedShortEdge() {
        return videoWidth > 0 && videoHeight > 0 ? Math.min(videoWidth, videoHeight) : sourceShortEdge;
    }
    private void failCurrentMedia(int token, String reason, boolean unsupported) {
        if (!validPlaybackCallback(token, video)) return;
        cancelPlaybackWatchdogs(); decoderPreparing = false;
        if (!recoverMedia(token, unsupported ? MediaPlayer.MEDIA_ERROR_UNSUPPORTED : 1, 0, reason) && !lowerCurrentMedia(token, reason))
            playbackError(token, reason + (lastMediaError == null || lastMediaError.equals(reason) ? "" : "；原错误：" + lastMediaError) + "，可重试或选择其他分集");
    }
    private void stageProgress(int token, String stageQuality, int stage, Exception previous, boolean switching) {
        main.post(() -> {
            if (destroyed || token != generation) return;
            String message = stage == 1 ? "正在准备 "
                : PlaybackSources.isQualityUnavailable(previous) ? "当前清晰度无片源 · 自动切换至 "
                : "当前档多次失败 · 自动降低至 ";
            status.setText(message + qualityLabel(stageQuality) + " 视频…" + (switching ? "；当前播放保持" : ""));
            showControlsUnlessQuiet();
        });
    }
    private void loadAt(int position, String initialUrl, int startAt) { loadAt(position, initialUrl, startAt, false); }
    private void loadAt(int position, String initialUrl, int startAt, boolean remainPaused) {
        if (castCommand("select", position)) { quietEpisodeSwitch = false; return; }
        if (initialUrl == null && startAt == 0 && !remainPaused) {
            if (advanceQueuedSoftNext(position)) return;
            if (promotePrewarm(position)) return;
        }
        loadAtInternal(position, initialUrl, startAt, remainPaused, false, false);
    }
    private void loadAtInternal(int position, String initialUrl, int startAt, boolean remainPaused, boolean recovering, boolean failedWeb) {
        boolean requestQuiet = quietEpisodeSwitch;
        quietEpisodeSwitch = false;
        if (destroyed || position < 0 || position >= queue.size()) return;
        cancelPrewarm();
        retireOldVideo();
        clearQueuedSoftNext();
        stopAudioOnlyPlayer();
        boolean wasSoft = softActive;
        boolean wasEpisodeVlc = episodeVlcFallback;
        if (!recovering) episodeVlcFallback = false;
        String initialDecMode = decoderMode();
        boolean keepSoft = wasSoft && softLayer != null && !recovering && !casting()
            && !wasEpisodeVlc
            && (prefersDirectSoftDecoder(initialDecMode) || (sessionSoftFallback && !"hw".equals(initialDecMode)))
            && SoftDecoder.supportsReuse(softLayer);
        if (keepSoft) {
            SoftDecoder.setPlaying(softLayer, false);
            adoptedMedia = null;
        } else {
            SoftDecoder.stop(softLayer); softLayer = null; softActive = false; adoptedMedia = null;
            setBaseVideoVisible(true);
        }
        activeExternalSession = null; externalHlsVariant = -1;
        cancelQualitySwitch(); cancelPrewarm(); retireOldVideo(); cancelPlaybackWatchdogs(); decoderPreparing = false; currentPreparedAtMs = 0L; JSONObject previousEpisode = episode; if (!recovering && !keepSoft) saveProgress(); video.stopPlayback(); if (!keepSoft) releaseCurrent(); mediaPlayer = null;
        current = position; episode = queue.get(current); series = owner(episode); final JSONObject target = episode, targetSeries = series;
        if (previousEpisode != null && !recovering && !previousEpisode.optString("vid").equals(target.optString("vid"))) {
            persistProgress(targetSeries, target, Math.max(0, startAt), 0, false);
        }
        if (!offline) {
            if (localWindow == null) localWindow = cache.openQueueWindow(queueSeries == null ? series : queueSeries, queue, current, cleanup, 2, false);
            else localWindow.moveToNoPrune(current);
        }
        final int previousToken = generation, token = ++generation; final String targetQuality = actualQuality;
        final int maximumEdge = automaticCeiling;
        if (danmaku != null) danmaku.suspend();
        final PlaybackCache.QueueWindow targetWindow = localWindow;
        discardPendingMedia();
        if (recovering) recoveryBudget.carry(previousToken, token); else { recoveryBudget.reset(token); lastMediaError = null; currentManual = false; currentCache = false; currentWeb = false; }
        pendingPipErrorMessage = null;
        resumeAt = Math.max(0, startAt); lastGoodPosition = resumeAt; pendingSeekTarget = -1; lastKnownDuration = 0L; currentPreparedAtMs = 0L; prepared = false; completed = false; userPaused = remainPaused;
        if (!recovering) {
            boolean allowQuiet = !casting() && !remainPaused && hudDialogs == 0 && !dragging && !touchingControls;
            silentEpisodeTransition = requestQuiet && allowQuiet;
            suppressActivityBarsOnSoftSwitch = !silentEpisodeTransition && wasSoft && allowQuiet;
        }
        actualSpeed = Float.NaN; videoWidth = videoHeight = sourceShortEdge = 0;
        title.setText(series.optString("title") + " · 第 " + target.optInt("index") + " 集");
        currentKind = "正在连接片源"; status.setText(currentKind); time.setText("00:00 / --:--"); seek.setProgress(0);
        if (silentEpisodeTransition || suppressActivityBarsOnSoftSwitch || screenLocked || isInPipMode()) hideControlsQuietly();
        else showControls();
        updateButtons();
        if (resolution != null) resolution.cancel(true);
        resolution = resolver.submit(() -> {
            try {
                AdaptiveQuality.Result<PreparedMedia> result = AdaptiveQuality.prepare(targetQuality,
                    stageQuality -> prepareStage(target, stageQuality, stageQuality.equals(targetQuality) ? initialUrl : null, recovering || !stageQuality.equals(targetQuality), failedWeb, token, stageQuality.equals(targetQuality) ? maximumEdge : stageCeiling(stageQuality, maximumEdge > 0 ? maximumEdge : AdaptiveQuality.ceiling(stageQuality)), targetWindow),
                    error -> !offline && !(error instanceof RetryLookupFailure) && PlaybackSources.canRecoverPlayback(error),
                    () -> !destroyed && token == generation,
                    (stageQuality, stage, error) -> stageProgress(token, stageQuality, stage, error, false), this::releasePrepared);
                final PreparedMedia media = result.value; final String playedQuality = result.quality;
                main.post(() -> {
                    if (destroyed || token != generation) { releasePrepared(media); return; }
                    adoptMedia(media);
                    if (externalSource && media.uri != null) {
                        SourcePlaybackSessions.Session extSession = SourceMediaProxy.sessionForUrl(media.uri.toString());
                        activeExternalSession = extSession;
                        if (extSession != null) {
                            if (externalPreferredHlsHeight > 0) extSession.setPreferredHlsHeight(externalPreferredHlsHeight);
                            if (externalModuleVariant < 0 && extSession.moduleVariants.size() > 1) {
                                externalModuleVariant = extSession.activeModuleVariant;
                            }
                            externalHlsVariant = extSession.lockedHlsVariant();
                            extSession.setOnHlsVariantsChanged(() -> main.post(() -> {
                                if (!destroyed && token == generation && activeExternalSession == extSession) {
                                    externalHlsVariant = extSession.lockedHlsVariant();
                                    updateButtons();
                                    renderStatus();
                                }
                            }));
                        }
                    }
                    currentKind = media.kind; currentManual = media.manual; currentCache = media.cached; currentWeb = false;
                    int inferredEdge = media.plan != null && media.plan.width > 0 && media.plan.height > 0
                        ? Math.min(media.plan.width, media.plan.height)
                        : media.ceiling > 0 ? media.ceiling
                        : "1080p".equals(playedQuality) ? 1080
                        : "720p".equals(playedQuality) ? 720
                        : "480p".equals(playedQuality) ? 480
                        : "360p".equals(playedQuality) ? 360 : 0;
                    sourceShortEdge = inferredEdge; renderStatus();
                    VideoView targetView = video;
                    // Decoder preference: "media3" / "media3_gl", "sw" (tvNative), or tvNative on
                    // Android 5.0–7.1 in "auto" mode launches Media3 directly (bypassing legacy
                    // monolithic-mediaserver VideoView). Android 8+ "auto" falls back to Media3 on decode errors.
                    String decMode = decoderMode();
                    if ((prefersDirectSoftDecoder(decMode) || (sessionSoftFallback && !"hw".equals(decMode))) && launchSoftDecoder(token, media)) return;
                    if (softLayer != null) { SoftDecoder.stop(softLayer); softLayer = null; softActive = false; setBaseVideoVisible(true); }
                    if (suppressActivityBarsOnSoftSwitch) {
                        suppressActivityBarsOnSoftSwitch = false;
                        if (!silentEpisodeTransition) showControls();
                    }
                    if (launchBackgroundAudioIfNeeded(token, targetSeries, target, media, playedQuality)) return;
                    bindPlayback(targetView, token, target);
                    attachPreparedListener(targetView, token, targetSeries, target, media, playedQuality);
                    Map<String, String> headers = new HashMap<>();
                    headers.put("User-Agent", media.plan == null ? NetworkGuard.UA : media.plan.userAgent); headers.put("Referer", media.plan == null ? NetworkGuard.REFERER : media.plan.referer);
                    try { armPreparationTimeout(token, targetView); setVideoUri(targetView, media.uri, headers); }
                    catch (RuntimeException error) { failCurrentMedia(token, "设备打开视频未成功：" + error.getMessage(), false); }
                });
            } catch (Exception error) { main.post(() -> playbackError(token, recovering ? "自动恢复未成功：" + error.getMessage() + "；原错误：" + lastMediaError : error.getMessage())); }
            catch (LinkageError | AssertionError error) {
                android.util.Log.w("HongguoPlayer", "sourcePreparation failure=" + error.getClass().getSimpleName());
                main.post(() -> playbackError(token, "片源准备异常，可重试或选择其他分集"));
            }
        });
    }
    private void attachPreparedListener(VideoView targetView, int token, JSONObject targetSeries, JSONObject target, PreparedMedia media, String playedQuality) {
        targetView.setOnPreparedListener(player -> {
            if (destroyed || token != generation || video != targetView) return;
            cancelPlaybackWatchdogs(); decoderPreparing = false;
            videoWidth = player.getVideoWidth(); videoHeight = player.getVideoHeight();
            if (!offline && !externalSource && !media.manual && (!MediaQuality.meets(videoWidth, videoHeight, playedQuality)
                    || media.ceiling > 0 && (videoWidth <= 0 || videoHeight <= 0 || Math.min(videoWidth, videoHeight) > media.ceiling))) {
                final String reason = "当前片源实际分辨率不符合 " + qualityLabel(playedQuality) + " 播放档位";
                // Android 4.x VideoView$2.onPrepared calls mp.getVideoWidth() AFTER our listener returns;
                // stopping/releasing VideoView synchronously here throws IllegalStateException on API 17-20.
                main.post(() -> { if (!destroyed && token == generation && video == targetView) failCurrentMedia(token, reason, false); });
                return;
            }
            mediaPlayer = player; prepared = true; completed = false;
            currentPreparedAtMs = SystemClock.elapsedRealtime();
            adoptedMedia = media;
            if (externalSource) currentKind = media.kind;
            watchProgressSeeks(player, token, targetView);
            videoWidth = player.getVideoWidth(); videoHeight = player.getVideoHeight();
            applyAspectRatio();
            PlayerPipHelper.updateAspectRatio(this, videoWidth, videoHeight);
            player.setOnVideoSizeChangedListener((mp, width, height) -> {
                if (video == targetView && token == generation) {
                    videoWidth = width; videoHeight = height;
                    applyAspectRatio();
                    PlayerPipHelper.updateAspectRatio(this, videoWidth, videoHeight);
                    renderStatus();
                    if (externalSource) updateButtons();
                }
            });
            if (systemSpeedUnsupported && Math.abs(requestedSpeed - 1f) > .001f) {
                actualSpeed = PlayerOptions.observedSpeed(player);
            } else {
                try { actualSpeed = PlayerOptions.setVerifiedSpeed(player, requestedSpeed, false); }
                catch (PlayerOptions.SpeedUnsupportedException error) {
                    systemSpeedUnsupported = true;
                    actualSpeed = PlayerOptions.observedSpeed(player);
                    Toast.makeText(this, "本机系统播放器不支持倍速，可在设置切换 Media3 解码使用倍速", Toast.LENGTH_LONG).show();
                }
                catch (Exception error) { actualSpeed = PlayerOptions.observedSpeed(player); Toast.makeText(this, "设备未接受倍速设置，当前速度以播放器确认为准", Toast.LENGTH_LONG).show(); }
            }
            int dur = video.getDuration();
            if (dur > 0) lastKnownDuration = dur;
            if (resumeAt > 0 && (dur <= 0 || resumeAt < dur - 1500)) {
                pendingSeekTarget = resumeAt;
                video.seekTo(resumeAt);
            } else {
                pendingSeekTarget = -1;
                if (dur > 0 && resumeAt >= dur - 1500) { resumeAt = 0; lastGoodPosition = 0; }
            }
            if (audioDuckScale != BackgroundAudioPolicy.VOLUME_FULL) {
                try { player.setVolume(audioDuckScale, audioDuckScale); } catch (RuntimeException ignored) { }
            }
            if (isVideoForeground() && !userPaused) video.start();
            recordProgress(targetSeries, target, resumeAt); renderStatus(); updateButtons();
            pruneCache();
            if (!offline && autoplay) {
                schedulePrefetch(token);
                main.postDelayed(this::maybePrepareNextTransition, 1500);
            }
        });
    }
    private void bindPlayback(VideoView view, int token, JSONObject target) {
        final JSONObject targetSeries = owner(target);
        buffering = false;
        view.setOnInfoListener((player, what, extra) -> {
            if (destroyed || token != generation || video != view) return false;
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                deviceEmitsRenderStart = true;
                promotedAwaitingRenderStart = false;
                if (prewarmRenderWatchdog != null) { main.removeCallbacks(prewarmRenderWatchdog); prewarmRenderWatchdog = null; }
                retireOldVideo();
                silentEpisodeTransition = false; suppressActivityBarsOnSoftSwitch = false; updateControlsState();
            } else if (what == MEDIA_INFO_VIDEO_NOT_PLAYING) {
                handleVideoNotPlaying(token, view, player, extra);
                return true;
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START || what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                buffering = what == MediaPlayer.MEDIA_INFO_BUFFERING_START; updateBufferingWatchdog(token, view); updateControlsState();
            }
            return false;
        });
        view.setOnCompletionListener(player -> {
            if (destroyed || token != generation || video != view) return;
            cancelPlaybackWatchdogs(); decoderPreparing = false;
            completed = true;
            long dur = safeDuration();
            if (sleepTimer.consumeEndOfEpisode()) {
                updateSleepButton();
                resumeAt = 0;
                persistProgress(targetSeries, target, dur > 0 ? dur : 0, dur, true);
                currentKind = "本集已播完 · 已按定时暂停"; renderStatus(); showControls(); updateButtons();
                Toast.makeText(this, "本集已播完，已按定时暂停", Toast.LENGTH_LONG).show();
            } else if (autoplay && current + 1 < queue.size()) {
                JSONObject nextEp = queue.get(current + 1);
                resumeAt = 0;
                // Record the next episode immediately (async apply) so exiting while it resolves/buffers never wipes progress without stalling TV eMMC.
                persistProgress(owner(nextEp), nextEp, 0, 0, false);
                prepared = false;
                quietEpisodeSwitch = true;
                loadAt(current + 1, null, 0);
            } else {
                boolean seriesEnd = current + 1 == queue.size() && dur > 0;
                resumeAt = 0;
                persistProgress(targetSeries, target, seriesEnd ? dur : 0, dur, true);
                currentKind = current + 1 == queue.size() ? "本剧已播完" : "本集已播完 · 可点击下一集"; renderStatus(); showControls(); updateButtons();
            }
        });
        view.setOnErrorListener((player, what, extra) -> {
            if (token == generation && !destroyed && video == view) {
                String reason = "当前片源或设备解码暂不可用（" + what + "/" + extra + "）";
                detachStuckNuPlayer(view, player);
                boolean decoderError = what == -38 || extra == -38 || extra == Integer.MIN_VALUE
                    || what == MediaPlayer.MEDIA_ERROR_UNSUPPORTED
                    || extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED
                    || extra == MediaPlayer.MEDIA_ERROR_MALFORMED;
                if (decoderError) {
                    if (shouldLowerBeforeCpuSoftDecode() && lowerCurrentMedia(token, reason)) return true;
                    if (!"hw".equals(decoderMode()) && launchSoftDecoder(token, adoptedMedia)) {
                        sessionSoftFallback = true;
                        return true;
                    }
                }
                failCurrentMedia(token, reason, what == MediaPlayer.MEDIA_ERROR_UNSUPPORTED || extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED);
            }
            return true;
        });
    }
    /** Android NuPlayer emits MEDIA_INFO_VIDEO_NOT_PLAYING (805) instead of onError when hardware
     *  video decoding fails while audio continues playing (black screen with sound). Automatically
     *  hand off to Media3/soft decode in auto mode, or lower/surface an actionable error in hw mode. */
    private void handleVideoNotPlaying(int token, VideoView view, MediaPlayer player, int extra) {
        if (!validPlaybackCallback(token, view) || !isVideoForeground() || listenMode || softActive || audioOnlyActive) return;
        try { int pos = view.getCurrentPosition(); if (pos > 0) lastGoodPosition = pos; } catch (RuntimeException ignored) { }
        view.setOnInfoListener(null);
        detachStuckNuPlayer(view, player);
        if (shouldLowerBeforeCpuSoftDecode() && lowerCurrentMedia(token, "系统硬解无法渲染当前视频画面（805/" + extra + "），已自动降档")) {
            return;
        }
        if (!"hw".equals(decoderMode()) && launchSoftDecoder(token, adoptedMedia)) {
            sessionSoftFallback = true;
            return;
        }
        failCurrentMedia(token, "系统硬解无法渲染当前视频画面（805/" + extra + "），建议在播放设置切换为「自动」或「优先 Media3 播放」", true);
    }
    private boolean recoverMedia(int token, int what, int extra, String reason) {
        if (!validPlaybackCallback(token, video)) return false;
        boolean unsupported = what == MediaPlayer.MEDIA_ERROR_UNSUPPORTED || extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED;
        if (!recoveryBudget.take(token, offline, currentManual, unsupported)) return false;
        int position = Math.max(0, lastGoodPosition);
        try { int actual = video.getCurrentPosition(); if (actual > 0) position = actual; } catch (RuntimeException ignored) { }
        float confirmed = mediaPlayer == null ? Float.NaN : PlayerOptions.observedSpeed(mediaPlayer);
        if (!Float.isFinite(confirmed)) confirmed = actualSpeed;
        if (Float.isFinite(confirmed)) requestedSpeed = confirmed;
        lastMediaError = reason; boolean wasPaused = userPaused, wasWeb = currentWeb;
        // Internal re-entry carries the consumed budget; only an explicit selection resets it.
        loadAtInternal(current, null, position, wasPaused, true, wasWeb);
        currentKind = "片源中断 · 正在自动恢复本集"; renderStatus(); return true;
    }
    private boolean lowerCurrentMedia(int token, String reason) {
        if (!validPlaybackCallback(token, video) || offline || currentManual || externalSource) return false;
        int observed = observedShortEdge();
        String lower = AdaptiveQuality.next(actualQuality, observed); if (lower == null) return false;
        int lowerCeiling = AdaptiveQuality.ceiling(lower);
        if (observed > 0) lowerCeiling = Math.min(lowerCeiling, observed - 1);
        int nextCeiling = automaticCeiling <= 0 ? lowerCeiling : Math.min(automaticCeiling, lowerCeiling);
        int position = Math.max(0, lastGoodPosition);
        try { int actual = video.getCurrentPosition(); if (actual > 0) position = actual; } catch (RuntimeException ignored) { }
        float confirmed = mediaPlayer == null ? Float.NaN : PlayerOptions.observedSpeed(mediaPlayer);
        if (!Float.isFinite(confirmed)) confirmed = actualSpeed;
        if (Float.isFinite(confirmed)) requestedSpeed = confirmed;
        try { cache.invalidate(owner(episode).optString("seriesId"), episode.optString("vid"), episode.optInt("index"), actualQuality, protectedCeiling); }
        catch (Exception error) { return false; }
        // Decoder/size failures move only down. Carry a consumed reconnect allowance across every stage.
        recoveryBudget.take(token, false, false, false);
        lastMediaError = reason; boolean wasPaused = userPaused, wasWeb = currentWeb;
        actualQuality = lower; automaticCeiling = nextCeiling;
        loadAtInternal(current, null, position, wasPaused, true, wasWeb);
        currentKind = "当前档播放未成功 · 自动降低至 " + qualityLabel(lower); renderStatus(); return true;
    }
    private static String qualityLabel(String value) { return "auto".equals(value) ? "自动" : value; }
    private static String rateLabel(float value) { return String.format(Locale.ROOT, "%s×", value == (int) value ? Integer.toString((int) value) : Float.toString(value)); }
    private void renderStatus() {
        String size = videoWidth > 0 && videoHeight > 0 ? "实际 " + videoWidth + "×" + videoHeight : "实际分辨率待解码确认";
        if (externalSource) {
            status.setText(currentKind + " · " + externalQualitySummary() + " · " + size);
            return;
        }
        status.setText(currentKind + " · 当前 " + qualityLabel(actualQuality) + (quality.equals(actualQuality) ? "" : "（首选 " + qualityLabel(quality) + "）") + " · " + size);
    }
    private void selectSpeed() {
        if (!prepared || mediaPlayer == null) return;
        if (systemSpeedUnsupported) {
            Toast.makeText(this, "本机系统播放器不支持倍速，可在设置或剧集操作切换 Media3 解码", Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[PlayerOptions.SPEEDS.length]; int selected = -1;
        for (int i = 0; i < labels.length; i++) { labels[i] = rateLabel(PlayerOptions.SPEEDS[i]); if (Math.abs(actualSpeed - PlayerOptions.SPEEDS[i]) < .001f) selected = i; }
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("播放倍速 · 设备实际确认").setSingleChoiceItems(labels, selected, (dialog, which) -> {
            dialog.dismiss(); if (!prepared || mediaPlayer == null) return;
            float before = PlayerOptions.observedSpeed(mediaPlayer); boolean wasPlaying = video.isPlaying();
            try {
                float accepted = PlayerOptions.setVerifiedSpeed(mediaPlayer, PlayerOptions.SPEEDS[which], wasPlaying);
                try { PlayerOptions.update(this, new JSONObject().put("speed", (double) accepted)); }
                catch (Exception error) { if (Float.isFinite(before)) PlayerOptions.setVerifiedSpeed(mediaPlayer, before, wasPlaying); throw error; }
                requestedSpeed = accepted; actualSpeed = accepted;
            } catch (PlayerOptions.SpeedUnsupportedException error) {
                systemSpeedUnsupported = true;
                actualSpeed = PlayerOptions.observedSpeed(mediaPlayer);
                Toast.makeText(this, error.getMessage(), Toast.LENGTH_LONG).show();
            } catch (Exception error) { actualSpeed = PlayerOptions.observedSpeed(mediaPlayer); Toast.makeText(this, "倍速设置未成功：" + error.getMessage(), Toast.LENGTH_LONG).show(); }
            updateButtons();
        }).setNegativeButton("关闭", null).create());
    }
    private static final class QualitySwitch {
        final int generation, serial; int ceiling, observedShortEdge; final String quality; final JSONObject episode; final PlaybackCache.QueueWindow window;
        Future<?> work; VideoView view; MediaPlayer player; Runnable timeout; PreparedMedia media;
        QualitySwitch(int generation, int serial, String quality, JSONObject episode, PlaybackCache.QueueWindow window) { this.generation = generation; this.serial = serial; this.quality = quality; this.episode = episode; this.window = window; }
    }
    private boolean validSwitch(QualitySwitch job) { return !destroyed && qualitySwitch == job && job.generation == generation && job.serial == qualitySerial; }
    private void releaseSwitch(QualitySwitch job) {
        if (job.timeout != null) main.removeCallbacks(job.timeout);
        if (job.work != null) job.work.cancel(true);
        if (job.player != null) job.player.setOnSeekCompleteListener(null);
        if (job.view != null && job.view != video) { job.view.stopPlayback(); playerRoot.removeView(job.view); }
        releasePrepared(job.media);
    }
    private void cancelQualitySwitch() {
        QualitySwitch job = qualitySwitch; qualitySwitch = null; ++qualitySerial;
        if (job != null) releaseSwitch(job);
    }
    private void failQualitySwitch(QualitySwitch job, String reason) {
        if (!validSwitch(job)) return;
        qualitySwitch = null; releaseSwitch(job); renderStatus(); updateButtons(); showControls();
        Toast.makeText(this, "保留当前播放；" + qualityLabel(job.quality) + " 切换未成功：" + (reason == null ? "对应片源暂未取得" : reason), Toast.LENGTH_LONG).show();
    }
    private void selectQuality() {
        if (externalSource) { selectExternalQuality(); return; }
        if (!prepared || offline) return;
        String[] values = { "auto", "720p", "1080p" }, labels = { "自动 · 可用片源", "720p · 实际短边至少 720", "1080p · 实际短边至少 1080" };
        int selected = Arrays.asList(values).indexOf(quality);
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("清晰度 · 先准备，成功后切换").setSingleChoiceItems(labels, selected, (dialog, which) -> {
            dialog.dismiss(); if (!values[which].equals(quality) || !values[which].equals(actualQuality) || qualitySwitch != null) switchQuality(values[which]);
        }).setNegativeButton("关闭", null).create());
    }
    private static String compactLabel(String value, int maxChars) {
        if (value == null) return "";
        String clean = value.trim();
        return clean.length() <= maxChars ? clean : clean.substring(0, Math.max(1, maxChars - 1)) + "…";
    }
    private String externalQualitySummary() {
        SourcePlaybackSessions.Session session = activeExternalSession;
        if (session == null) {
            String badge = HlsVariantSelector.resolutionBadge(videoWidth, videoHeight);
            return badge.isEmpty() ? "来源画质" : badge;
        }
        List<HlsVariantSelector.Variant> hls = session.hlsVariants();
        List<SourcePlaybackSessions.VariantOption> mods = session.moduleVariants;
        if (hls.size() > 1) {
            int locked = session.lockedHlsVariant();
            String hlsText = locked >= 0 && locked < hls.size() ? "清晰度 " + hls.get(locked).shortLabel : "清晰度 自动";
            if (mods.size() > 1) {
                String modText = session.activeModuleVariantLabel();
                if (!modText.isEmpty()) return hlsText + " · " + modText;
            }
            return hlsText;
        }
        if (mods.size() > 1) {
            String modText = session.activeModuleVariantLabel();
            return modText.isEmpty() ? "多线路可选" : "当前 " + modText;
        }
        String badge = HlsVariantSelector.resolutionBadge(videoWidth, videoHeight);
        return badge.isEmpty() ? "单档画质" : badge + " 单档";
    }
    private void updateExternalQualityButton() {
        if (softActive) {
            qualityButton.setEnabled(false);
            qualityButton.setText("软解播放 · 画质不可切");
            return;
        }
        SourcePlaybackSessions.Session session = activeExternalSession;
        List<HlsVariantSelector.Variant> hls = session == null ? Collections.emptyList() : session.hlsVariants();
        List<SourcePlaybackSessions.VariantOption> mods = session == null ? Collections.emptyList() : session.moduleVariants;
        if (hls.size() > 1) {
            int locked = session.lockedHlsVariant();
            String label;
            if (locked >= 0 && locked < hls.size()) {
                label = "清晰度 " + hls.get(locked).shortLabel;
            } else {
                String badge = HlsVariantSelector.resolutionBadge(videoWidth, videoHeight);
                label = badge.isEmpty() ? "清晰度 自动" : "清晰度 自动 · " + badge;
            }
            qualityButton.setEnabled(prepared);
            qualityButton.setText(label);
            return;
        }
        if (mods.size() > 1) {
            String activeLabel = session.activeModuleVariantLabel();
            String shortName = compactLabel(activeLabel.isEmpty() ? "线路 " + (session.activeModuleVariant + 1) : activeLabel, 12);
            boolean looksLikeRes = activeLabel.matches("(?i).*\\b(?:2160|1440|1080|720|540|480|360)p\\b.*") || activeLabel.matches("(?i).*[24]k.*");
            qualityButton.setEnabled(true);
            qualityButton.setText((looksLikeRes ? "清晰度 " : "线路 ") + shortName);
            return;
        }
        String badge = HlsVariantSelector.resolutionBadge(videoWidth, videoHeight);
        qualityButton.setEnabled(false);
        qualityButton.setText(badge.isEmpty() ? "来源画质 · 单档" : badge + " · 单档");
    }
    private void selectExternalQuality() {
        SourcePlaybackSessions.Session session = activeExternalSession;
        if (session == null || softActive) return;
        List<HlsVariantSelector.Variant> hls = session.hlsVariants();
        List<SourcePlaybackSessions.VariantOption> mods = session.moduleVariants;
        if (hls.size() > 1 && prepared) {
            String[] labels = new String[hls.size() + 1];
            labels[0] = "自动（自适应）";
            for (int i = 0; i < hls.size(); i++) labels[i + 1] = hls.get(i).label;
            int locked = session.lockedHlsVariant();
            int selected = locked >= 0 && locked < hls.size() ? locked + 1 : 0;
            AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("清晰度 · 当前源支持 " + hls.size() + " 档")
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    dialog.dismiss();
                    int targetIdx = which - 1;
                    if (targetIdx != session.lockedHlsVariant()) reloadExternalHlsVariant(targetIdx);
                })
                .setNegativeButton("关闭", null);
            if (mods.size() > 1) {
                builder.setNeutralButton("切换线路 (" + mods.size() + ")", (dialog, which) -> showExternalModuleVariantDialog(session));
            }
            showPlayerDialog(builder.create());
            return;
        }
        if (mods.size() > 1) {
            showExternalModuleVariantDialog(session);
        }
    }
    private void showExternalModuleVariantDialog(SourcePlaybackSessions.Session session) {
        List<SourcePlaybackSessions.VariantOption> mods = session.moduleVariants;
        if (mods.size() <= 1) return;
        String[] labels = new String[mods.size()];
        for (int i = 0; i < mods.size(); i++) {
            String lbl = mods.get(i).label;
            labels[i] = lbl.isEmpty() ? "线路 " + (i + 1) : lbl;
        }
        int selected = session.activeModuleVariant >= 0 && session.activeModuleVariant < mods.size() ? session.activeModuleVariant : 0;
        showPlayerDialog(new AlertDialog.Builder(this)
            .setTitle("切换清晰度 / 线路 · 共 " + mods.size() + " 项")
            .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                dialog.dismiss();
                if (which != session.activeModuleVariant) switchExternalModuleVariant(which);
            })
            .setNegativeButton("关闭", null)
            .create());
    }
    private void reloadExternalHlsVariant(int hlsVariantIndex) {
        SourcePlaybackSessions.Session session = activeExternalSession;
        PreparedMedia media = adoptedMedia;
        if (!externalSource || destroyed || session == null || !session.active() || media == null || media.uri == null || episode == null) return;
        int pos = Math.max(0, lastGoodPosition);
        try {
            int cur = video.getCurrentPosition();
            if (cur > 0) pos = cur;
        } catch (RuntimeException ignored) { }
        boolean wasPaused = userPaused;
        List<HlsVariantSelector.Variant> hlsList = session.hlsVariants();
        int clamped = hlsVariantIndex >= 0 && hlsVariantIndex < hlsList.size() ? hlsVariantIndex : -1;
        externalHlsVariant = clamped;
        externalPreferredHlsHeight = clamped >= 0 ? hlsList.get(clamped).shortEdge() : 0;
        session.setPreferredHlsHeight(externalPreferredHlsHeight);
        session.setLockedHlsVariant(clamped);

        final int token = ++generation;
        final JSONObject target = episode, targetSeries = owner(episode);
        cancelQualitySwitch(); cancelPrewarm(); retireOldVideo(); cancelPlaybackWatchdogs(); decoderPreparing = false; currentPreparedAtMs = 0L;
        if (resolution != null) resolution.cancel(true);
        saveProgress();
        video.stopPlayback();
        mediaPlayer = null;
        prepared = false; completed = false; buffering = false;
        userPaused = wasPaused;
        resumeAt = pos; lastGoodPosition = pos;
        videoWidth = videoHeight = 0;

        Uri nextUri = Uri.parse(SourceMediaProxy.urlWithVariantTag(media.uri.toString(), ++externalHlsReloadSerial));
        media.uri = nextUri;
        String chosenDesc = clamped >= 0 ? hlsList.get(clamped).shortLabel : "自动";
        currentKind = "正在切换至 " + chosenDesc;
        status.setText(currentKind);
        showControls();
        updateButtons();

        VideoView targetView = video;
        bindPlayback(targetView, token, target);
        attachPreparedListener(targetView, token, targetSeries, target, media, actualQuality);
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", media.plan == null ? NetworkGuard.UA : media.plan.userAgent);
        headers.put("Referer", media.plan == null ? NetworkGuard.REFERER : media.plan.referer);
        try { armPreparationTimeout(token, targetView); setVideoUri(targetView, nextUri, headers); }
        catch (RuntimeException error) { failCurrentMedia(token, "切换清晰度未成功：" + error.getMessage(), false); }
    }
    private void switchExternalModuleVariant(int variantIndex) {
        if (!externalSource || destroyed) return;
        int pos = Math.max(0, lastGoodPosition);
        try {
            int cur = video.getCurrentPosition();
            if (cur > 0) pos = cur;
        } catch (RuntimeException ignored) { }
        boolean wasPaused = userPaused;
        externalModuleVariant = variantIndex;
        externalHlsVariant = -1;
        externalPreferredHlsHeight = 0;
        loadAtInternal(current, null, pos, wasPaused, false, false);
    }
    private void setVideoUri(VideoView view, Uri uri, Map<String, String> headers) {
        if (Build.VERSION.SDK_INT >= 21) view.setVideoURI(uri, headers);
        else view.setVideoURI(uri);
    }
    /** Single-instance hardware decoders (e.g. Amlogic VDEC_TYPE_SINGLE on Android 4–7 TVs)
     *  crash mediaserver (error 100/0) when a second VideoView prepares concurrently. */
    private boolean singleDecoderSwitch() {
        return BuildConfig.NATIVE_UI || Build.VERSION.SDK_INT < 26;
    }
    private void switchQuality(String requested) {
        if (!prepared || offline || destroyed) return;
        cancelQualitySwitch(); cancelPlaybackWatchdogs(); if (requested.equals(quality) && requested.equals(actualQuality)) { renderStatus(); updateButtons(); return; }
        if (singleDecoderSwitch()) {
            int position = completed ? 0 : Math.max(0, lastGoodPosition);
            if (!completed) {
                try { int cur = video.getCurrentPosition(); if (cur > 0) position = cur; } catch (RuntimeException ignored) { }
            }
            float confirmed = mediaPlayer == null ? Float.NaN : PlayerOptions.observedSpeed(mediaPlayer);
            if (!Float.isFinite(confirmed)) confirmed = actualSpeed;
            if (Float.isFinite(confirmed)) requestedSpeed = confirmed;
            boolean wasPaused = userPaused;
            try { PlayerOptions.update(this, new JSONObject().put("quality", requested)); }
            catch (Exception error) {
                Toast.makeText(this, "清晰度设置保存未成功：" + error.getMessage(), Toast.LENGTH_LONG).show();
                renderStatus(); updateButtons(); showControls();
                return;
            }
            quality = requested;
            actualQuality = requested;
            automaticCeiling = 0;
            loadAtInternal(current, null, position, wasPaused, false, false);
            return;
        }
        cancelPrewarm();
        retireOldVideo();
        final QualitySwitch job = new QualitySwitch(generation, ++qualitySerial, requested, episode, localWindow); qualitySwitch = job;
        status.setText(currentKind + " · 后台准备 " + qualityLabel(requested) + "；当前播放保持"); updateButtons();
        resolveQualitySwitch(job, requested);
    }
    private void resolveQualitySwitch(QualitySwitch job, String startQuality) {
        if (!validSwitch(job)) return;
        try { job.work = resolver.submit(() -> {
            try {
                AdaptiveQuality.Result<PreparedMedia> result = AdaptiveQuality.prepare(startQuality,
                    stageQuality -> prepareMedia(job.episode, stageQuality, null, !stageQuality.equals(job.quality) || job.ceiling > 0, false, false, stageQuality.equals(job.quality) ? job.ceiling : stageCeiling(stageQuality, job.ceiling > 0 ? job.ceiling : AdaptiveQuality.ceiling(stageQuality)), job.window, job.generation, false),
                    PlaybackSources::canRecoverPlayback, () -> validSwitch(job),
                    (stageQuality, stage, error) -> main.post(() -> { if (validSwitch(job)) { status.setText((stage == 1 && startQuality.equals(job.quality) ? "后台准备 " : PlaybackSources.isQualityUnavailable(error) ? "当前清晰度无片源 · 自动切换至 " : "当前档多次失败 · 自动降低至 ") + qualityLabel(stageQuality) + " 视频…；当前播放保持"); showControls(); } }), this::releasePrepared);
                PreparedMedia media = result.value;
                main.post(() -> {
                    if (!validSwitch(job)) { releasePrepared(media); return; }
                    job.media = media;
                    prepareQualitySwitch(job, media.uri);
                });
            } catch (Exception error) { main.post(() -> failQualitySwitch(job, error.getMessage())); }
        }); } catch (RejectedExecutionException error) { failQualitySwitch(job, "播放页面已关闭"); }
    }
    private void prepareQualitySwitch(QualitySwitch job, Uri uri) {
        if (!validSwitch(job)) return;
        // The current decoder stays above the candidate until prepare/seek/rate all succeed.
        final PreparedMedia stageMedia = job.media;
        VideoView candidate = new VideoView(this); job.view = candidate; candidate.setFocusable(true); candidate.setFocusableInTouchMode(true); installVideoTouch(candidate);
        playerRoot.addView(candidate, 0, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        job.timeout = () -> { if (!validCandidate(job, candidate, stageMedia)) return; if (!lowerQualitySwitch(job, "设备准备或定位超时")) failQualitySwitch(job, "设备准备或定位超时"); }; main.postDelayed(job.timeout, 20000);
        candidate.setOnErrorListener((mp, what, extra) -> { if (!validCandidate(job, candidate, stageMedia)) return true; String reason = "设备解码暂不可用（" + what + "/" + extra + "）"; if (!lowerQualitySwitch(job, reason)) failQualitySwitch(job, reason); return true; });
        candidate.setOnInfoListener((mp, what, extra) -> {
            if (what == MEDIA_INFO_VIDEO_NOT_PLAYING && validCandidate(job, candidate, stageMedia)) {
                candidate.setOnInfoListener(null);
                String reason = "系统硬解无法渲染当前清晰度画面（805/" + extra + "）";
                if (!lowerQualitySwitch(job, reason)) failQualitySwitch(job, reason);
                return true;
            }
            return false;
        });
        candidate.setOnPreparedListener(mp -> {
            if (!validCandidate(job, candidate, stageMedia)) return;
            try {
                // Some decoders start as a side effect of setPlaybackParams. The candidate
                // must stay silent until the old player stops and the preference commit succeeds.
                mp.setVolume(0f, 0f);
                job.observedShortEdge = mp.getVideoWidth() > 0 && mp.getVideoHeight() > 0 ? Math.min(mp.getVideoWidth(), mp.getVideoHeight()) : 0;
                if (!MediaQuality.meets(mp.getVideoWidth(), mp.getVideoHeight(), job.media.quality)
                        || job.media.ceiling > 0 && (job.observedShortEdge <= 0 || job.observedShortEdge > job.media.ceiling)) {
                    String reason = "实际分辨率 " + mp.getVideoWidth() + "×" + mp.getVideoHeight() + " 未达到当前清晰度";
                    if (!lowerQualitySwitch(job, reason)) failQualitySwitch(job, reason); return;
                }
                job.player = mp;
                if (Float.isFinite(actualSpeed)) PlayerOptions.setVerifiedSpeed(mp, actualSpeed, false); else if (mp.isPlaying()) mp.pause();
                int position = completed ? 0 : Math.max(0, video.getCurrentPosition());
                if (candidate.getDuration() > 0) position = Math.min(position, Math.max(0, candidate.getDuration() - 250));
                if (position > 0) { mp.setOnSeekCompleteListener(ignored -> { if (!validCandidate(job, candidate, stageMedia) || job.player != mp) return; mp.setOnSeekCompleteListener(null); finishQualitySwitch(job); }); candidate.seekTo(position); }
                else finishQualitySwitch(job);
            } catch (Exception error) { failQualitySwitch(job, error.getMessage()); }
        });
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", job.media.plan == null ? NetworkGuard.UA : job.media.plan.userAgent);
        headers.put("Referer", job.media.plan == null ? NetworkGuard.REFERER : job.media.plan.referer);
        setVideoUri(candidate, uri, headers);
    }
    private boolean validCandidate(QualitySwitch job, VideoView candidate, PreparedMedia stageMedia) {
        return validSwitch(job) && job.view == candidate && job.media == stageMedia;
    }
    private boolean lowerQualitySwitch(QualitySwitch job, String reason) {
        if (!validSwitch(job) || job.media == null) return false;
        String lower = AdaptiveQuality.next(job.media.quality, job.observedShortEdge); if (lower == null) return false;
        int lowerCeiling = AdaptiveQuality.ceiling(lower);
        if (job.observedShortEdge > 0) lowerCeiling = Math.min(lowerCeiling, job.observedShortEdge - 1);
        job.ceiling = job.ceiling <= 0 ? lowerCeiling : Math.min(job.ceiling, lowerCeiling);
        job.observedShortEdge = 0;
        try { cache.invalidate(job.media.seriesId, job.episode.optString("vid"), job.episode.optInt("index"), job.media.quality, job.media.ceiling); }
        catch (Exception error) { return false; }
        if (job.timeout != null) main.removeCallbacks(job.timeout);
        if (job.player != null) job.player.setOnSeekCompleteListener(null);
        if (job.view != null && job.view != video) {
            VideoView rejected = job.view; job.view = null; rejected.setOnErrorListener(null); rejected.setOnPreparedListener(null);
            rejected.stopPlayback(); playerRoot.removeView(rejected);
        }
        releasePrepared(job.media); job.media = null; job.player = null;
        status.setText(reason + " · 自动降低至 " + qualityLabel(lower) + "；当前播放保持");
        resolveQualitySwitch(job, lower); return true;
    }
    private void finishQualitySwitch(QualitySwitch job) {
        if (!validSwitch(job)) return;
        try {
            boolean shouldPlay = isVideoForeground() && !userPaused && !completed;
            float accepted = Float.isFinite(actualSpeed) ? PlayerOptions.setVerifiedSpeed(job.player, actualSpeed, shouldPlay) : PlayerOptions.observedSpeed(job.player);
            if (shouldPlay) job.view.start(); else if (job.view.isPlaying()) job.view.pause();
            PlayerOptions.update(this, new JSONObject().put("quality", job.quality));
            VideoView old = video; old.stopPlayback(); adoptMedia(job.media); playerRoot.removeView(old);
            video = job.view; mediaPlayer = job.player; quality = job.quality;
            try {
                mediaPlayer.setVolume(1f, 1f);
                videoWidth = mediaPlayer.getVideoWidth(); videoHeight = mediaPlayer.getVideoHeight();
            } catch (IllegalStateException released) { mediaPlayer = null; }
            qualitySwitch = null; if (job.timeout != null) main.removeCallbacks(job.timeout);
            automaticCeiling = job.media.ceiling;
            actualSpeed = accepted; if (Float.isFinite(accepted)) requestedSpeed = accepted;
            bindPlayback(video, generation, episode);
            final VideoView currentView = video; final int token = generation;
            watchProgressSeeks(mediaPlayer, token, currentView);
            mediaPlayer.setOnVideoSizeChangedListener((mp, width, height) -> { if (video == currentView && token == generation) { videoWidth = width; videoHeight = height; renderStatus(); } });
            currentManual = false; currentCache = job.media.cached; currentWeb = false;
            currentKind = "清晰度已切换 · " + job.media.kind; renderStatus(); updateButtons(); showControls(); pruneCache();
            if (autoplay) schedulePrefetch(generation);
        } catch (Exception error) { failQualitySwitch(job, error.getMessage()); }
    }
    private Uri downloaded(JSONObject target) throws Exception {        DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE); JSONArray records = store.downloads();
        for (int i = 0; i < records.length(); i++) {
            JSONObject row = records.optJSONObject(i); if (row == null) continue;
            JSONObject s = row.optJSONObject("series"), e = row.optJSONObject("episode");
            if (s == null || e == null || !s.optString("seriesId").equals(owner(target).optString("seriesId")) || !e.optString("vid").equals(target.optString("vid"))) continue;
            File preparedFile = TvDownloads.preparedFile(this, row);
            if (preparedFile != null) return Uri.fromFile(preparedFile);
            if (row.has("preparedFile")) continue;
            long id = row.optLong("id", -1);
            try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
                if (cursor != null && cursor.moveToFirst() && cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL) {
                    Uri uri = manager.getUriForDownloadedFile(id);
                    if (uri != null && "content".equals(uri.getScheme())) {
                        try (ParcelFileDescriptor file = getContentResolver().openFileDescriptor(uri, "r")) {
                            if (file != null) return uri;
                        } catch (Exception ignored) { /* Try another completed copy, then stream/cache. */ }
                    }
                }
            }
        }
        return null;
    }
    private void playbackError(int token, String message) {
        if (destroyed || token != generation || isFinishing()) return;
        if (softLayer != null) { SoftDecoder.stop(softLayer); softLayer = null; softActive = false; setBaseVideoVisible(true); releaseCurrent(); }
        cancelQualitySwitch(); cancelPrewarm(); retireOldVideo(); cancelPlaybackWatchdogs(); decoderPreparing = false; currentPreparedAtMs = 0L;
        prepared = false; video.stopPlayback(); status.setText(message == null ? "本集片源暂不可用" : message); updateButtons();
        if (isInPipMode()) {
            pendingPipErrorMessage = status.getText().toString();
            hideControlsQuietly();
            return;
        }
        pendingPipErrorMessage = null;
        showControls();
        AlertDialog.Builder errorDialog = new AlertDialog.Builder(this).setTitle("第 " + episode.optInt("index") + " 集暂未播放")
            .setMessage(status.getText()).setPositiveButton("重试", (dialog, which) -> loadAt(current, null, resumeAt))
            .setNegativeButton("返回", (dialog, which) -> exitPlayer())
            .setOnCancelListener(dialog -> exitPlayer());
        String mode = decoderMode();
        if (SoftDecoder.available(mode)) {
            errorDialog.setNeutralButton(SoftDecoder.label(mode), (dialog, which) -> launchSoftDecoder(token, adoptedMedia));
        }
        showPlayerDialog(errorDialog.create());
    }
    /** Launches or reuses the Media3 / libVLC decoder layer. Returns false when unavailable so
     *  the regular error flow continues. */
    private boolean launchSoftDecoder(int token, PreparedMedia media) {
        return launchSoftDecoder(token, media, null);
    }
    private boolean launchSoftDecoder(int token, PreparedMedia media, String overrideMode) {
        if (destroyed || token != generation || isFinishing()) return false;
        String mode = overrideMode != null ? overrideMode : decoderMode();
        if (!SoftDecoder.available(mode) || media == null || media.uri == null) return false;
        PlaybackSources.Plan plan = media.plan;
        String userAgent = plan == null ? NetworkGuard.UA : plan.userAgent, referer = plan == null ? NetworkGuard.REFERER : plan.referer;
        String caption = series.optString("title", "红果短剧") + " · 第 " + episode.optInt("index") + " 集";
        boolean startHidden = silentEpisodeTransition || screenLocked || isInPipMode();
        Object layer = null;
        if (softActive && softLayer != null) {
            Class<?> desiredType = SoftDecoder.resolveLayerClass(mode);
            boolean sameLayer = desiredType != null && desiredType.isInstance(softLayer);
            if (sameLayer && SoftDecoder.switchMedia(softLayer, media.uri, userAgent, referer, Math.max(0, lastGoodPosition), caption, startHidden)) {
                layer = softLayer;
            } else {
                SoftDecoder.stop(softLayer); softLayer = null; softActive = false;
            }
        }
        if (layer == null) {
            if (softActive) return false;
            // Hide the base VideoView (SurfaceView) before adding Media3/libVLC's video surface so
            // single-overlay HWC chips (e.g. MStar tcl_m7642) never suffer dual-SurfaceView punch-through tearing.
            try { video.stopPlayback(); } catch (RuntimeException ignored) { }
            setBaseVideoVisible(false);
            layer = SoftDecoder.start(softHost, this, media.uri, userAgent, referer, Math.max(0, lastGoodPosition), caption, mode, startHidden);
            if (layer == null) {
                setBaseVideoVisible(true);
                return false;
            }
            softLayer = layer; softActive = true;
        }
        softToken = token; adoptedMedia = media;
        silentEpisodeTransition = false; suppressActivityBarsOnSoftSwitch = false;
        if (!isVideoForeground() && listenMode && !BuildConfig.IS_TV) SoftDecoder.setVideoDisabled(layer, true);
        if (audioDuckScale != BackgroundAudioPolicy.VOLUME_FULL) SoftDecoder.setVolume(layer, audioDuckScale);
        try { video.stopPlayback(); } catch (RuntimeException ignored) { }
        setBaseVideoVisible(false);
        cancelPrewarm();
        mediaPlayer = null; decoderPreparing = false; cancelPlaybackWatchdogs();
        currentKind = SoftDecoder.labelForLayer(layer) + "播放中"; renderStatus(); updateControlsState(); updateButtons();
        pruneCache();
        if (!offline && autoplay) {
            schedulePrefetch(token);
            main.post(this::maybePrepareNextTransition);
        }
        return true;
    }
    private boolean lowerSoftMedia(int token, String reason, int decodedShortEdge) {
        if (destroyed || token != generation || offline || currentManual || externalSource || episode == null) return false;
        int observed = decodedShortEdge > 0 ? decodedShortEdge : observedShortEdge();
        String lower = AdaptiveQuality.next(actualQuality, observed);
        if (lower == null) return false;
        int lowerCeiling = AdaptiveQuality.ceiling(lower);
        if (observed > 0) lowerCeiling = Math.min(lowerCeiling, observed - 1);
        int nextCeiling = automaticCeiling <= 0 ? lowerCeiling : Math.min(automaticCeiling, lowerCeiling);
        int position = Math.max(0, lastGoodPosition);
        try { cache.invalidate(owner(episode).optString("seriesId"), episode.optString("vid"), episode.optInt("index"), actualQuality, protectedCeiling); }
        catch (Exception error) { return false; }
        recoveryBudget.take(token, false, false, false);
        lastMediaError = reason;
        boolean wasPaused = userPaused, wasWeb = currentWeb;
        actualQuality = lower;
        automaticCeiling = nextCeiling;
        loadAtInternal(current, null, position, wasPaused, true, wasWeb);
        currentKind = "软解过载或解码受限 · 自动降低至 " + qualityLabel(lower); renderStatus();
        return true;
    }
    private String decoderMode() {
        try { return PlayerOptions.decoder(PlayerOptions.read(this).optString("decoder", "auto")); }
        catch (Exception error) { return "auto"; }
    }
    private final SoftDecoder.Host softHost = new SoftDecoder.Host() {
        @Override public JSONObject series() { return PlayerActivity.this.series; }
        @Override public JSONObject episode() { return PlayerActivity.this.episode; }
        @Override public void onSoftEnded() {
            clearQueuedSoftNext();
            completed = true;
            long dur = lastKnownDuration;
            if (sleepTimer.consumeEndOfEpisode()) {
                softActive = false; SoftDecoder.stop(softLayer); softLayer = null; setBaseVideoVisible(true);
                updateSleepButton();
                resumeAt = 0;
                if (PlayerActivity.this.episode != null) {
                    persistProgress(owner(PlayerActivity.this.episode), PlayerActivity.this.episode, dur > 0 ? dur : 0, dur, true);
                }
                currentKind = "本集已播完 · 已按定时暂停"; renderStatus(); showControls(); updateButtons();
                if (listenMode) syncListenNotification(false);
                Toast.makeText(PlayerActivity.this, "本集已播完，已按定时暂停", Toast.LENGTH_LONG).show();
            } else if (autoplay && current + 1 < queue.size()) {
                if (episodeVlcFallback || !SoftDecoder.supportsReuse(softLayer)) {
                    softActive = false; SoftDecoder.stop(softLayer); softLayer = null; setBaseVideoVisible(true);
                }
                JSONObject nextEp = queue.get(current + 1);
                resumeAt = 0;
                persistProgress(owner(nextEp), nextEp, 0, 0, false);
                prepared = false;
                quietEpisodeSwitch = true;
                loadAt(current + 1, null, 0);
            } else {
                softActive = false; SoftDecoder.stop(softLayer); softLayer = null; setBaseVideoVisible(true);
                boolean seriesEnd = current + 1 == queue.size() && dur > 0;
                resumeAt = 0;
                if (PlayerActivity.this.episode != null) {
                    persistProgress(owner(PlayerActivity.this.episode), PlayerActivity.this.episode, seriesEnd ? dur : 0, dur, true);
                }
                currentKind = current + 1 == queue.size() ? "本剧已播完" : "本集已播完 · 可点击下一集"; renderStatus(); showControls(); updateButtons();
            }
        }
        @Override public void onSoftClosed() {
            clearQueuedSoftNext();
            softActive = false; softLayer = null;
            if (!destroyed) exitPlayer();
        }
        @Override public void onSoftAutoAdvanced(String vid) {
            if (destroyed || vid == null || queuedSoftMedia == null || queuedSoftIndex != current + 1 || queuedSoftIndex >= queue.size() || !vid.equals(queuedSoftVid)) return;
            PreparedMedia nextMedia = queuedSoftMedia;
            queuedSoftMedia = null;
            queuedSoftIndex = -1;
            queuedSoftVid = null;
            current = current + 1;
            episode = queue.get(current);
            series = owner(episode);
            int token = ++generation;
            softToken = token;
            adoptMedia(nextMedia);
            if (localWindow != null) localWindow.moveToNoPrune(current);
            recoveryBudget.reset(token);
            episodeVlcFallback = false;
            lastMediaError = null;
            currentManual = nextMedia.manual;
            currentCache = nextMedia.cached;
            currentWeb = false;
            resumeAt = 0; lastGoodPosition = 0; pendingSeekTarget = -1; lastKnownDuration = 0L;
            completed = false;
            title.setText(series.optString("title") + " · 第 " + episode.optInt("index") + " 集");
            persistProgress(series, episode, 0, 0, false);
            renderStatus(); updateButtons();
            pruneCache();
            if (!offline && autoplay) {
                schedulePrefetch(token);
                main.post(PlayerActivity.this::maybePrepareNextTransition);
            }
        }
        @Override public boolean hasAdjacentEpisode(int delta) {
            int nextIdx = current + delta;
            return queue != null && nextIdx >= 0 && nextIdx < queue.size();
        }
        @Override public void onSoftMoveEpisode(int delta) {
            if (destroyed) return;
            move(delta);
        }
        @Override public void onSoftEnterPip() {
            if (destroyed) return;
            enterPipMode();
        }
        @Override public void onSoftProgress(long positionMs, long durationMs) {
            if (PlayerActivity.this.episode == null) return;
            long pos = Math.max(0L, positionMs);
            if (durationMs > 0L) lastKnownDuration = durationMs;
            lastGoodPosition = (int) Math.min(Integer.MAX_VALUE, pos);
            resumeAt = lastGoodPosition;
            persistProgress(owner(PlayerActivity.this.episode), PlayerActivity.this.episode, pos, durationMs > 0L ? durationMs : lastKnownDuration, false);
        }
        @Override public void onSoftOverload() {
            if (destroyed || !softActive || softLayer == null) return;
            int edge = SoftDecoder.videoShortEdge(softLayer);
            lowerSoftMedia(softToken, "软解高码率过载", edge);
        }
        @Override public void onSoftFailed(String message) {
            boolean wasMedia3 = SoftDecoder.isMedia3Layer(softLayer);
            int failedEdge = SoftDecoder.videoShortEdge(softLayer);
            PreparedMedia failedMedia = adoptedMedia;
            clearQueuedSoftNext();
            softActive = false; SoftDecoder.stop(softLayer); softLayer = null; setBaseVideoVisible(true);
            if (destroyed) return;
            if (wasMedia3 && "auto".equals(decoderMode())) {
                if (lowerSoftMedia(softToken, message, failedEdge)) return;
                // Last-resort per-episode libVLC software fallback; next episode returns to Media3.
                if (!episodeVlcFallback && SoftDecoder.hasVlc() && failedMedia != null && failedMedia.uri != null) {
                    episodeVlcFallback = true;
                    if (launchSoftDecoder(softToken, failedMedia, "sw")) return;
                    episodeVlcFallback = false;
                }
            }
            main.post(() -> { if (!destroyed && !softActive) playbackError(softToken, message + (lastMediaError == null ? "" : "；原错误：" + lastMediaError)); });
        }
    };
    private void updateDanmakuButton() {
        if (danmakuButton == null) return;
        String value = !danmakuEnabled ? "关" : offline ? "离线停用" : casting() || castWasActive ? "投屏停用" : danmakuNotice.contains("未载入") ? "未载入" : danmakuNotice.contains("正在") ? "读取中" : danmakuNotice.contains("暂无") ? "本段无" : "开";
        danmakuButton.setText("弹幕 " + value);
        danmakuButton.setContentDescription("时间轴弹幕：" + value + "；" + danmakuNotice + "；点击" + (danmakuEnabled ? "关闭" : "开启"));
    }
    private void toggleDanmaku() {
        try {
            danmakuEnabled = PlayerOptions.update(this, new JSONObject().put("danmaku", !danmakuEnabled)).getBoolean("danmaku");
            danmakuNotice = danmakuEnabled ? "正在读取弹幕…" : "弹幕已关闭";
            updateDanmaku(); updateDanmakuButton();
            Toast.makeText(this, danmakuEnabled ? offline ? "已下载播放不读取在线弹幕" : casting() || castWasActive ? "投屏不显示本机弹幕" : "已开启时间轴弹幕，暂停和拖动跟随视频" : "弹幕已关闭", Toast.LENGTH_SHORT).show();
        } catch (Exception error) { Toast.makeText(this, "弹幕设置保存未成功", Toast.LENGTH_LONG).show(); }
    }
    private void updateDanmaku() {
        if (danmaku == null || video == null || series == null || episode == null) return;
        try {
            long position = prepared ? Math.max(0, video.getCurrentPosition()) : Math.max(0, resumeAt);
            String sid = series.optString("seriesId");
            boolean local = active && prepared && !offline && !casting() && !castWasActive && !PlaybackSources.isRetiredSeries(sid);
            danmaku.update(sid, episode.optString("vid"), generation, position,
                Math.max(1, video.getDuration()), local, danmakuEnabled); updateDanmakuButton();
        } catch (RuntimeException ignored) { danmaku.suspend(); } // A decoder transition never turns a comment error into playback failure.
    }
    private void move(int delta) { if (current + delta >= 0 && current + delta < queue.size()) loadAt(current + delta, null, 0); }
    private void selectEpisode() {
        String[] labels = new String[queue.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = owner(queue.get(i)).optString("title") + " · 第 " + queue.get(i).optInt("index") + " 集" + (i == current ? " · 当前" : "");
        showPlayerDialog(new AlertDialog.Builder(this).setTitle(offline ? "已下载分集" : "选集 · 逐集核验片源").setSingleChoiceItems(labels, current, (dialog, which) -> {
            dialog.dismiss(); loadAt(which, null, 0);
        }).setNegativeButton("关闭", null).create());
    }
    private void togglePlayback() {
        if (castCommand("toggle", 0)) return;
        if (!prepared) return;
        if (video.isPlaying()) { video.pause(); userPaused = true; saveProgress(); }
        else { if (completed) { pendingSeekTarget = -1; lastGoodPosition = 0; video.seekTo(0); completed = false; } video.start(); userPaused = false; }
        updateButtons();
    }
    private void seekBy(int delta) {
        if (castCommand("seekRelative", delta)) { showControls(); return; }
        if (!prepared) return;
        int targetPos = Math.max(0, Math.min(Math.max(0, video.getDuration() - 250), video.getCurrentPosition() + delta));
        pendingSeekTarget = -1; lastGoodPosition = targetPos;
        video.seekTo(targetPos); showControls();
    }
    private void pruneCache() {
        if (!cleanup || offline || destroyed || castWasActive) return;
        try { cacheWorker.execute(() -> {
            if (destroyed || castWasActive) return;
            // Read the current queue position at execution time, never a stale prefetch index.
            PlaybackCache.QueueWindow window = localWindow; if (window != null) { window.moveTo(current); window.prune(); }
        }); } catch (RejectedExecutionException ignored) { }
    }
    private void cacheEpisode(String sid, JSONObject target, PlaybackSources.Plan plan, String targetQuality, int token) {
        if (plan == null || destroyed || castWasActive || token != generation) return;
        final int cacheToken = token, ceiling = plan.playbackCeiling;
        String path = Uri.parse(plan.url).getPath(); if (path == null || path.toLowerCase(Locale.ROOT).endsWith(".m3u8")) return;
        String key = sid + ":" + target.optString("vid") + ":" + target.optInt("index") + ":" + targetQuality + ":" + ceiling;
        if (!caching.add(key)) return;
        try { cacheWorker.execute(() -> {
            try { if (!destroyed && !castWasActive && cacheToken == generation) cache.fetch(sid, target.optString("vid"), target.optInt("index"), plan, targetQuality); }
            catch (Exception ignored) { /* A cache miss never interrupts streaming. */ }
            finally {
                caching.remove(key);
                main.post(() -> {
                    pruneCache();
                    if (!destroyed && cacheToken == generation) maybePrepareNextTransition();
                });
            }
        }); } catch (RejectedExecutionException ignored) { caching.remove(key); }
    }
    private void schedulePrefetch(int token) {
        // SourcePlaybackSessions holds a single active session at a time; prefetching the
        // next episode would immediately revoke the currently playing external session.
        if (externalSource) return;
        int nextIndex = current + 1; if (nextIndex >= queue.size() || destroyed || castWasActive) return;
        final String targetQuality = actualQuality;
        final int targetCeiling = stageCeiling(targetQuality, automaticCeiling);
        JSONObject following = queue.get(nextIndex); final String sid = owner(following).optString("seriesId");
        String key = "resolve:" + sid + ":" + following.optString("vid") + ":" + following.optInt("index") + ":" + targetQuality + ":" + targetCeiling;
        if (!caching.add(key)) return;
        try { cacheWorker.execute(() -> {
            try {
                if (token != generation || destroyed || !autoplay || castWasActive) return;
                if (cache.find(sid, following.optString("vid"), following.optInt("index"), targetQuality, targetCeiling) != null
                        || (targetCeiling == 0 && "auto".equals(targetQuality) && downloaded(following) != null)) return;
                PlaybackSources.Plan plan = PlaybackSources.resolvePlayback(sid, following.optString("vid"), targetQuality, targetCeiling, false, false, RegisteredPlaybackLookup.SPECULATIVE);
                if (token == generation && !destroyed && !castWasActive && autoplay && actualQuality.equals(targetQuality)
                        && stageCeiling(actualQuality, automaticCeiling) == targetCeiling) cacheEpisode(sid, following, plan, targetQuality, token);
            } catch (Exception ignored) { /* The next episode is checked again when requested. */ }
            finally { caching.remove(key); }
        }); } catch (RejectedExecutionException ignored) { caching.remove(key); }
    }
    private final Runnable nextTransitionPulse = new Runnable() { public void run() {
        if (destroyed) return;
        maybePrepareNextTransition();
        main.postDelayed(this, 1000);
    }};
    private void retireOldVideo() {
        if (retireVideoTask != null) { main.removeCallbacks(retireVideoTask); retireVideoTask = null; }
        VideoView doomed = retiringVideo;
        retiringVideo = null;
        if (doomed != null && doomed != video) {
            doomed.setOnPreparedListener(null);
            doomed.setOnCompletionListener(null);
            doomed.setOnErrorListener(null);
            doomed.setOnInfoListener(null);
            try { doomed.stopPlayback(); } catch (RuntimeException ignored) { }
            if (playerRoot != null) playerRoot.removeView(doomed);
        }
    }
    private void cancelPrewarm() {
        PrewarmJob job = prewarm;
        prewarm = null;
        if (job == null) return;
        if (job.timeout != null) { main.removeCallbacks(job.timeout); job.timeout = null; }
        if (job.view != null && job.view != video) {
            job.view.setOnPreparedListener(null);
            job.view.setOnErrorListener(null);
            job.view.setOnInfoListener(null);
            job.view.setOnCompletionListener(null);
            try { job.view.stopPlayback(); } catch (RuntimeException ignored) { }
            if (playerRoot != null) playerRoot.removeView(job.view);
        }
        releasePrepared(job.media);
    }
    private void clearQueuedSoftNext() {
        if (softLayer != null) SoftDecoder.clearQueuedNext(softLayer);
        PreparedMedia held = queuedSoftMedia;
        queuedSoftMedia = null;
        queuedSoftIndex = -1;
        queuedSoftVid = null;
        if (held != null) releasePrepared(held);
    }
    private boolean advanceQueuedSoftNext(int position) {
        if (!softActive || softLayer == null || queuedSoftMedia == null
                || queuedSoftIndex != position || position != current + 1) return false;
        if (!SoftDecoder.advanceQueuedNext(softLayer)) return false;
        quietEpisodeSwitch = false;
        return true;
    }
    private boolean canPrewarmVideoView() {
        return !singleDecoderSwitch() && !prewarmDisabled;
    }
    private VideoView newPrewarmVideoView() {
        return new VideoView(this) {
            @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                // Keep 1x1 pre-warm surfaces non-zero; stock VideoView integer-truncates
                // non-square videos (e.g. 9:16 portrait) to 0x1 or 1x0 under LayoutParams(1, 1).
                if (getMeasuredWidth() <= 0 || getMeasuredHeight() <= 0) {
                    setMeasuredDimension(Math.max(1, getMeasuredWidth()), Math.max(1, getMeasuredHeight()));
                }
            }
        };
    }
    private void armPrewarmRenderWatchdog(int token, VideoView activeView) {
        if (prewarmRenderWatchdog != null) { main.removeCallbacks(prewarmRenderWatchdog); prewarmRenderWatchdog = null; }
        if (!deviceEmitsRenderStart) {
            promotedAwaitingRenderStart = false;
            return;
        }
        promotedAwaitingRenderStart = true;
        final Runnable[] captured = new Runnable[1];
        prewarmRenderWatchdog = captured[0] = () -> {
            if (prewarmRenderWatchdog != captured[0]) return;
            prewarmRenderWatchdog = null;
            if (!validPlaybackCallback(token, activeView) || !promotedAwaitingRenderStart) return;
            promotedAwaitingRenderStart = false;
            if (!isVideoForeground() || userPaused || completed || buffering || softActive || audioOnlyActive) return;
            boolean progressing = false;
            try { progressing = activeView.isPlaying() || safeCurrentPosition() > 500; } catch (RuntimeException ignored) { }
            if (!progressing) return;
            // Audio/clock advanced on the promoted pre-warm VideoView with no video frame rendered:
            // disable concurrent pre-warm for this session and recover on a clean single VideoView.
            prewarmDisabled = true;
            int pos = Math.max(0, safeCurrentPosition());
            loadAtInternal(current, null, pos, false, false, false);
        };
        main.postDelayed(prewarmRenderWatchdog, 2200L);
    }
    private void maybePrepareNextTransition() {
        if (destroyed || !active || offline || externalSource || casting() || castWasActive
                || !autoplay || sleepTimer.isEndOfEpisode() || qualitySwitch != null) return;
        final int nextIdx = current + 1;
        if (nextIdx >= queue.size()) return;
        final int token = generation;
        final boolean forSoft = softActive && softLayer != null;
        if (forSoft) {
            if (queuedSoftMedia != null && queuedSoftIndex == nextIdx) {
                scheduleSecondLookahead(token);
                return;
            }
        } else {
            if (!prepared || completed || userPaused || audioOnlyActive) return;
            if (prewarm != null && prewarm.generation == token && prewarm.targetIndex == nextIdx) {
                scheduleSecondLookahead(token);
                return;
            }
            if (!canPrewarmVideoView()) {
                if (lookaheadStartedGen == token) return;
            } else {
                // Let the current episode settle after prepare/resume before touching a second hardware decoder.
                long settledMs = currentPreparedAtMs > 0L ? SystemClock.elapsedRealtime() - currentPreparedAtMs : 0L;
                if (settledMs < 2000L && (lastKnownDuration <= 0 || lastKnownDuration > 6000)) return;
            }
        }
        if (prewarmLookupBusy) return;
        final JSONObject nextEp = queue.get(nextIdx);
        final String nextSid = owner(nextEp).optString("seriesId");
        final String nextVid = nextEp.optString("vid");
        final int nextEpIndex = nextEp.optInt("index");
        final String targetQuality = actualQuality;
        final int targetCeiling = stageCeiling(targetQuality, automaticCeiling);
        prewarmLookupBusy = true;
        try {
            cacheWorker.execute(() -> {
                try {
                    if (destroyed || token != generation || !autoplay || castWasActive) return;
                    Uri localUri = (targetCeiling == 0 && "auto".equals(targetQuality)) ? downloaded(nextEp) : null;
                    boolean isManual = localUri != null;
                    if (localUri == null) {
                        File cached = cache.find(nextSid, nextVid, nextEpIndex, targetQuality, targetCeiling);
                        if (cached != null) localUri = Uri.fromFile(cached);
                    }
                    if (localUri == null) return;
                    final Uri readyUri = localUri;
                    main.post(() -> {
                        if (destroyed || !active || token != generation || !autoplay || casting() || castWasActive
                                || sleepTimer.isEndOfEpisode() || qualitySwitch != null) return;
                        scheduleSecondLookahead(token);
                        if (forSoft) {
                            if (!softActive || softLayer == null) return;
                            if (queuedSoftMedia != null && queuedSoftIndex == nextIdx) return;
                            PreparedMedia nextMedia;
                            try { nextMedia = reserveMedia(nextEp, targetQuality, targetCeiling, localWindow); }
                            catch (Exception ignored) { return; }
                            nextMedia.uri = readyUri;
                            nextMedia.manual = isManual;
                            nextMedia.cached = !isManual;
                            nextMedia.kind = isManual ? "手动下载 · 本地播放" : "播放缓存 · 本地播放";
                            String nextCaption = owner(nextEp).optString("title", "红果短剧") + " · 第 " + nextEpIndex + " 集";
                            if (SoftDecoder.queueNext(softLayer, readyUri, nextCaption, nextVid)) {
                                if (queuedSoftMedia != null) releasePrepared(queuedSoftMedia);
                                queuedSoftMedia = nextMedia;
                                queuedSoftIndex = nextIdx;
                                queuedSoftVid = nextVid;
                            } else {
                                releasePrepared(nextMedia);
                            }
                        } else if (canPrewarmVideoView()) {
                            startPrewarm(token, nextIdx, nextEp, readyUri, targetQuality, targetCeiling, isManual);
                        }
                    });
                } catch (Exception ignored) { }
                finally { prewarmLookupBusy = false; }
            });
        } catch (RejectedExecutionException ignored) {
            prewarmLookupBusy = false;
        }
    }
    private void scheduleSecondLookahead(int token) {
        if (externalSource || offline || !autoplay || destroyed || castWasActive || token != generation) return;
        if (lookaheadStartedGen == token) return;
        int idx2 = current + 2;
        if (idx2 >= queue.size()) return;
        lookaheadStartedGen = token;
        final String targetQuality = actualQuality;
        final int targetCeiling = stageCeiling(targetQuality, automaticCeiling);
        final JSONObject ep2 = queue.get(idx2);
        final String sid = owner(ep2).optString("seriesId");
        String key = "resolve:" + sid + ":" + ep2.optString("vid") + ":" + ep2.optInt("index") + ":" + targetQuality + ":" + targetCeiling;
        if (!caching.add(key)) return;
        try {
            cacheWorker.execute(() -> {
                try {
                    if (token != generation || destroyed || !autoplay || castWasActive) return;
                    if (cache.find(sid, ep2.optString("vid"), ep2.optInt("index"), targetQuality, targetCeiling) != null
                            || (targetCeiling == 0 && "auto".equals(targetQuality) && downloaded(ep2) != null)) return;
                    PlaybackSources.Plan plan = PlaybackSources.resolvePlayback(sid, ep2.optString("vid"), targetQuality, targetCeiling, false, false, RegisteredPlaybackLookup.SPECULATIVE);
                    if (token == generation && !destroyed && !castWasActive && autoplay && actualQuality.equals(targetQuality)
                            && stageCeiling(actualQuality, automaticCeiling) == targetCeiling) cacheEpisode(sid, ep2, plan, targetQuality, token);
                } catch (Exception ignored) { }
                finally { caching.remove(key); }
            });
        } catch (RejectedExecutionException ignored) { caching.remove(key); }
    }
    private void startPrewarm(int token, int nextIdx, JSONObject nextEp, Uri readyUri, String targetQuality, int targetCeiling, boolean isManual) {
        if (destroyed || !active || token != generation || softActive || audioOnlyActive || casting() || castWasActive
                || !autoplay || sleepTimer.isEndOfEpisode() || !canPrewarmVideoView() || prewarm != null || qualitySwitch != null
                || playerRoot == null || !prepared || completed || userPaused) return;
        PreparedMedia nextMedia;
        try { nextMedia = reserveMedia(nextEp, targetQuality, targetCeiling, localWindow); }
        catch (Exception ignored) { return; }
        nextMedia.uri = readyUri;
        nextMedia.manual = isManual;
        nextMedia.cached = !isManual;
        nextMedia.kind = isManual ? "手动下载 · 本地播放" : "播放缓存 · 本地播放";
        final PrewarmJob job = new PrewarmJob(token, nextIdx, nextEp, nextMedia);
        prewarm = job;
        final VideoView candidate = newPrewarmVideoView();
        job.view = candidate;
        if (Build.VERSION.SDK_INT >= 26) {
            try { candidate.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE); } catch (Throwable ignored) { }
        }
        candidate.setFocusable(false);
        candidate.setFocusableInTouchMode(false);
        // 1x1 hidden surface at index 0 triggers MediaPlayer/MediaCodec prepare without drawing over the playing SurfaceView.
        playerRoot.addView(candidate, 0, new FrameLayout.LayoutParams(1, 1, Gravity.START | Gravity.TOP));
        job.timeout = () -> { if (prewarm == job && !job.ready) cancelPrewarm(); };
        main.postDelayed(job.timeout, 12_000L);
        candidate.setOnErrorListener((mp, what, extra) -> {
            if (prewarm == job) { prewarmDisabled = true; cancelPrewarm(); }
            return true;
        });
        candidate.setOnInfoListener((mp, what, extra) -> {
            if (what == MEDIA_INFO_VIDEO_NOT_PLAYING && prewarm == job) {
                prewarmDisabled = true;
                cancelPrewarm();
                return true;
            }
            return false;
        });
        candidate.setOnPreparedListener(mp -> {
            if (destroyed || prewarm != job || job.generation != generation || job.view != candidate) return;
            if (job.timeout != null) { main.removeCallbacks(job.timeout); job.timeout = null; }
            try {
                mp.setVolume(0f, 0f);
                int w = mp.getVideoWidth(), h = mp.getVideoHeight();
                if (!offline && !externalSource && !job.media.manual && (!MediaQuality.meets(w, h, job.media.quality)
                        || job.media.ceiling > 0 && (w <= 0 || h <= 0 || Math.min(w, h) > job.media.ceiling))) {
                    cancelPrewarm();
                    return;
                }
                candidate.seekTo(0);
                job.player = mp;
                job.videoWidth = w;
                job.videoHeight = h;
                job.ready = true;
            } catch (RuntimeException error) {
                prewarmDisabled = true;
                cancelPrewarm();
            }
        });
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", NetworkGuard.UA);
        headers.put("Referer", NetworkGuard.REFERER);
        try { setVideoUri(candidate, readyUri, headers); }
        catch (RuntimeException error) { prewarmDisabled = true; cancelPrewarm(); }
    }
    private boolean promotePrewarm(int position) {
        PrewarmJob job = prewarm;
        if (job == null || !job.ready || job.view == null || job.player == null
                || !canPrewarmVideoView()
                || job.generation != generation || job.targetIndex != position
                || position != current + 1 || position >= queue.size()
                || destroyed || casting() || softActive || audioOnlyActive) {
            return false;
        }
        boolean requestQuiet = quietEpisodeSwitch;
        quietEpisodeSwitch = false;
        prewarm = null;
        if (job.timeout != null) { main.removeCallbacks(job.timeout); job.timeout = null; }
        VideoView old = video;
        video = job.view;
        mediaPlayer = job.player;
        current = position;
        episode = job.episode;
        series = owner(episode);
        final int token = ++generation;
        adoptMedia(job.media);
        if (localWindow != null) localWindow.moveToNoPrune(current);
        recoveryBudget.reset(token);
        lastMediaError = null;
        currentManual = job.media.manual;
        currentCache = job.media.cached;
        currentWeb = false;
        resumeAt = 0; lastGoodPosition = 0; pendingSeekTarget = -1;
        prepared = true; completed = false; buffering = false; userPaused = false; decoderPreparing = false;
        currentPreparedAtMs = SystemClock.elapsedRealtime();
        cancelPlaybackWatchdogs();
        if (danmaku != null) danmaku.suspend();
        videoWidth = job.videoWidth; videoHeight = job.videoHeight;
        sourceShortEdge = videoWidth > 0 && videoHeight > 0 ? Math.min(videoWidth, videoHeight) : 0;
        int dur = 0;
        try { dur = video.getDuration(); } catch (RuntimeException ignored) { }
        lastKnownDuration = dur > 0 ? dur : 0L;
        video.setFocusable(true);
        video.setFocusableInTouchMode(true);
        installVideoTouch(video);
        video.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        video.requestLayout();
        bindPlayback(video, token, episode);
        watchProgressSeeks(mediaPlayer, token, video);
        final VideoView activeView = video;
        try {
            mediaPlayer.setVolume(audioDuckScale, audioDuckScale);
            if (requestedSpeed != 1f) actualSpeed = PlayerOptions.setVerifiedSpeed(mediaPlayer, requestedSpeed, false);
            else actualSpeed = PlayerOptions.observedSpeed(mediaPlayer);
        } catch (Exception ignored) {
            try { actualSpeed = PlayerOptions.observedSpeed(mediaPlayer); } catch (RuntimeException ignored2) { actualSpeed = Float.NaN; }
        }
        mediaPlayer.setOnVideoSizeChangedListener((mp, width, height) -> {
            if (video == activeView && token == generation) {
                videoWidth = width; videoHeight = height;
                applyAspectRatio();
                PlayerPipHelper.updateAspectRatio(this, videoWidth, videoHeight);
                renderStatus();
            }
        });
        applyAspectRatio();
        PlayerPipHelper.updateAspectRatio(this, videoWidth, videoHeight);
        if (isVideoForeground()) {
            video.start();
            armPrewarmRenderWatchdog(token, activeView);
        }
        if (old != null && old != video) {
            retireOldVideo();
            old.setOnPreparedListener(null);
            old.setOnCompletionListener(null);
            old.setOnErrorListener(null);
            old.setOnInfoListener(null);
            try { if (old.isPlaying()) old.pause(); } catch (RuntimeException ignored) { }
            retiringVideo = old;
            retireVideoTask = this::retireOldVideo;
            main.postDelayed(retireVideoTask, 120L);
        }
        title.setText(series.optString("title") + " · 第 " + episode.optInt("index") + " 集");
        currentKind = job.media.kind;
        boolean allowQuiet = !casting() && hudDialogs == 0 && !dragging && !touchingControls;
        silentEpisodeTransition = requestQuiet && allowQuiet;
        if (silentEpisodeTransition || screenLocked || isInPipMode()) hideControlsQuietly();
        else showControls();
        persistProgress(series, episode, 0, lastKnownDuration, false);
        renderStatus(); updateButtons();
        pruneCache();
        if (!offline && autoplay) {
            schedulePrefetch(token);
            main.postDelayed(this::maybePrepareNextTransition, 1500);
        }
        return true;
    }
    private static String format(int millis) { int seconds = Math.max(0, millis / 1000); return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60); }
    private final Runnable tick = new Runnable() { public void run() {
        if (destroyed) return;
        checkSleepTimerTick();
        updateDanmaku();
        if (casting()) {
            if (listenMode) stopListenMode(false);
            cancelPlaybackWatchdogs(); decoderPreparing = false; renderCastControls(); main.postDelayed(this, 500); return;
        }
        if (listenMode) {
            tickAudioOnlyProgress();
            syncListenNotification(false);
        }
        updateBufferingWatchdog(generation, video);
        if (prepared && !dragging) {
            int rawPos = Math.max(0, video.getCurrentPosition());
            int rawDur = Math.max(0, video.getDuration());
            if (rawDur > 0) lastKnownDuration = rawDur;
            if (pendingSeekTarget > 0) {
                if (rawPos >= pendingSeekTarget - 1500) pendingSeekTarget = -1;
                else if (rawPos == 0) rawPos = pendingSeekTarget;
            }
            if (isVideoForeground() && rawDur > 0) lastGoodPosition = rawPos;
            else if (rawPos > 0) lastGoodPosition = rawPos;
            int displayDur = rawDur > 0 ? rawDur : (int) Math.min(Integer.MAX_VALUE, lastKnownDuration);
            seek.setMax(Math.max(1, displayDur)); seek.setProgress(lastGoodPosition); time.setText(format(lastGoodPosition) + " / " + format(displayDur));
            if (mediaPlayer != null) {
                // 换集/换源窗口内实例可能已释放：捕获状态异常并放弃失效引用，避免轮询崩溃。
                try {
                    if (video.isPlaying()) actualSpeed = PlayerOptions.observedSpeed(mediaPlayer);
                    int width = mediaPlayer.getVideoWidth(), height = mediaPlayer.getVideoHeight();
                    if (width != videoWidth || height != videoHeight) { videoWidth = width; videoHeight = height; renderStatus(); }
                } catch (IllegalStateException released) { mediaPlayer = null; }
            }
            periodicProgress(); updateButtons();
        }
        main.postDelayed(this, 500);
    }};
    private boolean casting() {
        return !BuildConfig.IS_TV && (browserCastSelected ? browserCastService != null : castService != null) && castSnapshot != null && castSnapshot.active
            && !queueIdentity.isEmpty() && queueIdentity.equals(castSnapshot.seriesId);
    }
    private int playbackDuration() { return casting() ? (int) Math.min(Integer.MAX_VALUE, castSnapshot.durationMs) : video.getDuration(); }
    private boolean castCommand(String command, long value) {
        if (!casting()) return false;
        if (browserCastSelected) return browserCastCommand(command, value);
        try {
            switch (command) {
                case "select": castService.select((int) value); break;
                case "toggle": if (castSnapshot.playing) castService.pause(); else castService.play(); break;
                case "play": castService.play(); break;
                case "pause": castService.pause(); break;
                case "seek": castService.seek(Math.max(0, value)); break;
                case "seekRelative": castService.seek(Math.max(0, castSnapshot.positionMs + value)); break;
                case "autoplay": castService.setAutoplay(value != 0); break;
                default: return false;
            }
        } catch (RuntimeException error) { Toast.makeText(this, "投屏操作未完成，请重试", Toast.LENGTH_LONG).show(); }
        return true;
    }
    private boolean browserCastCommand(String command, long value) {
        if (browserCastService == null) return false;
        switch (command) {
            case "select": browserCastService.select((int) value); break;
            case "toggle": if (castSnapshot.playing) browserCastService.pause(); else browserCastService.play(); break;
            case "play": browserCastService.play(); break;
            case "pause": browserCastService.pause(); break;
            case "seek": browserCastService.seek(Math.max(0, value)); break;
            case "seekRelative": browserCastService.seek(Math.max(0, castSnapshot.positionMs + value)); break;
            case "autoplay": browserCastService.setAutoplay(value != 0); break;
            default: return false;
        }
        return true;
    }
    private void onProtocolCastSnapshot(boolean browser, DlnaSession.Snapshot value) {
        if (destroyed || isFinishing()) return;
        // Idle callbacks from the other bound service must never clear an active receiver.
        if (browser) {
            if (!value.active && !browserCastSelected) {
                if (showBrowserPairWhenReady && value.error != null && !value.error.isEmpty()) {
                    showBrowserPairWhenReady = false; notifyCastError(value, true);
                }
                return;
            }
            if (value.active && castService != null && castService.snapshot().active) return;
            browserCastSelected = true;
        } else {
            if (browserCastSelected && browserCastService != null && browserCastService.snapshot().active) return;
            browserCastSelected = false;
        }
        onCastSnapshot(value);
        if (browser && value.active && showBrowserPairWhenReady && browserCastService != null && !browserCastService.landingUrl().isEmpty()) {
            showBrowserPairWhenReady = false; showBrowserPairing();
        }
        if (browser && !value.active) { browserCastSelected = false; showBrowserPairWhenReady = false; }
    }
    private void onCastSnapshot(DlnaSession.Snapshot value) {
        if (destroyed || isFinishing()) return;
        boolean before = castWasActive;
        castSnapshot = value;
        boolean owns = casting();
        if (owns && !before) {
            saveProgressBeforeCast();
            cancelQualitySwitch(); cancelPrewarm(); retireOldVideo(); clearQueuedSoftNext(); cancelPlaybackWatchdogs(); decoderPreparing = false; currentPreparedAtMs = 0L; ++generation;
            if (softLayer != null) { SoftDecoder.stop(softLayer); softLayer = null; softActive = false; }
            if (resolution != null) resolution.cancel(true);
            video.stopPlayback(); mediaPlayer = null; discardPendingMedia(); releaseCurrent(); closeLocalWindow();
            prepared = false; completed = false; buffering = false;
        }
        castWasActive = owns;
        notifyCastError(value, owns || before);
        if (owns) {
            if (value.current >= 0 && value.current < queue.size()) { current = value.current; episode = queue.get(current); series = owner(episode); }
            actualQuality = value.actualQuality;
            autoplay = value.autoplay;
            quality = value.preferredQuality;
            if (!value.preparing || value.durationMs > 0 || value.positionMs > 0) {
                resumeAt = (int) Math.min(Integer.MAX_VALUE, Math.max(0, value.positionMs)); lastGoodPosition = resumeAt;
            }
            title.setText(series.optString("title") + " · 第 " + episode.optInt("index") + " 集");
            renderCastControls(); showControls();
        } else if (before) {
            // A stopped cast returns at the last receiver-confirmed position, not local 00:00.
            prepared = false;
            loadAtInternal(current, null, Math.max(0, resumeAt), false, false, false);
            if (castButton != null) castButton.setText("投屏");
        }
    }
    private void saveProgressBeforeCast() {
        if (prepared && episode != null) {
            try { int position = Math.max(0, video.getCurrentPosition()); resumeAt = position; lastGoodPosition = position; recordProgress(owner(episode), episode, position); }
            catch (RuntimeException ignored) { }
        }
    }
    private boolean renderCastControls() {
        if (!casting()) return false;
        DlnaSession.Snapshot snapshot = castSnapshot;
        prepared = snapshot.durationMs > 0 && !snapshot.preparing
            && (!browserCastSelected || "PLAYING".equals(snapshot.state) || "PAUSED".equals(snapshot.state) || "BUFFERING".equals(snapshot.state) || "ENDED".equals(snapshot.state));
        completed = "ENDED".equals(snapshot.state);
        previous.setEnabled(current > 0); next.setEnabled(current + 1 < queue.size());
        toggle.setEnabled(!snapshot.preparing); toggle.setText(snapshot.playing ? "暂停" : completed ? "重播" : "播放");
        qualityButton.setEnabled(false); qualityButton.setText("投屏 " + qualityLabel(snapshot.actualQuality));
        speedButton.setEnabled(false); speedButton.setText(browserCastSelected ? "倍速 · 接收端控制" : "倍速 · 电视控制");
        autoplayButton.setText(autoplay ? "连播 开" : "连播 关");
        if (castButton != null) { castButton.setText("投屏中"); castButton.setContentDescription("投屏到 " + castDiagnosticValue(snapshot.deviceName) + "，点击管理或断开"); }
        if (!dragging) {
            int position = (int) Math.min(Integer.MAX_VALUE, Math.max(0, snapshot.positionMs));
            int duration = (int) Math.min(Integer.MAX_VALUE, Math.max(0, snapshot.durationMs));
            seek.setMax(Math.max(1, duration)); seek.setProgress(position); seek.setEnabled(duration > 0 && !snapshot.preparing && (!browserCastSelected || prepared));
            time.setText(format(position) + " / " + (duration > 0 ? format(duration) : "--:--"));
        }
        String detail = browserCastSelected ? browserCastStatusDetail(snapshot) : castStatusDetail(snapshot);
        if (browserCastSelected && snapshot.targetCurrent != snapshot.current && snapshot.targetCurrent >= 0 && snapshot.targetCurrent < queue.size())
            detail += " · 正在切到第 " + queue.get(snapshot.targetCurrent).optInt("index") + " 集";
        status.setText((browserCastSelected ? "浏览器 · " : "DLNA · ") + castDiagnosticValue(snapshot.deviceName) + " · " + detail + " · 当前 " + qualityLabel(snapshot.actualQuality)
            + (snapshot.error == null || snapshot.error.isEmpty() ? "" : "\n" + castDiagnosticValue(snapshot.error)));
        updateControlsState(); return true;
    }
    private static String browserCastStatusDetail(DlnaSession.Snapshot snapshot) {
        switch (snapshot.state) {
            case "CONNECTING": return "正在启动接收页";
            case "WAITING_RECEIVER": return "请在接收端打开网页并输入配对码";
            case "PREPARING": return "正在准备片源";
            case "WAITING_GESTURE": return "请在接收页面点按开始播放";
            case "WAITING_RECEIVER_PLAY": return "等待接收端确认播放";
            case "BUFFERING": return "接收端正在缓冲";
            case "DISCONNECTED": return "接收页面连接中断，未自动跳集";
            case "ERROR": return "接收端播放未完成，请查看诊断";
            case "ENDED": return "本集已播完";
            case "PLAYING": return "接收端正在播放";
            case "PAUSED": return "接收端已暂停";
            default: return "等待接收端";
        }
    }
    private static String castStatusDetail(DlnaSession.Snapshot snapshot) {
        // A pending file task must not hide a lost receiver connection or an unconfirmed handoff.
        if ("DISCONNECTED".equals(snapshot.state)) return "电视连接已断开，后台自动重连中；也可重试或切集";
        if ("ERROR".equals(snapshot.state)) return "电视播放尚未确认，请查看投屏诊断";
        if ("CONNECTING".equals(snapshot.state)) return "正在连接电视";
        if ("WAITING_TV".equals(snapshot.state)) return "片源已发送，等待电视确认播放";
        if ("PREPARING".equals(snapshot.state) || snapshot.preparing) return "正在准备电视片源";
        if ("ENDED".equals(snapshot.state)) return "本集已播完";
        if ("VERIFYING_END".equals(snapshot.state)) return "正在确认本集结束";
        return snapshot.playing ? "电视正在播放" : "投屏状态：" + castDiagnosticValue(snapshot.state);
    }
    private void notifyCastError(DlnaSession.Snapshot snapshot, boolean relevant) {
        if (!relevant) return;
        String message = castDiagnosticValue(snapshot.error);
        if (message.isEmpty()) {
            // Only confirmed playback clears error de-duplication, not every preparation poll.
            if (snapshot.active && !snapshot.preparing && "PLAYING".equals(snapshot.state)) lastCastError = "";
        } else if (!message.equals(lastCastError)) {
            lastCastError = message;
            Toast.makeText(this, "投屏：" + message, Toast.LENGTH_LONG).show();
        }
    }
    private static String castDiagnosticValue(String value) {
        if (value == null) return "";
        String clean = value.replaceAll("(?i)\\b(?:(?:https?|rtsp)://|www\\.)\\S+", "[地址已隐藏]")
            .replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").trim();
        return clean.length() <= 240 ? clean : clean.substring(0, 240) + "…";
    }
    private String castDiagnostics() {
        DlnaSession.Snapshot snapshot = castSnapshot;
        if (snapshot == null) return "版本：" + castDiagnosticValue(BuildConfig.VERSION_NAME) + "\n投屏会话：尚未连接";
        String transport = "控制/供流：服务尚未连接";
        if (browserCastSelected && browserCastService != null) transport = browserCastService.diagnostics();
        else if (castService != null) try { transport = castService.diagnostics(); }
        catch (RuntimeException ignored) { transport = "控制/供流诊断暂未就绪"; }
        StringBuilder cleanTransport = new StringBuilder();
        String[] lines = transport == null ? new String[0] : transport.split("\n", -1);
        for (int i = 0; i < Math.min(16, lines.length); i++) cleanTransport.append('\n').append(castDiagnosticValue(lines[i]));
        return "版本：" + castDiagnosticValue(BuildConfig.VERSION_NAME)
            + "\n设备：" + castDiagnosticValue(snapshot.deviceName)
            + "\nstate：" + castDiagnosticValue(snapshot.state)
            + "\ncurrent/target（从 0 开始）：" + snapshot.current + "/" + snapshot.targetCurrent
            + "\npreparing：" + snapshot.preparing
            + "\nposition/duration（毫秒）：" + Math.max(0, snapshot.positionMs) + "/" + Math.max(0, snapshot.durationMs)
            + "\n实际/偏好画质：" + castDiagnosticValue(snapshot.actualQuality) + "/" + castDiagnosticValue(snapshot.preferredQuality)
            + "\n错误：" + castDiagnosticValue(snapshot.error)
            + cleanTransport
            + "\n说明：集数位置与命令受理不代表电视已出画；写出字节不代表解码成功。";
    }
    private void showCastDiagnostics() {
        final String detail = castDiagnostics();
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("投屏诊断").setMessage(detail)
            .setPositiveButton("复制诊断", (dialog, which) -> copyCastDiagnostics(detail))
            .setNeutralButton(castBackgroundButtonLabel(), (dialog, which) -> openCastBackgroundSettings())
            .setNegativeButton("关闭", null).create());
    }
    private void copyCastDiagnostics(String detail) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("红果投屏诊断", detail));
            Toast.makeText(this, "投屏诊断已复制", Toast.LENGTH_LONG).show();
        } else Toast.makeText(this, "剪贴板尚未就绪，请重试", Toast.LENGTH_LONG).show();
    }
    private int castMergeWindow() { return Math.max(1, getSharedPreferences("hongguo.cast", MODE_PRIVATE).getInt("mergeWindow", 1)); }
    private void setCastMergeWindow(int value) {
        getSharedPreferences("hongguo.cast", MODE_PRIVATE).edit().putInt("mergeWindow", Math.max(1, value)).apply();
        Toast.makeText(this, "合并投屏已" + (value > 1 ? "设为每段 " + value + " 集；重新连接投屏后生效" : "关闭；重新连接投屏后生效"), Toast.LENGTH_LONG).show();
    }
    private void showMergeCastDialog() {
        int current = castMergeWindow();
        int[] options = {1, 2, 3, 5};
        String[] labels = {"关闭（每集单独投屏）", "每段 2 集", "每段 3 集", "每段 5 集"};
        int selected = 0;
        for (int i = 0; i < options.length; i++) if (options[i] == current) selected = i;
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("合并投屏")
            .setMessage("投屏时把连续几集合并为一个视频交给电视，减少电视端换集次数。仅合并编码参数一致的分集，不一致时自动回退单集；合并会额外占用临时缓存空间，投屏结束后自动清理。")
            .setSingleChoiceItems(labels, selected, (dialog, which) -> { setCastMergeWindow(options[which]); dialog.dismiss(); })
            .setNegativeButton("取消", null).create());
    }
    private String externalCastModeLabel() {
        return SourceCastSource.MODE_MP4.equals(SourceCastSource.readMode(this)) ? "转 MP4 兼容" : "代理直投";
    }
    private void showExternalCastModeDialog() {
        String current = SourceCastSource.readMode(this);
        String[] values = {SourceCastSource.MODE_PROXY, SourceCastSource.MODE_MP4};
        String[] labels = {
            "代理直投（推荐）\n局域网实时解密转发，秒开、不占缓存",
            "转 MP4 兼容模式\n整集转 MP4，适配老电视／车机（256／96MB）"
        };
        int selected = SourceCastSource.MODE_MP4.equals(current) ? 1 : 0;
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("外部来源投屏模式")
            .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                SourceCastSource.saveMode(this, values[which]);
                Toast.makeText(this, "外源投屏模式已设为：" + externalCastModeLabel() + "；重新连接投屏后生效", Toast.LENGTH_LONG).show();
                dialog.dismiss();
            })
            .setNegativeButton("取消", null).create());
    }
    private void showExternalDlnaMenu() {
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("投屏到 " + castDiagnosticValue(castSnapshot.deviceName))
            .setItems(new String[]{"选择其他电视", "重试当前集", "停止投屏，返回手机", "查看投屏诊断", "外源模式：" + externalCastModeLabel()}, (dialog, which) -> {
                if (which == 0) searchCastDevices();
                else if (which == 1) castService.select(castSnapshot.targetCurrent >= 0 ? castSnapshot.targetCurrent : current);
                else if (which == 2) castService.stopCast();
                else if (which == 3) showCastDiagnostics();
                else if (which == 4) showExternalCastModeDialog();
            }).setNeutralButton(castBackgroundButtonLabel(), (dialog, which) -> openCastBackgroundSettings())
            .setNegativeButton("关闭", null).create());
    }
    private void showCastChoices() {
        if (BuildConfig.IS_TV || destroyed) return;
        if (offline) { Toast.makeText(this, "请从在线剧集进入投屏；手动下载保持本地播放", Toast.LENGTH_LONG).show(); return; }
        boolean hasBrowser = browserCastService != null && browserCastService.snapshot().active;
        boolean hasDlna = castService != null && castService.snapshot().active;
        if ((hasBrowser || hasDlna) && !casting()) {
            showPlayerDialog(new AlertDialog.Builder(this).setTitle("另一部剧正在投屏")
                .setMessage("先停止原投屏，再从本剧选择接收设备。")
                .setPositiveButton("停止原投屏", (dialog, which) -> { if (hasBrowser) browserCastService.stopCast(); if (hasDlna) castService.stopCast(); })
                .setNegativeButton("保留", null).create());
            return;
        }
        if (hasBrowser) { showBrowserCastMenu(); return; }
        if (hasDlna) {
            if (externalSource) showExternalDlnaMenu();
            else showCastDevices();
            return;
        }
        if (externalSource) {
            showPlayerDialog(new AlertDialog.Builder(this).setTitle("选择投屏方式（外部影视来源）")
                .setItems(new String[]{"电视／车机 · DLNA", "Mac／iPhone／iPad／浏览器 · 网页接收"}, (dialog, which) -> {
                    if (which == 0) showCastDevices(); else startBrowserCast();
                }).setNeutralButton("外源模式：" + externalCastModeLabel(), (dialog, which) -> showExternalCastModeDialog())
                .setNegativeButton("取消", null).create());
            return;
        }
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("选择投屏方式")
            .setItems(new String[]{"电视／车机 · DLNA", "Mac／iPhone／iPad · 浏览器接收"}, (dialog, which) -> {
                if (which == 0) showCastDevices(); else startBrowserCast();
            }).setNeutralButton(castMergeWindow() > 1 ? "DLNA 合并投屏：每段 " + castMergeWindow() + " 集" : "DLNA 合并投屏：关闭", (dialog, which) -> showMergeCastDialog())
            .setNegativeButton("取消", null).create());
    }
    private void startBrowserCast() {
        if (destroyed || BuildConfig.IS_TV) return;
        if (browserCastService == null) { Toast.makeText(this, "接收服务正在准备，请稍后再试", Toast.LENGTH_LONG).show(); return; }
        if (castService != null && castService.snapshot().active) { Toast.makeText(this, "请先停止电视投屏再切换", Toast.LENGTH_LONG).show(); return; }
        try {
            String bind = castWifiAddress();
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 914);
            JSONArray episodes = new JSONArray(); for (JSONObject row : queue) episodes.put(row);
            long position = prepared ? Math.max(0, video.getCurrentPosition()) : Math.max(0, resumeAt);
            if (externalSource) SourceCastSource.rememberSelection(series.optString("seriesId", ""), externalModuleVariant, externalPreferredHlsHeight);
            showBrowserPairWhenReady = true;
            browserCastService.connect(bind, series, episodes, current, quality, autoplay, cleanup, position);
            hintCastBackgroundGuard();
        } catch (Exception error) { showBrowserPairWhenReady = false; Toast.makeText(this, "请连接同一 Wi-Fi 后重试浏览器投屏", Toast.LENGTH_LONG).show(); }
    }
    private void showBrowserCastMenu() {
        String[] items = externalSource
            ? new String[]{"查看接收地址／配对码", "重试当前集", "停止投屏，返回手机", "查看投屏诊断", "外源模式：" + externalCastModeLabel()}
            : new String[]{"查看接收地址／配对码", "重试当前集", "停止投屏，返回手机", "查看投屏诊断"};
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("浏览器投屏")
            .setItems(items, (dialog, which) -> {
                if (browserCastService == null) return;
                if (which == 0) showBrowserPairing();
                else if (which == 1) browserCastService.select(castSnapshot.targetCurrent >= 0 ? castSnapshot.targetCurrent : current);
                else if (which == 2) browserCastService.stopCast();
                else if (which == 3) showCastDiagnostics();
                else if (which == 4) showExternalCastModeDialog();
            }).setNeutralButton(castBackgroundButtonLabel(), (dialog, which) -> openCastBackgroundSettings())
            .setNegativeButton("关闭", null).create());
    }
    private void showBrowserPairing() {
        if (destroyed || browserCastService == null) return;
        String url = browserCastService.landingUrl(), code = browserCastService.pairCode();
        if (url.isEmpty()) { Toast.makeText(this, "接收页面正在启动", Toast.LENGTH_SHORT).show(); return; }
        String info = "同一 Wi-Fi 下，在 Mac／iPhone／iPad 的 Safari" + (externalSource ? " 或 Chrome／Edge 浏览器" : "") + "打开：\n\n" + url
            + "\n\n配对码：" + code + "\n\n首次连接后，请在接收页点按开始播放。" + (externalSource ? "外源投屏由手机实时解密转发（当前模式：" + externalCastModeLabel() + "）。" : "手机可切集、控制连播，连播开启时预缓存后 5 集。")
            + "\n\nApple TV：通过 Safari 的 AirPlay 按钮转投；不是安卓直接连接 AirPlay。配对码 10 分钟有效，过期后停止并重新开启。";
        showPlayerDialog(new AlertDialog.Builder(this).setTitle("苹果／浏览器接收")
            .setMessage(info).setPositiveButton("复制连接信息", (dialog, which) -> {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (clipboard != null) { clipboard.setPrimaryClip(ClipData.newPlainText("红果接收连接", url + "\n配对码：" + code)); Toast.makeText(this, "连接信息已复制", Toast.LENGTH_SHORT).show(); }
            }).setNegativeButton("关闭", null).create());
    }
    private void showCastDevices() {
        if (BuildConfig.IS_TV || destroyed) return;
        if (offline) { Toast.makeText(this, "请从在线剧集进入投屏；手动下载保持本地播放", Toast.LENGTH_LONG).show(); return; }
        if (castService == null) { Toast.makeText(this, "投屏服务正在准备，请稍后再试", Toast.LENGTH_LONG).show(); return; }
        if (casting()) {
            showPlayerDialog(new AlertDialog.Builder(this).setTitle("投屏到 " + castDiagnosticValue(castSnapshot.deviceName))
                .setItems(new String[]{"选择其他电视", "重试当前集", "停止投屏，返回手机", "查看投屏诊断", "合并投屏：" + (castMergeWindow() > 1 ? "每段 " + castMergeWindow() + " 集" : "关闭")}, (dialog, which) -> {
                    if (which == 0) searchCastDevices();
                    else if (which == 1) castService.select(castSnapshot.targetCurrent >= 0 ? castSnapshot.targetCurrent : current);
                    else if (which == 2) castService.stopCast();
                    else if (which == 3) showCastDiagnostics();
                    else if (which == 4) showMergeCastDialog();
                }).setNeutralButton(castBackgroundButtonLabel(), (dialog, which) -> openCastBackgroundSettings())
                .setNegativeButton("关闭", null).create());
        } else searchCastDevices();
    }
    private String castBackgroundButtonLabel() { return CastBackgroundGuard.buttonLabel(this); }
    private void openCastBackgroundSettings() {
        if (!CastBackgroundGuard.openBatterySettings(this)) Toast.makeText(this, "请在系统设置中将红果电池策略设为「无限制」", Toast.LENGTH_LONG).show();
    }
    private void hintCastBackgroundGuard() {
        if (!CastBackgroundGuard.isIgnoringBatteryOptimizations(this))
            Toast.makeText(this, "切其他应用连播建议点「投屏中 → 后台保活」关闭省电限制", Toast.LENGTH_LONG).show();
    }
    private void searchCastDevices() {
        cancelCastDiscovery();
        final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        castDiscoveryCancelled = cancelled;
        final ArrayList<DlnaDevice> devices = new ArrayList<>();
        final ArrayList<PeerDirectCast.PeerTarget> peerTargets = new ArrayList<>();
        final Set<String> seenPeerKeys = Collections.synchronizedSet(new HashSet<>());
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        final TextView hint = label(14); hint.setPadding(dp(20), dp(12), dp(20), dp(12));
        hint.setText("正在搜索同一 Wi-Fi 下的红果 TV 与 DLNA 电视…\n红果 TV 支持免手机中转原生直投，其他电视走标准 DLNA。");
        final AlertDialog picker = new AlertDialog.Builder(this).setTitle("选择电视 · 红果直投 / DLNA").setView(hint)
            .setAdapter(adapter, (dialog, which) -> {
                if (which >= 0 && which < peerTargets.size()) {
                    PeerDirectCast.PeerTarget peer = peerTargets.get(which);
                    if (peer != null) connectPeerDirectCast(peer);
                    else if (which < devices.size() && devices.get(which) != null) connectCast(devices.get(which));
                }
            })
            .setNegativeButton("取消", null).create();
        ++hudDialogs; showControls();
        picker.setOnDismissListener(dialog -> { cancelled.set(true); if (castDiscovery != null) castDiscovery.cancel(true); hudDialogs = Math.max(0, hudDialogs - 1); showControls(); });
        picker.show();
        final String requiredCap = externalSource ? "source" : "hongguo";
        final java.util.function.Consumer<PeerDirectCast.PeerTarget> insertPeer = peer -> {
            if (peer == null || !peer.supports(requiredCap) || cancelled.get() || !seenPeerKeys.add(peer.dedupKey())) return;
            main.post(() -> {
                if (destroyed || cancelled.get() || !picker.isShowing()) return;
                devices.add(0, null);
                peerTargets.add(0, peer);
                adapter.insert("⚡ " + peer.name + " · 红果原生直投（免手机中转 · 电视独立连播）", 0);
                adapter.notifyDataSetChanged();
                hint.setText("已发现红果 TV！点击带 ⚡ 项即可免手机中转直投（手机可息屏）。");
            });
        };
        castDiscovery = castDiscoveryWorker.submit(() -> {
            android.net.wifi.WifiManager.MulticastLock multicast = null;
            try {
                android.net.wifi.WifiManager wifi = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wifi == null) throw new IllegalStateException("请连接 Wi-Fi 后重试");
                multicast = wifi.createMulticastLock("hongguo-dlna-discovery"); multicast.setReferenceCounted(false); multicast.acquire();
                String wifiIp = castWifiAddress();
                PeerDirectCast.discoverPeers(getApplicationContext(), wifiIp, 5500, requiredCap, insertPeer, cancelled::get);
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
                    }, "hongguo-peer-probe");
                    probe.setDaemon(true);
                    probe.start();
                }, cancelled::get);
                main.post(() -> { if (!destroyed && !cancelled.get() && picker.isShowing()) hint.setText(adapter.isEmpty()
                    ? "没有找到 DLNA 或红果 TV 电视。请检查同一 Wi-Fi、电视端「局域网投屏接收」开关，以及路由器是否开启了 AP 隔离。"
                    : "请选择电视；带 ⚡ 为红果 TV 原生直投（投送后手机可息屏或切其他应用）。"); });
            } catch (Exception error) {
                main.post(() -> { if (!destroyed && !cancelled.get() && picker.isShowing()) hint.setText("搜索未完成，请检查 Wi-Fi 与电视投屏入口后重试。"); });
            } finally { if (multicast != null && multicast.isHeld()) multicast.release(); }
        });
    }
    private void connectPeerDirectCast(PeerDirectCast.PeerTarget peer) {
        if (destroyed || peer == null || current < 0 || current >= queue.size()) return;
        final long position = casting() ? castSnapshot.positionMs : prepared ? Math.max(0, video.getCurrentPosition()) : Math.max(0, resumeAt);
        flushProgress();
        if (casting() && castService != null) castService.stopCast();
        if (video != null && prepared && video.isPlaying()) { userPaused = true; video.pause(); updateButtons(); }
        if (softActive && softLayer != null && SoftDecoder.isPlaying(softLayer)) { SoftDecoder.setPlaying(softLayer, false); updateButtons(); }
        final JSONObject curSeries = series;
        final JSONObject curEp = queue.get(current);
        final List<JSONObject> curQueue = new ArrayList<>(queue);
        final boolean isExt = externalSource;
        final String curQuality = quality;
        final double curSpeed = requestedSpeed;
        final boolean curAuto = autoplay;
        final boolean curDanmaku = danmakuEnabled;
        Toast.makeText(this, "正在直投到 " + peer.name + "…", Toast.LENGTH_SHORT).show();
        Thread t = new Thread(() -> {
            try {
                if (isExt) {
                    PeerDirectCast.sendExternalSource(
                        peer,
                        curSeries.optString("seriesId", ""),
                        curSeries.optString("title", ""),
                        curSeries.optString("coverUrl", ""),
                        curEp.optInt("index", current + 1),
                        curEp.optString("vid", ""),
                        position,
                        false
                    );
                } else {
                    PeerDirectCast.sendHongguoDrama(peer, curSeries, curEp, curQueue, position, curQuality, curSpeed, curAuto, curDanmaku, false);
                }
                main.post(() -> {
                    if (!destroyed) {
                        Toast.makeText(this, "已直投到 " + peer.name + "，电视正在独立连播（手机可息屏或自由切应用）", Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception err) {
                main.post(() -> {
                    if (!destroyed) {
                        Toast.makeText(this, "直投未成功：" + (err.getMessage() == null ? "请改选下方 DLNA 投屏" : err.getMessage()), Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "hongguo-peer-send");
        t.setDaemon(true);
        t.start();
    }
    private String castWifiAddress() throws java.io.IOException {
        if (Build.VERSION.SDK_INT >= 21) {
            android.net.ConnectivityManager manager = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (manager != null) for (android.net.Network network : manager.getAllNetworks()) {
                android.net.NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                if (capabilities == null || !capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    || capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue;
                android.net.LinkProperties properties = manager.getLinkProperties(network);
                if (properties == null) continue;
                for (android.net.LinkAddress row : properties.getLinkAddresses()) {
                    java.net.InetAddress address = row.getAddress();
                    if (address instanceof java.net.Inet4Address && DlnaNetwork.isPrivateIpv4(address.getHostAddress())) return address.getHostAddress();
                }
            }
        }
        throw new java.io.IOException("请连接有局域网 IPv4 地址的 Wi-Fi 后重试投屏");
    }
    private void connectCast(DlnaDevice device) {
        if (destroyed || castService == null) return;
        if (browserCastService != null && browserCastService.snapshot().active) { Toast.makeText(this, "请先停止浏览器投屏再切换", Toast.LENGTH_LONG).show(); return; }
        try {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 913);
            JSONArray episodes = new JSONArray(); for (JSONObject row : queue) episodes.put(row);
            long position = casting() ? castSnapshot.positionMs : prepared ? Math.max(0, video.getCurrentPosition()) : Math.max(0, resumeAt);
            if (externalSource) SourceCastSource.rememberSelection(series.optString("seriesId", ""), externalModuleVariant, externalPreferredHlsHeight);
            castService.connect(device, series, episodes, current, quality, autoplay, cleanup, position, externalSource ? 1 : castMergeWindow());
            hintCastBackgroundGuard();
        } catch (Exception error) { Toast.makeText(this, "投屏连接未完成，请重新选择电视", Toast.LENGTH_LONG).show(); }
    }
    private void cancelCastDiscovery() {
        if (castDiscoveryCancelled != null) castDiscoveryCancelled.set(true);
        if (castDiscovery != null) castDiscovery.cancel(true);
        castDiscovery = null;
    }
    private void detachCast() {
        cancelCastDiscovery(); castDiscoveryWorker.shutdownNow();
        if (castService != null) castService.removeListener(castListener);
        if (castBound) { unbindService(castConnection); castBound = false; }
        castService = null; // Started foreground service and its file leases deliberately survive this Activity.
        if (browserCastService != null) browserCastService.removeListener(browserCastListener);
        if (browserCastBound) { unbindService(browserCastConnection); browserCastBound = false; }
        browserCastService = null;
    }
    private void selectSleepTimer() {
        String[] labels = sleepTimer.menuLabels(true);
        showPlayerDialog(new AlertDialog.Builder(this)
            .setTitle("定时暂停播放")
            .setItems(labels, (dialog, which) -> {
                String msg = sleepTimer.applyMenuSelection(which, true, SystemClock.elapsedRealtime());
                if (sleepTimer.isEndOfEpisode()) {
                    cancelPrewarm();
                    clearQueuedSoftNext();
                } else {
                    maybePrepareNextTransition();
                }
                updateSleepButton();
                showGestureBadge(msg, false, 1400L);
            })
            .setNegativeButton("取消", null).create());
    }
    private void updateSleepButton() {
        if (sleepButton != null) sleepButton.setText(sleepTimer.buttonLabel(SystemClock.elapsedRealtime()));
    }
    private void checkSleepTimerTick() {
        if (!sleepTimer.isActive()) return;
        long now = SystemClock.elapsedRealtime();
        if (sleepTimer.consumeIfExpired(now)) {
            updateSleepButton();
            flushProgress();
            if (casting()) {
                castCommand("pause", 0);
            } else if (softActive && softLayer != null) {
                userPaused = true;
                SoftDecoder.setPlaying(softLayer, false);
            } else if (audioOnlyActive && audioOnlyPlayer != null) {
                userPaused = true;
                try { if (audioOnlyPlayer.isPlaying()) audioOnlyPlayer.pause(); } catch (RuntimeException ignored) { }
            } else if (prepared && video != null) {
                userPaused = true;
                try { if (video.isPlaying()) video.pause(); } catch (RuntimeException ignored) {}
            }
            if (listenMode) syncListenNotification(false);
            currentKind = "定时时间到 · 已自动暂停";
            renderStatus(); updateButtons(); showControls();
            Toast.makeText(this, "定时时间到，已自动暂停", Toast.LENGTH_LONG).show();
        } else {
            updateSleepButton();
        }
    }
    private void toggleListenMode() {
        if (BuildConfig.IS_TV) return;
        if (casting()) {
            Toast.makeText(this, "投屏中无需开启息屏听剧", Toast.LENGTH_SHORT).show();
            return;
        }
        if (listenMode) {
            stopListenMode(true);
            showGestureBadge("已关闭息屏听剧", false, 1200L);
        } else {
            listenMode = true;
            autoListenActivated = false;
            updateListenButton();
            if (!syncListenNotification(true)) {
                listenMode = false;
                updateListenButton();
                Toast.makeText(this, "无法启动后台听剧通知，请检查通知权限", Toast.LENGTH_SHORT).show();
                return;
            }
            String tip = autoBackgroundAudioEnabled
                ? "已开启息屏听剧 · 已启用切后台自动听剧"
                : "已开启息屏听剧 · 锁屏/切后台自动纯音频播放（长按可设自动）";
            showGestureBadge(tip, false, 2000L);
        }
    }
    private void showListenModeDialog() {
        if (BuildConfig.IS_TV) return;
        String[] items = new String[]{
            listenMode ? "关闭本次息屏听剧" : "开启本次息屏听剧",
            "切后台/熄屏自动听剧：" + (autoBackgroundAudioEnabled ? "已开启（点此关闭）" : "已关闭（点此开启）")
        };
        showPlayerDialog(new AlertDialog.Builder(this)
            .setTitle("息屏听剧设置")
            .setItems(items, (dialog, which) -> {
                if (which == 0) {
                    toggleListenMode();
                } else if (which == 1) {
                    boolean next = !autoBackgroundAudioEnabled;
                    try {
                        autoBackgroundAudioEnabled = PlayerOptions.update(this, new JSONObject().put("autoBackgroundAudio", next)).optBoolean("autoBackgroundAudio", next);
                        showGestureBadge(autoBackgroundAudioEnabled
                            ? "已开启切后台/熄屏自动听剧（小窗/暂停/投屏时不触发）"
                            : "已关闭切后台/熄屏自动听剧", false, 2000L);
                    } catch (Exception error) {
                        Toast.makeText(this, "保存自动听剧设置失败", Toast.LENGTH_SHORT).show();
                    }
                }
            })
            .setNegativeButton("关闭", null).create());
    }
    private void stopListenMode(boolean updateUi) {
        listenMode = false;
        autoListenActivated = false;
        audioDuckScale = BackgroundAudioPolicy.VOLUME_FULL;
        BackgroundAudioService.stopListening(this);
        if (audioOnlyActive && active) restoreVideoFromAudioOnly();
        else if (audioOnlyActive) stopAudioOnlyPlayer();
        if (softActive && softLayer != null) {
            SoftDecoder.setVideoDisabled(softLayer, false);
            SoftDecoder.setVolume(softLayer, BackgroundAudioPolicy.VOLUME_FULL);
        }
        if (mediaPlayer != null) {
            try { mediaPlayer.setVolume(BackgroundAudioPolicy.VOLUME_FULL, BackgroundAudioPolicy.VOLUME_FULL); } catch (RuntimeException ignored) { }
        }
        if (updateUi) updateListenButton();
    }
    private void updateListenButton() {
        if (listenButton == null) return;
        listenButton.setText(listenMode ? "听剧中" : "听剧");
        if (!BuildConfig.IS_TV) {
            if (listenMode) stylePhonePill(listenButton, 0xccD97706, 0xffB45309, 0x44D97706, 0x55ffffff, 0x12ffffff, 14, 0xffffffff, 0x80ffffff, true);
            else stylePhonePill(listenButton, 0x18ffffff, 0x38ffffff, 0x0cffffff, 0x1affffff, 0x0dffffff, 14, 0xdce8ecf2, 0x50ffffff, false);
        }
    }
    private boolean syncListenNotification(boolean startIfNeeded) {
        if (BuildConfig.IS_TV || !listenMode || destroyed || casting()) return false;
        String sTitle = series == null ? "红果短剧" : series.optString("title", "红果短剧");
        String sid = series == null ? "" : series.optString("seriesId", "");
        String vid = episode == null ? "" : episode.optString("vid", "");
        String trackKey = sid + ":" + vid;
        int epNum = episode == null ? current + 1 : Math.max(1, episode.optInt("index", current + 1));
        int total = Math.max(queue.size(), epNum);
        boolean isPlaying;
        long pos;
        long dur;
        float speed;
        if (audioOnlyActive) {
            isPlaying = audioOnlyPrepared && audioOnlyPlayer != null && !userPaused && isMediaPlayerPlaying(audioOnlyPlayer);
            pos = audioOnlyPosition();
            dur = audioOnlyDuration();
            speed = currentPlaybackSpeed();
        } else if (softActive && softLayer != null) {
            isPlaying = SoftDecoder.isPlaying(softLayer);
            pos = SoftDecoder.currentPositionMs(softLayer);
            dur = SoftDecoder.durationMs(softLayer);
            speed = SoftDecoder.playbackSpeed(softLayer);
        } else {
            isPlaying = prepared && video != null && video.isPlaying() && !userPaused;
            pos = Math.max(0L, lastGoodPosition);
            dur = Math.max(0L, lastKnownDuration);
            speed = currentPlaybackSpeed();
        }
        String modeTag = audioOnlyActive ? "纯音频听剧" : "息屏听剧";
        String stateTag = completed ? " · 已播完" : (isPlaying ? " · 播放中" : (audioOnlyActive && !audioOnlyPrepared && !userPaused ? " · 加载中" : " · 已暂停"));
        String sub = modeTag + " · 第 " + epNum + "/" + total + " 集" + stateTag;
        boolean canPrev = current > 0;
        boolean canNext = current + 1 < queue.size();
        if (startIfNeeded || !BackgroundAudioService.isListening()) {
            return BackgroundAudioService.startListening(this, sTitle, sub, trackKey, isPlaying, pos, dur, speed, canPrev, canNext, listenController);
        } else {
            BackgroundAudioService.updateState(sTitle, sub, trackKey, isPlaying, pos, dur, speed, canPrev, canNext);
            return true;
        }
    }
    private float currentPlaybackSpeed() {
        if (Float.isFinite(actualSpeed) && actualSpeed > 0f) return actualSpeed;
        return Float.isFinite(requestedSpeed) && requestedSpeed > 0f ? requestedSpeed : 1f;
    }
    private static boolean isMediaPlayerPlaying(MediaPlayer mp) {
        if (mp == null) return false;
        try { return mp.isPlaying(); } catch (RuntimeException ignored) { return false; }
    }
    private int audioOnlyPosition() {
        if (audioOnlyPlayer != null && audioOnlyPrepared) {
            try {
                int raw = audioOnlyPlayer.getCurrentPosition();
                if (raw > 0) {
                    if (audioOnlyPendingSeek > 0 && raw >= audioOnlyPendingSeek - 1500) audioOnlyPendingSeek = -1;
                    lastGoodPosition = raw;
                    return raw;
                }
                if (audioOnlyPendingSeek > 0) return audioOnlyPendingSeek;
                return Math.max(0, lastGoodPosition);
            } catch (RuntimeException ignored) { }
        }
        return Math.max(0, audioOnlyPendingSeek > 0 ? audioOnlyPendingSeek : lastGoodPosition);
    }
    private long audioOnlyDuration() {
        if (audioOnlyPlayer != null && audioOnlyPrepared) {
            try {
                int dur = audioOnlyPlayer.getDuration();
                if (dur > 0) { lastKnownDuration = dur; return dur; }
            } catch (RuntimeException ignored) { }
        }
        return Math.max(0L, lastKnownDuration);
    }
    private void tickAudioOnlyProgress() {
        if (!audioOnlyActive || !audioOnlyPrepared || audioOnlyPlayer == null || destroyed || casting()) return;
        int pos = audioOnlyPosition();
        long dur = audioOnlyDuration();
        if (pos > 0) lastGoodPosition = pos;
        if (dur > 0) lastKnownDuration = dur;
        if (isMediaPlayerPlaying(audioOnlyPlayer)) {
            long now = SystemClock.elapsedRealtime();
            if (now < lastProgressSavedAt || now - lastProgressSavedAt >= 15000L) saveProgress();
        }
    }
    private void registerScreenOffReceiver() {
        if (screenOffReceiverRegistered || BuildConfig.IS_TV) return;
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screenOffReceiver, filter);
            screenOffReceiverRegistered = true;
        } catch (RuntimeException ignored) { }
    }
    private void unregisterScreenOffReceiver() {
        if (!screenOffReceiverRegistered) return;
        screenOffReceiverRegistered = false;
        try { unregisterReceiver(screenOffReceiver); } catch (RuntimeException ignored) { }
    }
    @SuppressWarnings("deprecation")
    private boolean isDeviceInteractive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null) return true;
            return Build.VERSION.SDK_INT >= 20 ? pm.isInteractive() : pm.isScreenOn();
        } catch (RuntimeException ignored) { return true; }
    }
    private void onSystemBackgroundTrigger(BackgroundAudioPolicy.Trigger trigger) {
        if (BuildConfig.IS_TV || destroyed || isFinishing() || casting()) return;
        if (enteringPip || isInPipMode() || isChangingConfigurations()) return;
        boolean mediaReady = (softActive && softLayer != null) || (prepared && video != null) || audioOnlyActive;
        boolean hasUri = adoptedMedia != null && adoptedMedia.uri != null;
        if (!listenMode && BackgroundAudioPolicy.shouldAutoEnterListen(
                BuildConfig.IS_TV, autoBackgroundAudioEnabled, listenMode, destroyed, isFinishing(),
                isChangingConfigurations(), casting(), isInPipMode(), enteringPip, userPaused, completed, mediaReady, hasUri)) {
            listenMode = true;
            autoListenActivated = true;
            updateListenButton();
            if (!syncListenNotification(true)) {
                listenMode = false;
                autoListenActivated = false;
                updateListenButton();
                return;
            }
        }
        if (!listenMode) return;
        if (softActive && softLayer != null) {
            SoftDecoder.setVideoDisabled(softLayer, true);
            syncListenNotification(true);
            return;
        }
        if (BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
                BuildConfig.IS_TV, listenMode, destroyed, isFinishing(), casting(), isInPipMode(),
                enteringPip, softActive, audioOnlyActive, prepared, completed, userPaused, hasUri)) {
            handoffVideoToAudioOnly();
        }
    }
    private boolean launchBackgroundAudioIfNeeded(int token, JSONObject targetSeries, JSONObject target, PreparedMedia media, String playedQuality) {
        if (!BackgroundAudioPolicy.shouldLaunchResolvedEpisodeAudioOnly(
                BuildConfig.IS_TV, isVideoForeground(), listenMode, casting(), isInPipMode(), softActive)) {
            return false;
        }
        if (media == null || media.uri == null) return false;
        return startAudioOnlyPlayer(token, targetSeries, target, media, playedQuality, resumeAt, userPaused);
    }
    private void handoffVideoToAudioOnly() {
        PreparedMedia media = adoptedMedia;
        if (media == null || media.uri == null || episode == null) return;
        int pos = completed ? 0 : safeCurrentPosition();
        long dur = safeDuration();
        lastGoodPosition = pos;
        resumeAt = pos;
        if (dur > 0) lastKnownDuration = dur;
        flushProgress();
        cancelPlaybackWatchdogs();
        decoderPreparing = false;
        try { if (video != null) video.stopPlayback(); } catch (RuntimeException ignored) { }
        mediaPlayer = null;
        prepared = false;
        buffering = false;
        startAudioOnlyPlayer(generation, series, episode, media, actualQuality, pos, userPaused);
    }
    @SuppressWarnings("deprecation")
    private boolean startAudioOnlyPlayer(int token, JSONObject targetSeries, JSONObject target, PreparedMedia media,
                                         String playedQuality, int startPosMs, boolean remainPaused) {
        if (destroyed || token != generation || media == null || media.uri == null) return false;
        stopAudioOnlyPlayer();
        final int localAudioToken = ++audioOnlyToken;
        final MediaPlayer mp = new MediaPlayer();
        audioOnlyPlayer = mp;
        audioOnlyActive = true;
        audioOnlyPrepared = false;
        audioOnlyPendingSeek = Math.max(0, startPosMs);
        lastGoodPosition = Math.max(0, startPosMs);
        resumeAt = lastGoodPosition;
        userPaused = remainPaused;
        completed = false;
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            } else {
                mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            }
            Uri uri = media.uri;
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ("file".equals(scheme) && uri.getPath() != null) {
                mp.setDataSource(uri.getPath());
            } else if ("http".equals(scheme) || "https".equals(scheme)) {
                Map<String, String> headers = new HashMap<>();
                headers.put("User-Agent", media.plan == null ? NetworkGuard.UA : media.plan.userAgent);
                headers.put("Referer", media.plan == null ? NetworkGuard.REFERER : media.plan.referer);
                mp.setDataSource(this, uri, headers);
            } else {
                mp.setDataSource(this, uri);
            }
            mp.setOnPreparedListener(ready -> {
                if (destroyed || token != generation || localAudioToken != audioOnlyToken || audioOnlyPlayer != ready || !audioOnlyActive) return;
                deselectVideoTracks(ready);
                try { actualSpeed = PlayerOptions.setVerifiedSpeed(ready, requestedSpeed, false); }
                catch (Exception ignored) { actualSpeed = PlayerOptions.observedSpeed(ready); }
                float vol = BackgroundAudioService.currentVolumeScale();
                audioDuckScale = vol;
                try { ready.setVolume(vol, vol); } catch (RuntimeException ignored) { }
                int dur = 0;
                try { dur = ready.getDuration(); } catch (RuntimeException ignored) { }
                if (dur > 0) lastKnownDuration = dur;
                int seekTarget = BackgroundAudioPolicy.clampedResumePositionMs(audioOnlyPendingSeek, dur);
                if (seekTarget > 0) {
                    try { ready.seekTo(seekTarget); } catch (RuntimeException ignored) { }
                } else {
                    audioOnlyPendingSeek = -1;
                }
                audioOnlyPrepared = true;
                if (!userPaused) {
                    try { ready.start(); } catch (RuntimeException ignored) { }
                }
                recordProgress(targetSeries, target, seekTarget);
                syncListenNotification(true);
                if (!offline && autoplay) schedulePrefetch(token);
            });
            mp.setOnSeekCompleteListener(ready -> {
                if (destroyed || token != generation || localAudioToken != audioOnlyToken || audioOnlyPlayer != ready || !audioOnlyActive) return;
                audioOnlyPendingSeek = -1;
                saveProgress();
                syncListenNotification(false);
            });
            mp.setOnCompletionListener(finished -> {
                if (destroyed || token != generation || localAudioToken != audioOnlyToken || audioOnlyPlayer != finished || !audioOnlyActive) return;
                completed = true;
                long dur = audioOnlyDuration();
                if (sleepTimer.consumeEndOfEpisode()) {
                    updateSleepButton();
                    resumeAt = 0;
                    persistProgress(targetSeries, target, dur > 0 ? dur : 0, dur, true);
                    currentKind = "本集已播完 · 已按定时暂停";
                    syncListenNotification(false);
                } else if (autoplay && current + 1 < queue.size()) {
                    JSONObject nextEp = queue.get(current + 1);
                    resumeAt = 0;
                    persistProgress(owner(nextEp), nextEp, 0, 0, false);
                    quietEpisodeSwitch = true;
                    loadAt(current + 1, null, 0);
                } else {
                    boolean seriesEnd = current + 1 == queue.size() && dur > 0;
                    resumeAt = 0;
                    persistProgress(targetSeries, target, seriesEnd ? dur : 0, dur, true);
                    currentKind = current + 1 == queue.size() ? "本剧已播完" : "本集已播完 · 可点击下一集";
                    syncListenNotification(false);
                }
            });
            mp.setOnErrorListener((failed, what, extra) -> {
                if (destroyed || token != generation || localAudioToken != audioOnlyToken || audioOnlyPlayer != failed || !audioOnlyActive) return true;
                stopAudioOnlyPlayer();
                if (!"hw".equals(decoderMode()) && launchSoftDecoder(token, media)) {
                    syncListenNotification(false);
                    return true;
                }
                syncListenNotification(false);
                return true;
            });
            mp.prepareAsync();
            syncListenNotification(true);
            return true;
        } catch (Exception error) {
            stopAudioOnlyPlayer();
            if (!"hw".equals(decoderMode()) && launchSoftDecoder(token, media)) {
                syncListenNotification(false);
                return true;
            }
            return false;
        }
    }
    private static void deselectVideoTracks(MediaPlayer mp) {
        if (mp == null) return;
        try {
            MediaPlayer.TrackInfo[] tracks = mp.getTrackInfo();
            if (tracks == null) return;
            for (int i = 0; i < tracks.length; i++) {
                if (tracks[i] != null && tracks[i].getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) {
                    mp.deselectTrack(i);
                }
            }
        } catch (RuntimeException ignored) { /* No Surface is attached; video frames are never rendered. */ }
    }
    private void stopAudioOnlyPlayer() {
        audioOnlyToken++;
        audioOnlyActive = false;
        audioOnlyPrepared = false;
        audioOnlyPendingSeek = -1;
        MediaPlayer mp = audioOnlyPlayer;
        audioOnlyPlayer = null;
        if (mp != null) {
            try { mp.setOnPreparedListener(null); mp.setOnSeekCompleteListener(null); mp.setOnCompletionListener(null); mp.setOnErrorListener(null); } catch (RuntimeException ignored) { }
            try { if (mp.isPlaying()) mp.stop(); } catch (RuntimeException ignored) { }
            try { mp.release(); } catch (RuntimeException ignored) { }
        }
    }
    private void restoreVideoFromAudioOnly() {
        if (!audioOnlyActive) return;
        int pos = completed ? 0 : audioOnlyPosition();
        long dur = audioOnlyDuration();
        boolean wasPaused = userPaused;
        boolean wasCompleted = completed;
        PreparedMedia reuseMedia = adoptedMedia;
        JSONObject currentEpisode = episode;
        JSONObject currentSeries = series;
        String playedQuality = actualQuality;
        flushProgress();
        stopAudioOnlyPlayer();
        if (BackgroundAudioPolicy.shouldStopListenOnResume(listenMode, autoListenActivated)) {
            listenMode = false;
            autoListenActivated = false;
            audioDuckScale = BackgroundAudioPolicy.VOLUME_FULL;
            BackgroundAudioService.stopListening(this);
            updateListenButton();
        } else {
            autoListenActivated = false;
        }
        if (wasCompleted) {
            completed = true;
            userPaused = true;
            renderStatus(); updateButtons(); showControls();
            return;
        }
        resumeAt = BackgroundAudioPolicy.clampedResumePositionMs(pos, dur);
        lastGoodPosition = resumeAt;
        userPaused = wasPaused;
        completed = false;
        if (reuseMedia != null && reuseMedia.uri != null && currentEpisode != null && reuseMedia.episode == currentEpisode && video != null) {
            final int token = ++generation;
            prepared = false;
            buffering = false;
            VideoView targetView = video;
            bindPlayback(targetView, token, currentEpisode);
            attachPreparedListener(targetView, token, currentSeries == null ? owner(currentEpisode) : currentSeries, currentEpisode, reuseMedia, playedQuality);
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", reuseMedia.plan == null ? NetworkGuard.UA : reuseMedia.plan.userAgent);
            headers.put("Referer", reuseMedia.plan == null ? NetworkGuard.REFERER : reuseMedia.plan.referer);
            try {
                armPreparationTimeout(token, targetView);
                setVideoUri(targetView, reuseMedia.uri, headers);
                renderStatus(); updateButtons();
                return;
            } catch (RuntimeException ignored) { }
        }
        loadAt(current, null, resumeAt, wasPaused);
    }
    private final BackgroundAudioService.Controller listenController = new BackgroundAudioService.Controller() {
        @Override public void onAudioPlay() {
            main.post(() -> {
                if (destroyed) return;
                userPaused = false;
                if (audioOnlyActive && audioOnlyPlayer != null && audioOnlyPrepared) {
                    try {
                        if (completed) { audioOnlyPlayer.seekTo(0); completed = false; }
                        audioOnlyPlayer.start();
                    } catch (RuntimeException ignored) { }
                } else if (audioOnlyActive && !audioOnlyPrepared && adoptedMedia != null) {
                    // Still preparing; onPrepared will start automatically because userPaused is now false.
                } else if (softActive && softLayer != null) {
                    SoftDecoder.setPlaying(softLayer, true);
                } else if (prepared && video != null) {
                    video.start();
                } else if (!isVideoForeground() && adoptedMedia != null && adoptedMedia.uri != null) {
                    startAudioOnlyPlayer(generation, series, episode, adoptedMedia, actualQuality, lastGoodPosition, false);
                }
                updateButtons();
                syncListenNotification(false);
            });
        }
        @Override public void onAudioPause() {
            main.post(() -> {
                if (destroyed) return;
                userPaused = true;
                if (audioOnlyActive && audioOnlyPlayer != null && audioOnlyPrepared) {
                    try { if (audioOnlyPlayer.isPlaying()) audioOnlyPlayer.pause(); } catch (RuntimeException ignored) { }
                } else if (softActive && softLayer != null) {
                    SoftDecoder.setPlaying(softLayer, false);
                } else if (prepared && video != null && video.isPlaying()) {
                    video.pause();
                }
                flushProgress();
                updateButtons();
                syncListenNotification(false);
            });
        }
        @Override public void onAudioPrev() { main.post(() -> { if (!destroyed) move(-1); }); }
        @Override public void onAudioNext() { main.post(() -> { if (!destroyed) move(1); }); }
        @Override public void onAudioSeek(long posMs) {
            main.post(() -> {
                if (destroyed) return;
                int target = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, posMs));
                lastGoodPosition = target;
                if (audioOnlyActive && audioOnlyPlayer != null && audioOnlyPrepared) {
                    try { audioOnlyPlayer.seekTo(target); } catch (RuntimeException ignored) { }
                } else if (softActive && softLayer != null) {
                    SoftDecoder.seekTo(softLayer, posMs);
                } else if (prepared && video != null) {
                    video.seekTo(target);
                }
                syncListenNotification(false);
            });
        }
        @Override public void onAudioStop() {
            main.post(() -> {
                if (destroyed) return;
                listenMode = false;
                autoListenActivated = false;
                audioDuckScale = BackgroundAudioPolicy.VOLUME_FULL;
                updateListenButton();
                userPaused = true;
                if (audioOnlyActive && audioOnlyPlayer != null && audioOnlyPrepared) {
                    try { if (audioOnlyPlayer.isPlaying()) audioOnlyPlayer.pause(); } catch (RuntimeException ignored) { }
                } else if (softActive && softLayer != null) {
                    SoftDecoder.setPlaying(softLayer, false);
                    SoftDecoder.setVideoDisabled(softLayer, false);
                } else if (prepared && video != null && video.isPlaying()) {
                    video.pause();
                }
                flushProgress();
                stopAudioOnlyPlayer();
                updateButtons();
            });
        }
        @Override public void onAudioVolumeScale(float scale) {
            main.post(() -> {
                if (destroyed) return;
                audioDuckScale = scale;
                if (audioOnlyActive && audioOnlyPlayer != null && audioOnlyPrepared) {
                    try { audioOnlyPlayer.setVolume(scale, scale); } catch (RuntimeException ignored) { }
                }
                if (softActive && softLayer != null) {
                    SoftDecoder.setVolume(softLayer, scale);
                }
                if (prepared && mediaPlayer != null) {
                    try { mediaPlayer.setVolume(scale, scale); } catch (RuntimeException ignored) { }
                }
            });
        }
    };
    private void showReviewsDialog() {
        if (externalSource || series == null || destroyed) return;
        final String sid = series.optString("seriesId", "");
        final String epWebId = episode == null ? "" : episode.optString("webId", "");
        if (!sid.matches("[0-9]{6,30}")) {
            Toast.makeText(this, "当前剧集暂不支持读取公开热评", Toast.LENGTH_SHORT).show();
            return;
        }
        showGestureBadge("正在读取公开热门短评…", false, 1400L);
        cacheWorker.execute(() -> {
            try {
                JSONObject data = SeriesReviewsClient.load(sid, epWebId);
                main.post(() -> {
                    if (destroyed || isFinishing()) return;
                    StringBuilder sb = new StringBuilder();
                    double rating = data.optDouble("rating", 0d);
                    long seriesTotal = data.optLong("seriesTotal", 0L);
                    long epTotal = data.optLong("episodeTotal", 0L);
                    if (rating > 0d) sb.append(String.format(Locale.ROOT, "★ 评分 %.1f", rating));
                    if (seriesTotal > 0L) sb.append(sb.length() > 0 ? " · " : "").append("剧评 ").append(seriesTotal).append(" 条");
                    if (epTotal > 0L) sb.append(sb.length() > 0 ? " · " : "").append("本集 ").append(epTotal).append(" 条");
                    String notice = data.optString("notice", "");
                    if (!notice.isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append(notice);
                    JSONArray epRows = data.optJSONArray("episodeReviews");
                    if (epRows != null && epRows.length() > 0) {
                        sb.append("\n\n【本集公开热评】");
                        appendReviewRows(sb, epRows, 12);
                    }
                    JSONArray serRows = data.optJSONArray("seriesReviews");
                    if (serRows != null && serRows.length() > 0) {
                        sb.append("\n\n【本剧热门短评】");
                        appendReviewRows(sb, serRows, 15);
                    }
                    if ((epRows == null || epRows.length() == 0) && (serRows == null || serRows.length() == 0)) {
                        sb.append("\n\n当前暂无可展示的公开短评。");
                    }
                    ScrollView scroll = new ScrollView(this);
                    TextView tv = new TextView(this);
                    tv.setText(sb.toString().trim());
                    tv.setTextSize(BuildConfig.IS_TV ? 16 : 13.5f);
                    tv.setTextColor(0xFFEDEDED);
                    tv.setLineSpacing(dp(3), 1.0f);
                    tv.setPadding(dp(20), dp(14), dp(20), dp(14));
                    scroll.setBackgroundColor(0xFF1A1D23);
                    scroll.addView(tv);
                    showPlayerDialog(new AlertDialog.Builder(this)
                        .setTitle(series.optString("title", "红果短剧") + " · 热门短评")
                        .setView(scroll)
                        .setPositiveButton("关闭", null)
                        .create());
                });
            } catch (Exception err) {
                main.post(() -> {
                    if (!destroyed && !isFinishing()) {
                        Toast.makeText(this, err.getMessage() == null ? "热评加载失败" : err.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }
    private static void appendReviewRows(StringBuilder sb, JSONArray rows, int limit) {
        for (int i = 0; i < rows.length() && i < limit; i++) {
            JSONObject r = rows.optJSONObject(i);
            if (r == null) continue;
            sb.append("\n\n").append(i + 1).append(". ").append(r.optString("author", "观众"));
            if (r.optLong("likes", 0L) > 0L) sb.append("  👍 ").append(r.optLong("likes"));
            if (r.optDouble("rating", 0d) > 0d) sb.append(String.format(Locale.ROOT, " · %.0f分", r.optDouble("rating")));
            sb.append("\n").append(r.optString("content", ""));
        }
    }
    private void setScreenLocked(boolean locked) {
        if (BuildConfig.IS_TV) return;
        screenLocked = locked;
        if (locked) {
            if (controlsHud != null) controlsHud.quiet();
            top.setVisibility(View.GONE); bottom.setVisibility(View.GONE);
            showUnlockButtonBriefly();
            showGestureBadge("已锁屏，点击解锁按钮恢复操控", false, 1500L);
        } else {
            hideUnlockButton();
            showControls();
            showGestureBadge("已解锁", false, 900L);
        }
    }
    private void unlockScreen() { setScreenLocked(false); }
    private void showUnlockButtonBriefly() {
        if (unlockButton == null) return;
        unlockButton.setVisibility(View.VISIBLE);
        if (hideUnlockButtonTask != null) main.removeCallbacks(hideUnlockButtonTask);
        hideUnlockButtonTask = () -> { if (unlockButton != null) unlockButton.setVisibility(View.GONE); };
        main.postDelayed(hideUnlockButtonTask, 3000L);
    }
    private void hideUnlockButton() {
        if (hideUnlockButtonTask != null) { main.removeCallbacks(hideUnlockButtonTask); hideUnlockButtonTask = null; }
        if (unlockButton != null) unlockButton.setVisibility(View.GONE);
    }
    private boolean isInPipMode() { return PlayerPipHelper.isInPip(this); }
    private boolean isVideoForeground() {
        return PlayerPipHelper.isVideoPlaybackForeground(active, started, isInPipMode(), enteringPip);
    }
    private void enterPipMode() {
        if (casting()) { Toast.makeText(this, "投屏中无需小窗播放", Toast.LENGTH_SHORT).show(); return; }
        if (!PlayerPipHelper.isSupported(this)) { Toast.makeText(this, "当前设备不支持画中画", Toast.LENGTH_SHORT).show(); return; }
        hideUnlockButton();
        if (controlsHud != null) controlsHud.quiet();
        top.setVisibility(View.GONE); bottom.setVisibility(View.GONE);
        if (danmakuOverlay != null) danmakuOverlay.setVisibility(View.GONE);
        if (softActive && softLayer != null) SoftDecoder.onPipModeChanged(softLayer, true);
        enteringPip = true;
        if (!PlayerPipHelper.enter(this, videoWidth, videoHeight)) {
            enteringPip = false;
            if (softActive && softLayer != null) SoftDecoder.onPipModeChanged(softLayer, false);
            if (danmakuOverlay != null) danmakuOverlay.setVisibility(View.VISIBLE);
            showControls();
            Toast.makeText(this, "无法进入画中画模式", Toast.LENGTH_SHORT).show();
        }
    }
    @Override public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        enteringPip = false;
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (softActive && softLayer != null) {
            SoftDecoder.onPipModeChanged(softLayer, isInPictureInPictureMode);
        }
        if (isInPictureInPictureMode) {
            hideUnlockButton();
            if (controlsHud != null) controlsHud.quiet();
            top.setVisibility(View.GONE); bottom.setVisibility(View.GONE);
            if (danmakuOverlay != null) danmakuOverlay.setVisibility(View.GONE);
        } else {
            if (danmakuOverlay != null) danmakuOverlay.setVisibility(View.VISIBLE);
            if (pendingPipErrorMessage != null && !prepared && !softActive) {
                String deferredError = pendingPipErrorMessage;
                pendingPipErrorMessage = null;
                playbackError(generation, deferredError);
            } else if (!screenLocked) {
                showControls();
            }
        }
        applyAspectRatio();
    }
    private void exitPlayer() {
        if (controlsHud != null) controlsHud.suspend();
        if (decoderPreparing && video != null) detachStuckNuPlayer(video, mediaPlayer);
        flushProgress();
        finish();
    }
    @Override public void onBackPressed() { exitPlayer(); }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (softActive && softLayer != null) {
            int key = event.getKeyCode();
            if (key == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    if (screenLocked) unlockScreen();
                    else if (!SoftDecoder.hideHudIfVisible(softLayer)) exitPlayer();
                }
                return true;
            }
            if (key == KeyEvent.KEYCODE_MEDIA_NEXT || key == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) move(key == KeyEvent.KEYCODE_MEDIA_NEXT ? 1 : -1);
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) { if (event.getAction() == KeyEvent.ACTION_UP) { if (screenLocked) unlockScreen(); else exitPlayer(); } return true; }
        int key = event.getKeyCode();
        boolean navigation = key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT || key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        if (navigation && key == wakeKey) { showControls(); if (event.getAction() == KeyEvent.ACTION_UP) wakeKey = KeyEvent.KEYCODE_UNKNOWN; return true; }
        if (navigation && event.getAction() == KeyEvent.ACTION_DOWN && controlsHud != null && !controlsHud.isVisible()) {
            wakeKey = key; showControls();
            if (toggle.isEnabled()) toggle.requestFocus(); else back.requestFocus();
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN || event.getAction() == KeyEvent.ACTION_UP) showControls();
        return super.dispatchKeyEvent(event);
    }
    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (video == null || (softActive && softLayer != null)) return super.onKeyDown(key, event);
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || ((key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) && video.hasFocus())) { togglePlayback(); showControls(); return true; }
        if (key == KeyEvent.KEYCODE_MEDIA_NEXT) { move(1); return true; }
        if (key == KeyEvent.KEYCODE_MEDIA_PREVIOUS) { move(-1); return true; }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY) { if (!castCommand("play", 0) && prepared) { userPaused = false; video.start(); updateButtons(); } return true; }
        if (key == KeyEvent.KEYCODE_MEDIA_PAUSE) { if (!castCommand("pause", 0) && prepared) { userPaused = true; if (video.isPlaying()) video.pause(); saveProgress(); updateButtons(); } return true; }
        if (key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || key == KeyEvent.KEYCODE_MEDIA_REWIND) { seekBy(key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ? 30000 : -10000); return true; }
        if (video.hasFocus() && (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)) { seekBy(key == KeyEvent.KEYCODE_DPAD_LEFT ? -10000 : 10000); return true; }
        if (video.hasFocus() && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN)) { showControls(); toggle.requestFocus(); return true; }
        return super.onKeyDown(key, event);
    }
    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        onSystemBackgroundTrigger(BackgroundAudioPolicy.Trigger.USER_LEAVE);
    }
    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (PlayerPipHelper.shouldResumeOnActivityStartInPip(isInPipMode(), casting(), listenMode, completed, userPaused)) {
            if (softActive && softLayer != null) {
                SoftDecoder.setVideoDisabled(softLayer, false);
                if (softPausedByLifecycle) {
                    softPausedByLifecycle = false;
                    SoftDecoder.setPlaying(softLayer, true);
                }
                return;
            }
            if (decoderPreparing && !castWasActive) armPreparationTimeout(generation, video);
            updateBufferingWatchdog(generation, video);
            if (prepared && video != null && !video.isPlaying()) {
                video.start();
                updateButtons();
            }
        }
    }
    @Override protected void onPause() {
        active = false;
        if (!isInPipMode() && !enteringPip) {
            cancelPlaybackWatchdogs();
        }
        cancelRichGestures();
        if (danmaku != null) danmaku.suspend();
        touchingControls = false;
        controlsVisibleAtDown = false;
        videoTouchActive = false;
        videoTapHideRequested = false;
        wakeKey = KeyEvent.KEYCODE_UNKNOWN;
        silentEpisodeTransition = false;
        suppressActivityBarsOnSoftSwitch = false;
        if (controlsHud != null) controlsHud.suspend();
        if (softActive && softLayer != null) {
            top.setVisibility(View.GONE);
            bottom.setVisibility(View.GONE);
        }
        flushProgress();
        if (!BuildConfig.IS_TV && !isDeviceInteractive()) {
            onSystemBackgroundTrigger(BackgroundAudioPolicy.Trigger.SCREEN_OFF);
        }
        if (PlayerPipHelper.shouldPauseOnActivityPause(casting(), isInPipMode(), enteringPip, listenMode)) {
            cancelPrewarm();
            retireOldVideo();
            if (softActive && softLayer != null && SoftDecoder.isPlaying(softLayer)) {
                softPausedByLifecycle = true;
                SoftDecoder.setPlaying(softLayer, false);
            }
            if (video != null && prepared && video.isPlaying()) video.pause();
        }
        if (listenMode) syncListenNotification(true);
        super.onPause();
    }
    @Override protected void onStop() {
        started = false;
        cancelPlaybackWatchdogs();
        flushProgress();
        WebDavAutoSync.triggerAfterPlayback(this);
        if (!BuildConfig.IS_TV && !isDeviceInteractive()) {
            onSystemBackgroundTrigger(BackgroundAudioPolicy.Trigger.SCREEN_OFF);
        }
        if (listenMode && !casting() && !isInPipMode() && !enteringPip) {
            if (softActive && softLayer != null) {
                SoftDecoder.setVideoDisabled(softLayer, true);
            } else if (BackgroundAudioPolicy.shouldHandoffVideoToAudioOnly(
                    BuildConfig.IS_TV, listenMode, destroyed, isFinishing(), casting(), isInPipMode(),
                    enteringPip, softActive, audioOnlyActive, prepared, completed, userPaused,
                    adoptedMedia != null && adoptedMedia.uri != null)) {
                handoffVideoToAudioOnly();
            }
            syncListenNotification(false);
        } else if (!casting() && !listenMode) {
            cancelPrewarm();
            retireOldVideo();
            if (softActive && softLayer != null && SoftDecoder.isPlaying(softLayer)) {
                softPausedByLifecycle = true;
                SoftDecoder.setPlaying(softLayer, false);
            }
            if (video != null && prepared && video.isPlaying()) video.pause();
        }
        super.onStop();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersiveUi();
    }
    @Override protected void onResume() {
        super.onResume();
        applyImmersiveUi();
        started = true;
        active = true;
        enteringPip = false;
        if (!BuildConfig.IS_TV) {
            try { autoBackgroundAudioEnabled = PlayerOptions.read(this).optBoolean("autoBackgroundAudio", autoBackgroundAudioEnabled); }
            catch (Exception ignored) { }
        }
        if (audioOnlyActive) {
            restoreVideoFromAudioOnly();
            showControls();
            return;
        }
        if (softActive && softLayer != null) {
            SoftDecoder.setVideoDisabled(softLayer, false);
            if (BackgroundAudioPolicy.shouldStopListenOnResume(listenMode, autoListenActivated)) {
                stopListenMode(true);
            } else {
                autoListenActivated = false;
            }
            if (softPausedByLifecycle) {
                softPausedByLifecycle = false;
                if (!casting() && !completed && !userPaused) SoftDecoder.setPlaying(softLayer, true);
            }
            showControls();
            return;
        }
        if (BackgroundAudioPolicy.shouldStopListenOnResume(listenMode, autoListenActivated)) {
            stopListenMode(true);
        } else {
            autoListenActivated = false;
        }
        if (decoderPreparing && !casting() && !castWasActive) armPreparationTimeout(generation, video);
        updateBufferingWatchdog(generation, video);
        if (!casting() && prepared && !completed && !userPaused) video.start();
        if (pendingPipErrorMessage != null && !prepared && !softActive && !isInPipMode()) {
            String deferredError = pendingPipErrorMessage;
            pendingPipErrorMessage = null;
            playbackError(generation, deferredError);
            return;
        }
        showControls();
    }
    @Override protected void onSaveInstanceState(Bundle state) { savePlaybackState(state); super.onSaveInstanceState(state); }
    @Override protected void onDestroy() {
        // Keep file deletion/update blocked until all media handles have been released.
        unregisterScreenOffReceiver();
        stopAudioOnlyPlayer();
        stopListenMode(false);
        SoftDecoder.stop(softLayer); softLayer = null; softActive = false;
        if (danmaku != null) danmaku.close();
        detachCast();
        if (controlsHud != null) controlsHud.destroy();
        cancelQualitySwitch(); cancelPrewarm(); retireOldVideo(); clearQueuedSoftNext(); cancelPlaybackWatchdogs(); decoderPreparing = false; destroyed = true; ++generation; discardPendingMedia(); main.removeCallbacksAndMessages(null);
        if (video != null) video.stopPlayback(); releaseCurrent(); closeLocalWindow(); resolver.shutdownNow(); cacheWorker.shutdownNow();
        if (registeredPlayer) { registeredPlayer = false; LIVE_PLAYERS.decrementAndGet(); }
        if (externalSource) SourceMediaProxy.shutdownIfIdle();
        super.onDestroy();
    }
}
