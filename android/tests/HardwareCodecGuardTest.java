package io.github.jackotom.hongguo.android;

/** Pure-logic unit tests for HardwareCodecGuard.Profile, alignUp8, and software codec filtering. */
public final class HardwareCodecGuardTest {
    private static int checks;
    private static void check(boolean v, String msg) { checks++; if (!v) throw new AssertionError(msg); }

    public static void main(String[] args) {
        check(HardwareCodecGuard.alignUp8(1920) == 1920, "1920 stays 1920");
        check(HardwareCodecGuard.alignUp8(1924) == 1928, "1924 aligns up to 1928");
        check(HardwareCodecGuard.alignUp8(1282) == 1288, "1282 aligns up to 1288");
        check(HardwareCodecGuard.alignUp8(1080) == 1080, "1080 stays 1080");

        check(HardwareCodecGuard.isSoftwareCodecName("OMX.google.hevc.decoder"), "google HEVC is software");
        check(HardwareCodecGuard.isSoftwareCodecName("c2.android.hevc.decoder"), "c2.android HEVC is software");
        check(HardwareCodecGuard.isSoftwareCodecName("OMX.ffmpeg.hevc.decoder"), "ffmpeg HEVC is software");
        check(HardwareCodecGuard.isSoftwareCodecName("OMX.SEC.hevc.sw.dec"), "sec sw HEVC is software");
        check(!HardwareCodecGuard.isSoftwareCodecName("OMX.amlogic.hevc.decoder.awesome"), "amlogic HW HEVC");
        check(!HardwareCodecGuard.isSoftwareCodecName("OMX.MS.HEVC.Decoder"), "mstar HW HEVC");
        check(!HardwareCodecGuard.isSoftwareCodecName("OMX.rk.video_decoder.hevc"), "rockchip HW HEVC");

        // Android 6.0 1080p-capped TV (max 1920x1080 HW HEVC)
        HardwareCodecGuard.Profile tv6_1080 = new HardwareCodecGuard.Profile(true, true, 1920, 1080, true, 1920, 1080, 23);
        check(tv6_1080.supportsHardware("hevc", 1920, 1080), "1920x1080 fits 1080p HW HEVC");
        check(tv6_1080.supportsHardware("bytevc1", 1080, 1920), "portrait 1080x1920 fits 1080p HW HEVC");
        check(!tv6_1080.supportsHardware("hevc", 1924, 1080), "1924x1080 (coded 1928) exceeds 1920 HW HEVC limit");
        check(tv6_1080.supportsHardware("hevc", 1282, 720), "1282x720 (coded 1288) fits 1080p HW HEVC");
        check(tv6_1080.toConstraint().softwareShortEdgeCap() == 720, "API 23 sets 720p software cap");

        // 4K TV (max 3840x2160 HW HEVC)
        HardwareCodecGuard.Profile tv4k = new HardwareCodecGuard.Profile(true, true, 3840, 2160, true, 3840, 2160, 28);
        check(tv4k.supportsHardware("hevc", 1924, 1080), "4K TV supports 1924x1080 HW HEVC");
        check(tv4k.toConstraint().softwareShortEdgeCap() == 0, "API 28 has no legacy software cap");

        // Legacy Android 5/6 TV with NO hardware HEVC (H.264 only)
        HardwareCodecGuard.Profile noHevc = new HardwareCodecGuard.Profile(true, false, 0, 0, true, 1920, 1080, 23);
        check(!noHevc.supportsHardware("hevc", 1282, 720), "no HW HEVC rejects HEVC");
        check(noHevc.supportsHardware("h264", 1920, 1080), "H.264 still HW supported");
        check(noHevc.toConstraint().softwareShortEdgeCap() == 720, "API 23 no-HW-HEVC caps auto at 720p");

        // 32-bit low-RAM TV (<= 1.5 GB RAM) caps automatic selection at 720p even when HW reports 1080p/4K
        HardwareCodecGuard.Profile lowRam = new HardwareCodecGuard.Profile(true, true, 3840, 2160, true, 1920, 1080, 25, true);
        check(!lowRam.supportsHardware("hevc", 1920, 1080), "low-RAM 32-bit caps HEVC 1080p");
        check(!lowRam.supportsHardware("h264", 1920, 1080), "low-RAM 32-bit caps H.264 1080p");
        check(lowRam.supportsHardware("hevc", 1280, 720), "low-RAM 32-bit allows 1280x720 HEVC");
        check(lowRam.supportsHardware("hevc", 720, 1280), "low-RAM 32-bit allows portrait 720x1280 HEVC");
        check(lowRam.toConstraint().softwareShortEdgeCap() == 720, "low-RAM 32-bit enforces 720p software cap");

        // Unprobed profile stays permissive
        HardwareCodecGuard.Profile unprobed = new HardwareCodecGuard.Profile(false, false, 0, 0, false, 0, 0, 23);
        check(unprobed.toConstraint() == null, "unprobed returns null constraint");

        System.out.println("PASS HardwareCodecGuardTest checks=" + checks);
    }
}
