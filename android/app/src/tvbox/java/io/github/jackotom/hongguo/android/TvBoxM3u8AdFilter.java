package io.github.jackotom.hongguo.android;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HLS (m3u8) playlist ad-segment filter & URI rewriter for TVBox media proxy.
 *  - Strips ad segments matching config rule regexes or short discontinuity ad blocks.
 *  - Rewrites relative segment/key/map URIs into absolute or loopback proxy URLs. */
final class TvBoxM3u8AdFilter {
    private static final Pattern URI_ATTR = Pattern.compile("(URI|URL)=\"([^\"]*)\"");
    private static final Pattern EXTINF_DUR = Pattern.compile("#EXTINF:([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern IV_ATTR = Pattern.compile("(?:^|[,:])\\s*IV=", Pattern.CASE_INSENSITIVE);

    interface UrlRewriter {
        String rewrite(String absoluteUrl, boolean isPlaylist);
    }

    private TvBoxM3u8AdFilter() {}

    static String filterAndRewrite(String content, URI baseUri, List<Pattern> adPatterns, UrlRewriter rewriter) {
        if (content == null || content.isEmpty()) return "";
        String[] rawLines = content.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        boolean isMaster = content.contains("#EXT-X-STREAM-INF");
        if (isMaster) {
            return rewriteMaster(rawLines, baseUri, rewriter);
        }

        // Parse media playlist into header + segments while tracking active #EXT-X-KEY / #EXT-X-MAP
        // and original media sequence numbers so dropping ad segments never loses keys/maps or
        // corrupts implicit-IV AES-128 decryption (RFC 8216 Section 5.2).
        List<String> header = new ArrayList<>();
        List<Segment> segments = new ArrayList<>();
        List<String> pendingMeta = new ArrayList<>();
        boolean inHeader = true;
        boolean nextDiscontinuity = false;
        long mediaSequence = 0L;
        String activeKey = "";
        String activeMap = "";

        for (String raw : rawLines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                try {
                    mediaSequence = Long.parseLong(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
                } catch (Exception ignored) {}
                if (inHeader) header.add(line);
                continue;
            }
            if (line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE")) {
                inHeader = false;
                nextDiscontinuity = true;
                continue;
            }
            if (line.startsWith("#EXTINF:")) {
                inHeader = false;
                pendingMeta.add(line);
                continue;
            }
            if (line.startsWith("#EXT-X-KEY:")) {
                activeKey = rewriteUriAttributes(line, baseUri, rewriter, false);
                continue;
            }
            if (line.startsWith("#EXT-X-MAP:")) {
                activeMap = rewriteUriAttributes(line, baseUri, rewriter, false);
                continue;
            }
            if (line.startsWith("#EXT-X-BYTERANGE:") || line.startsWith("#EXT-X-PROGRAM-DATE-TIME:")) {
                String rewrittenLine = rewriteUriAttributes(line, baseUri, rewriter, false);
                if (inHeader) header.add(rewrittenLine);
                else pendingMeta.add(rewrittenLine);
                continue;
            }
            if (line.startsWith("#EXT-X-ENDLIST")) {
                continue;
            }
            if (line.startsWith("#")) {
                if (inHeader) header.add(line);
                else pendingMeta.add(line);
                continue;
            }
            // Segment URI line
            inHeader = false;
            String abs = resolveUrl(baseUri, line);
            double dur = extractDuration(pendingMeta);
            long origSeq = mediaSequence + segments.size();
            Segment seg = new Segment(new ArrayList<>(pendingMeta), abs, dur, nextDiscontinuity, origSeq, activeKey, activeMap);
            segments.add(seg);
            pendingMeta.clear();
            nextDiscontinuity = false;
        }

        boolean[] drop = new boolean[segments.size()];
        if (adPatterns != null && !adPatterns.isEmpty()) {
            for (int i = 0; i < segments.size(); i++) {
                String u = segments.get(i).url;
                for (Pattern p : adPatterns) {
                    if (p != null && p.matcher(u).find()) {
                        drop[i] = true;
                        break;
                    }
                }
            }
        }

        // Heuristic: drop obvious ad-inserted discontinuity blocks whose host/path differs from
        // the dominant stream prefix and total block duration is short (<= 65s).
        if (segments.size() >= 8) {
            markDiscontinuityAds(segments, drop);
        }

        // Safety valve: never drop more than 50% of segments (avoid false positive killing valid video)
        int dropped = 0;
        for (boolean d : drop) if (d) dropped++;
        if (dropped > segments.size() / 2) {
            java.util.Arrays.fill(drop, false);
        }

        StringBuilder out = new StringBuilder(content.length() + 512);
        for (String h : header) out.append(h).append('\n');
        boolean needDiscontinuityBeforeNext = false;
        boolean emittedAny = false;
        long emittedCount = 0L;
        String lastEmittedKey = "";
        String lastEmittedMap = "";
        for (int i = 0; i < segments.size(); i++) {
            Segment seg = segments.get(i);
            if (drop[i]) {
                if (emittedAny) needDiscontinuityBeforeNext = true;
                continue;
            }
            if (emittedAny && (seg.discontinuity || needDiscontinuityBeforeNext)) {
                out.append("#EXT-X-DISCONTINUITY\n");
            }
            needDiscontinuityBeforeNext = false;
            if (!seg.activeMap.isEmpty() && !seg.activeMap.equals(lastEmittedMap)) {
                out.append(seg.activeMap).append('\n');
                lastEmittedMap = seg.activeMap;
            }
            String desiredKey = seg.activeKey;
            if (isImplicitIvAes128(desiredKey)) {
                long emittedSeq = mediaSequence + emittedCount;
                if (emittedSeq != seg.origSeq) {
                    desiredKey = desiredKey + ",IV=" + formatSeqIv(seg.origSeq);
                }
            }
            if (!desiredKey.isEmpty() && !desiredKey.equals(lastEmittedKey)) {
                out.append(desiredKey).append('\n');
                lastEmittedKey = desiredKey;
            }
            for (String m : seg.meta) out.append(m).append('\n');
            String finalUrl = rewriter != null ? rewriter.rewrite(seg.url, false) : seg.url;
            out.append(finalUrl).append('\n');
            emittedAny = true;
            emittedCount++;
        }
        if (content.contains("#EXT-X-ENDLIST")) {
            out.append("#EXT-X-ENDLIST\n");
        }
        return out.toString();
    }

    private static boolean isImplicitIvAes128(String keyLine) {
        if (keyLine == null || keyLine.isEmpty()) return false;
        String up = keyLine.toUpperCase(Locale.ROOT);
        return up.contains("METHOD=AES-128") && !IV_ATTR.matcher(keyLine).find();
    }

    private static String formatSeqIv(long seq) {
        return String.format(Locale.ROOT, "0x%032x", seq);
    }

    private static String rewriteMaster(String[] rawLines, URI baseUri, UrlRewriter rewriter) {
        StringBuilder out = new StringBuilder();
        for (String raw : rawLines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#")) {
                boolean isMediaTag = line.startsWith("#EXT-X-MEDIA:") || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:");
                out.append(rewriteUriAttributes(line, baseUri, rewriter, isMediaTag)).append('\n');
            } else {
                String abs = resolveUrl(baseUri, line);
                out.append(rewriter != null ? rewriter.rewrite(abs, true) : abs).append('\n');
            }
        }
        return out.toString();
    }

