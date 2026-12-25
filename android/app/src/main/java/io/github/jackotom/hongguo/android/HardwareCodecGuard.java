package io.github.jackotom.hongguo.android;

import android.app.ActivityManager;
import android.content.Context;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.util.Range;
import java.util.Locale;

/** Inspects device hardware video decoder limits (e.g. 1920x1080 HEVC max width on Android 6.0 TVs)
 *  and 32-bit low-RAM constraints so auto-quality selection avoids feeding oversized non-aligned
 *  streams (such as 1924x1080 / coded_width 1928 HEVC) into a 1080p-capped OMX decoder or
 *  allocating 1080p buffers on <= 1.5 GB 32-bit TV boxes. */
final class HardwareCodecGuard {
    static final class Profile {
        final boolean probed;
        final boolean hasHardwareHevc;
        final int hwHevcMaxLong;
        final int hwHevcMaxShort;
        final boolean hasHardwareAvc;
        final int hwAvcMaxLong;
        final int hwAvcMaxShort;
        final int apiLevel;
        final boolean lowRamConstrained;

        Profile(boolean probed, boolean hasHardwareHevc, int hwHevcMaxLong, int hwHevcMaxShort,
                boolean hasHardwareAvc, int hwAvcMaxLong, int hwAvcMaxShort, int apiLevel) {
            this(probed, hasHardwareHevc, hwHevcMaxLong, hwHevcMaxShort,
                hasHardwareAvc, hwAvcMaxLong, hwAvcMaxShort, apiLevel, false);
        }

        Profile(boolean probed, boolean hasHardwareHevc, int hwHevcMaxLong, int hwHevcMaxShort,
                boolean hasHardwareAvc, int hwAvcMaxLong, int hwAvcMaxShort, int apiLevel,
                boolean lowRamConstrained) {
            this.probed = probed;
            this.hasHardwareHevc = hasHardwareHevc;
            this.hwHevcMaxLong = hwHevcMaxLong;
            this.hwHevcMaxShort = hwHevcMaxShort;
            this.hasHardwareAvc = hasHardwareAvc;
            this.hwAvcMaxLong = hwAvcMaxLong;
            this.hwAvcMaxShort = hwAvcMaxShort;
            this.apiLevel = apiLevel;
            this.lowRamConstrained = lowRamConstrained;
        }

        AppMediaSource.CodecConstraint toConstraint() {
            if (!probed) return null;
            return new AppMediaSource.CodecConstraint() {
                @Override public boolean hardwareSupported(String codec, int width, int height) {
                    return supportsHardware(codec, width, height);
                }
                @Override public int softwareShortEdgeCap() {
                    // On 32-bit low-RAM TVs or Android 5.0–6.0 devices without hardware HEVC,
                    // cap auto CPU-soft-decode selection at 720p so 1080p@30fps 4-B-frame HEVC
                    // does not saturate the CPU / OOM / ANR.
                    return (lowRamConstrained || (apiLevel > 0 && apiLevel <= 23)) ? 720 : 0;
                }
            };
        }

        boolean supportsHardware(String codec, int width, int height) {
            if (!probed) return true;
            String norm = codec == null ? "" : codec.trim().toLowerCase(Locale.ROOT);
            boolean isHevc = "hevc".equals(norm) || "h265".equals(norm) || "hvc1".equals(norm)
                || "hev1".equals(norm) || "bytevc1".equals(norm);
            boolean isAvc = "h264".equals(norm) || "avc".equals(norm) || "avc1".equals(norm);
            if (!isHevc && !isAvc) return false;
            boolean hasHw = isHevc ? hasHardwareHevc : hasHardwareAvc;
            if (!hasHw) return false;
            if (width <= 0 || height <= 0) return true;
            if (lowRamConstrained && !Media3DecoderPolicy.isWithinLowRamCap(width, height)) return false;
            int maxLong = isHevc ? hwHevcMaxLong : hwAvcMaxLong;
            int maxShort = isHevc ? hwHevcMaxShort : hwAvcMaxShort;
            if (maxLong <= 0 || maxShort <= 0) return true;
            int longEdge = Math.max(width, height);
            int shortEdge = Math.min(width, height);
            // HEVC min coding block is 8px (e.g. 1924 -> coded_width 1928), which exceeds 1920px 1080p slots.
            int effectiveLong = isHevc ? alignUp8(longEdge) : longEdge;
            return effectiveLong <= maxLong && shortEdge <= maxShort;
        }
    }

    private static volatile Profile cachedProfile;
    private static volatile boolean probedOnce;
    private static volatile boolean detectedLowRamConstrained;

    private HardwareCodecGuard() { }

