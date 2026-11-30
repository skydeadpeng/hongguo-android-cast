package io.github.jackotom.hongguo.android;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure-Java HLS master playlist (#EXT-X-STREAM-INF) variant parser, resolution-first
 *  selector, and single-variant master playlist filter shared by SourceMediaProxy,
 *  SourceCastProxy, and SourceModuleRuntime. */
final class HlsVariantSelector {
    private static final Pattern ATTR_PAIR = Pattern.compile("([A-Za-z0-9-]+)\\s*=\\s*(\"[^\"]*\"|[^,]+)");
    private static final Pattern RESOLUTION = Pattern.compile("(\\d{2,5})\\s*[xX]\\s*(\\d{2,5})");

    private HlsVariantSelector() {}

    static final class Variant {
        final URI uri;
        final int width;
        final int height;
        final long bandwidth;
        final double frameRate;
        final boolean audioOnly;
        final String label;
        final String shortLabel;

        Variant(URI uri, int width, int height, long bandwidth, double frameRate, boolean audioOnly, String label, String shortLabel) {
            this.uri = uri;
            this.width = width;
            this.height = height;
            this.bandwidth = bandwidth;
            this.frameRate = frameRate;
            this.audioOnly = audioOnly;
            this.label = label;
            this.shortLabel = shortLabel;
        }

        long pixels() {
            return (long) Math.max(0, width) * (long) Math.max(0, height);
        }

        int shortEdge() {
            return width > 0 && height > 0 ? Math.min(width, height) : Math.max(width, height);
        }
    }

    /** Parse all usable video renditions from a master playlist, sorted descending by quality
     *  (RESOLUTION pixel area -> BANDWIDTH/AVERAGE-BANDWIDTH -> FRAME-RATE). */
    static List<Variant> parseMasterVariants(String playlist, URI baseUri, boolean upgradeHttpToHttps) {
        if (playlist == null || baseUri == null || !containsStreamInf(playlist)) {
            return Collections.emptyList();
        }
        String text = playlist.startsWith("\uFEFF") ? playlist.substring(1) : playlist;
        String[] lines = text.split("\\r?\\n", -1);
        List<RawVariant> rawList = new ArrayList<>();
        Set<String> seenUris = new LinkedHashSet<>();

        boolean expectUrl = false;
        int pendingW = 0, pendingH = 0;
        long pendingBw = 0;
        double pendingFps = 0;
        boolean pendingAudioOnly = false;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.regionMatches(true, 0, "#EXT-X-STREAM-INF:", 0, 18)) {
                Map<String, String> attrs = parseAttrs(line.substring(18));
                int[] res = parseResolution(unquote(attrs.get("RESOLUTION")));
                pendingW = res[0];
                pendingH = res[1];
                long bw = parseLongSafe(unquote(attrs.get("BANDWIDTH")));
                long avgBw = parseLongSafe(unquote(attrs.get("AVERAGE-BANDWIDTH")));
                pendingBw = bw > 0 ? bw : avgBw;
                pendingFps = parseDoubleSafe(unquote(attrs.get("FRAME-RATE")));
                pendingAudioOnly = isAudioOnly(pendingW, pendingH, unquote(attrs.get("CODECS")), unquote(attrs.get("VIDEO")));
                expectUrl = true;
            } else if (expectUrl && !line.startsWith("#")) {
                URI resolved = resolveUri(baseUri, line, upgradeHttpToHttps);
                if (resolved != null && seenUris.add(resolved.toASCIIString())) {
                    rawList.add(new RawVariant(resolved, pendingW, pendingH, pendingBw, pendingFps, pendingAudioOnly));
                }
                expectUrl = false;
            }
        }
        if (rawList.isEmpty()) return Collections.emptyList();

        // Filter out audio-only renditions whenever at least one video rendition exists.
        boolean hasVideo = false;
        for (RawVariant rv : rawList) {
            if (!rv.audioOnly) { hasVideo = true; break; }
        }
        List<RawVariant> filtered = new ArrayList<>(rawList.size());
        for (RawVariant rv : rawList) {
            if (!hasVideo || !rv.audioOnly) filtered.add(rv);
        }

        Collections.sort(filtered, (a, b) -> compareQualityDesc(a, b));

        // Detect duplicate resolution heights so labels stay unambiguous.
        Map<String, Integer> badgeCounts = new LinkedHashMap<>();
        for (RawVariant rv : filtered) {
            String badge = resolutionBadge(rv.width, rv.height);
            if (!badge.isEmpty()) badgeCounts.put(badge, badgeCounts.getOrDefault(badge, 0) + 1);
        }

        List<Variant> out = new ArrayList<>(filtered.size());
        for (int i = 0; i < filtered.size(); i++) {
            RawVariant rv = filtered.get(i);
            String badge = resolutionBadge(rv.width, rv.height);
            String label;
            String shortLabel;
            if (!badge.isEmpty()) {
                boolean dup = badgeCounts.getOrDefault(badge, 0) > 1;
                StringBuilder full = new StringBuilder(badge);
                if (rv.width > 0 && rv.height > 0) {
                    full.append(" (").append(rv.width).append('×').append(rv.height).append(')');
                }
                if (dup) {
                    if (rv.frameRate >= 45.0) full.append(" · ").append(Math.round(rv.frameRate)).append("fps");
                    else if (rv.bandwidth > 0) full.append(" · ").append(formatBitrate(rv.bandwidth));
                }
                label = full.toString();
                shortLabel = badge;
            } else if (rv.bandwidth > 0) {
                String br = formatBitrate(rv.bandwidth);
                label = br;
                shortLabel = br;
            } else {
                label = "画质 " + (i + 1);
                shortLabel = label;
            }
            out.add(new Variant(rv.uri, rv.width, rv.height, rv.bandwidth, rv.frameRate, rv.audioOnly, label, shortLabel));
        }
        return Collections.unmodifiableList(out);
    }

    static Variant pickBest(List<Variant> variants) {
        return variants == null || variants.isEmpty() ? null : variants.get(0);
    }

    /** Pick the variant whose short edge (or height) matches targetHeight, or the closest available. */
    static Variant pickByTargetHeight(List<Variant> variants, int targetHeight) {
        if (variants == null || variants.isEmpty()) return null;
        if (targetHeight <= 0) return variants.get(0);
        Variant best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (Variant v : variants) {
            int dim = v.shortEdge();
            if (dim <= 0) continue;
            int diff = Math.abs(dim - targetHeight);
            if (best == null || diff < bestDiff) {
                best = v;
                bestDiff = diff;
            }
        }
        return best != null ? best : variants.get(0);
    }

    /** Produce a valid single-variant master playlist containing only the selected rendition
     *  (while preserving global tags and #EXT-X-MEDIA audio/subtitle tracks). */
    static String filterMasterPlaylistToVariant(String playlist, URI baseUri, URI chosenUri, boolean upgradeHttpToHttps) {
        if (playlist == null || baseUri == null || chosenUri == null) return playlist;
        String text = playlist.startsWith("\uFEFF") ? playlist.substring(1) : playlist;
        String[] lines = text.split("\\r?\\n", -1);
        String targetAscii = chosenUri.toASCIIString();
        StringBuilder out = new StringBuilder(text.length());

        String pendingStreamInf = null;
        boolean matchedAny = false;
        for (String raw : lines) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.regionMatches(true, 0, "#EXT-X-STREAM-INF:", 0, 18)) {
                pendingStreamInf = raw;
                continue;
            }
            if (pendingStreamInf != null) {
                if (trimmed.startsWith("#")) {
                    // Comment or auxiliary tag between STREAM-INF and URI
                    pendingStreamInf = pendingStreamInf + "\n" + raw;
                    continue;
                }
                URI resolved = resolveUri(baseUri, trimmed, upgradeHttpToHttps);
                if (resolved != null && targetAscii.equals(resolved.toASCIIString())) {
                    out.append(pendingStreamInf).append('\n').append(raw).append('\n');
                    matchedAny = true;
                }
                pendingStreamInf = null;
                continue;
            }
            out.append(raw).append('\n');
        }
        return matchedAny ? out.toString() : playlist;
    }

    /** Friendly short badge from pixel dimensions (handles both landscape 1920x1080 and portrait 1080x1920). */
    static String resolutionBadge(int width, int height) {
        if (width <= 0 || height <= 0) return "";
        int shortEdge = Math.min(width, height);
        int longEdge = Math.max(width, height);
        if (shortEdge >= 2100 || longEdge >= 3800) return "4K";
        if (shortEdge >= 1400 || longEdge >= 2500) return "2K";
        if (shortEdge >= 1000 || longEdge >= 1880) return "1080P";
        if (shortEdge >= 680 || longEdge >= 1220) return "720P";
        if (shortEdge >= 520) return "540P";
        if (shortEdge >= 440) return "480P";
        if (shortEdge >= 320) return "360P";
        return shortEdge + "P";
    }

    private static final class RawVariant {
        final URI uri;
        final int width, height;
        final long bandwidth;
        final double frameRate;
        final boolean audioOnly;

        RawVariant(URI uri, int width, int height, long bandwidth, double frameRate, boolean audioOnly) {
            this.uri = uri;
            this.width = width;
            this.height = height;
            this.bandwidth = bandwidth;
            this.frameRate = frameRate;
            this.audioOnly = audioOnly;
        }

        long pixels() { return (long) Math.max(0, width) * (long) Math.max(0, height); }
    }

    private static int compareQualityDesc(RawVariant a, RawVariant b) {
        if (a.audioOnly != b.audioOnly) return a.audioOnly ? 1 : -1;
        long ap = a.pixels(), bp = b.pixels();
        if (ap > 0 && bp > 0) {
            if (ap != bp) return Long.compare(bp, ap);
            if (a.bandwidth != b.bandwidth) return Long.compare(b.bandwidth, a.bandwidth);
            return Double.compare(b.frameRate, a.frameRate);
        }
        if (ap > 0 || bp > 0) {
            if (a.bandwidth > 10_000 && b.bandwidth > 10_000 && a.bandwidth != b.bandwidth) {
                return Long.compare(b.bandwidth, a.bandwidth);
            }
            return Long.compare(bp, ap);
        }
        if (a.bandwidth != b.bandwidth) return Long.compare(b.bandwidth, a.bandwidth);
        return Double.compare(b.frameRate, a.frameRate);
    }

    private static URI resolveUri(URI base, String raw, boolean upgradeHttpToHttps) {
        if (base == null || raw == null || raw.isEmpty() || !base.isAbsolute()) return null;
        String clean = raw.trim();
        if (clean.length() > 4096 || clean.indexOf('\r') >= 0 || clean.indexOf('\n') >= 0 || clean.indexOf('\\') >= 0) {
            return null;
        }
        try {
            URI resolved;
            if (clean.startsWith("?")) {
                String baseNoQuery = base.toString().split("\\?", 2)[0];
                resolved = new URI(baseNoQuery + clean);
            } else {
                resolved = base.resolve(clean);
            }
            String scheme = resolved.getScheme();
            String host = resolved.getHost();
            if (scheme == null || host == null || host.isEmpty()) return null;
            if ("http".equalsIgnoreCase(scheme) && upgradeHttpToHttps) {
                resolved = new URI("https" + resolved.toASCIIString().substring(4));
                scheme = "https";
            }
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return null;
            return resolved;
        } catch (URISyntaxException | IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean containsStreamInf(String text) {
        return text.contains("#EXT-X-STREAM-INF") || text.toUpperCase(Locale.ROOT).contains("#EXT-X-STREAM-INF");
    }

    private static Map<String, String> parseAttrs(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return map;
        Matcher m = ATTR_PAIR.matcher(raw);
        while (m.find()) {
            map.put(m.group(1).toUpperCase(Locale.ROOT), m.group(2).trim());
        }
        return map;
    }

    private static String unquote(String v) {
        if (v == null) return "";
        String t = v.trim();
        return t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"") ? t.substring(1, t.length() - 1) : t;
    }

    private static int[] parseResolution(String raw) {
        if (raw == null || raw.isEmpty()) return new int[]{0, 0};
        Matcher m = RESOLUTION.matcher(raw);
        if (!m.find()) return new int[]{0, 0};
        try {
            int w = Integer.parseInt(m.group(1));
            int h = Integer.parseInt(m.group(2));
            if (w >= 64 && w <= 15360 && h >= 64 && h <= 8640) return new int[]{w, h};
        } catch (NumberFormatException ignored) {}
        return new int[]{0, 0};
    }

    private static long parseLongSafe(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            long v = Long.parseLong(raw.trim());
            return v > 0 ? v : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static double parseDoubleSafe(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            double v = Double.parseDouble(raw.trim());
            return Double.isFinite(v) && v > 0 ? v : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static boolean isAudioOnly(int width, int height, String codecs, String videoGroup) {
        if ("NONE".equalsIgnoreCase(videoGroup == null ? "" : videoGroup.trim())) return true;
        if (width > 0 && height > 0) return false;
        if (codecs == null || codecs.trim().isEmpty()) return false;
        String lower = codecs.toLowerCase(Locale.ROOT);
        boolean hasVideo = lower.contains("avc1") || lower.contains("avc3") || lower.contains("hev1")
            || lower.contains("hvc1") || lower.contains("dvh1") || lower.contains("dvhe")
            || lower.contains("vp09") || lower.contains("vp8") || lower.contains("av01")
            || lower.contains("mp4v") || lower.contains("mp2v");
        boolean hasAudio = lower.contains("mp4a") || lower.contains("ac-3") || lower.contains("ec-3")
            || lower.contains("opus") || lower.contains("flac") || lower.contains("alac");
        return !hasVideo && hasAudio;
    }

    private static String formatBitrate(long bps) {
        if (bps >= 1_000_000L) {
            return String.format(Locale.ROOT, "%.1fMbps", bps / 1_000_000.0);
        }
        return Math.max(1L, Math.round(bps / 1000.0)) + "kbps";
    }
}
