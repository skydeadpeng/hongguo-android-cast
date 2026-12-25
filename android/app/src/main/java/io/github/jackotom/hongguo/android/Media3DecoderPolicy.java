package io.github.jackotom.hongguo.android;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** Pure-Java playback decoder policy and runtime guards shared between HardwareCodecGuard
 *  and Media3VodLayer / Media3PlaybackRenderers. Keeps all decision logic unit-testable
 *  without Android framework or Media3 runtime dependencies. */
final class Media3DecoderPolicy {
    static final long LOW_RAM_LIMIT_BYTES = 1536L * 1024L * 1024L;
    static final int LOW_RAM_MAX_SHORT_EDGE = 720;
    static final int LOW_RAM_MAX_LONG_EDGE = 1280;
    static final long LATE_INPUT_DROP_THRESHOLD_US = 50_000L;
    static final long LEGACY_AUDIO_MIN_PCM_BUFFER_US = 650_000L;

    private Media3DecoderPolicy() {}

    /** Orders video decoders:
     *  1. Non-software decoders that formally support the format (hardwareAccelerated first);
     *  2. Non-software decoders that satisfy compatible hardware relaxation (e.g. HEVC Main@L6.2);
     *  3. Software-only decoders last.
     *  Preserves relative order within each bucket. */
    static <T> List<T> orderVideoDecoders(
            List<T> candidates,
            Predicate<T> softwareOnly,
            Predicate<T> hardwareAccelerated,
            Predicate<T> supportsFormat,
            Predicate<T> supportsCompatibleHardware) {
        List<T> software = new ArrayList<>();
        List<T> supportedHw = new ArrayList<>();
        List<T> supportedOther = new ArrayList<>();
        List<T> compatHw = new ArrayList<>();
        List<T> compatOther = new ArrayList<>();
        if (candidates == null) return new ArrayList<>();
        for (T candidate : candidates) {
            if (candidate == null) continue;
            if (softwareOnly.test(candidate)) {
                software.add(candidate);
                continue;
            }
            boolean hw = hardwareAccelerated.test(candidate);
            if (supportsFormat.test(candidate)) {
                if (hw) supportedHw.add(candidate);
                else supportedOther.add(candidate);
            } else if (supportsCompatibleHardware != null && supportsCompatibleHardware.test(candidate)) {
                if (hw) compatHw.add(candidate);
                else compatOther.add(candidate);
            }
        }
        List<T> ordered = new ArrayList<>(candidates.size());
        ordered.addAll(supportedHw);
        ordered.addAll(supportedOther);
        ordered.addAll(compatHw);
        ordered.addAll(compatOther);
        ordered.addAll(software);
        return ordered;
    }

    /** Hongguo HEVC streams routinely declare Main@L6.2 (level=186) even for SDR 720p/1080p 30fps
     *  video. Relax that overstated level check when the coded dimensions, frame rate, and
     *  hardware decoder's profile/size/rate capabilities are within 1080p@30fps bounds. */
    static boolean shouldRelaxHevcLevel(
            String mimeType,
            boolean isMainProfile,
            boolean isLevel62,
            int width,
            int height,
            float frameRate) {
        if (mimeType == null || !"video/hevc".equals(mimeType.toLowerCase(Locale.ROOT))) return false;
        if (!isMainProfile || !isLevel62) return false;
        if (width <= 0 || height <= 0) return false;
        int shortEdge = Math.min(width, height);
        int longEdge = Math.max(width, height);
        if (shortEdge > 1080 || longEdge > 1920) return false;
        return frameRate <= 30f;
    }

    /** Effective frame rate used when checking hardware decoder rate capabilities:
     *  missing/non-positive container frame rate is conservatively treated as 30fps. */
    static double effectiveHevcCheckFrameRate(float frameRate) {
        return frameRate > 0f && Float.isFinite(frameRate) ? frameRate : 30.0;
    }

    /** 32-bit TVs/boxes with <= 1.5 GB RAM or Android low-RAM flag should cap automatic quality
     *  at 720p before codec allocation to prevent OMX OOM and frame drops. */
    static boolean isLowRamConstrained(boolean is32Bit, boolean isLowRamDevice, long totalMemBytes) {
        return is32Bit && (isLowRamDevice || (totalMemBytes > 0L && totalMemBytes <= LOW_RAM_LIMIT_BYTES));
    }

    static boolean isWithinLowRamCap(int width, int height) {
        if (width <= 0 || height <= 0) return true;
        return Math.min(width, height) <= LOW_RAM_MAX_SHORT_EDGE
            && Math.max(width, height) <= LOW_RAM_MAX_LONG_EDGE;
    }

    /** Per-episode software-only retry ledger (bounded LRU, max 16 episodes).
     *  A runtime hardware decode error on one episode retries that episode in software-only mode
     *  without poisoning subsequent episodes in the series. */
    static final class EpisodeSoftwareFallback {
        private static final int MAX_ENTRIES = 16;
        private final LinkedHashSet<String> softwareEpisodes = new LinkedHashSet<>();

        synchronized boolean isSoftwareOnly(String episodeId) {
            return episodeId != null && !episodeId.isEmpty() && softwareEpisodes.contains(episodeId);
        }

