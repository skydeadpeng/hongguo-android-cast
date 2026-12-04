package io.github.jackotom.hongguo.android;

import android.content.Context;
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
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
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

    private final SurfaceView surfaceView;
    private final ExoPlayer player;
    private Callbacks callbacks;
    private boolean notifiedPrepared;
    private boolean released;

    IptvExoSurface(Context context) {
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

        OkHttpDataSource.Factory httpFactory = new OkHttpDataSource.Factory(loopbackHttpClient())
            .setUserAgent(IptvStore.SUB_UA);
        DefaultMediaSourceFactory msFactory = new DefaultMediaSourceFactory(context)
            .setDataSourceFactory(httpFactory);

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
        if (released || playbackUrl == null || playbackUrl.isEmpty()) return;
        notifiedPrepared = false;
        MediaItem.Builder item = new MediaItem.Builder().setUri(playbackUrl);
        if (isHls) {
            item.setMimeType(MimeTypes.APPLICATION_M3U8);
        }
        player.stop();
        player.clearMediaItems();
        player.setMediaItem(item.build());
        player.setPlayWhenReady(true);
        player.prepare();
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
        try { player.clearVideoSurfaceView(surfaceView); } catch (Exception ignored) {}
        try { player.release(); } catch (Exception ignored) {}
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
