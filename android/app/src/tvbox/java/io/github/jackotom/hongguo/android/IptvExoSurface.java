package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.media.audiofx.LoudnessEnhancer;
import android.view.SurfaceView;
import android.view.View;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.drm.FrameworkMediaDrm;
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback;
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback;
import androidx.media3.exoplayer.drm.MediaDrmCallback;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;

/** Media3 ExoPlayer live IPTV playback surface for phone & TV WebView.
 *  Connects exclusively to IptvMediaProxy's local loopback endpoint (maintaining strict
 *  usesCleartextTraffic="false") and enables codec fallback + multi-audio selection so 4K
 *  HEVC Main 10, open-GOP H.264, AC3+AAC live HLS, and raw udpxy MPEG-TS streams render cleanly. */
@UnstableApi
final class IptvExoSurface implements IptvPlayerSurface {
    private static volatile OkHttpClient loopbackClient;

    private final Context appContext;
    private final SurfaceView surfaceView;
    private final ExoPlayer player;
    private final OkHttpDataSource.Factory loopbackDataSourceFactory;
    private Callbacks callbacks;
    private boolean notifiedPrepared;
    private boolean released;
    private boolean loudnessBoostEnabled;
    private LoudnessEnhancer loudnessEnhancer;
    private int loudnessSessionId;

    IptvExoSurface(Context context) {
        this.appContext = context.getApplicationContext();
        this.surfaceView = new SurfaceView(context);
        this.surfaceView.setFocusable(false);

        DefaultRenderersFactory renderers = new DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER);

        DefaultTrackSelector trackSelector = new DefaultTrackSelector(context);
        trackSelector.setParameters(
            trackSelector.buildUponParameters()
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setExceedAudioConstraintsIfNecessary(true)
                .setExceedVideoConstraintsIfNecessary(true)
        );

        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
            .setBufferDurationsMs(12_000, 30_000, 1_000, 2_000)
            .build();

        this.loopbackDataSourceFactory = new OkHttpDataSource.Factory(
                LoopbackCallFactory.wrap(loopbackHttpClient(), IptvMediaProxy::isActivePort))
            .setUserAgent(IptvStore.SUB_UA);
        DefaultMediaSourceFactory msFactory = new DefaultMediaSourceFactory(context)
            .setDataSourceFactory(this.loopbackDataSourceFactory);

