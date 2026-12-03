package io.github.jackotom.hongguo.android;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Offline tests for PlaybackRuntimeConfig: schema validation, allowlist bounds, mirrors and disk cache. */
public final class PlaybackRuntimeConfigTest {
    private static int checks;
    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) throws Exception {
        PlaybackRuntimeConfig.resetForTest();
        try {
            // 1. Built-in default policy shape
            PlaybackRuntimeConfig.Policy def = PlaybackRuntimeConfig.current();
            check("auto".equals(def.channel), "default channel auto");
            check("auto".equals(def.medusaMode), "default medusaMode auto");
            check(def.versionCode == 74532 && "7.4.5.32".equals(def.versionName), "default version 7.4.5.32");
            check(def.field21 == 312 && def.deviceField21 == 369, "default field21 312/369");
            check(def.preloadDeviceLevel == 4 && def.playerDeviceLevel == 1 && def.videoTabDeviceLevel == 1, "default device levels");
            check(def.sdkFallback && !def.sdkFirst(), "default sdkFallback=true, sdkFirst=false");
            check(def.effectiveOrder().equals(Arrays.asList(
                "player_v1_device", "preload_device", "preload_primary", "preload_backup", "video_tab", "video_tab_alt"
            )), "default 6-route ladder leads with real-device player/v1 and preload/v1");
            check(def.useRealDeviceMedusa("player_v1_device") && def.useRealDeviceMedusa("preload_device") && !def.useRealDeviceMedusa("preload_primary"), "auto medusaMode enables device layout only on *_device");
            check(def.field21For("preload_primary") == 312 && def.field21For("player_v1_device") == 369 && def.field21For("preload_device") == 369, "auto field21 selects 312 vs 369");

            // 2. Repository android/playback-runtime.json parses cleanly
            if (args.length > 0) {
                File repoFile = new File(args[0]);
                String repoRaw = new String(Files.readAllBytes(repoFile.toPath()), StandardCharsets.UTF_8);
                PlaybackRuntimeConfig.Policy repoPolicy = PlaybackRuntimeConfig.parse(repoRaw);
                check(repoPolicy != null, "repo android/playback-runtime.json parses cleanly");
                check(!repoPolicy.effectiveOrder().isEmpty()
                    && "player_v1_device".equals(repoPolicy.effectiveOrder().get(0)), "repo config leads with real-device player/v1");
                check(repoPolicy.versionCode >= 74532 && repoPolicy.field21 == 369 && repoPolicy.deviceField21 == 369
                    && repoPolicy.detailField21 == 369 && "device".equals(repoPolicy.medusaMode)
                    && repoPolicy.detailRealDeviceMedusa(), "repo config switches detail and playback to real-device f21=369");
            }

            // 3. Reject invalid/malicious envelopes
            for (String bad : new String[]{
                null, "", "   ", "<html>502 Bad Gateway</html>", "[]", "{}",
                "{\"schema\":2,\"playback\":{\"channel\":\"v5\"}}",
                "{\"schema\":1}",
                "{\"schema\":1,\"playback\":\"v5\"}"
            }) {
                check(PlaybackRuntimeConfig.parse(bad) == null, "reject invalid runtime config: " + bad);
            }

            // 4. Channel switches & unknown fallback
            PlaybackRuntimeConfig.Policy pPreload = PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"preload\"}}");
            check(pPreload != null && pPreload.effectiveOrder().equals(Arrays.asList("preload_primary", "preload_backup")), "channel preload");
            PlaybackRuntimeConfig.Policy pV5 = PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"V5\"}}");
            check(pV5 != null && pV5.effectiveOrder().equals(Arrays.asList("player_v1_device", "player_v1")), "channel v5");
            PlaybackRuntimeConfig.Policy pDev = PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"device\"}}");
            check(pDev != null && pDev.effectiveOrder().equals(Arrays.asList("player_v1_device", "preload_device", "video_tab_device")), "channel device");
            PlaybackRuntimeConfig.Policy pTab = PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"video_tab\"}}");
            check(pTab != null && pTab.effectiveOrder().equals(Arrays.asList("video_tab", "video_tab_alt", "video_tab_device")), "channel video_tab");
            PlaybackRuntimeConfig.Policy pSdk = PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"sdk\"}}");
            check(pSdk != null && pSdk.sdkFirst() && pSdk.effectiveOrder().equals(PlaybackRuntimeConfig.DEFAULT_ORDER), "channel sdk");
            PlaybackRuntimeConfig.Policy pUnknown = PlaybackRuntimeConfig.parse("{\"schema\":1,\"playback\":{\"channel\":\"evil-host\"}}");
            check(pUnknown != null && "auto".equals(pUnknown.channel) && pUnknown.effectiveOrder().equals(PlaybackRuntimeConfig.DEFAULT_ORDER), "unknown channel falls back to auto");

            // 5. Custom order deduplication, allowlist filtering, medusaMode & parameter bounds
            String customJson = "{\"schema\":1,\"playback\":{"
                + "\"channel\":\"auto\","
                + "\"order\":[\"player_v1_device\",\"https://evil.invalid\",\"player_v1_device\",\"preload_primary\"],"
                + "\"medusaMode\":\"device\","
                + "\"medusaFlags\":\"08\","
                + "\"versionCode\":74732,\"versionName\":\"7.4.7.32\","
                + "\"field21\":315,\"deviceField21\":371,"
                + "\"preloadDeviceLevel\":3,\"playerDeviceLevel\":2,\"videoTabDeviceLevel\":2,"
                + "\"sdkFallback\":false,"
                + "\"detailVersionCode\":74632,\"detailVersionName\":\"7.4.6.32\",\"detailField21\":318"
                + "}}";
            PlaybackRuntimeConfig.Policy custom = PlaybackRuntimeConfig.parse(customJson);
            check(custom != null, "custom policy parsed");
            check(custom.effectiveOrder().equals(Arrays.asList("player_v1_device", "preload_primary")), "allowlisted deduplicated custom order");
            check(custom.useRealDeviceMedusa("preload_primary") && custom.detailRealDeviceMedusa(), "medusaMode=device forces device layout everywhere");
            check("08".equals(custom.medusaFlags), "medusaFlags=08 accepted");
            check(custom.field21For("preload_primary") == 371, "medusaMode=device uses deviceField21");
            check(custom.versionCode == 74732 && "7.4.7.32".equals(custom.versionName), "version hot override");
            check(custom.detailVersionCode == 74632 && "7.4.6.32".equals(custom.detailVersionName) && custom.detailField21 == 318, "detail hot override");
            check(custom.preloadDeviceLevel == 3 && custom.playerDeviceLevel == 2 && custom.videoTabDeviceLevel == 2 && !custom.sdkFallback, "levels & sdkFallback");

            // Out-of-bounds values fall back safely
            String outOfBounds = "{\"schema\":1,\"playback\":{\"versionCode\":10,\"versionName\":\"bad;inject\",\"field21\":999999,\"deviceField21\":0,\"preloadDeviceLevel\":99,\"order\":[\"unknown\"]}}";
            PlaybackRuntimeConfig.Policy bounded = PlaybackRuntimeConfig.parse(outOfBounds);
            check(bounded != null && bounded.versionCode == 74532 && "7.4.5.32".equals(bounded.versionName)
                && bounded.field21 == 312 && bounded.deviceField21 == 369 && bounded.preloadDeviceLevel == 4
                && bounded.effectiveOrder().equals(PlaybackRuntimeConfig.DEFAULT_ORDER), "out-of-bounds values fall back to safe defaults");

            // 6. Mirror prioritization + refresh + disk cache + stale fallback
            List<PlaybackRuntimeConfig.Candidate> cands = PlaybackRuntimeConfig.candidates("jsdelivr");
            check(cands.size() == 7 && "jsdelivr".equals(cands.get(0).routeKey), "preferred mirror promoted to index 0");

            File tmpDir = Files.createTempDirectory("hg-runtime-cfg-test").toFile();
            File cache = new File(tmpDir, "playback-runtime-cache.json");
            try {
                AtomicInteger calls = new AtomicInteger();
                PlaybackRuntimeConfig.Policy refreshed = PlaybackRuntimeConfig.refreshNow(cache, 1_700_000_000_000L, url -> {
                    int n = calls.incrementAndGet();
                    if (n == 1) return "<html>proxy error</html>";
                    if (n == 2) return "{\"schema\":1,\"playback\":{\"channel\":\"v5\",\"versionCode\":74832,\"versionName\":\"7.4.8.32\"}}";
                    return null;
                });
                check(calls.get() == 2 && "v5".equals(refreshed.channel) && refreshed.versionCode == 74832, "HTML mirror error skipped, second mirror adopted");
                check(cache.isFile(), "valid remote config written to disk cache");
                PlaybackRuntimeConfig.CacheRecord rec = PlaybackRuntimeConfig.readCache(cache);
                check(rec != null && rec.fetchedAt == 1_700_000_000_000L && "v4.gh-proxy.org".equals(rec.route) && "v5".equals(rec.policy.channel), "disk cache preserves route and policy");

                // All mirrors down -> stale disk cache retained
                PlaybackRuntimeConfig.setForTest(PlaybackRuntimeConfig.Policy.DEFAULT);
                PlaybackRuntimeConfig.Policy stale = PlaybackRuntimeConfig.refreshNow(cache, 1_700_010_000_000L, url -> null);
                check("v5".equals(stale.channel) && stale.versionCode == 74832, "all mirrors failing retains stale disk cache");
            } finally {
                cache.delete();
                tmpDir.delete();
            }

            System.out.println("PlaybackRuntimeConfigTest PASS checks=" + checks + " networkRequests=0");
        } finally {
            PlaybackRuntimeConfig.resetForTest();
        }
    }
}
