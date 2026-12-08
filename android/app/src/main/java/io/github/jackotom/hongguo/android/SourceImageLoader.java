package io.github.jackotom.hongguo.android;

import android.net.Uri;
import android.util.Base64;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Handles external source cover images that WebView cannot render directly:
 *  - Douban poster CDNs requiring a Douban Referer
 *  - Public AES-128-CBC encrypted covers (/upload_01/upload/...) used by huangguoai/yeguo
 *  - Single-byte XOR (0x12) data-URI .txt covers (/resources/.../*.txt) used by beabox */
final class SourceImageLoader {
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    private static final byte[] AES_KEY = "f5d965df75336270".getBytes(StandardCharsets.UTF_8);
    private static final byte[] AES_IV = "97b60394abc2fbe1".getBytes(StandardCharsets.UTF_8);
    private static volatile OkHttpClient client;

    private SourceImageLoader() {}

    static boolean handles(Uri url) {
        if (url == null || !"https".equalsIgnoreCase(url.getScheme())) return false;
        String host = url.getHost();
        if (host == null || host.isEmpty()) return false;
        String lowerHost = host.toLowerCase(Locale.ROOT);
        String path = url.getPath() == null ? "" : url.getPath().toLowerCase(Locale.ROOT);
        if (lowerHost.equals("doubanio.com") || lowerHost.endsWith(".doubanio.com")) return true;
        if (path.contains("/upload_01/upload/")) return true;
        return path.contains("/resources/") && path.endsWith(".txt");
    }

    static byte[] fetchDecodedBytes(Uri url) {
        if (url == null) return null;
        try {
            URI target = SourcePlaybackSessions.mediaAddress(url.toString());
            String lowerHost = target.getHost().toLowerCase(Locale.ROOT);
            String path = target.getPath() == null ? "" : target.getPath().toLowerCase(Locale.ROOT);
            Request.Builder req = new Request.Builder()
                .url(target.toASCIIString())
                .header("User-Agent", NetworkGuard.UA)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
            if (lowerHost.equals("doubanio.com") || lowerHost.endsWith(".doubanio.com")) {
                req.header("Referer", "https://movie.douban.com/");
            }
            byte[] raw;
            try (Response response = httpClient().newCall(req.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) return null;
                ResponseBody body = response.body();
                if (body.contentLength() > MAX_IMAGE_BYTES) return null;
                raw = readBounded(body.byteStream());
            }
            byte[] decoded = raw;
            String mime = sniffMime(decoded);
            if (mime == null && path.contains("/resources/") && path.endsWith(".txt")) {
                decoded = decodeBeaboxXor(raw);
                if (decoded == null) return null;
            } else if (mime == null && path.contains("/upload_01/upload/") && raw.length >= 16 && raw.length % 16 == 0) {
                decoded = decryptAesCbc(raw);
                if (decoded == null) return null;
            }
            return decoded;
        } catch (Exception ignored) {
            return null;
        }
    }

    static WebResourceResponse load(Uri url) {
        try {
            URI target = SourcePlaybackSessions.mediaAddress(url.toString());
            String lowerHost = target.getHost().toLowerCase(Locale.ROOT);
            String path = target.getPath() == null ? "" : target.getPath().toLowerCase(Locale.ROOT);
            Request.Builder req = new Request.Builder()
                .url(target.toASCIIString())
                .header("User-Agent", NetworkGuard.UA)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
            if (lowerHost.equals("doubanio.com") || lowerHost.endsWith(".doubanio.com")) {
                req.header("Referer", "https://movie.douban.com/");
            }
            byte[] raw;
            String upstreamType;
            try (Response response = httpClient().newCall(req.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) return null;
                ResponseBody body = response.body();
                if (body.contentLength() > MAX_IMAGE_BYTES) return null;
                raw = readBounded(body.byteStream());
                upstreamType = response.header("Content-Type", "");
            }
            byte[] decoded = raw;
            String mime = sniffMime(decoded);
            if (mime == null && path.contains("/resources/") && path.endsWith(".txt")) {
                decoded = decodeBeaboxXor(raw);
                if (decoded == null) return null;
                mime = sniffMime(decoded);
            } else if (mime == null && path.contains("/upload_01/upload/") && raw.length >= 16 && raw.length % 16 == 0) {
                decoded = decryptAesCbc(raw);
                if (decoded == null) return null;
                mime = sniffMime(decoded);
            }
            if (mime == null) {
                String clean = upstreamType == null ? "" : upstreamType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                mime = clean.startsWith("image/") ? clean : "image/jpeg";
            }
            Map<String, String> headers = new HashMap<>();
            headers.put("Cache-Control", "public, max-age=86400");
            headers.put("Access-Control-Allow-Origin", "*");
            return new WebResourceResponse(mime, null, 200, "OK", headers, new ByteArrayInputStream(decoded));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static OkHttpClient httpClient() {
        if (client != null) return client;
        synchronized (SourceImageLoader.class) {
            if (client != null) return client;
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(true)
                .retryOnConnectionFailure(true)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .dns(host -> {
                    try {
                        URI uri = SourcePlaybackSessions.mediaAddress("https://" + host);
                        return Arrays.asList(NetworkGuard.sourceAddresses(uri, System.nanoTime() + 8_000_000_000L));
                    } catch (IOException error) {
                        throw new UnknownHostException("封面域名解析失败");
                    }
                });
            LegacyTlsCompat.configure(b);
            client = b.build();
            return client;
        }
    }

    private static byte[] readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(32768);
        byte[] buf = new byte[16384];
        int total = 0, n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_IMAGE_BYTES) throw new IOException("image too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] decryptAesCbc(byte[] raw) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(AES_KEY, "AES"), new IvParameterSpec(AES_IV));
            return cipher.doFinal(raw);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static final int BEABOX_XOR_PREFIX = 4096;

    private static byte[] decodeBeaboxXor(byte[] raw) {
        if (raw == null || raw.length < 32) return null;
        byte[] copy = Arrays.copyOf(raw, raw.length);
        int limit = Math.min(copy.length, BEABOX_XOR_PREFIX);
        for (int i = 0; i < limit; i++) copy[i] = (byte) (copy[i] ^ 0x12);
        String text = new String(copy, StandardCharsets.US_ASCII).trim();
        if (!text.startsWith("data:image/")) return null;
        int comma = text.indexOf(";base64,");
        if (comma < 0 || comma > 64) return null;
        try {
            return Base64.decode(text.substring(comma + 8), Base64.DEFAULT);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String sniffMime(byte[] b) {
        if (b == null || b.length < 12) return null;
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) return "image/jpeg";
        if ((b[0] & 0xff) == 0x89 && b[1] == 0x50 && b[2] == 0x4e && b[3] == 0x47) return "image/png";
        if (b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x38) return "image/gif";
        if (b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46
            && b[8] == 0x57 && b[9] == 0x45 && b[10] == 0x42 && b[11] == 0x50) return "image/webp";
        return null;
    }
}