    static void init(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            Context target = app != null ? app : context;
            boolean is32Bit = Build.VERSION.SDK_INT >= 21
                ? (Build.SUPPORTED_64_BIT_ABIS == null || Build.SUPPORTED_64_BIT_ABIS.length == 0)
                : true;
            ActivityManager am = (ActivityManager) target.getSystemService(Context.ACTIVITY_SERVICE);
            boolean isLowRam = false;
            long totalMem = 0L;
            if (am != null) {
                if (Build.VERSION.SDK_INT >= 19) isLowRam = am.isLowRamDevice();
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                totalMem = mi.totalMem;
            }
            boolean constrained = Media3DecoderPolicy.isLowRamConstrained(is32Bit, isLowRam, totalMem);
            if (constrained != detectedLowRamConstrained) {
                synchronized (HardwareCodecGuard.class) {
                    detectedLowRamConstrained = constrained;
                    probedOnce = false;
                    cachedProfile = null;
                }
            }
        } catch (Throwable ignored) { }
    }

    static boolean isLowRamConstrained() {
        return detectedLowRamConstrained;
    }

    static int alignUp8(int value) {
        return value <= 0 ? 0 : ((value + 7) & ~7);
    }

    static boolean isSoftwareCodecName(String name) {
        if (name == null || name.isEmpty()) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith("omx.google.")
            || lower.startsWith("c2.android.")
            || lower.startsWith("omx.ffmpeg.")
            || lower.startsWith("omx.sec.hevc.sw")
            || lower.startsWith("omx.sec.avc.sw")
            || lower.contains(".sw.")
            || lower.contains("swdec")
            || lower.contains("software");
    }

    static AppMediaSource.CodecConstraint deviceConstraint() {
        Profile p = deviceProfile();
        return p == null ? null : p.toConstraint();
    }

    static boolean hasHardwareHevc() {
        Profile p = deviceProfile();
        return p != null && p.probed && p.hasHardwareHevc;
    }

    static Profile deviceProfile() {
        if (probedOnce) return cachedProfile;
        synchronized (HardwareCodecGuard.class) {
            if (probedOnce) return cachedProfile;
            cachedProfile = probeAndroidCodecs();
            probedOnce = true;
            return cachedProfile;
        }
    }

    private static Profile probeAndroidCodecs() {
        try {
            int sdk = Build.VERSION.SDK_INT;
            if (sdk < 21) return null;
            MediaCodecInfo[] infos = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
            if (infos == null || infos.length == 0) return null;
            boolean hasHevc = false, hasAvc = false;
            int hevcLong = 0, hevcShort = 0, avcLong = 0, avcShort = 0;
            for (MediaCodecInfo info : infos) {
                if (info == null || info.isEncoder()) continue;
                if (!isHardwareDecoder(info, sdk)) continue;
                String[] types;
                try { types = info.getSupportedTypes(); } catch (Throwable ignored) { continue; }
                if (types == null) continue;
                for (String type : types) {
                    if (type == null) continue;
                    boolean hevc = "video/hevc".equalsIgnoreCase(type);
                    boolean avc = "video/avc".equalsIgnoreCase(type);
                    if (!hevc && !avc) continue;
                    int[] limits = videoLimits(info, type);
                    if (hevc) {
                        hasHevc = true;
                        if (limits != null) {
                            hevcLong = Math.max(hevcLong, limits[0]);
                            hevcShort = Math.max(hevcShort, limits[1]);
                        }
                    } else {
                        hasAvc = true;
                        if (limits != null) {
                            avcLong = Math.max(avcLong, limits[0]);
                            avcShort = Math.max(avcShort, limits[1]);
                        }
                    }
                }
            }
            return new Profile(true, hasHevc, hevcLong, hevcShort, hasAvc, avcLong, avcShort, sdk, detectedLowRamConstrained);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isHardwareDecoder(MediaCodecInfo info, int sdk) {
        String name = info.getName();
        if (isSoftwareCodecName(name)) return false;
        if (sdk >= 29) {
            try {
                if (info.isSoftwareOnly()) return false;
                return info.isHardwareAccelerated();
            } catch (Throwable ignored) { }
        }
        return true;
    }

    private static int[] videoLimits(MediaCodecInfo info, String mime) {
        try {
            MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(mime);
            if (caps == null) return null;
            MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
            if (vc == null) return null;
            Range<Integer> widths = vc.getSupportedWidths();
            Range<Integer> heights = vc.getSupportedHeights();
            if (widths == null || heights == null) return null;
            int maxW = widths.getUpper();
            int maxH = heights.getUpper();
            if (maxW <= 0 || maxH <= 0) return null;
            return new int[]{ Math.max(maxW, maxH), Math.min(maxW, maxH) };
        } catch (Throwable ignored) {
            return null;
        }
    }
}
