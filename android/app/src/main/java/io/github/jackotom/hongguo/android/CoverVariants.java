package io.github.jackotom.hongguo.android;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Official cover URLs are byte-CDN templates whose trailing extension selects the
 * delivered format: the original bytes are HEIC (".image"/".heic"), which old TV
 * WebViews cannot decode. Asking the CDN for ".webp" returns the same picture in
 * a format every supported Android can render, no proxy or transcoder needed.
 */
final class CoverVariants {
    private static final Pattern NOVEL_PIC_HEIC = Pattern.compile("^(/novel-pic/[A-Za-z0-9_-]{8,128})~.+\\.(?:heic|image)$", Pattern.CASE_INSENSITIVE);
    private CoverVariants() { }
    /** Returns the webp twin of a HEIC-template cover URL, or null when the URL is not one. */
    static String webp(String url) {
        if (url == null) return null;
        if (url.regionMatches(true, url.length() - 5, ".heic", 0, 5)) return url.substring(0, url.length() - 5) + ".webp";
        if (url.regionMatches(true, url.length() - 6, ".image", 0, 6)) return url.substring(0, url.length() - 6) + ".webp";
        return null;
    }
    /** Unsigned public WebP twin on p3-novel.byteimg.com for signed /novel-pic/...~...heic?lk3s=...
     *  covers returned by video_detail/v1 when older Android (< API 28) cannot decode raw HEIC. */
    static String publicWebp(String url) {
        if (url == null || url.isEmpty() || url.length() > 4096) return null;
        try {
            URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null) return null;
            if (uri.getPort() != -1 && uri.getPort() != 443) return null;
            String host = uri.getHost();
            if (host == null) return null;
            String lower = host.toLowerCase(Locale.ROOT);
            if (!lower.equals("fqnovelpic.com") && !lower.endsWith(".fqnovelpic.com")
                    && !lower.equals("byteimg.com") && !lower.endsWith(".byteimg.com")) return null;
            String path = uri.getRawPath();
            if (path == null) return null;
            Matcher m = NOVEL_PIC_HEIC.matcher(path);
            if (!m.matches()) return null;
            String candidate = "https://p3-novel.byteimg.com" + m.group(1) + "~tplv-shrink:640:0.webp";
            return candidate.equals(url) ? null : candidate;
        } catch (Exception ignored) {
            return null;
        }
    }
}
