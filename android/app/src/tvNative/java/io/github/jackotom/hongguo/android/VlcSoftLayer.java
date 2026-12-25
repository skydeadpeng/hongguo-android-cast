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
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Locale;
import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaPlayer;
import org.videolan.libvlc.util.VLCVideoLayout;

/** Built-in software decoder layer: libVLC decodes in software what the device's hardware
 *  cannot (H.265/ByteVC2 on Android 5.0–7.1 TVs and boxes). Owns a full-screen overlay with
 *  PlayerHud 4s auto-hide, TV D-pad focus containment, speed/aspect controls, and full
 *  SoftDecoder reflection parity; PlayerActivity keeps episode queue and progress persistence. */
public final class VlcSoftLayer {
    private static final float[] SPEEDS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f};
    private static final String[] SPEED_LABELS = {"0.5x", "0.75x", "1.0x", "1.25x", "1.5x", "2.0x", "3.0x"};

    private LibVLC engine;
    private MediaPlayer player;
    private Activity activity;
    private SoftDecoder.Host host;
    private FrameLayout overlay;
    private VLCVideoLayout videoLayout;
    private SurfaceView surface;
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
    private final Handler main = new Handler(Looper.getMainLooper());
    private long length = -1L;
    private long pendingSeekMs;
    private long lastKnownTimeMs;
    private boolean seeking;
    private boolean ended;
    private boolean started;
    private boolean silentStart;
    private boolean vlcPlaying;
    private boolean userPaused;
    private boolean fillScreen;
    private int speedIndex = 2;
    private int swallowUpKeyCode = KeyEvent.KEYCODE_UNKNOWN;
    private long lastReport;
    private Runnable watchdog;
    private View.OnLayoutChangeListener surfaceLayoutListener;

    /** Builds the overlay and starts playback. Returns false (and cleans up) when libVLC cannot start. */
    public boolean start(SoftDecoder.Host host, Activity activity, Uri uri, String userAgent, String referer, long startAtMs, String title) {
        return start(host, activity, uri, userAgent, referer, startAtMs, title, false);
    }

    public boolean start(SoftDecoder.Host host, Activity activity, Uri uri, String userAgent, String referer, long startAtMs, String title, boolean startHidden) {
        if (host == null || activity == null || uri == null) return false;
        this.host = host;
        this.activity = activity;
        this.silentStart = startHidden;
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

        // Software-decoding 1080P on a weak CPU can take very long to show the first frame; if
        // nothing starts within 30s, fail so the player lowers the quality and retries.
        watchdog = () -> {
            if (!started && !ended) {
                ended = true;
                silentStart = false;
                syncHudEligibility();
                host.onSoftFailed("内置软解起播等待超时，请稍后重试");
            }
        };
        main.postDelayed(watchdog, 30_000L);
        try {
            this.boundUa = userAgent == null ? "" : userAgent;
            this.boundReferer = referer == null ? "" : referer;
            ArrayList<String> args = new ArrayList<>();
            args.add("--no-video-title-show");
            args.add("--audio-time-stretch");
            // Keep CPU software HEVC playback smooth on weak Android 5–9 TV SoCs without dropping
            // every frame into a black screen (avoid aggressive --skip-frames).
            args.add("--avcodec-skiploopfilter=1");
            args.add("--avcodec-fast");
            args.add("--drop-late-frames");
            if (!boundUa.isEmpty()) args.add("--http-user-agent=" + boundUa);
            if (!boundReferer.isEmpty()) args.add("--http-referrer=" + boundReferer);
            engine = new LibVLC(activity.getApplicationContext(), args);
            player = new MediaPlayer(engine);
        } catch (Throwable error) {
            releaseEngine();
            return false;
        }

        buildOverlay(title, startHidden);

        try {
            Media media = new Media(engine, uri);
            media.setHWDecoderEnabled(false, false); // software decode by design: hardware HEVC is what's missing here
            player.setMedia(media);
            media.release();
            // libVLC dispatches events on its own thread; marshal all state & UI updates onto main.
            player.setEventListener(event -> main.post(() -> {
                if (ended || player == null) return;
                switch (event.type) {
                    case MediaPlayer.Event.EndReached: {
                        ended = true;
                        vlcPlaying = false;
                        cancelWatchdog();
                        if (hud != null) hud.quiet();
                        long finalPos = length > 0 ? length : Math.max(lastKnownTimeMs, Math.max(0L, player.getTime()));
                        host.onSoftProgress(finalPos, Math.max(0L, length));
                        host.onSoftEnded();
                        break;
                    }
                    case MediaPlayer.Event.EncounteredError:
                        ended = true;
                        silentStart = false;
                        vlcPlaying = false;
                        cancelWatchdog();
                        if (hud != null) hud.suspend();
                        host.onSoftFailed("内置软解播放该分集未成功");
                        break;
                    case MediaPlayer.Event.LengthChanged:
                        length = event.getLengthChanged();
                        if (length > 0 && seek != null) {
                            seek.setMax((int) Math.min(Integer.MAX_VALUE, length));
                            seek.setKeyProgressIncrement((int) Math.max(5_000L, Math.min(15_000L, length / 20L)));
                        }
                        applyPendingSeek();
                        refreshTime();
                        break;
                    case MediaPlayer.Event.TimeChanged: {
                        if (!started) {
                            started = true;
                            cancelWatchdog();
                        }
                        if (!userPaused) {
                            vlcPlaying = true;
                        }
                        long nowTime = Math.max(0L, player.getTime());
                        if (pendingSeekMs > 0 && nowTime >= pendingSeekMs - 1500L) pendingSeekMs = 0L;
                        if (nowTime > 0L || pendingSeekMs == 0L) lastKnownTimeMs = nowTime;
                        if (!seeking && seek != null) {
                            if (length > 0) seek.setMax((int) Math.min(Integer.MAX_VALUE, length));
                            seek.setProgress((int) Math.min(Integer.MAX_VALUE, nowTime));
                            refreshTime();
                        }
                        syncHudEligibility();
                        if (length > 0 && System.currentTimeMillis() - lastReport >= 5000L) {
                            lastReport = System.currentTimeMillis();
                            host.onSoftProgress(lastKnownTimeMs, length);
                        }
                        break;
                    }
                    case MediaPlayer.Event.Playing:
                        if (!started) {
                            started = true;
                            cancelWatchdog();
                        }
                        vlcPlaying = true;
                        userPaused = false;
                        applyPendingSeek();
                        if (speedIndex >= 0 && speedIndex < SPEEDS.length && SPEEDS[speedIndex] != 1.0f) {
                            try { player.setRate(SPEEDS[speedIndex]); } catch (Throwable ignored) {}
                        }
                        refreshToggle();
                        syncHudEligibility();
                        break;
                    case MediaPlayer.Event.Paused:
                        silentStart = false;
                        vlcPlaying = false;
                        flushProgress();
                        refreshToggle();
                        syncHudEligibility();
                        break;
                    case MediaPlayer.Event.Stopped:
                        vlcPlaying = false;
                        refreshToggle();
                        syncHudEligibility();
                        break;
                    default:
                        break;
                }
            }));
            // Attach VLCVideoLayout BEFORE adding overlay to android.R.id.content so VideoHelper
            // inflates the SurfaceView, receives OnNewVideoLayoutListener callbacks, supports
            // setVideoScale(), and lets us mark setZOrderMediaOverlay(true) before surfaceCreated().
            player.attachViews(videoLayout, null, false, false);
            surface = findSurfaceView(videoLayout);
            if (surface != null) {
                surface.setFocusable(false);
                try { surface.setZOrderMediaOverlay(true); } catch (Throwable ignored) { }
            }
            attachOverlayToWindow(startHidden);
            if (videoLayout != null) {
                surfaceLayoutListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    int w = right - left, h = bottom - top;
                    if (w > 0 && h > 0 && (w != oldRight - oldLeft || h != oldBottom - oldTop)) {
                        syncWindowSize(w, h);
                        refreshRotateLabel();
                    }
                };
                videoLayout.addOnLayoutChangeListener(surfaceLayoutListener);
            }
            player.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT);
            player.play();
            return true;
        } catch (Throwable error) {
            host.onSoftFailed("内置软解启动未成功");
            stop();
            return false;
        }
    }

    /** Reuses the warm LibVLC engine, SurfaceView, and HUD overlay across episode switches. */
    public boolean switchMedia(Uri uri, String userAgent, String referer, long startAtMs, String title, boolean startHidden) {
        if (engine == null || player == null || overlay == null || activity == null || host == null || uri == null) return false;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            String ua = userAgent == null ? "" : userAgent;
            String ref = referer == null ? "" : referer;
            if (!ua.equals(boundUa) || !ref.equals(boundReferer)) return false;
        }
        cancelWatchdog();
        this.ended = false;
        this.started = false;
        this.vlcPlaying = false;
        this.userPaused = false;
        this.seeking = false;
        this.length = -1L;
        this.silentStart = startHidden;
        this.pendingSeekMs = Math.max(0L, startAtMs);
        this.lastKnownTimeMs = this.pendingSeekMs;
        this.lastReport = 0L;
        if (titleView != null) titleView.setText(title == null ? "内置软解播放" : title);
        if (seek != null) { seek.setMax(1000); seek.setProgress(0); }
        if (status != null) status.setText("00:00 / --:--");
        syncAdjacentButtons();

        watchdog = () -> {
            if (!started && !ended) {
                ended = true;
                silentStart = false;
                syncHudEligibility();
                if (host != null) host.onSoftFailed("内置软解起播等待超时，请稍后重试");
            }
        };
        main.postDelayed(watchdog, 30_000L);

        try {
            Media media = new Media(engine, uri);
            media.setHWDecoderEnabled(false, false);
            player.setMedia(media);
            media.release();
            player.play();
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

    private void applyPendingSeek() {
        if (player == null || pendingSeekMs <= 0L) return;
        if (length > 0L && pendingSeekMs >= length - 1500L) {
            pendingSeekMs = 0L;
            return;
        }
        try {
            player.setTime(pendingSeekMs);
            lastKnownTimeMs = pendingSeekMs;
            if (started) pendingSeekMs = 0L;
        } catch (Throwable ignored) { }
    }

    /** Reports the latest safe playback position before pause/exit/teardown. */
    public void flushProgress() {
        SoftDecoder.Host currentHost = host;
        if (ended || currentHost == null) return;
        long pos = lastKnownTimeMs;
        try {
            if (player != null) {
                long raw = player.getTime();
                if (raw > 0L && (pendingSeekMs == 0L || raw >= pendingSeekMs - 1500L)) pos = raw;
            }
        } catch (Throwable ignored) { }
        if (pendingSeekMs > 0L && pos <= 0L) pos = pendingSeekMs;
        lastKnownTimeMs = Math.max(0L, pos);
        lastReport = System.currentTimeMillis();
        currentHost.onSoftProgress(lastKnownTimeMs, Math.max(0L, length));
    }

    private void syncWindowSize(int width, int height) {
        if (ended || player == null || width <= 0 || height <= 0) return;
        try {
            player.setVideoScale(fillScreen ? MediaPlayer.ScaleType.SURFACE_FIT_SCREEN : MediaPlayer.ScaleType.SURFACE_BEST_FIT);
            player.updateVideoSurfaces();
        } catch (Throwable ignored) { }
    }

    private static SurfaceView findSurfaceView(View root) {
        if (root instanceof SurfaceView) return (SurfaceView) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                SurfaceView found = findSurfaceView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void attachOverlayToWindow(boolean startHidden) {
        if (activity == null || overlay == null) return;
        ViewGroup parent = (ViewGroup) activity.findViewById(android.R.id.content);
        if (parent != null && overlay.getParent() == null) {
            parent.addView(overlay, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (startHidden) overlay.requestFocus();
            else if (toggle != null) toggle.requestFocus();
            else overlay.requestFocus();
        }
    }

    private void refreshRotateLabel() {
        if (rotateBtn == null || activity == null) return;
        boolean land = TvPlayerOrientation.isActivityLandscape(activity, overlay);
        rotateBtn.setText(TvPlayerOrientation.buttonLabel(land));
        rotateBtn.setContentDescription(TvPlayerOrientation.buttonDescription(land));
    }

    /** Removes the overlay and frees the decoder off the UI thread so a saturated CPU decode
     *  thread on weak TVs cannot ANR Back/exit/switch. Safe to call twice. */
    public void stop() {
        if (!ended) flushProgress();
        ended = true;
        vlcPlaying = false;
        if (hud != null) hud.destroy();
        if (videoLayout != null && surfaceLayoutListener != null) {
            try { videoLayout.removeOnLayoutChangeListener(surfaceLayoutListener); } catch (Throwable ignored) { }
            surfaceLayoutListener = null;
        }
        cancelWatchdog();
        final MediaPlayer doomedPlayer = player;
        final LibVLC doomedEngine = engine;
        player = null;
        engine = null;
        videoLayout = null;
        surface = null;
        if (doomedPlayer != null) {
            try { doomedPlayer.setEventListener(null); } catch (Throwable ignored) { }
            try { doomedPlayer.detachViews(); } catch (Throwable ignored) { }
        }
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
        if (doomedPlayer != null || doomedEngine != null) {
            Thread cleanup = new Thread(() -> {
                try { if (doomedPlayer != null) doomedPlayer.stop(); } catch (Throwable ignored) { }
                try { if (doomedPlayer != null) doomedPlayer.release(); } catch (Throwable ignored) { }
                try { if (doomedEngine != null) doomedEngine.release(); } catch (Throwable ignored) { }
            }, "hongguo-vlc-release");
            cleanup.setDaemon(true);
            cleanup.start();
        }
    }

    private void cancelWatchdog() {
        if (watchdog != null) {
            main.removeCallbacks(watchdog);
            watchdog = null;
        }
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
        root.setOnClickListener(v -> {
            if (hud == null) return;
            silentStart = false;
            syncHudEligibility();
            if (hud.isVisible() && hud.hideNow()) return;
            hud.interact();
            syncHudEligibility();
        });

        videoLayout = new VLCVideoLayout(activity);
        videoLayout.setFocusable(false);
        root.addView(videoLayout, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top HUD bar
        topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(16), dp(24), dp(16), dp(12));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xCC000000, 0x00000000}));
        topBar.setClickable(true);
        topBar.setOnClickListener(v -> touchHud());
        topBar.setFocusable(false);

        LinearLayout titleCol = new LinearLayout(activity);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(activity);
        titleView.setText(title == null ? "内置软解播放" : title);
        titleView.setTextColor(0xFFF5F5F5);
        titleView.setTextSize(15);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleCol.addView(titleView);

        metaView = new TextView(activity);
        metaView.setText("内置软解 (libVLC)");
        metaView.setTextColor(0xFFB8B8B8);
        metaView.setTextSize(12);
        titleCol.addView(metaView);
        topBar.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        speedBtn = chipButton(SPEED_LABELS[speedIndex], false);
        speedBtn.setOnClickListener(v -> {
            speedIndex = (speedIndex + 1) % SPEEDS.length;
            if (player != null) {
                try { player.setRate(SPEEDS[speedIndex]); } catch (Throwable ignored) {}
            }
            speedBtn.setText(SPEED_LABELS[speedIndex]);
            touchHud();
        });
        topBar.addView(speedBtn, chipMargin());

        ratioBtn = chipButton("适应", false);
        ratioBtn.setOnClickListener(v -> {
            fillScreen = !fillScreen;
            ratioBtn.setText(fillScreen ? "铺满" : "适应");
            if (player != null) {
                try {
                    player.setVideoScale(fillScreen ? MediaPlayer.ScaleType.SURFACE_FIT_SCREEN : MediaPlayer.ScaleType.SURFACE_BEST_FIT);
                } catch (Throwable ignored) {}
            }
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

        Button closeBtn = chipButton("关闭", false);
        closeBtn.setOnClickListener(v -> close());
        topBar.addView(closeBtn, chipMargin());
        root.addView(topBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom HUD bar
        bottomBar = new LinearLayout(activity);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setPadding(dp(16), dp(12), dp(16), dp(20));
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
                // TV D-pad Left/Right on focused SeekBar triggers onProgressChanged without touch tracking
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

        overlay = root;
        refreshTime();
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
        if (hud == null || ended) return;
        silentStart = false;
        hud.interact();
        syncHudEligibility();
    }

    private void syncHudEligibility() {
        if (hud == null) return;
        boolean canHide = started && !ended && !seeking && !userPaused && vlcPlaying;
        if (silentStart) {
            if (canHide) {
                if (lastKnownTimeMs > 500L) {
                    silentStart = false;
                }
                hud.playback(true);
            } else if (userPaused || seeking) {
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

    private void togglePlayPause() {
        if (player == null || ended) return;
        boolean currentlyPlaying = !userPaused && (vlcPlaying || safeIsPlaying());
        setPlaying(!currentlyPlaying);
    }

    private boolean safeIsPlaying() {
        try { return player != null && player.isPlaying(); }
        catch (Throwable ignored) { return false; }
    }

    public boolean isPlaying() {
        return !ended && !userPaused && (vlcPlaying || safeIsPlaying());
    }

    public void setPlaying(boolean play) {
        if (player == null || ended) return;
        if (play) {
            userPaused = false;
            vlcPlaying = true;
            try { player.play(); } catch (Throwable ignored) {}
        } else {
            userPaused = true;
            vlcPlaying = false;
            try { if (player.isPlaying()) player.pause(); } catch (Throwable ignored) {}
            flushProgress();
        }
        refreshToggle();
        syncHudEligibility();
    }

    public void seekTo(long positionMs) {
        if (player == null || ended) return;
        long target = Math.max(0L, length > 0 ? Math.min(length, positionMs) : positionMs);
        commitSeek(target);
    }

    public long currentPositionMs() {
        if (player == null) return Math.max(0L, lastKnownTimeMs);
        try {
            long raw = player.getTime();
            return Math.max(0L, raw > 0L ? raw : lastKnownTimeMs);
        } catch (Throwable ignored) {
            return Math.max(0L, lastKnownTimeMs);
        }
    }

    public long durationMs() {
        return Math.max(0L, length);
    }

    public void setVolume(float volume) {
        if (player == null || ended) return;
        try {
            float clamped = Math.max(0f, Math.min(1f, Float.isFinite(volume) ? volume : 1f));
            player.setVolume(Math.round(clamped * 100f));
        } catch (Throwable ignored) {}
    }

    public float playbackSpeed() {
        return (speedIndex >= 0 && speedIndex < SPEEDS.length) ? SPEEDS[speedIndex] : 1f;
    }

    private void commitSeek(long targetMs) {
        pendingSeekMs = 0L;
        lastKnownTimeMs = targetMs;
        if (player != null) {
            try { player.setTime(targetMs); } catch (Throwable ignored) {}
        }
        if (seek != null && length > 0) {
            seek.setProgress((int) Math.min(Integer.MAX_VALUE, targetMs));
        }
        refreshTime();
        flushProgress();
    }

    private void seekBy(long deltaMs) {
        if (player == null || ended) return;
        long cur = currentPositionMs();
        long target = Math.max(0L, cur + deltaMs);
        if (length > 0) target = Math.min(length, target);
        commitSeek(target);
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

    private void refreshToggle() {
        if (toggle == null) return;
        boolean playingNow = isPlaying();
        activity.runOnUiThread(() -> toggle.setText(playingNow ? "暂停" : "继续"));
    }

    private void refreshTime() {
        if (status == null) return;
        long position = currentPositionMs();
        activity.runOnUiThread(() -> status.setText(format(position) + " / " + (length > 0 ? format(length) : "--:--")));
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
        return (int) (value * activity.getResources().getDisplayMetrics().density + 0.5f);
    }

    private void close() {
        SoftDecoder.Host notified = host;
        stop();
        if (notified != null) notified.onSoftClosed();
    }

    private void releaseEngine() {
        try { if (player != null) { player.release(); player = null; } } catch (Throwable ignored) { }
        try { if (engine != null) { engine.release(); engine = null; } } catch (Throwable ignored) { }
    }
}
