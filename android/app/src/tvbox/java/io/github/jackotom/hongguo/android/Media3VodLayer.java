package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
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

/** Media3 ExoPlayer compatibility decoder layer for phone, TV WebView, and tvNative flavors.
 *  Loaded reflectively by SoftDecoder when VideoView / NuPlayer hits an unsupported codec or
 *  container, or when the user chooses compatibility mode. Uses PlayerHud for 4s idle auto-hide
 *  across slow buffering, pause/resume, and TV D-pad navigation, while maintaining strict
 *  usesCleartextTraffic="false" (HTTP allowed only to local 127.0.0.1 loopback proxies). */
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
    private View videoSurface;
    private SurfaceView surface;
    private TextureView textureView;
    private boolean useTextureView;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private SeekBar seek;
    private TextView titleView;
    private TextView status;
    private TextView metaView;
    private Button prevBtn;
    private Button nextBtn;
    private Button toggle;
    private Button speedBtn;
    private Button ratioBtn;
    private Button rotateBtn;
    private PlayerHud hud;
    private String boundUa = "";
    private String boundReferer = "";
    private String queuedNextVid;
    private String queuedNextTitle;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long length = -1L;
    private long pendingSeekMs;
    private long lastKnownTimeMs;
    private boolean seeking;
    private boolean ended;
    private boolean started;
    private boolean silentStart;
    private boolean firstFrameRendered;
    private boolean fillScreen;
    private int speedIndex = 2;
    private int swallowUpKeyCode = KeyEvent.KEYCODE_UNKNOWN;
    private int videoW;
    private int videoH;
    private float videoSar = 1f;
    private long lastReportAt;
    private Runnable watchdog;
    private Runnable tickTask;

    /** Builds the fullscreen overlay and starts Media3 playback. Returns false on init failure. */
    public boolean start(SoftDecoder.Host host, Activity activity, Uri uri,
                         String userAgent, String referer, long startAtMs, String title) {
        return start(host, activity, uri, userAgent, referer, startAtMs, title, false, false);
    }

    public boolean start(SoftDecoder.Host host, Activity activity, Uri uri,
                         String userAgent, String referer, long startAtMs, String title, boolean startHidden) {
        return start(host, activity, uri, userAgent, referer, startAtMs, title, startHidden, false);
    }

    public boolean start(SoftDecoder.Host host, Activity activity, Uri uri,
                         String userAgent, String referer, long startAtMs, String title,
                         boolean startHidden, boolean useTexture) {
        if (host == null || activity == null || uri == null) return false;
        this.host = host;
        this.activity = activity;
        this.useTextureView = useTexture;
        this.silentStart = startHidden;
        this.firstFrameRendered = false;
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
                silentStart = false;
                syncHudEligibility();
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
                .setBufferDurationsMs(12_000, 36_000, 500, 1_500)
                .build();

            String normUa = (userAgent == null || userAgent.trim().isEmpty()) ? NetworkGuard.UA : userAgent.trim();
            String normRef = referer == null ? "" : referer.trim();
            this.boundUa = normUa;
            this.boundReferer = normRef;
            Map<String, String> headers = new HashMap<>();
            if (!normRef.isEmpty()) headers.put("Referer", normRef);
            OkHttpDataSource.Factory httpFactory = new OkHttpDataSource.Factory(vodHttpClient())
                .setUserAgent(normUa);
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

        buildOverlay(title, startHidden);

        try {
            if (useTextureView && textureView != null) {
                player.setVideoTextureView(textureView);
            } else {
                player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
                player.setVideoSurfaceView(surface);
            }
            player.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (ended || player == null) return;
                    if (state == Player.STATE_READY) {
                        started = true;
                        cancelWatchdog();
                        long dur = player.getDuration();
                        if (dur > 0 && dur != C.TIME_UNSET) {
                            updateDuration(dur);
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
                        syncHudEligibility();
                    } else if (state == Player.STATE_BUFFERING) {
                        syncHudEligibility();
                    } else if (state == Player.STATE_ENDED) {
                        ended = true;
                        cancelWatchdog();
                        if (hud != null) hud.quiet();
                        long finalPos = length > 0 ? length : Math.max(lastKnownTimeMs, Math.max(0L, player.getCurrentPosition()));
                        host.onSoftProgress(finalPos, Math.max(0L, length));
                        host.onSoftEnded();
                    }
                }

                @Override public void onMediaItemTransition(MediaItem mediaItem, int reason) {
                    if (ended || player == null || mediaItem == null || queuedNextVid == null) return;
                    if (!queuedNextVid.equals(mediaItem.mediaId)) return;
                    String advancedVid = queuedNextVid;
                    String nextTitle = queuedNextTitle;
                    queuedNextVid = null;
                    queuedNextTitle = null;
                    started = true;
                    firstFrameRendered = true;
                    pendingSeekMs = 0L;
                    lastKnownTimeMs = 0L;
                    lastReportAt = 0L;
                    cancelWatchdog();
                    int idx = player.getCurrentMediaItemIndex();
                    if (idx > 0) {
                        try { player.removeMediaItems(0, idx); } catch (Throwable ignored) { }
                    }
                    long dur = player.getDuration();
                    length = (dur > 0 && dur != C.TIME_UNSET) ? dur : -1L;
                    if (titleView != null && nextTitle != null) titleView.setText(nextTitle);
                    if (seek != null) {
                        seek.setMax(length > 0 ? (int) Math.min(Integer.MAX_VALUE, length) : 1000);
                        seek.setProgress(0);
                    }
                    if (speedIndex >= 0 && speedIndex < SPEEDS.length && SPEEDS[speedIndex] != 1.0f) {
                        player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
                    }
                    if (host != null) host.onSoftAutoAdvanced(advancedVid);
                    syncAdjacentButtons();
                    refreshUi();
                    refreshToggle();
                    syncHudEligibility();
                }

                @Override public void onRenderedFirstFrame() {
                    if (ended) return;
                    firstFrameRendered = true;
                    syncHudEligibility();
                }

                @Override public void onIsPlayingChanged(boolean isPlaying) {
                    if (!ended) {
                        refreshToggle();
                        syncHudEligibility();
                    }
                }

                @Override public void onVideoSizeChanged(VideoSize videoSize) {
                    if (ended || videoSize == null || videoSize.width <= 0 || videoSize.height <= 0) return;
                    videoW = videoSize.width;
                    videoH = videoSize.height;
                    videoSar = videoSize.pixelWidthHeightRatio > 0f ? videoSize.pixelWidthHeightRatio : 1f;
                    applySurfaceSize();
                    PlayerPipHelper.updateAspectRatio(activity, videoW, videoH);
                    if (metaView != null) {
                        metaView.setText(videoW + "×" + videoH + (useTextureView ? " · Media3 GL" : " · Media3"));
                    }
                }

                @Override public void onPlayerError(PlaybackException error) {
                    if (ended) return;
                    ended = true;
                    silentStart = false;
                    cancelWatchdog();
                    if (hud != null) hud.suspend();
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
            syncHudEligibility();
            return true;
        } catch (Throwable error) {
            stop();
            return false;
        }
    }

    /** Reuses the warm ExoPlayer, SurfaceView, and HUD overlay across episode switches. */
    public boolean switchMedia(Uri uri, String userAgent, String referer,
                               long startAtMs, String title, boolean startHidden) {
        if (player == null || overlay == null || activity == null || host == null || uri == null) return false;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            String normUa = (userAgent == null || userAgent.trim().isEmpty()) ? NetworkGuard.UA : userAgent.trim();
            String normRef = referer == null ? "" : referer.trim();
            if (!normUa.equals(boundUa) || !normRef.equals(boundReferer)) return false;
        }
        cancelWatchdog();
        this.ended = false;
        this.started = false;
        this.firstFrameRendered = false;
        this.seeking = false;
        this.length = -1L;
        this.silentStart = startHidden;
        this.pendingSeekMs = Math.max(0L, startAtMs);
        this.lastKnownTimeMs = this.pendingSeekMs;
        this.lastReportAt = 0L;
        this.queuedNextVid = null;
        this.queuedNextTitle = null;
        if (titleView != null) titleView.setText(title == null ? "Media3 兼容播放" : title);
        if (seek != null) { seek.setMax(1000); seek.setProgress(0); }
        if (status != null) status.setText("00:00 / --:--");
        syncAdjacentButtons();

        watchdog = () -> {
            if (!started && !ended) {
                ended = true;
                silentStart = false;
                syncHudEligibility();
                if (host != null) host.onSoftFailed("Media3 兼容解码起播等待超时，请重试");
            }
        };
        main.postDelayed(watchdog, 25_000L);

        try {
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
            if (hud != null) {
                if (startHidden) {
                    hud.quiet();
                    overlay.requestFocus();
                } else {
                    hud.interact();
                }
            }
            refreshToggle();
            syncHudEligibility();
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    private void syncAdjacentButtons() {
        if (prevBtn != null) prevBtn.setVisibility(host != null && host.hasAdjacentEpisode(-1) ? View.VISIBLE : View.GONE);
        if (nextBtn != null) nextBtn.setVisibility(host != null && host.hasAdjacentEpisode(1) ? View.VISIBLE : View.GONE);
    }

    /** Appends a locally cached next episode to ExoPlayer's playlist for 0ms gapless transition.
     *  Skipped on API < 23 (Android 5.x) where vendor OMX hardware decoders lack setOutputSurface
     *  and can black-screen on concatenated MP4 codec reuse; switchMedia() keeps warm ExoPlayer reuse. */
    public boolean queueNext(Uri uri, String title, String vid) {
        if (Build.VERSION.SDK_INT < 23) return false;
        if (player == null || ended || uri == null || vid == null || vid.isEmpty()) return false;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"file".equals(scheme) && !"content".equals(scheme)) return false;
        try {
            int curIdx = player.getCurrentMediaItemIndex();
            if (vid.equals(queuedNextVid) && player.getMediaItemCount() > curIdx + 1) return true;
            while (player.getMediaItemCount() > curIdx + 1) {
                player.removeMediaItem(player.getMediaItemCount() - 1);
            }
            MediaItem nextItem = new MediaItem.Builder().setUri(uri).setMediaId(vid).build();
            player.addMediaItem(nextItem);
            queuedNextVid = vid;
            queuedNextTitle = title;
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Clears any pre-queued next episode from ExoPlayer's playlist (e.g. autoplay off or sleep timer). */
    public void clearQueuedNext() {
        queuedNextVid = null;
        queuedNextTitle = null;
        if (player == null) return;
        try {
            int curIdx = player.getCurrentMediaItemIndex();
            while (player.getMediaItemCount() > curIdx + 1) {
                player.removeMediaItem(player.getMediaItemCount() - 1);
            }
        } catch (Throwable ignored) { }
    }

    /** Jumps instantaneously to the already-buffered next MediaItem in ExoPlayer's playlist. */
    public boolean advanceQueuedNext() {
        if (player == null || ended || queuedNextVid == null) return false;
        try {
            if (!player.hasNextMediaItem()) return false;
            player.seekToNextMediaItem();
            player.play();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Reports the latest position back to PlayerActivity before pause or exit. */
    public void flushProgress() {
        SoftDecoder.Host currentHost = host;
        if (ended || currentHost == null) return;
        long pos = player != null ? Math.max(0L, player.getCurrentPosition()) : Math.max(0L, lastKnownTimeMs);
        lastKnownTimeMs = pos;
        currentHost.onSoftProgress(pos, Math.max(0L, length));
    }

    public void stop() {
        if (!ended) flushProgress();
        ended = true;
        if (hud != null) hud.destroy();
        cancelWatchdog();
        stopTicking();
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

    private void buildOverlay(String title, boolean startHidden) {
        hud = new PlayerHud(new PlayerHud.Scheduler() {
            @Override public void cancel(Runnable action) { main.removeCallbacks(action); }
            @Override public void later(Runnable action, long delay) { main.postDelayed(action, delay); }
        }, visible -> {
            int vis = visible ? View.VISIBLE : View.GONE;
            if (topBar != null) topBar.setVisibility(vis);
            if (bottomBar != null) bottomBar.setVisibility(vis);
            if (!visible && overlay != null) overlay.requestFocus();
        });

        FrameLayout root = new FrameLayout(activity) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (handleOverlayKeyEvent(event)) return true;
                return super.dispatchKeyEvent(event);
            }
            @Override public View focusSearch(View focused, int direction) {
                View next = android.view.FocusFinder.getInstance().findNextFocus(this, focused == this ? null : focused, direction);
                return next != null ? next : (focused != null ? focused : this);
            }
        };
        root.setBackgroundColor(Color.BLACK);
        root.setClickable(true);
        root.setFocusable(true);
        root.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or2, ob) -> {
            if ((r - l) != (or2 - ol) || (b - t) != (ob - ot)) {
                applySurfaceSize();
                refreshRotateLabel();
            }
        });
        root.setOnClickListener(v -> {
            if (hud == null || PlayerPipHelper.isInPip(activity)) return;
            silentStart = false;
            syncHudEligibility();
            if (hud.isVisible() && hud.hideNow()) return;
            hud.interact();
            syncHudEligibility();
        });

        if (useTextureView) {
            textureView = new TextureView(activity);
            textureView.setFocusable(false);
            surface = null;
            videoSurface = textureView;
        } else {
            surface = new SurfaceView(activity);
            surface.setFocusable(false);
            textureView = null;
            videoSurface = surface;
        }
        root.addView(videoSurface, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        // Top HUD bar
        topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(16), dp(28), dp(16), dp(12));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xCC000000, 0x00000000}));
        topBar.setClickable(true);
        topBar.setOnClickListener(v -> touchHud());
        topBar.setFocusable(false);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(activity);
        titleView.setText(title == null ? "Media3 兼容播放" : title);
        titleView.setTextColor(0xFFF5F5F5);
        titleView.setTextSize(15);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleCol.addView(titleView);

        metaView = new TextView(activity);
        metaView.setText(useTextureView ? "Media3 防花屏 (TextureView)" : "Media3 兼容解码");
        metaView.setTextColor(0xFFB8B8B8);
        metaView.setTextSize(12);
        titleCol.addView(metaView);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        speedBtn = chipButton(SPEED_LABELS[speedIndex], false);
        speedBtn.setOnClickListener(v -> {
            speedIndex = (speedIndex + 1) % SPEEDS.length;
            if (player != null) player.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
            speedBtn.setText(SPEED_LABELS[speedIndex]);
            touchHud();
        });
        topBar.addView(speedBtn, chipMargin());

        ratioBtn = chipButton("适应", false);
        ratioBtn.setOnClickListener(v -> {
            fillScreen = !fillScreen;
            ratioBtn.setText(fillScreen ? "铺满" : "适应");
            applySurfaceSize();
            touchHud();
        });
        topBar.addView(ratioBtn, chipMargin());

        rotateBtn = chipButton(TvPlayerOrientation.buttonLabel(TvPlayerOrientation.isActivityLandscape(activity, root)), false);
        rotateBtn.setOnClickListener(v -> {
            boolean toPortrait = TvPlayerOrientation.toggle(activity, overlay, true);
            rotateBtn.setText(TvPlayerOrientation.buttonLabel(!toPortrait));
            rotateBtn.setContentDescription(TvPlayerOrientation.buttonDescription(!toPortrait));
            touchHud();
        });
        topBar.addView(rotateBtn, chipMargin());

        if (PlayerPipHelper.isSupported(activity)) {
            Button pipBtn = chipButton("小窗", false);
            pipBtn.setOnClickListener(v -> {
                if (host != null) host.onSoftEnterPip();
            });
            topBar.addView(pipBtn, chipMargin());
        }

        Button closeBtn = chipButton("返回", false);
        closeBtn.setOnClickListener(v -> close());
        topBar.addView(closeBtn, chipMargin());
        root.addView(topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom HUD bar
        bottomBar = new LinearLayout(activity);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(16), dp(12), dp(16), dp(22));
        bottomBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xD9000000, 0x00000000}));
        bottomBar.setClickable(true);
        bottomBar.setOnClickListener(v -> touchHud());
        bottomBar.setFocusable(false);

        LinearLayout seekRow = new LinearLayout(activity);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        seek = new SeekBar(activity);
        seek.setMax(1000);
        seek.setFocusable(true);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                if (status != null) {
                    status.setText(format(value) + " / " + (length > 0 ? format(length) : "--:--"));
                }
                if (!seeking) {
                    commitSeek(Math.max(0L, value));
                    touchHud();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                seeking = true;
                syncHudEligibility();
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                seeking = false;
                commitSeek(Math.max(0L, bar.getProgress()));
                touchHud();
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

        prevBtn = chipButton("上一集", false);
        prevBtn.setOnClickListener(v -> {
            SoftDecoder.Host h = host;
            if (h != null) h.onSoftMoveEpisode(-1);
        });
        actionRow.addView(prevBtn, chipMargin());

        Button rewBtn = chipButton("-10秒", false);
        rewBtn.setOnClickListener(v -> { seekBy(-10_000L); touchHud(); });
        actionRow.addView(rewBtn, chipMargin());

        toggle = chipButton("暂停", true);
        toggle.setOnClickListener(v -> { togglePlayPause(); touchHud(); });
        actionRow.addView(toggle, chipMargin());

        Button fwdBtn = chipButton("+10秒", false);
        fwdBtn.setOnClickListener(v -> { seekBy(10_000L); touchHud(); });
        actionRow.addView(fwdBtn, chipMargin());

        nextBtn = chipButton("下一集", false);
        nextBtn.setOnClickListener(v -> {
            SoftDecoder.Host h = host;
            if (h != null) h.onSoftMoveEpisode(1);
        });
        actionRow.addView(nextBtn, chipMargin());
        syncAdjacentButtons();
        HorizontalScrollView actionScroll = new HorizontalScrollView(activity);
        actionScroll.setHorizontalScrollBarEnabled(false);
        actionScroll.setFillViewport(true);
        actionScroll.setFocusable(false);
        actionScroll.setFocusableInTouchMode(false);
        actionScroll.addView(actionRow, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bottomBar.addView(actionScroll, arLp);

        root.addView(bottomBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        if (!BuildConfig.IS_TV) {
            PlayerFullscreen.installCutoutSafeInsets(root, (left, top, right, bottom) -> {
                if (topBar != null) {
                    topBar.setPadding(dp(16) + left, dp(14) + Math.max(dp(14), top), dp(16) + right, dp(12));
                }
                if (bottomBar != null) {
                    bottomBar.setPadding(dp(16) + left, dp(12), dp(16) + right, dp(14) + Math.max(dp(8), bottom));
                }
            });
        }

        overlay = root;
        ViewGroup parent = activity.findViewById(android.R.id.content);
        if (parent != null) {
            parent.addView(overlay, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (startHidden) overlay.requestFocus();
            else if (toggle != null) toggle.requestFocus();
            else overlay.requestFocus();
        }
        if (startHidden) hud.quiet();
        else hud.interact();
        syncHudEligibility();
    }

    private boolean handleOverlayKeyEvent(KeyEvent event) {
        if (event == null || ended) return false;
        int code = event.getKeyCode();
        int action = event.getAction();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return false;
        }
        if (code == swallowUpKeyCode) {
            if (action == KeyEvent.ACTION_UP) swallowUpKeyCode = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                togglePlayPause();
                wakeHudAndFocusToggle();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY) {
            if (action == KeyEvent.ACTION_DOWN) { setPlaying(true); touchHud(); }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (action == KeyEvent.ACTION_DOWN) { setPlaying(false); touchHud(); }
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND) {
            if (action == KeyEvent.ACTION_DOWN) {
                seekBy(code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ? 10_000L : -10_000L);
                wakeHudAndFocusToggle();
            }
            return true;
        }

        boolean hidden = hud != null && !hud.isVisible();
        if (hidden) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (action == KeyEvent.ACTION_DOWN) {
                    swallowUpKeyCode = code;
                    seekBy(code == KeyEvent.KEYCODE_DPAD_LEFT ? -10_000L : 10_000L);
                    wakeHudAndFocusToggle();
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    swallowUpKeyCode = code;
                    togglePlayPause();
                    wakeHudAndFocusToggle();
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_INFO || code == KeyEvent.KEYCODE_SETTINGS) {
                if (action == KeyEvent.ACTION_DOWN) {
                    swallowUpKeyCode = code;
                    wakeHudAndFocusToggle();
                }
                return true;
            }
            return false;
        }

        if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
            touchHud();
        }
        if (action == KeyEvent.ACTION_DOWN && overlay != null && overlay.isFocused()) {
            boolean dpad = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER;
            if (dpad && toggle != null) {
                swallowUpKeyCode = code;
                toggle.requestFocus();
                return true;
            }
        }
        return false;
    }

    private void wakeHudAndFocusToggle() {
        touchHud();
        if (toggle != null) toggle.requestFocus();
    }

    private void touchHud() {
        if (hud == null || ended || PlayerPipHelper.isInPip(activity)) return;
        silentStart = false;
        hud.interact();
        syncHudEligibility();
    }

    private void syncHudEligibility() {
        if (hud == null) return;
        if (PlayerPipHelper.isInPip(activity)) {
            hud.quiet();
            return;
        }
        boolean canHide = started && !ended && !seeking && player != null
            && player.getPlayWhenReady()
            && player.getPlaybackState() == Player.STATE_READY
            && player.isPlaying();
        if (silentStart) {
            if (canHide) {
                if (firstFrameRendered || player.getCurrentPosition() > 500L) {
                    silentStart = false;
                }
                hud.playback(true);
            } else if (seeking || (player != null && !player.getPlayWhenReady())) {
                silentStart = false;
                hud.playback(false);
            } else {
                hud.quiet();
            }
            return;
        }
        hud.playback(canHide);
    }

    public boolean hideHudIfVisible() {
        if (hud == null || ended) return false;
        syncHudEligibility();
        return hud.hideNow();
    }

    public void onPipModeChanged(boolean inPip) {
        if (hud == null || ended) return;
        if (inPip) {
            hud.quiet();
        } else {
            silentStart = false;
            hud.interact();
            syncHudEligibility();
        }
        applySurfaceSize();
    }

    private void updateDuration(long dur) {
        length = dur;
        if (seek != null) {
            seek.setMax((int) Math.min(Integer.MAX_VALUE, dur));
            seek.setKeyProgressIncrement((int) Math.max(5_000L, Math.min(15_000L, dur / 20L)));
        }
    }

    private void commitSeek(long target) {
        pendingSeekMs = 0L;
        lastKnownTimeMs = target;
        if (player != null) player.seekTo(target);
        flushProgress();
        syncHudEligibility();
    }

    private void refreshRotateLabel() {
        if (rotateBtn == null || activity == null) return;
        boolean land = TvPlayerOrientation.isActivityLandscape(activity, overlay);
        rotateBtn.setText(TvPlayerOrientation.buttonLabel(land));
        rotateBtn.setContentDescription(TvPlayerOrientation.buttonDescription(land));
    }

    public boolean isTextureMode() {
        return useTextureView;
    }

    private void applySurfaceSize() {
        if (videoSurface == null || overlay == null || videoW <= 0 || videoH <= 0) return;
        int cw = overlay.getWidth();
        int ch = overlay.getHeight();
        if (cw <= 0 || ch <= 0) return;
        int[] dims = PlayerGestures.computeSurfaceSize(cw, ch, videoW, videoH, videoSar, fillScreen ? 1 : 0);
        ViewGroup.LayoutParams lp = videoSurface.getLayoutParams();
        if (lp.width != dims[0] || lp.height != dims[1]) {
            lp.width = dims[0];
            lp.height = dims[1];
            videoSurface.setLayoutParams(lp);
        }
    }

    private void togglePlayPause() {
        if (player == null || ended) return;
        setPlaying(!player.getPlayWhenReady());
    }

    public boolean isPlaying() {
        return player != null && !ended && player.isPlaying();
    }

    public void setPlaying(boolean play) {
        if (player == null || ended) return;
        if (play) {
            player.play();
        } else {
            player.pause();
            flushProgress();
        }
        refreshToggle();
        syncHudEligibility();
    }

    public void seekTo(long positionMs) {
        if (player == null || ended) return;
        long target = Math.max(0L, length > 0 ? Math.min(length, positionMs) : positionMs);
        pendingSeekMs = 0L;
        lastKnownTimeMs = target;
        player.seekTo(target);
        refreshUi();
        syncHudEligibility();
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
        if (player == null || ended) return;
        long cur = Math.max(0L, player.getCurrentPosition());
        long target = Math.max(0L, cur + deltaMs);
        if (length > 0) target = Math.min(length, target);
        commitSeek(target);
        refreshUi();
    }

    private void startTicking() {
        stopTicking();
        tickTask = new Runnable() {
            @Override public void run() {
                if (ended || player == null) return;
                refreshUi();
                syncHudEligibility();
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
            updateDuration(dur);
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
            boolean willPlay = player.getPlayWhenReady() && !ended;
            toggle.setText(willPlay ? "暂停" : "播放");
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
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        applyChipStyle(bg, b, primary, false);
        b.setBackground(bg);
        b.setOnFocusChangeListener((v, hasFocus) -> applyChipStyle(bg, b, primary, hasFocus));
        return b;
    }

    private void applyChipStyle(GradientDrawable bg, Button b, boolean primary, boolean focused) {
        bg.setColor(primary ? (focused ? 0xFFF04837 : 0xFFD93B2B) : (focused ? 0xE6303842 : 0xB31E2228));
        bg.setStroke(dp(focused ? 2 : 1), focused ? 0xFFFFFFFF : (primary ? 0xFFE55343 : 0x44FFFFFF));
        b.setScaleX(focused ? 1.05f : 1.0f);
        b.setScaleY(focused ? 1.05f : 1.0f);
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
        stop();
        if (notified != null) notified.onSoftClosed();
    }

    private void releaseEngine() {
        trackSelector = null;
        try {
            if (player != null) {
                try {
                    if (textureView != null) player.clearVideoTextureView(textureView);
                    if (surface != null) player.clearVideoSurfaceView(surface);
                } catch (Throwable ignored) { }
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
