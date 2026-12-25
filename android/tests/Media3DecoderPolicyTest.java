package io.github.jackotom.hongguo.android;

import java.util.*;

/** Pure-Java unit tests for Media3DecoderPolicy: HEVC Main@L6.2 relaxation, hardware-first decoder
 *  ordering, per-episode software fallback isolation, software drop guard, A/V sync drift guard,
 *  video stall / first-frame black-screen guard, and 32-bit low-RAM cap. */
public final class Media3DecoderPolicyTest {
    private static int checks;
    private static void check(boolean v, String msg) { checks++; if (!v) throw new AssertionError(msg); }

    private static final class Codec {
        final String name;
        final boolean sw, hw, supported, compatHw;
        Codec(String name, boolean sw, boolean hw, boolean supported, boolean compatHw) {
            this.name = name; this.sw = sw; this.hw = hw; this.supported = supported; this.compatHw = compatHw;
        }
    }

    public static void main(String[] args) {
        // 1. Decoder ordering: supported HW > compatible HW (HEVC Main@L6.2) > SW
        Codec swHevc = new Codec("OMX.google.hevc.decoder", true, false, true, false);
        Codec hwCompat = new Codec("OMX.amlogic.hevc.decoder.awesome", false, true, false, true);
        Codec hwFull = new Codec("OMX.qcom.hevc.decoder", false, true, true, false);
        Codec hwUnsupported = new Codec("OMX.broken.hevc", false, true, false, false);

        List<Codec> ordered = Media3DecoderPolicy.orderVideoDecoders(
            Arrays.asList(swHevc, hwUnsupported, hwCompat),
            c -> c.sw, c -> c.hw, c -> c.supported, c -> c.compatHw
        );
        check(ordered.size() == 2 && ordered.get(0) == hwCompat && ordered.get(1) == swHevc,
            "compatible HW HEVC must outrank OMX.google software decoder and exclude unsupported HW");

        List<Codec> orderedFull = Media3DecoderPolicy.orderVideoDecoders(
            Arrays.asList(swHevc, hwCompat, hwFull),
            c -> c.sw, c -> c.hw, c -> c.supported, c -> c.compatHw
        );
        check(orderedFull.size() == 3 && orderedFull.get(0) == hwFull && orderedFull.get(1) == hwCompat && orderedFull.get(2) == swHevc,
            "formally supported HW leads, followed by compatible HW, then SW");

        // 2. HEVC Main@L6.2 relaxation bounds
        check(Media3DecoderPolicy.shouldRelaxHevcLevel("video/hevc", true, true, 1280, 720, 30f),
            "720p30 HEVC Main@L6.2 relaxes");
        check(Media3DecoderPolicy.shouldRelaxHevcLevel("video/hevc", true, true, 1080, 1920, 0f),
            "portrait 1080x1920 unknown fps HEVC Main@L6.2 relaxes");
        check(!Media3DecoderPolicy.shouldRelaxHevcLevel("video/hevc", true, true, 1924, 1080, 30f),
            "oversized 1924x1080 exceeds 1920 long-edge cap and does NOT relax");
        check(!Media3DecoderPolicy.shouldRelaxHevcLevel("video/hevc", true, true, 1920, 1080, 60f),
            "60fps HEVC Main@L6.2 does NOT relax");
        check(!Media3DecoderPolicy.shouldRelaxHevcLevel("video/hevc", false, true, 1280, 720, 30f),
            "non-Main (e.g. Main10) profile does NOT relax");
        check(!Media3DecoderPolicy.shouldRelaxHevcLevel("video/avc", true, true, 1280, 720, 30f),
            "AVC never relaxes via HEVC rule");
        check(Media3DecoderPolicy.effectiveHevcCheckFrameRate(0f) == 30.0, "missing fps defaults to 30fps");
        check(Media3DecoderPolicy.effectiveHevcCheckFrameRate(24f) == 24.0, "valid fps preserved");

        // 3. Low-RAM 32-bit policy
        check(Media3DecoderPolicy.isLowRamConstrained(true, false, 1024L * 1024L * 1024L), "32-bit 1GB TV is constrained");
        check(Media3DecoderPolicy.isLowRamConstrained(true, true, 2048L * 1024L * 1024L), "32-bit lowRam flag is constrained");
        check(!Media3DecoderPolicy.isLowRamConstrained(false, false, 1024L * 1024L * 1024L), "64-bit is not constrained");
        check(!Media3DecoderPolicy.isLowRamConstrained(true, false, 2048L * 1024L * 1024L), "32-bit 2GB non-lowRam is not constrained");
        check(Media3DecoderPolicy.isWithinLowRamCap(1280, 720), "1280x720 fits low-RAM cap");
        check(Media3DecoderPolicy.isWithinLowRamCap(720, 1280), "portrait 720x1280 fits low-RAM cap");
        check(!Media3DecoderPolicy.isWithinLowRamCap(1920, 1080), "1080p exceeds low-RAM cap");

        // 4. Per-episode software fallback isolation + 16-entry LRU eviction
        Media3DecoderPolicy.EpisodeSoftwareFallback fb = new Media3DecoderPolicy.EpisodeSoftwareFallback();
        check(!fb.isSoftwareOnly("ep1"), "fresh episode is hardware-first");
        check(!fb.tryMarkSoftware("ep1", false, false, true, true), "non-hardware failure does not switch to SW");
        check(!fb.tryMarkSoftware("ep1", true, false, false, true), "non-video error (e.g. network/audio) does not switch to SW");
        check(!fb.tryMarkSoftware("ep1", true, false, true, false), "no SW decoder available rejects switch");
        check(fb.tryMarkSoftware("ep1", true, false, true, true), "HW video decoder failure marks ep1 SW once");
        check(fb.isSoftwareOnly("ep1"), "ep1 is now software-only");
        check(!fb.isSoftwareOnly("ep2"), "ep2 stays hardware-first (no session poisoning)");
        check(!fb.tryMarkSoftware("ep1", true, false, true, true), "ep1 cannot loop SW retry twice");
        for (int i = 2; i <= 18; i++) {
            fb.tryMarkSoftware("ep" + i, true, false, true, true);
        }
        check(fb.size() == 16 && !fb.isSoftwareOnly("ep1") && fb.isSoftwareOnly("ep18"), "bounded 16-entry LRU evicts oldest");

        // 5. SoftwareDropGuard
        Media3DecoderPolicy.SoftwareDropGuard drops = new Media3DecoderPolicy.SoftwareDropGuard();
        check(!drops.offer(40, 2000, 10_000), "below 50 drops does not trigger");
        check(!drops.offer(60, 4000, 15_000), "first large burst arms guard");
        check(drops.offer(55, 3000, 22_000), "second large burst within 12s triggers overload");
        drops.reset();
        check(!drops.offer(60, 4000, 30_000), "first burst after reset");
        check(!drops.offer(60, 4000, 45_000), "burst after >12s gap resets window instead of triggering");

        // 6. SyncDriftGuard
        Media3DecoderPolicy.SyncDriftGuard sync = new Media3DecoderPolicy.SyncDriftGuard(150_000L, 120, 30_000L, 0L);
        check(!sync.offer(-200_000L * 60, 60, true, 35_000L), "below 120 frames accumulates");
        check(sync.offer(-200_000L * 60, 60, true, 36_000L), "120 frames averaging -200ms advises resync");
        check(!sync.offer(-200_000L * 120, 120, true, 40_000L), "cooldown suppresses immediate repeat resync");
        check(sync.offer(-200_000L * 120, 120, true, 67_000L), "resync allowed again after 30s cooldown");

        // 7. VideoStallGuard + first-frame black-screen detection
        Media3DecoderPolicy.VideoStallGuard stall = new Media3DecoderPolicy.VideoStallGuard(15_000L, 2_500L, 2);
        check(!stall.isFirstFrameBlackScreen(true, true, 5000, 0), "rendered first frame is not black screen");
        check(!stall.isFirstFrameBlackScreen(false, true, 2000, 0), "under 2.5s lead is not black screen yet");
        check(stall.isFirstFrameBlackScreen(false, true, 3000, 0), "3s audio lead without first frame flags black screen");
        check(!stall.isFirstFrameBlackScreen(false, true, 12_000, 10_000), "resume at 10s uses relative delta (2s < 2.5s)");
        check(stall.isFirstFrameBlackScreen(false, true, 13_000, 10_000), "resume at 10s triggers after 3s without first frame");

        check(!stall.offerRenderedFrames("ep1", 1000L, 10, true), "initial frame count recorded");
        check(!stall.offerRenderedFrames("ep1", 10_000L, 10, true), "9s stall under 15s timeout");
        check(stall.offerRenderedFrames("ep1", 17_000L, 10, true), "16s frozen frame count triggers recovery #1");
        check(!stall.offerRenderedFrames("ep1", 18_000L, 10, true), "re-seeds timer after recovery #1");
        check(stall.offerRenderedFrames("ep1", 34_000L, 10, true), "recovery #2 triggers after next 15s");
        check(!stall.offerRenderedFrames("ep1", 60_000L, 10, true), "capped at maxRecoveries=2 per episode");
        check(!stall.offerRenderedFrames("ep2", 61_000L, 5, true), "new episode resets recovery budget");

        System.out.println("PASS Media3DecoderPolicyTest checks=" + checks);
    }
}
