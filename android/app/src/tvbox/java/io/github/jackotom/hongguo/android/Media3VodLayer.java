package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;

/** Media3 ExoPlayer compatibility decoder layer for phone & TV WebView flavors (zero APK growth,
 *  reuses existing Media3 1.5.1 runtime). Loaded reflectively by SoftDecoder when VideoView /
 *  NuPlayer hits an unsupported codec/container or when the user chooses compatibility mode.
 *  Maintains strict usesCleartextTraffic="false" by routing HTTP via OkHttp only to local
 *  loopback proxies (127.0.0.1) while supporting file://, content://, and HTTPS streams. */
@UnstableApi
public final class Media3VodLayer {
    private static final float[] SPEEDS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f};
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x", "3.0x"};
    private static volatile OkHttpClient sharedClient;

    private ExoPlayer player;
    private DefaultTrackSelector trackSelector;
    private Activity activity;
    private SoftDecoder.Host host;
    private FrameLayout overlay;
    private SurfaceView surface;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private SeekBar seek;
    private TextView status;
    private TextView metaView;
    private Button toggle;
    private Button speedBtn;
    private Button ratioBtn;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long length = -1L;
    private long pendingSeekMs;
    private long lastKnownTimeMs;
    private boolean seeking;
    private boolean ended;
    private boolean started;
    private boolean fillScreen;
    private int speedIndex = 2;
    private int videoW;
    private int videoH;
    private float videoSar = 1f;
    private long lastReportAt;
    private boolean hudVisible = true;
    private Runnable watchdog;
    private Runnable tickTask;
    private Runnable autoHideTask;

    /** Builds the fullscreen overlay and starts Media3 playback. Returns false on init failure. */
    public boolean start(SoftDecoder.Host host, Activity activity, Uri uri,
                         String userAgent, String referer, long startAtMs, String title) {
        if (host == null || activity == null || uri == null) return false;
        this.host = host;
        this.activity = activity;
        this.pendingSeekMs = Math.max(0L, startAtMs);
        this.lastKnownTimeMs = this.pendingSeekMs;
        try {
            double savedSpeed = PlayerOptions.read(activity).optDouble("speed", 1.0);
            int bestIdx = 2;
            double bestDiff = Double.MAX_VALUE;
            for (int i = 0; i < SPEEDS.length; i++) {
                double diff = Math.abs(SPEEDS[i] - savedSpeed);
                if (diff < bestDiff) { bestDiff = diff; bestIdx = i; }
            }
            this.speedIndex = bestIdx;
        } catch (Throwable ignored) {
            this.speedIndex = 2;
        }

        watchdog = () -> {
            if (!started && !ended) {
                ended = true;
                host.onSoftFailed("Media3 兼容解码起播等待超时，请重试");
            }
        };
        main.postDelayed(watchdog, 25_000L);

        try {
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(activity)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);
            DefaultTrackSelector selector = new DefaultTrackSelector(activity);
            selector.setParameters(
                selector.buildUponParameters()
                    .setExceedRendererCapabilitiesIfNecessary(true)
                    .setExceedAudioConstraintsIfNecessary(true)
                    .setExceedVideoConstraintsIfNecessary(true)
            );
            this.trackSelector = selector;
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(12_000, 36_000, 1_000, 2_000)
                .build();

            Map<String, String> headers = new HashMap<>();
            if (referer != null && !referer.trim().isEmpty()) headers.put("Referer", referer.trim());
            OkHttpDataSource.Factory httpFactory = new OkHttpDataSource.Factory(vodHttpClient())
                .setUserAgent((userAgent == null || userAgent.trim().isEmpty()) ? NetworkGuard.UA : userAgent.trim());
            if (!headers.isEmpty()) httpFactory.setDefaultRequestProperties(headers);
            DefaultDataSource.Factory dataFactory = new DefaultDataSource.Factory(activity, httpFactory);
            DefaultMediaSourceFactory msFactory = new DefaultMediaSourceFactory(activity)
                .setDataSourceFactory(dataFactory);

            player = new ExoPlayer.Builder(activity, renderers)
                .setTrackSelector(selector)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(msFactory)
                .build();
        } catch (Throwable error) {
            releaseEngine();
            return false;
        }

        buildOverlay(title);

        try {
            player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
            player.setVideoSurfaceView(surface);
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (ended || player == null) return;
                    if (state == Player.STATE_READY) {
                        started = true;
                        cancelWatchdog();
                        long dur = player.getDuration();
                        if (dur > 0 && dur != C.TIME_UNSET) {
                            length = dur;
                            if (seek != null) seek.setMax((int) Math.min(Integer.MAX_VALUE, dur));
                        }
                        if (pendingSeekMs > 0L) {
                            long seekTarget = pendingSeekMs;
                            pendingSeekMs = 0L;
                            player.seekTo(seekTarget);
                        }
                        if (speedIndex >= 0 && speedIndex < SPEEDS.length && SPEEDS[speedIndex] != 1.0f) {
                            player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
                        }
                        refreshUi();
                    } else if (state == Player.STATE_ENDED) {
                        ended = true;
                        cancelWatchdog();
                        long finalPos = length > 0 ? length : Math.max(lastKnownTimeMs, Math.max(0L, player.getCurrentPosition()));
                        host.onSoftProgress(finalPos, Math.max(0L, length));
                        host.onSoftEnded();
                    }
                }

                @Override public void onIsPlayingChanged(boolean isPlaying) {
                    if (!ended) refreshToggle();
                }

                @Override public void onVideoSizeChanged(VideoSize videoSize) {
                    if (ended || videoSize == null || videoSize.width <= 0 || videoSize.height <= 0) return;
                    videoW = videoSize.width;
                    videoH = videoSize.height;
                    videoSar = videoSize.pixelWidthHeightRatio > 0f ? videoSize.pixelWidthHeightRatio : 1f;
                    applySurfaceSize();
                    if (metaView != null) {
                        metaView.setText(videoW + "×" + videoH + " · Media3");
                    }
                }

                @Override public void onPlayerError(PlaybackException error) {
                    if (ended) return;
                    ended = true;
                    cancelWatchdog();
                    String detail = error == null ? "" : error.getErrorCodeName();
                    host.onSoftFailed("Media3 兼容解码未成功" + (detail.isEmpty() ? "" : "（" + detail + "）"));
                }
            });

            MediaItem.Builder item = new MediaItem.Builder().setUri(uri);
            String u = uri.toString().toLowerCase(Locale.ROOT);
            if (u.contains(".m3u8") || u.contains("/playlist.m3u8") || u.contains("/index.m3u8")) {
                item.setMimeType(MimeTypes.APPLICATION_M3U8);
            } else if (u.contains(".mpd")) {
                item.setMimeType(MimeTypes.APPLICATION_MPD);
            }
            player.setMediaItem(item.build());
            player.prepare();
            player.setPlayWhenReady(true);
            startTicking();
            scheduleAutoHide();
            return true;
        } catch (Throwable error) {
            stop();
            return false;
        }
    }

    /** Reports the latest position back to PlayerActivity before pause or exit. */
    public void flushProgress() {
        SoftDecoder.Host currentHost = host;
        if (currentHost == null) return;
        long pos = player != null ? Math.max(0L, player.getCurrentPosition()) : Math.max(0L, lastKnownTimeMs);
        lastKnownTimeMs = pos;
        currentHost.onSoftProgress(pos, Math.max(0L, length));
    }

    public void stop() {
        ended = true;
        cancelWatchdog();
        stopTicking();
        cancelAutoHide();
        releaseEngine();
        final View viewToRemove = overlay;
        overlay = null;
        if (activity != null && viewToRemove != null) {
            activity.runOnUiThread(() -> {
                if (viewToRemove.getParent() instanceof ViewGroup) {
                    ((ViewGroup) viewToRemove.getParent()).removeView(viewToRemove);
                }
            });
        }
        host = null;
    }

    private void buildOverlay(String title) {
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setFocusable(true);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) applySurfaceSize();
        });
        root.setOnClickListener(v -> toggleHud());
        root.setOnKeyListener((view, code, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_BACK) { close(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                togglePlayPause();
                showHud();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && !hudVisible) {
                seekBy(-10_000L);
                showHud();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT && !hudVisible) {
                seekBy(10_000L);
                showHud();
                return true;
            }
            if (!hudVisible && (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_MENU)) {
                showHud();
                return true;
            }
            return false;
        });

        surface = new SurfaceView(activity);
        surface.setFocusable(false);
        root.addView(surface, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // Top HUD bar
        topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(16), dp(28), dp(16), dp(12));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xCC000000, 0x00000000}));

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView caption = new TextView(activity);
        caption.setText(title == null ? "Media3 兼容播放" : title);
        caption.setTextColor(0xFFF5F5F5);
        caption.setTextSize(15);
        caption.setSingleLine(true);
        titleCol.addView(caption);

        metaView = new TextView(activity);
        metaView.setText("Media3 兼容解码");
        metaView.setTextColor(0xFFB8B8B8);
        metaView.setTextSize(12);
        titleCol.addView(metaView);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        speedBtn = chipButton(SPEED_LABELS[speedIndex], false);
        speedBtn.setOnClickListener(v -> {
            speedIndex = (speedIndex + 1) % SPEEDS.length;
            if (player != null) player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
            speedBtn.setText(SPEED_LABELS[speedIndex]);
            scheduleAutoHide();
        });
        topBar.addView(speedBtn, chipMargin());

        ratioBtn = chipButton("适应", false);
        ratioBtn.setOnClickListener(v -> {
            fillScreen = !fillScreen;
            ratioBtn.setText(fillScreen ? "铺满" : "适应");
            applySurfaceSize();
            scheduleAutoHide();
        });
        topBar.addView(ratioBtn, chipMargin());

        Button closeBtn = chipButton("返回", false);
        closeBtn.setOnClickListener(v -> close());
        topBar.addView(closeBtn, chipMargin());
        root.addView(topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom HUD bar
        bottomBar = new LinearLayout(activity);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(16), dp(12), dp(16), dp(22));
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xD9000000, 0x00000000}));

        LinearLayout seekRow = new LinearLayout(activity);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seek = new SeekBar(activity);
        seek.setMax(1000);
        seek.setFocusable(true);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser && status != null) {
                    status.setText(format(value) + " / " + (length > 0 ? format(length) : "--:--"));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { seeking = true; cancelAutoHide(); }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                long target = Math.max(0L, bar.getProgress());
                pendingSeekMs = 0L;
                lastKnownTimeMs = target;
                if (player != null) player.seekTo(target);
                flushProgress();
                scheduleAutoHide();
            }
        });
        seekRow.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        status = new TextView(activity);
        status.setTextColor(0xFFD6D6D6);
        status.setTextSize(12);
        status.setPadding(dp(8), 0, 0, 0);
        status.setText("00:00 / --:--");
        seekRow.addView(status);
        bottomBar.addView(seekRow);

        LinearLayout actionRow = new LinearLayout(activity);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = dp(8);
        Button rewBtn = chipButton("-10秒", false);
        rewBtn.setOnClickListener(v -> { seekBy(-10_000L); scheduleAutoHide(); });
        actionRow.addView(rewBtn, chipMargin());

        toggle = chipButton("暂停", true);
        toggle.setOnClickListener(v -> { togglePlayPause(); scheduleAutoHide(); });
        actionRow.addView(toggle, chipMargin());

        Button fwdBtn = chipButton("+10秒", false);
        fwdBtn.setOnClickListener(v -> { seekBy(10_000L); scheduleAutoHide(); });
        actionRow.addView(fwdBtn, chipMargin());
        bottomBar.addView(actionRow, arLp);

        root.addView(bottomBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        overlay = root;
        ViewGroup parent = activity.findViewById(android.R.id.content);
        if (parent != null) {
            parent.addView(overlay, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            overlay.requestFocus();
        }
    }

    private void applySurfaceSize() {
        if (surface == null || overlay == null || videoW <= 0 || videoH <= 0) return;
        int cw = overlay.getWidth();
        int ch = overlay.getHeight();
        if (cw <= 0 || ch <= 0) return;
        int[] dims = PlayerGestures.computeSurfaceSize(cw, ch, videoW, videoH, videoSar, fillScreen ? 1 : 0);
        ViewGroup.LayoutParams lp = surface.getLayoutParams();
        if (lp.width != dims[0] || lp.height != dims[1]) {
            lp.width = dims[0];
            lp.height = dims[1];
            surface.setLayoutParams(lp);
        }
    }

    private void togglePlayPause() {
        if (player == null) return;
        if (player.isPlaying()) {
            player.pause();
            flushProgress();
        } else {
            player.play();
        }
        refreshToggle();
    }

    public boolean isPlaying() {
        return player != null && !ended && player.isPlaying();
    }

    public void setPlaying(boolean play) {
        if (player == null || ended) return;
        if (play) player.play();
        else { player.pause(); flushProgress(); }
        refreshToggle();
    }

    public void seekTo(long positionMs) {
        if (player == null || ended) return;
        long target = Math.max(0L, length > 0 ? Math.min(length, positionMs) : positionMs);
        pendingSeekMs = 0L;
        lastKnownTimeMs = target;
        player.seekTo(target);
        refreshUi();
    }

    public long currentPositionMs() {
        if (player == null) return lastKnownTimeMs;
        return Math.max(0L, player.getCurrentPosition());
    }

    public long durationMs() {
        return Math.max(0L, length);
    }

    public void setVideoDisabled(boolean disabled) {
        DefaultTrackSelector selector = trackSelector;
        if (selector == null || ended) return;
        try {
            selector.setParameters(selector.buildUponParameters().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disabled));
        } catch (Throwable ignored) { }
    }

    public void setVolume(float volume) {
        if (player == null || ended) return;
        try {
            float clamped = Math.max(0f, Math.min(1f, Float.isFinite(volume) ? volume : 1f));
            player.setVolume(clamped);
        } catch (Throwable ignored) { }
    }

    public float playbackSpeed() {
        return (speedIndex >= 0 && speedIndex < SPEEDS.length) ? SPEEDS[speedIndex] : 1f;
    }

    private void seekBy(long deltaMs) {
        if (player == null) return;
        long cur = Math.max(0L, player.getCurrentPosition());
        long target = Math.max(0L, cur + deltaMs);
        if (length > 0) target = Math.min(length, target);
        lastKnownTimeMs = target;
        player.seekTo(target);
        refreshUi();
    }

    private void toggleHud() {
        if (hudVisible) hideHud();
        else showHud();
    }

    private void showHud() {
        hudVisible = true;
        if (topBar != null) topBar.setVisibility(View.VISIBLE);
        if (bottomBar != null) bottomBar.setVisibility(View.VISIBLE);
        scheduleAutoHide();
    }

    private void hideHud() {
        hudVisible = false;
        cancelAutoHide();
        if (topBar != null) topBar.setVisibility(View.GONE);
        if (bottomBar != null) bottomBar.setVisibility(View.GONE);
    }

    private void scheduleAutoHide() {
        cancelAutoHide();
        autoHideTask = () -> {
            if (!ended && !seeking && player != null && player.isPlaying()) hideHud();
        };
        main.postDelayed(autoHideTask, 4000L);
    }

    private void cancelAutoHide() {
        if (autoHideTask != null) { main.removeCallbacks(autoHideTask); autoHideTask = null; }
    }

    private void startTicking() {
        stopTicking();
        tickTask = new Runnable() {
            @Override public void run() {
                if (ended || player == null) return;
                refreshUi();
                long now = android.os.SystemClock.elapsedRealtime();
                if (player.isPlaying() && now - lastReportAt >= 2000L) {
                    lastReportAt = now;
                    flushProgress();
                }
                main.postDelayed(this, 500L);
            }
        };
        main.postDelayed(tickTask, 500L);
    }

    private void stopTicking() {
        if (tickTask != null) { main.removeCallbacks(tickTask); tickTask = null; }
    }

    private void cancelWatchdog() {
        if (watchdog != null) { main.removeCallbacks(watchdog); watchdog = null; }
    }

    private void refreshUi() {
        if (player == null) return;
        long dur = player.getDuration();
        if (dur > 0 && dur != C.TIME_UNSET && dur != length) {
            length = dur;
            if (seek != null) seek.setMax((int) Math.min(Integer.MAX_VALUE, dur));
        }
        long pos = Math.max(0L, player.getCurrentPosition());
        lastKnownTimeMs = pos;
        if (seek != null && !seeking && length > 0) {
            seek.setProgress((int) Math.min(Integer.MAX_VALUE, pos));
        }
        if (status != null && !seeking) {
            status.setText(format(pos) + " / " + (length > 0 ? format(length) : "--:--"));
        }
        refreshToggle();
    }

    private void refreshToggle() {
        if (toggle != null && player != null) {
            toggle.setText(player.isPlaying() ? "暂停" : "播放");
        }
    }

    private Button chipButton(String label, boolean primary) {
        Button b = new Button(activity);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setTextColor(0xFFF5F5F5);
        b.setFocusable(true);
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        b.setMinHeight(dp(36));
        b.setMinimumHeight(dp(36));
        b.setMinWidth(dp(56));
        b.setMinimumWidth(dp(56));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(primary ? 0xFFD93B2B : 0xB31E2228);
        bg.setStroke(dp(1), primary ? 0xFFE55343 : 0x44FFFFFF);
        b.setBackground(bg);
        return b;
    }

    private LinearLayout.LayoutParams chipMargin() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.leftMargin = dp(8);
        return lp;
    }

    private static String format(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        return h > 0
            ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
            : String.format(Locale.ROOT, "%02d:%02d", m, s);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private void close() {
        SoftDecoder.Host notified = host;
        flushProgress();
        stop();
        if (notified != null) notified.onSoftClosed();
    }

    private void releaseEngine() {
        trackSelector = null;
        try {
            if (player != null) {
                player.release();
                player = null;
            }
        } catch (Throwable ignored) {}
    }

    /** OkHttp client permitting local loopback proxies (127.0.0.1 for SourceMediaProxy) and
     *  public HTTPS media hosts with Fake-IP DoH fallback. */
    private static OkHttpClient vodHttpClient() {
        OkHttpClient existing = sharedClient;
        if (existing != null) return existing;
        synchronized (Media3VodLayer.class) {
            if (sharedClient == null) {
                OkHttpClient.Builder b = new OkHttpClient.Builder()
                    .proxy(Proxy.NO_PROXY)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(25, TimeUnit.SECONDS)
                    .dns(host -> {
                        if ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host)) {
                            return Collections.singletonList(InetAddress.getByName("127.0.0.1"));
                        }
                        try {
                            return IptvStore.safeIptvDns().lookup(host);
                        } catch (UnknownHostException err) {
                            throw err;
                        }
                    });
                LegacyTlsCompat.configure(b);
                sharedClient = b.build();
            }
            return sharedClient;
        }
    }
}