    private static void markDiscontinuityAds(List<Segment> segments, boolean[] drop) {
        // Count dominant host+first-path-segment
        java.util.Map<String, Integer> freq = new java.util.HashMap<>();
        for (Segment s : segments) {
            String sig = streamSignature(s.url);
            freq.put(sig, freq.getOrDefault(sig, 0) + 1);
        }
        String dominant = "";
        int maxCount = 0;
        for (java.util.Map.Entry<String, Integer> e : freq.entrySet()) {
            if (e.getValue() > maxCount) {
                maxCount = e.getValue();
                dominant = e.getKey();
            }
        }
        if (dominant.isEmpty() || maxCount < segments.size() * 0.6) return;

        int i = 0;
        while (i < segments.size()) {
            if (!segments.get(i).discontinuity) { i++; continue; }
            int start = i;
            double blockDur = 0;
            boolean allForeign = true;
            i++;
            while (i < segments.size() && !segments.get(i).discontinuity) {
                i++;
            }
            int end = i;
            for (int k = start; k < end; k++) {
                blockDur += segments.get(k).duration;
                if (dominant.equals(streamSignature(segments.get(k).url))) allForeign = false;
            }
            if (allForeign && blockDur > 0 && blockDur <= 65.0 && (end - start) <= 25) {
                for (int k = start; k < end; k++) drop[k] = true;
            }
        }
    }

    private static String streamSignature(String url) {
        try {
            URI u = URI.create(url);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            String path = u.getPath() == null ? "" : u.getPath();
            int slash = path.lastIndexOf('/');
            String dir = slash > 0 ? path.substring(0, slash) : "";
            return host + dir;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String rewriteUriAttributes(String line, URI baseUri, UrlRewriter rewriter, boolean isPlaylist) {
        if (rewriter == null) return line;
        Matcher m = URI_ATTR.matcher(line);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String attr = m.group(1);
            String val = m.group(2);
            if (val == null || val.isEmpty()) continue;
            String abs = resolveUrl(baseUri, val);
            String next = rewriter.rewrite(abs, isPlaylist || abs.toLowerCase(Locale.ROOT).contains(".m3u8"));
            m.appendReplacement(sb, Matcher.quoteReplacement(attr + "=\"" + next + "\""));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String resolveUrl(URI baseUri, String raw) {
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw;
        if (raw.startsWith("//")) return (baseUri != null && baseUri.getScheme() != null ? baseUri.getScheme() : "https") + ":" + raw;
        if (baseUri == null) return raw;
        try {
            return baseUri.resolve(raw).toASCIIString();
        } catch (Exception ignored) {
            return raw;
        }
    }

    private static double extractDuration(List<String> meta) {
        for (String line : meta) {
            Matcher m = EXTINF_DUR.matcher(line);
            if (m.find()) {
                try { return Double.parseDouble(m.group(1)); } catch (Exception ignored) {}
            }
        }
        return 0.0;
    }

    private static final class Segment {
        final List<String> meta;
        final String url;
        final double duration;
        final boolean discontinuity;
        final long origSeq;
        final String activeKey;
        final String activeMap;
        Segment(List<String> meta, String url, double duration, boolean discontinuity, long origSeq, String activeKey, String activeMap) {
            this.meta = meta;
            this.url = url;
            this.duration = duration;
            this.discontinuity = discontinuity;
            this.origSeq = origSeq;
            this.activeKey = activeKey == null ? "" : activeKey;
            this.activeMap = activeMap == null ? "" : activeMap;
        }
    }
}
