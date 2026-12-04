package io.github.jackotom.hongguo.android;

import java.io.IOException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Read-only fetcher for public Hongguo series ratings, hot series reviews, and public
 *  episode preview reviews. Uses official detail/token routes only (never numeric /player/<sid>/<num>). */
final class SeriesReviewsClient {
    private static final int MAX_REVIEWS = 25;
    private static final int MAX_CACHE = 32;
    private static final long CACHE_TTL_MS = 60_000L;
    private static final String NOTICE_FULL = "展示官网公开热门评论，更多评论请到红果短剧 App 查看。";
    private static final String NOTICE_SERIES_ONLY = "官网仅公开前几集单集评论，当前展示本剧公开热门短评。";

    private static final class CacheEntry {
        final JSONObject payload;
        final long expiresAt;
        CacheEntry(JSONObject payload, long expiresAt) {
            this.payload = payload;
            this.expiresAt = expiresAt;
        }
    }

    private static final LinkedHashMap<String, CacheEntry> CACHE = new LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
            return size() > MAX_CACHE;
        }
    };

    private SeriesReviewsClient() { }

    static JSONObject load(String seriesId, String episodeWebId) throws Exception {
        if (seriesId == null || !seriesId.matches("[0-9]{6,30}")) {
            throw new IOException("剧集编号无效");
        }
        String token = (episodeWebId != null && episodeWebId.matches(SiteCatalog.WEB_TOKEN)) ? episodeWebId : "";
        String key = seriesId + "|" + token;
        long now = System.currentTimeMillis();
        synchronized (CACHE) {
            CacheEntry cached = CACHE.get(key);
            if (cached != null && cached.expiresAt > now) {
                return new JSONObject(cached.payload.toString());
            }
        }

        long totalDeadline = System.nanoTime() + 16_000_000_000L;
        JSONObject detailParsed = null;
        try {
            long hopDeadline = Math.min(totalDeadline, System.nanoTime() + 9_000_000_000L);
            NetworkGuard.Reply reply = NetworkGuard.get(SiteCatalog.ORIGIN + "/detail?series_id=" + seriesId, hopDeadline);
            if (reply.status == 200) {
                detailParsed = parsePublicReviews(reply.body, seriesId, false);
            }
        } catch (Exception ignored) { }

        JSONObject episodeParsed = null;
        boolean needPlayerFallback = detailParsed == null
            || detailParsed.optJSONArray("seriesReviews") == null
            || detailParsed.optJSONArray("seriesReviews").length() == 0;
        if ((!token.isEmpty() || needPlayerFallback) && System.nanoTime() < totalDeadline - 1_500_000_000L) {
            String playerPath = !token.isEmpty()
                ? ("/player/" + seriesId + "/" + token)
                : ("/player/" + seriesId);
            try {
                NetworkGuard.Reply reply = NetworkGuard.get(SiteCatalog.ORIGIN + playerPath, totalDeadline);
                if (reply.status == 200) {
                    episodeParsed = parsePublicReviews(reply.body, seriesId, true);
                }
            } catch (Exception ignored) { }
        }

        if (detailParsed == null && episodeParsed == null) {
            throw new IOException("公开热门短评暂不可用，请稍后重试");
        }

        JSONObject socialSource = detailParsed != null ? detailParsed : episodeParsed;
        JSONObject out = new JSONObject();
        out.put("seriesId", seriesId);
        out.put("rating", socialSource != null ? socialSource.optDouble("rating", 0d) : 0d);
        out.put("ratingCount", socialSource != null ? socialSource.optLong("ratingCount", 0L) : 0L);
        out.put("likeCount", socialSource != null ? socialSource.optLong("likeCount", 0L) : 0L);
        out.put("favoriteCount", socialSource != null ? socialSource.optLong("favoriteCount", 0L) : 0L);

        JSONArray seriesItems = detailParsed != null && detailParsed.optJSONArray("seriesReviews") != null
            ? detailParsed.optJSONArray("seriesReviews") : new JSONArray();
        long seriesTotal = detailParsed != null ? detailParsed.optLong("seriesTotal", seriesItems.length()) : 0L;
        JSONArray epItems = episodeParsed != null && episodeParsed.optJSONArray("episodeReviews") != null
            ? episodeParsed.optJSONArray("episodeReviews") : new JSONArray();
        long epTotal = episodeParsed != null ? episodeParsed.optLong("episodeTotal", epItems.length()) : 0L;

        out.put("seriesTotal", seriesTotal);
        out.put("seriesReviews", seriesItems);
        out.put("episodeTotal", epTotal);
        out.put("episodeReviews", epItems);
        out.put("hasEpisodeReviews", epItems.length() > 0);
        out.put("notice", epItems.length() > 0 ? NOTICE_FULL : NOTICE_SERIES_ONLY);

        synchronized (CACHE) {
            CACHE.put(key, new CacheEntry(out, System.currentTimeMillis() + CACHE_TTL_MS));
        }
        return new JSONObject(out.toString());
    }

    /** Pure parser exposed for offline unit testing. */
    static JSONObject parsePublicReviews(String html, String seriesId, boolean expectEpisode) throws Exception {
        if (seriesId == null || !seriesId.matches("[0-9]{6,30}")) throw new IOException("剧集编号无效");
        JSONObject loaders = EpisodeResolver.extractRouterData(html).optJSONObject("loaderData");
        if (loaders == null) throw new IOException("来源页面缺少公开评论数据");
        JSONObject data = null;
        for (Iterator<String> it = loaders.keys(); it.hasNext(); ) {
            JSONObject candidate = loaders.optJSONObject(it.next());
            if (candidate != null && candidate.optJSONObject("seriesDetail") != null
                    && !Boolean.FALSE.equals(candidate.opt("isSuccess"))) {
                data = candidate;
                break;
            }
        }
        if (data == null) throw new IOException("来源页面未返回剧集社交信息");
        JSONObject detail = data.optJSONObject("seriesDetail");
        String actualSid = detail == null ? "" : String.valueOf(detail.opt("series_id")).trim();
        if (!seriesId.equals(actualSid)) throw new IOException("来源页面剧集编号不匹配");

        JSONObject result = new JSONObject().put("seriesId", seriesId);
        JSONObject social = data.optJSONObject("seriesSocialInfo");
        if (social != null) {
            double rating = parseDouble(social.opt("rating"));
            if (rating > 0d && rating <= 10d) result.put("rating", rating);
            result.put("ratingCount", parseLong(social.opt("rating_count")));
            result.put("likeCount", parseLong(social.opt("series_like_count")));
            result.put("favoriteCount", parseLong(social.opt("series_favorite_count")));
            JSONObject rev = social.optJSONObject("reviews");
            if (rev != null) {
                result.put("seriesTotal", parseLong(rev.opt("total_count")));
                result.put("seriesReviews", extractReviewItems(rev.optJSONArray("reviews")));
            }
        }
        if (expectEpisode) {
            JSONObject epSocial = data.optJSONObject("episodeSocialInfo");
            JSONObject epRev = epSocial == null ? null : epSocial.optJSONObject("reviews");
            if (epRev != null) {
                result.put("episodeTotal", parseLong(epRev.opt("total_count")));
                result.put("episodeReviews", extractReviewItems(epRev.optJSONArray("reviews")));
            }
        }
        return result;
    }

    private static JSONArray extractReviewItems(JSONArray raw) throws JSONException {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < raw.length() && out.length() < MAX_REVIEWS; i++) {
            JSONObject row = raw.optJSONObject(i);
            if (row == null) continue;
            String content = cleanText(row.optString("content", ""), 2000);
            if (content.isEmpty()) continue;
            String author = cleanText(row.optString("user_name", ""), 80);
            if (author.isEmpty()) author = "红果观众";
            long created = parseLong(row.opt("create_time"));
            if (created > 0L && created < 1_000_000_000_000L) created *= 1000L;
            long likes = parseLong(row.opt("digg_count"));
            double rating = parseDouble(row.opt("rating"));
            String dedupeKey = author + "|" + created + "|" + content;
            if (!seen.add(dedupeKey)) continue;
            JSONObject item = new JSONObject()
                .put("author", author)
                .put("content", content)
                .put("likes", likes)
                .put("createdAt", created);
            if (rating > 0d && rating <= 10d) item.put("rating", rating);
            out.put(item);
        }
        return out;
    }

    private static String cleanText(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = raw.replace('\r', ' ').replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]", "").trim();
        if (cleaned.length() > maxLen) cleaned = cleaned.substring(0, maxLen) + "…";
        return cleaned;
    }

    private static long parseLong(Object raw) {
        if (raw == null) return 0L;
        try {
            if (raw instanceof Number) return Math.max(0L, ((Number) raw).longValue());
            String s = String.valueOf(raw).trim();
            if (s.matches("[0-9]{1,16}")) return Long.parseLong(s);
        } catch (Exception ignored) { }
        return 0L;
    }

    private static double parseDouble(Object raw) {
        if (raw == null) return 0d;
        try {
            if (raw instanceof Number) {
                double d = ((Number) raw).doubleValue();
                return Double.isFinite(d) && d > 0d ? d : 0d;
            }
            String s = String.valueOf(raw).trim();
            if (!s.isEmpty()) {
                double d = Double.parseDouble(s);
                return Double.isFinite(d) && d > 0d ? d : 0d;
            }
        } catch (Exception ignored) { }
        return 0d;
    }
}