        synchronized boolean tryMarkSoftware(
                String episodeId,
                boolean hardwareActive,
                boolean softwareActive,
                boolean isVideoDecoderFailure,
                boolean hasSoftwareDecoder) {
            if (episodeId == null || episodeId.isEmpty()) return false;
            if (softwareEpisodes.contains(episodeId)) return false;
            if (!hardwareActive || softwareActive || !isVideoDecoderFailure || !hasSoftwareDecoder) return false;
            softwareEpisodes.add(episodeId);
            while (softwareEpisodes.size() > MAX_ENTRIES) {
                String oldest = softwareEpisodes.iterator().next();
                softwareEpisodes.remove(oldest);
            }
            return true;
        }

        synchronized void clear(String episodeId) {
            if (episodeId != null) softwareEpisodes.remove(episodeId);
        }

        synchronized void reset() {
            softwareEpisodes.clear();
        }

        synchronized int size() {
            return softwareEpisodes.size();
        }
    }

    /** Detects sustained software HEVC CPU overload: two bursts of >= 50 dropped frames
     *  (each within <= 10s) occurring within 12s of each other advise lowering quality. */
    static final class SoftwareDropGuard {
        private Long lastLargeDropAt;

        synchronized boolean offer(int droppedFrames, long elapsedMs, long timestampMs) {
            if (droppedFrames < 50 || elapsedMs <= 0L || elapsedMs > 10_000L) {
                lastLargeDropAt = null;
                return false;
            }
            Long previous = lastLargeDropAt;
            lastLargeDropAt = timestampMs;
            return previous != null && timestampMs - previous > 0L && timestampMs - previous <= 12_000L;
        }

        synchronized void reset() {
            lastLargeDropAt = null;
        }
    }

    /** Detects sustained A/V drift when frames arrive consistently late (negative processing
     *  offset <= -150ms averaged over >= 120 frames) and advises an in-place seek resync. */
    static final class SyncDriftGuard {
        private final long resyncThresholdUs;
        private final int minFrames;
        private final long cooldownMs;
        private long offsetUs;
        private int frames;
        private long lastResyncAt;

        SyncDriftGuard() {
            this(150_000L, 120, 30_000L, 0L);
        }

        SyncDriftGuard(long resyncThresholdUs, int minFrames, long cooldownMs, long initialNowMs) {
            this.resyncThresholdUs = resyncThresholdUs;
            this.minFrames = minFrames;
            this.cooldownMs = cooldownMs;
            this.lastResyncAt = initialNowMs;
        }

        synchronized boolean offer(long totalProcessingOffsetUs, int frameCount, boolean playing, long nowMs) {
            if (frameCount <= 0) return false;
            offsetUs += totalProcessingOffsetUs;
            frames += frameCount;
            if (frames < minFrames) return false;
            long average = offsetUs / frames;
            offsetUs = 0L;
            frames = 0;
            boolean advise = playing && average <= -resyncThresholdUs && nowMs - lastResyncAt >= cooldownMs;
            if (advise) lastResyncAt = nowMs;
            return advise;
        }

        synchronized void reset(long nowMs) {
            offsetUs = 0L;
            frames = 0;
            lastResyncAt = nowMs;
        }
    }

    /** Detects a frozen video decoder (rendered frames stop advancing while audio/clock runs)
     *  or an audio-only black screen where position advances past 2.5s without any first frame. */
    static final class VideoStallGuard {
        private final long stallTimeoutMs;
        private final long firstFrameLeadMs;
        private final int maxRecoveries;
        private String episodeId = "";
        private int lastRenderedFrames = -1;
        private long lastProgressAtMs;
        private int recoveries;

        VideoStallGuard() {
            this(15_000L, 2_500L, 2);
        }

        VideoStallGuard(long stallTimeoutMs, long firstFrameLeadMs, int maxRecoveries) {
            this.stallTimeoutMs = stallTimeoutMs;
            this.firstFrameLeadMs = firstFrameLeadMs;
            this.maxRecoveries = maxRecoveries;
        }

        synchronized void resetEpisode(String epId, long nowMs) {
            episodeId = epId == null ? "" : epId;
            lastRenderedFrames = -1;
            lastProgressAtMs = nowMs;
            recoveries = 0;
        }

        synchronized void suspendObservation(long nowMs) {
            lastRenderedFrames = -1;
            lastProgressAtMs = nowMs;
        }

        synchronized boolean isFirstFrameBlackScreen(
                boolean firstFrameRendered,
                boolean playing,
                long currentPosMs,
                long startPosMs) {
            return !firstFrameRendered && playing && currentPosMs - Math.max(0L, startPosMs) >= firstFrameLeadMs;
        }

        synchronized boolean offerRenderedFrames(String epId, long nowMs, int renderedFrames, boolean eligible) {
            String key = epId == null ? "" : epId;
            if (!key.equals(episodeId)) {
                episodeId = key;
                recoveries = 0;
                lastRenderedFrames = -1;
                lastProgressAtMs = nowMs;
            }
            if (!eligible || key.isEmpty() || renderedFrames < 0) {
                lastRenderedFrames = -1;
                lastProgressAtMs = nowMs;
                return false;
            }
            if (renderedFrames != lastRenderedFrames) {
                lastRenderedFrames = renderedFrames;
                lastProgressAtMs = nowMs;
                return false;
            }
            if (recoveries >= maxRecoveries || nowMs - lastProgressAtMs < stallTimeoutMs) return false;
            recoveries++;
            lastRenderedFrames = -1;
            lastProgressAtMs = nowMs;
            return true;
        }
    }
}
