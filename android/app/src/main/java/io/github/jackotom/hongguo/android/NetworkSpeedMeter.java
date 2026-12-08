package io.github.jackotom.hongguo.android;

import android.net.TrafficStats;
import android.os.Process;
import java.util.Locale;

/** Zero-permission per-UID download speed sampler for player buffering overlays & HUDs.
 *  Pure math helpers are package-visible for deterministic offline JVM unit testing. */
final class NetworkSpeedMeter {
    private long lastBytes = -1L;
    private long lastTimeMs = -1L;

    /** Resets sampling baseline when starting/resuming a player or entering buffering. */
    void reset() {
        lastBytes = sampleUidRxBytes();
        lastTimeMs = System.nanoTime() / 1_000_000L;
    }

    /** Samples current UID rx bytes and returns formatted rate (e.g. "3.4 MB/s", "512 KB/s") or "". */
    String sampleFormatted() {
        long nowBytes = sampleUidRxBytes();
        long nowMs = System.nanoTime() / 1_000_000L;
        if (nowBytes < 0L) return "";
        if (lastBytes < 0L || lastTimeMs < 0L || nowBytes < lastBytes) {
            lastBytes = nowBytes;
            lastTimeMs = nowMs;
            return "";
        }
        long elapsedMs = nowMs - lastTimeMs;
        if (elapsedMs < 250L) return "";
        long bps = computeBytesPerSec(lastBytes, nowBytes, elapsedMs);
        lastBytes = nowBytes;
        lastTimeMs = nowMs;
        return formatBytesPerSec(bps);
    }

    static long computeBytesPerSec(long prevBytes, long curBytes, long elapsedMs) {
        if (prevBytes < 0L || curBytes < prevBytes || elapsedMs <= 0L) return 0L;
        long delta = curBytes - prevBytes;
        if (delta > Long.MAX_VALUE / 1000L) return (delta / elapsedMs) * 1000L;
        return (delta * 1000L) / elapsedMs;
    }

    static String formatBytesPerSec(long bytesPerSec) {
        if (bytesPerSec <= 0L) return "0 KB/s";
        if (bytesPerSec >= 1024L * 1024L) {
            double mb = bytesPerSec / (1024.0 * 1024.0);
            return String.format(Locale.ROOT, mb >= 10.0 ? "%.1f MB/s" : "%.2f MB/s", mb);
        }
        long kb = Math.max(1L, Math.round(bytesPerSec / 1024.0));
        return kb + " KB/s";
    }

    private static long sampleUidRxBytes() {
        try {
            long rx = TrafficStats.getUidRxBytes(Process.myUid());
            if (rx == TrafficStats.UNSUPPORTED || rx < 0L) {
                long total = TrafficStats.getTotalRxBytes();
                return total == TrafficStats.UNSUPPORTED || total < 0L ? -1L : total;
            }
            return rx;
        } catch (Throwable ignored) {
            return -1L;
        }
    }
}
