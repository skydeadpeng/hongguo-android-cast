package io.github.jackotom.hongguo.android;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-Java subtitle timestamp offset helper supporting SRT, WebVTT, and ASS/SSA text tracks. */
final class TvBoxSubtitleHelper {
    private static final Pattern SRT_LINE = Pattern.compile(
        "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{3})(.*)");
    private static final Pattern VTT_SHORT = Pattern.compile(
        "(\\d{2}):(\\d{2})\\.(\\d{3})\\s*-->\\s*(\\d{2}):(\\d{2})\\.(\\d{3})(.*)");
    private static final Pattern ASS_DIALOGUE = Pattern.compile(
        "^(Dialogue\\s*:[^,]*,)(\\d{1,2}):(\\d{2}):(\\d{2})\\.(\\d{2}),(\\d{1,2}):(\\d{2}):(\\d{2})\\.(\\d{2})(,.*)$");

    private TvBoxSubtitleHelper() {}

    static String detectExtension(String displayName, String content) {
        String name = displayName == null ? "" : displayName.trim().toLowerCase(Locale.ROOT);
        if (name.endsWith(".vtt")) return "vtt";
        if (name.endsWith(".ass")) return "ass";
        if (name.endsWith(".ssa")) return "ssa";
        if (name.endsWith(".srt")) return "srt";
        String head = content == null ? "" : content.substring(0, Math.min(content.length(), 512));
        if (head.contains("WEBVTT")) return "vtt";
        if (head.contains("[Script Info]") || head.contains("Dialogue:")) return "ass";
        return "srt";
    }

    /** Shift all cue timestamps in SRT / WebVTT / ASS content by offsetMs (clamped >= 0). */
    static String shiftSubtitleTimestamps(String content, String formatHint, long offsetMs) {
        if (content == null || content.isEmpty() || offsetMs == 0L) return content == null ? "" : content;
        String hint = formatHint == null ? "" : formatHint.toLowerCase(Locale.ROOT);
        boolean isAss = hint.contains("ass") || hint.contains("ssa") || content.contains("[Events]");
        boolean isVtt = !isAss && (hint.contains("vtt") || content.trim().startsWith("WEBVTT"));

        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        StringBuilder out = new StringBuilder(normalized.length() + 64);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            String line = lines[i];
            if (isAss) {
                Matcher m = ASS_DIALOGUE.matcher(line);
                if (m.matches()) {
                    long start = Math.max(0L, toMs(m.group(2), m.group(3), m.group(4), Integer.parseInt(m.group(5)) * 10) + offsetMs);
                    long end = Math.max(start, toMs(m.group(6), m.group(7), m.group(8), Integer.parseInt(m.group(9)) * 10) + offsetMs);
                    out.append(m.group(1))
                        .append(formatAssTime(start))
                        .append(',')
                        .append(formatAssTime(end))
                        .append(m.group(10));
                    continue;
                }
            } else {
                Matcher m = SRT_LINE.matcher(line);
                if (m.matches()) {
                    long start = Math.max(0L, toMs(m.group(1), m.group(2), m.group(3), Integer.parseInt(m.group(4))) + offsetMs);
                    long end = Math.max(start, toMs(m.group(5), m.group(6), m.group(7), Integer.parseInt(m.group(8))) + offsetMs);
                    char sep = isVtt ? '.' : ',';
                    out.append(formatSrtTime(start, sep))
                        .append(" --> ")
                        .append(formatSrtTime(end, sep))
                        .append(m.group(9));
                    continue;
                }
                if (isVtt) {
                    Matcher sm = VTT_SHORT.matcher(line);
                    if (sm.matches()) {
                        long start = Math.max(0L, toMs("0", sm.group(1), sm.group(2), Integer.parseInt(sm.group(3))) + offsetMs);
                        long end = Math.max(start, toMs("0", sm.group(4), sm.group(5), Integer.parseInt(sm.group(6))) + offsetMs);
                        out.append(formatSrtTime(start, '.'))
                            .append(" --> ")
                            .append(formatSrtTime(end, '.'))
                            .append(sm.group(7));
                        continue;
                    }
                }
            }
            out.append(line);
        }
        return out.toString();
    }

    static String formatOffsetLabel(long offsetMs) {
        if (offsetMs == 0L) return "同步 (0.0s)";
        return String.format(Locale.ROOT, "%+.1fs", offsetMs / 1000.0);
    }

    private static long toMs(String hStr, String mStr, String sStr, int ms) {
        long h = Long.parseLong(hStr);
        long m = Long.parseLong(mStr);
        long s = Long.parseLong(sStr);
        return ((h * 60L + m) * 60L + s) * 1000L + ms;
    }

    private static String formatSrtTime(long totalMs, char msSep) {
        long safe = Math.max(0L, totalMs);
        long h = safe / 3_600_000L;
        long m = (safe / 60_000L) % 60L;
        long s = (safe / 1_000L) % 60L;
        long ms = safe % 1_000L;
        return String.format(Locale.ROOT, "%02d:%02d:%02d%c%03d", h, m, s, msSep, ms);
    }

    private static String formatAssTime(long totalMs) {
        long safe = Math.max(0L, totalMs);
        long h = safe / 3_600_000L;
        long m = (safe / 60_000L) % 60L;
        long s = (safe / 1_000L) % 60L;
        long cs = (safe % 1_000L) / 10L;
        return String.format(Locale.ROOT, "%d:%02d:%02d.%02d", h, m, s, cs);
    }
}
