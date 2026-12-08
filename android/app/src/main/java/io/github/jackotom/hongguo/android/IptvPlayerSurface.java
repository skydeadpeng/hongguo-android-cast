package io.github.jackotom.hongguo.android;

import android.view.View;
import java.util.Collections;
import java.util.List;

/** Playback surface abstraction for IptvPlayerActivity so phone & TV WebView use Media3 ExoPlayer
 *  (fixing 4K HEVC Main 10, AC3+AAC multi-audio, open-GOP live HLS/TS) with zero APK bloat, while
 *  tvNative keeps a lightweight VideoView fallback without pulling Media3 dependencies. */
interface IptvPlayerSurface {
    final class AudioTrackOption {
        final int groupIndex;
        final int trackIndex;
        final String label;
        final boolean selected;

        AudioTrackOption(int groupIndex, int trackIndex, String label, boolean selected) {
            this.groupIndex = groupIndex;
            this.trackIndex = trackIndex;
            this.label = label == null ? "" : label;
            this.selected = selected;
        }
    }

    interface Callbacks {
        void onPrepared(int width, int height, float pixelRatio);
        void onVideoSize(int width, int height, float pixelRatio);
        void onBuffering(boolean buffering);
        void onFirstFrame();
        void onError(String reason);
        void onEnded();
    }

    View view();
    boolean usesExplicitSurfaceSizing();
    void setCallbacks(Callbacks callbacks);
    void open(String playbackUrl, boolean isHls);
    default void open(String playbackUrl, boolean isHls, boolean isMpd, IptvParser.Line line) {
        open(playbackUrl, isHls);
    }
    void start();
    void pause();
    void stop();
    void release();
    boolean isPlaying();
    default long currentPositionMs() { return 0L; }
    default long durationMs() { return 0L; }
    default void seekTo(long positionMs) { }
    default List<AudioTrackOption> audioTracks() { return Collections.emptyList(); }
    default boolean selectAudioTrack(int groupIndex, int trackIndex) { return false; }
    default void setLoudnessBoost(boolean enabled) { }
}
