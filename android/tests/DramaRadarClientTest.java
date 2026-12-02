package io.github.jackotom.hongguo.android;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

public final class DramaRadarClientTest {
    private static int passed = 0;

    private static void check(boolean cond, String label) {
        if (!cond) throw new AssertionError("FAILED: " + label);
        passed++;
    }

    private static String sampleJson(String date) {
        return "{\"schema\":1,\"date\":\"" + date + "\",\"prev_date\":\"2026-12-01\","
            + "\"history_days\":51,\"dashboard_url\":\"https://skydeadpeng.github.io/drama-radar/\","
            + "\"insights\":[],\"rising_tags\":[],\"lists\":{\"potential\":[]},\"board_trends\":{}}";
    }

    public static void main(String[] args) throws Exception {
        // 1. Candidate ordering & preferred-route prioritization
        List<DramaRadarClient.Candidate> base = DramaRadarClient.candidates("");
        check(base.size() == UpdatePolicy.PROXY_HOSTS.length + 3, "candidate count includes proxies + jsdelivr + direct + pages");
        check("pages".equals(base.get(base.size() - 1).routeKey), "pages fallback is last");

        List<DramaRadarClient.Candidate> reordered = DramaRadarClient.candidates("jsdelivr");
        check("jsdelivr".equals(reordered.get(0).routeKey), "preferred route moves to front");
        check(reordered.size() == base.size(), "reordering preserves all fallbacks");

        // 2. Strict payload validation rejects non-JSON / wrong schema / bad date
        check(DramaRadarClient.parsePayload(null) == null, "null rejected");
        check(DramaRadarClient.parsePayload("<html>502</html>") == null, "HTML rejected");
        check(DramaRadarClient.parsePayload("{\"schema\":2,\"date\":\"2026-12-02\",\"lists\":{},\"board_trends\":{}}") == null, "wrong schema rejected");
        check(DramaRadarClient.parsePayload("{\"schema\":1,\"date\":\"bad\",\"lists\":{},\"board_trends\":{}}") == null, "bad date rejected");
        check(DramaRadarClient.parsePayload(sampleJson("2026-12-02")) != null, "valid payload accepted");

        // 3. Mirror failover + disk cache hit + preferred route persistence + force refresh + stale fallback
        File dir = Files.createTempDirectory("hongguo-radar-test").toFile();
        File cache = new File(dir, DramaRadarClient.CACHE_FILE);
        try {
            long t0 = 1_764_640_000_000L;
            List<String> tried1 = new ArrayList<>();
            JSONObject first = DramaRadarClient.fetch(cache, false, t0, () -> false, url -> {
                tried1.add(url);
                if (url.contains("cdn.jsdelivr.net")) return sampleJson("2026-12-02");
                return "<html>blocked</html>";
            });
            check(first != null, "first fetch succeeds via jsdelivr failover");
            check(!first.optBoolean("_from_cache"), "first fetch is fresh");
            check("jsdelivr".equals(first.optString("_route")), "winning route recorded");
            check(tried1.size() == UpdatePolicy.PROXY_HOSTS.length + 1, "proxies failed over to jsdelivr");
            check(cache.isFile(), "cache file written");

            // Within TTL: returns disk cache without touching network
            List<String> tried2 = new ArrayList<>();
            JSONObject cachedHit = DramaRadarClient.fetch(cache, false, t0 + 60_000L, () -> false, url -> {
                tried2.add(url);
                return null;
            });
            check(cachedHit != null && cachedHit.optBoolean("_from_cache") && !cachedHit.optBoolean("_stale"), "TTL hit returns non-stale cache");
            check(tried2.isEmpty(), "TTL hit avoids network");

            // Force refresh tries preferred route ("jsdelivr") first!
            List<String> tried3 = new ArrayList<>();
            JSONObject forced = DramaRadarClient.fetch(cache, true, t0 + 120_000L, () -> false, url -> {
                tried3.add(url);
                return sampleJson("2026-12-03");
            });
            check(forced != null && "2026-12-03".equals(forced.optString("date")), "force refresh fetches new date");
            check(tried3.size() == 1 && tried3.get(0).contains("cdn.jsdelivr.net"), "force refresh prioritized last working route");

            // Expired TTL + all mirrors fail -> gracefully returns stale disk cache
            JSONObject stale = DramaRadarClient.fetch(cache, false, t0 + 120_000L + DramaRadarClient.CACHE_TTL_MS + 1000L, () -> false, url -> null);
            check(stale != null && stale.optBoolean("_from_cache") && stale.optBoolean("_stale"), "expired offline returns stale cache");
            check("2026-12-03".equals(stale.optString("date")), "stale cache retains latest valid payload");
        } finally {
            if (cache.exists()) cache.delete();
            dir.delete();
        }

        System.out.println("DRAMA_RADAR_CLIENT_TEST_OK passed=" + passed);
    }
}