        this.player = new ExoPlayer.Builder(context, renderers)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(msFactory)
            .build();
        this.player.setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT);
        this.player.setVideoSurfaceView(this.surfaceView);
        this.player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (released) return;
                Callbacks cb = callbacks;
                if (cb == null) return;
                if (state == Player.STATE_BUFFERING) {
                    cb.onBuffering(true);
                } else if (state == Player.STATE_READY) {
                    cb.onBuffering(false);
                    if (!notifiedPrepared) {
                        notifiedPrepared = true;
                        VideoSize vs = player.getVideoSize();
                        cb.onPrepared(vs.width, vs.height, vs.pixelWidthHeightRatio > 0f ? vs.pixelWidthHeightRatio : 1f);
                    }
                } else if (state == Player.STATE_ENDED) {
                    cb.onEnded();
                }
            }

            @Override public void onVideoSizeChanged(VideoSize vs) {
                if (released || vs == null || vs.width <= 0 || vs.height <= 0) return;
                Callbacks cb = callbacks;
                if (cb != null) {
                    cb.onVideoSize(vs.width, vs.height, vs.pixelWidthHeightRatio > 0f ? vs.pixelWidthHeightRatio : 1f);
                }
            }

            @Override public void onRenderedFirstFrame() {
                if (released) return;
                Callbacks cb = callbacks;
                if (cb != null) cb.onFirstFrame();
            }

            @Override public void onPlayerError(PlaybackException error) {
                if (released) return;
                Callbacks cb = callbacks;
                if (cb != null) cb.onError(describeError(error));
            }

            @Override public void onAudioSessionIdChanged(int audioSessionId) {
                if (!released) syncLoudnessEnhancer(audioSessionId);
            }
        });
    }

    private static OkHttpClient loopbackHttpClient() {
        OkHttpClient existing = loopbackClient;
        if (existing != null) return existing;
        synchronized (IptvExoSurface.class) {
            if (loopbackClient != null) return loopbackClient;
            loopbackClient = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .dns(hostname -> {
                    if ("localhost".equalsIgnoreCase(hostname) || "127.0.0.1".equals(hostname)) {
                        return Collections.singletonList(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
                    }
                    throw new UnknownHostException("IPTV 播放器仅允许访问本机代理");
                })
                .build();
            return loopbackClient;
        }
    }

    private static String describeError(PlaybackException error) {
        if (error == null) return "直播流解码或连接失败";
        int code = error.errorCode;
        if (code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                || code == PlaybackException.ERROR_CODE_DECODING_FAILED
                || code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) {
            return "当前设备暂不支持该频道视频编码";
        }
        if (code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                || code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                || code == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
            return "直播流连接失败或已失效";
        }
        return "直播流解码或连接失败";
    }

    @Override public View view() { return surfaceView; }

    @Override public boolean usesExplicitSurfaceSizing() { return true; }

    @Override public void setCallbacks(Callbacks callbacks) { this.callbacks = callbacks; }

    @Override public void open(String playbackUrl, boolean isHls) {
        open(playbackUrl, isHls, false, null);
    }

    @Override public void open(String playbackUrl, boolean isHls, boolean isMpd, IptvParser.Line line) {
        if (released || playbackUrl == null || playbackUrl.isEmpty()) return;
        notifiedPrepared = false;
        MediaItem.Builder item = new MediaItem.Builder().setUri(playbackUrl);
        if (isMpd) {
            item.setMimeType(MimeTypes.APPLICATION_MPD);
        } else if (isHls) {
            item.setMimeType(MimeTypes.APPLICATION_M3U8);
        }
        MediaItem mediaItem = item.build();
        player.stop();
        player.clearMediaItems();

        DrmSessionManager drmMgr = buildDrmSessionManager(line);
        if (drmMgr != null) {
            MediaSource drmSource = new DefaultMediaSourceFactory(appContext)
                .setDataSourceFactory(loopbackDataSourceFactory)
                .setDrmSessionManagerProvider(unused -> drmMgr)
                .createMediaSource(mediaItem);
            player.setMediaSource(drmSource);
        } else {
            player.setMediaItem(mediaItem);
        }
        player.setPlayWhenReady(true);
        player.prepare();
    }

    private static DrmSessionManager buildDrmSessionManager(IptvParser.Line line) {
        if (line == null || !line.hasDrm()) return null;
        try {
            boolean isWidevine = IptvDrmHelper.DRM_WIDEVINE.equals(line.drmType);
            UUID uuid = isWidevine ? C.WIDEVINE_UUID : C.CLEARKEY_UUID;
            MediaDrmCallback callback;
            if (!isWidevine && !IptvDrmHelper.isLicenseServerUrl(line.drmKey)) {
                callback = new LocalMediaDrmCallback(line.drmKey.getBytes(StandardCharsets.UTF_8));
            } else {
                String ua = line.userAgent.isEmpty() ? IptvStore.SUB_UA : line.userAgent;
                OkHttpDataSource.Factory licenseDs = new OkHttpDataSource.Factory(IptvMediaProxy.liveHttpClient())
                    .setUserAgent(ua);
                HttpMediaDrmCallback httpCb = new HttpMediaDrmCallback(line.drmKey, licenseDs);
                if (!line.referer.isEmpty()) httpCb.setKeyRequestProperty("Referer", line.referer);
                for (Map.Entry<String, String> h : line.drmLicenseHeaders.entrySet()) {
                    httpCb.setKeyRequestProperty(h.getKey(), h.getValue());
                }
                callback = httpCb;
            }
            return new DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(uuid, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .setMultiSession(isWidevine)
                .build(callback);
        } catch (Exception ignored) {
            return null;
        }
    }

    @Override public void start() {
        if (!released) player.setPlayWhenReady(true);
    }

    @Override public void pause() {
        if (!released) player.setPlayWhenReady(false);
    }

    @Override public void stop() {
        if (!released) {
            notifiedPrepared = false;
            player.stop();
            player.clearMediaItems();
        }
    }

    @Override public void release() {
        if (released) return;
        released = true;
        callbacks = null;
        releaseLoudnessEnhancer();
        try { player.clearVideoSurfaceView(surfaceView); } catch (Exception ignored) {}
        try { player.release(); } catch (Exception ignored) {}
    }

    @Override public void setLoudnessBoost(boolean enabled) {
        if (released) return;
        loudnessBoostEnabled = enabled;
        syncLoudnessEnhancer(player.getAudioSessionId());
    }

    private void syncLoudnessEnhancer(int sessionId) {
        if (!loudnessBoostEnabled || sessionId <= 0 || sessionId == C.AUDIO_SESSION_ID_UNSET) {
            releaseLoudnessEnhancer();
            return;
        }
        try {
            if (loudnessEnhancer != null && loudnessSessionId != sessionId) {
                releaseLoudnessEnhancer();
            }
            if (loudnessEnhancer == null) {
                loudnessEnhancer = new LoudnessEnhancer(sessionId);
                loudnessSessionId = sessionId;
            }
            // +600 mB (+6 dB) broadcast loudness normalization for quiet IPTV streams
            loudnessEnhancer.setTargetGain(600);
            loudnessEnhancer.setEnabled(true);
        } catch (Throwable ignored) {
            // Gracefully ignore vendor DSPs that do not implement LoudnessEnhancer
            releaseLoudnessEnhancer();
        }
    }

    private void releaseLoudnessEnhancer() {
        if (loudnessEnhancer != null) {
            try { loudnessEnhancer.setEnabled(false); } catch (Throwable ignored) {}
            try { loudnessEnhancer.release(); } catch (Throwable ignored) {}
            loudnessEnhancer = null;
        }
        loudnessSessionId = 0;
    }

    @Override public boolean isPlaying() {
        return !released && player.getPlayWhenReady() && player.getPlaybackState() == Player.STATE_READY;
    }

    @Override public long currentPositionMs() {
        if (released) return 0L;
        return Math.max(0L, player.getCurrentPosition());
    }

    @Override public long durationMs() {
        if (released) return 0L;
        long d = player.getDuration();
        return d == C.TIME_UNSET || d < 0L ? 0L : d;
    }

    @Override public void seekTo(long positionMs) {
        if (released) return;
        player.seekTo(Math.max(0L, positionMs));
    }

    @Override public List<AudioTrackOption> audioTracks() {
        if (released) return Collections.emptyList();
        Tracks tracks = player.getCurrentTracks();
        List<Tracks.Group> groups = tracks.getGroups();
        List<AudioTrackOption> out = new ArrayList<>();
        int seq = 1;
        for (int gi = 0; gi < groups.size(); gi++) {
            Tracks.Group g = groups.get(gi);
            if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int ti = 0; ti < g.length; ti++) {
                Format f = g.getTrackFormat(ti);
                StringBuilder label = new StringBuilder();
                if (f.label != null && !f.label.isEmpty()) label.append(f.label);
                else if (f.language != null && !f.language.isEmpty() && !"und".equalsIgnoreCase(f.language)) label.append(f.language);
                else label.append("音轨 ").append(seq);
                if (f.sampleMimeType != null) {
                    String codec = f.sampleMimeType.replace("audio/", "").toUpperCase(java.util.Locale.ROOT);
                    if (!codec.isEmpty()) label.append(" · ").append(codec);
                }
                if (f.channelCount > 0) label.append(" · ").append(f.channelCount).append("ch");
                out.add(new AudioTrackOption(gi, ti, label.toString(), g.isTrackSelected(ti)));
                seq++;
            }
        }
        return out;
    }

    @Override public boolean selectAudioTrack(int groupIndex, int trackIndex) {
        if (released) return false;
        List<Tracks.Group> groups = player.getCurrentTracks().getGroups();
        if (groupIndex < 0 || groupIndex >= groups.size()) return false;
        Tracks.Group g = groups.get(groupIndex);
        if (g.getType() != C.TRACK_TYPE_AUDIO || trackIndex < 0 || trackIndex >= g.length) return false;
        TrackGroup tg = g.getMediaTrackGroup();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(new TrackSelectionOverride(tg, trackIndex))
            .build());
        return true;
    }
}
