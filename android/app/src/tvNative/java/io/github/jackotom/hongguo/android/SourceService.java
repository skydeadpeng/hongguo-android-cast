package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.IOException;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** No-op SourceService stub for tvNative so the standalone native TV flavor
 *  drops Rhino, Jsoup, and the 21-source WebView runtime cleanly. */
final class SourceService {
    interface Reply {
        void success(Object result, String playbackSession);
        void failure(String code, String message);
    }

    private static final SourceService INSTANCE = new SourceService();

    private SourceService() { }

    static SourceService shared(Context context) {
        return INSTANCE;
    }

    void submit(JSONObject params, Reply reply) {
        if (reply != null) reply.failure("UNSUPPORTED", "原生电视版不包含外部影视来源");
    }

    String openPlaybackSession(String sourceId, String seriesId, String episodeId) throws Exception {
        throw new IOException("原生电视版不包含外部影视来源");
    }

    String openPlaybackSession(String sourceId, String seriesId, String episodeId, int preferredVariantIndex) throws Exception {
        throw new IOException("原生电视版不包含外部影视来源");
    }

    SourcePlaybackSessions.Session openCastSession(String sourceId, String seriesId, String episodeId, int preferredVariantIndex, BooleanSupplier alive) throws Exception {
        throw new IOException("原生电视版不包含外部影视来源");
    }
}
