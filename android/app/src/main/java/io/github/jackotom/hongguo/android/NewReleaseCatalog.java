package io.github.jackotom.hongguo.android;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Official App catalog endpoints for Android Discover and search backfill:
 * - Hot ranking boards (/reading/bookapi/bookmall/cell/change/v)
 * - Category catalog with hot_score/online_time sort and theme filters (/reading/distribution/category/landpage/v/)
 * - Near-seven-day new-release directory for Discover and same-day search backfill
 * All three use the registered anonymous identity of OfficialApiClient without any new signer.
 */
final class NewReleaseCatalog {
    static final String CATEGORY_API = "/reading/distribution/category/landpage/v/";
    static final String RANK_API = "/reading/bookapi/bookmall/cell/change/v";
    static final int PAGE_LIMIT = 50;
    static final int FEED_LIMIT = 24;
    static final int MAX_RESULTS = 200;
    static final int MAX_SESSION_LEN = 4096;
    static final String[][] GENRES = {{"default", "short_play"}, {"ai_series", "ai_series"}};

    private NewReleaseCatalog() { }

    static String reqScene(String genre) {
        if ("comic_series".equals(genre)) return "comic_series";
        if ("ai_series".equals(genre)) return "ai_series";
        return "default";
    }

    static String[] rankBoardParams(String board) {
        if ("hot-real-drama".equals(board)) return new String[]{"human", "human_hot_play"};
        if ("hot-comic-drama".equals(board)) return new String[]{"comic_series_rank", "comic_series_hot_play"};
        if ("hot-ai-drama".equals(board)) return new String[]{"ai_playlet", "ai_playlet_hot_play"};
        return new String[]{"all", "ranklist_hot_play_sc"};
    }

    static String normalizeBoard(String board) {
        if ("hot-real-drama".equals(board) || "hot-comic-drama".equals(board) || "hot-ai-drama".equals(board)) return board;
        return "hot-drama";
    }

    /** One new-release genre page body; kept intact for near-seven-day search backfill. */
    static JSONObject pageBody(String reqScene, String genre, int offset, String sessionId) throws JSONException {
        if (reqScene == null || genre == null || !reqScene.matches("[a-z_]{1,30}") || !genre.matches("[a-z_]{1,30}")
                || offset < 0 || sessionId == null || sessionId.length() > MAX_SESSION_LEN) throw new IllegalArgumentException("上新目录筛选无效");
        return new JSONObject()
                .put("filter_ids", "")
                .put("req_scene", reqScene)
                .put("offset", offset)
                .put("need_selector_panel", false)
                .put("limit", PAGE_LIMIT)
                .put("select_items", new JSONObject()
                        .put("genre", new JSONArray().put(genre))
                        .put("sort", new JSONArray().put("online_time"))
                        .put("category_dim_theme", new JSONArray())
                        .put("category_dim_role", new JSONArray())
                        .put("category_dim_epoch", new JSONArray())
                        .put("gender", new JSONArray())
                        .put("online_time", new JSONArray().put("days_7"))
                        .put("creation_status", new JSONArray()))
                .put("session_id", sessionId)
                .put("req_type", offset > 0 ? "only_content" : "default")
                .put("client_req_type", 3);
    }

    /** Category / new-release discover body with explicit sort, optional theme, and optional 7-day window. */
    static JSONObject catalogBody(String genre, String sort, String theme, boolean sevenDays, int offset, String sessionId, boolean needPanel) throws JSONException {
        if (genre == null || !genre.matches("[a-z_]{1,30}")) genre = "short_play";
        String chosenSort = sevenDays ? "online_time" : ("online_time".equals(sort) ? "online_time" : "hot_score");
        String chosenTheme = !sevenDays && theme != null && theme.matches("cate_\\d{1,8}") ? theme : "";
        if (offset < 0 || sessionId == null || sessionId.length() > MAX_SESSION_LEN) throw new IllegalArgumentException("目录分页参数无效");
        JSONArray themeArr = new JSONArray();
        if (!chosenTheme.isEmpty()) themeArr.put(chosenTheme);
        JSONArray onlineArr = new JSONArray();
        if (sevenDays) onlineArr.put("days_7");
        return new JSONObject()
                .put("filter_ids", "")
                .put("req_scene", reqScene(genre))
                .put("offset", offset)
                .put("need_selector_panel", needPanel)
                .put("limit", FEED_LIMIT)
                .put("select_items", new JSONObject()
                        .put("genre", new JSONArray().put(genre))
                        .put("sort", new JSONArray().put(chosenSort))
                        .put("category_dim_theme", themeArr)
                        .put("category_dim_role", new JSONArray())
                        .put("category_dim_epoch", new JSONArray())
                        .put("gender", new JSONArray())
                        .put("online_time", onlineArr)
                        .put("creation_status", new JSONArray()))
                .put("session_id", sessionId)
                .put("req_type", offset > 0 ? "only_content" : "default")
                .put("client_req_type", 3);
    }

    /** Official App hot ranking query parameters (GET /reading/bookapi/bookmall/cell/change/v). */
    static JSONObject rankQuery(String board, int offset, String sessionId) throws JSONException {
        if (offset < 0 || sessionId == null || sessionId.length() > MAX_SESSION_LEN) throw new IllegalArgumentException("榜单分页参数无效");
        String[] pair = rankBoardParams(board);
        return new JSONObject()
                .put("tab_type", offset == 0 ? "26" : "18")
                .put("client_req_type", "2")
                .put("client_template", "2")
                .put("background_selected_items", "")
                .put("category_id", "0")
                .put("limit", "20")
                .put("cell_sub_id", "0")
                .put("gender", "2")
                .put("cell_id", "7470092475068071998")
                .put("selected_items", pair[0])
                .put("sub_selected_items", pair[1])
                .put("panel_selected_items", "")
                .put("offset", String.valueOf(offset))
                .put("session_id", sessionId)
                .put("filter_ids", "")
                .put("unlimited_selector_change_type", "0");
    }

    /** One request: the POSTed JSON body is bounded; the reply must be a valid envelope. */
    static JSONObject request(OfficialApiClient client, String reqScene, String genre, int offset, String sessionId) throws Exception {
        if (client == null) throw new IOException("红果上新目录未就绪");
        return client.cloud(CATEGORY_API, "POST", null, pageBody(reqScene, genre, offset, sessionId), false);
    }

    /** Legacy 4-arg overload: defaults to hot-sorted category feed. */
    static JSONObject feed(OfficialApiClient client, int offset, String sessionId, String genre) throws Exception {
        return feed(client, "category", "hot-drama", genre, "hot_score", "", offset, sessionId);
    }

    /**
     * Unified Discover feed entry:
     * - mode="rank": official App hot ranking boards (综合/真人/漫剧/AI热播榜)
     * - mode="new": near-seven-day new releases (online_time + days_7)
     * - mode="category" (default): hot_score / online_time catalog with dynamic theme chips
     */
    static JSONObject feed(OfficialApiClient client, String mode, String board, String genre, String sort, String theme, int offset, String sessionId) throws Exception {
        if (client == null || offset < 0 || sessionId == null || sessionId.length() > MAX_SESSION_LEN) throw new IOException("红果首页目录未就绪");
        if ("rank".equals(mode)) return rankFeed(client, normalizeBoard(board), offset, sessionId);
        if (genre == null || !genre.matches("[a-z_]{1,30}")) genre = "short_play";
        boolean sevenDays = "new".equals(mode);
        boolean needPanel = !sevenDays && offset == 0;
        JSONObject reply = client.cloud(CATEGORY_API, "POST", null, catalogBody(genre, sort, theme, sevenDays, offset, sessionId, needPanel), false);
        if (reply.optInt("code", -1) != 0) throw new IOException(sevenDays ? "红果上新目录暂不可用，请重试" : "红果分类目录暂不可用，请重试");
        JSONObject data = reply.optJSONObject("data");
        JSONArray rows = data == null ? null : data.optJSONArray("video_data");
        JSONArray items = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (int index = 0; rows != null && index < rows.length() && items.length() < FEED_LIMIT; index++) {
            JSONObject item = row(rows.optJSONObject(index), 0);
            if (item == null) continue;
            if (!seen.add(item.optString("series_id"))) continue;
            items.put(item);
        }
        if (items.length() == 0) throw new IOException(sevenDays ? "近 7 天暂无新剧，请稍后再试" : "该分类暂时没有内容，请重试");
        JSONObject result = new JSONObject()
                .put("mode", sevenDays ? "new" : "category")
                .put("genre", genre)
                .put("sort", sevenDays ? "online_time" : ("online_time".equals(sort) ? "online_time" : "hot_score"))
                .put("theme", !sevenDays && theme != null && theme.matches("cate_\\d{1,8}") ? theme : "")
                .put("items", items)
                .put("hasMore", data.optBoolean("has_more", false))
                .put("offset", Math.max(offset, data.optInt("next_offset", offset)))
                .put("sessionId", data.optString("session_id", ""));
        if (needPanel) {
            JSONArray selectorRows = data.optJSONArray("selector_rows");
            JSONArray genres = extractGenres(selectorRows);
            if (genres.length() >= 2) cachedGenres = genres;
            else if (cachedGenres != null) genres = cachedGenres;
            if (genres.length() > 0) result.put("genres", genres);
            JSONArray themes = extractThemes(selectorRows);
            if (themes.length() > 0) result.put("themes", themes);
        }
        return result;
    }

    /** Official App hot ranking board page; preserves exact ranking order and heat metadata. */
    static JSONObject rankFeed(OfficialApiClient client, String board, int offset, String sessionId) throws Exception {
        String normalized = normalizeBoard(board);
        String[] expected = rankBoardParams(normalized);
        JSONObject reply = client.cloud(RANK_API, "GET", rankQuery(normalized, offset, sessionId), null, false);
        if (reply.optInt("code", -1) != 0) throw new IOException("红果热播榜暂不可用，请重试");
        JSONObject data = reply.optJSONObject("data");
        JSONObject view = data == null ? null : data.optJSONObject("cell_view");
        JSONArray cellData = view == null ? null : view.optJSONArray("cell_data");
        if (cellData == null) throw new IOException("红果热播榜结构异常，请重试");
        // Verify selected board when selector metadata is returned so another board is never shown under the wrong tab.
        JSONObject selector = view.optJSONObject("cell_selector");
        JSONObject outer = selector == null ? null : selector.optJSONObject("outer_row");
        JSONArray outerItems = outer == null ? null : outer.optJSONArray("items");
        if (outerItems != null) {
            for (int i = 0; i < outerItems.length(); i++) {
                JSONObject item = outerItems.optJSONObject(i);
                if (item == null || !item.optBoolean("is_selected", false)) continue;
                if (!expected[0].equals(item.optString("selector_item_id", ""))) throw new IOException("红果热播榜返回了其他榜单，请重试");
                JSONObject sub = item.optJSONObject("sub_cell_selector");
                JSONObject subOuter = sub == null ? null : sub.optJSONObject("outer_row");
                JSONArray subItems = subOuter == null ? null : subOuter.optJSONArray("items");
                if (subItems != null) {
                    for (int j = 0; j < subItems.length(); j++) {
                        JSONObject subItem = subItems.optJSONObject(j);
                        if (subItem != null && subItem.optBoolean("is_selected", false)
                                && !expected[1].equals(subItem.optString("selector_item_id", ""))) {
                            throw new IOException("红果热播榜返回了其他子榜，请重试");
                        }
                    }
                }
            }
        }
        List<JSONObject> rawVideos = new ArrayList<>();
        boolean sawActors = false;
        for (int i = 0; i < cellData.length(); i++) {
            JSONObject cell = cellData.optJSONObject(i);
            if (cell == null) continue;
            Object vd = cell.opt("video_data");
            if (vd instanceof JSONArray) {
                JSONArray arr = (JSONArray) vd;
                for (int j = 0; j < arr.length(); j++) {
                    JSONObject v = arr.optJSONObject(j);
                    if (v != null) rawVideos.add(v);
                }
            } else if (vd instanceof JSONObject) {
                rawVideos.add((JSONObject) vd);
            }
            JSONArray actors = cell.optJSONArray("ugc_user_data");
            if (actors != null && actors.length() > 0) sawActors = true;
        }
        if (rawVideos.isEmpty() && sawActors) throw new IOException("当前榜单为演员榜，未作为短剧展示");
        JSONArray items = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (JSONObject raw : rawVideos) {
            int contentType = raw.optInt("content_type", 0);
            if (contentType != 0 && !matchesBoardContentType(normalized, contentType)) continue;
            String sid = String.valueOf(raw.optString("series_id", ""));
            if (seen.contains(sid)) continue;
            int rank = offset + items.length() + 1;
            JSONObject item = row(raw, rank);
            if (item == null) continue;
            seen.add(sid);
            items.put(item);
        }
        if (items.length() == 0) throw new IOException("红果热播榜暂无内容，请重试");
        int nextOffset = view.optInt("next_offset", offset + items.length());
        String nextSession = view.optString("session_id", "");
        boolean hasMore = view.optBoolean("has_more", false) && nextOffset > offset && !nextSession.isEmpty();
        return new JSONObject()
                .put("mode", "rank")
                .put("board", normalized)
                .put("items", items)
                .put("hasMore", hasMore)
                .put("offset", Math.max(offset, nextOffset))
                .put("sessionId", nextSession);
    }

    private static boolean matchesBoardContentType(String board, int contentType) {
        if ("hot-drama".equals(board)) return contentType == 1 || contentType == 1004;
        if ("hot-real-drama".equals(board)) return contentType == 1;
        return contentType == 1004;
    }

    private static volatile JSONArray cachedGenres;

    private static JSONArray extractGenres(JSONArray rows) throws JSONException {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (int index = 0; rows != null && index < rows.length(); index++) {
            JSONObject row = rows.optJSONObject(index);
            if (row == null || !"genre".equals(row.optString("type"))) continue;
            JSONArray items = row.optJSONArray("items");
            for (int at = 0; items != null && at < items.length(); at++) {
                JSONObject item = items.optJSONObject(at);
                String id = item == null ? "" : item.optString("selector_item_id", "");
                String label = item == null ? "" : clean(item.optString("show_name", ""));
                if (id.matches("[a-z_]{1,30}") && !label.isEmpty() && label.length() <= 12 && seen.add(id)) {
                    out.put(new JSONObject().put("id", id).put("label", label));
                }
            }
        }
        return out;
    }

    private static JSONArray extractThemes(JSONArray rows) throws JSONException {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (int index = 0; rows != null && index < rows.length(); index++) {
            JSONObject row = rows.optJSONObject(index);
            if (row == null || !"category_dim_theme".equals(row.optString("type"))) continue;
            JSONArray items = row.optJSONArray("items");
            for (int at = 0; items != null && at < items.length(); at++) {
                JSONObject item = items.optJSONObject(at);
                String id = item == null ? "" : item.optString("selector_item_id", "");
                String label = item == null ? "" : clean(item.optString("show_name", ""));
                if (id.matches("cate_\\d{1,8}") && !label.isEmpty() && label.length() <= 12 && seen.add(id)) {
                    out.put(new JSONObject().put("id", id).put("label", label));
                }
            }
        }
        return out;
    }

    /**
     * Reads both genres up to {@code pages} pages each and returns the merged, deduped
     * new-release rows. One failing genre keeps the other's results.
     */
    static JSONArray fetch(OfficialApiClient client, int pages, long deadlineNanos) throws Exception {
        if (pages < 1 || pages > 2) throw new IOException("上新目录页数无效");
        LinkedHashMap<String, JSONObject> seen = new LinkedHashMap<>();
        List<String> order = new ArrayList<>();
        Set<String> releasedToday = new HashSet<>();
        for (String[] genre : GENRES) {
            int offset = 0;
            String sessionId = "";
            for (int page = 1; page <= pages; page++) {
                if (System.nanoTime() >= deadlineNanos) break;
                JSONObject reply = request(client, genre[0], genre[1], offset, sessionId);
                if (reply.optInt("code", -1) != 0) break;
                JSONObject data = reply.optJSONObject("data");
                JSONArray rows = data == null ? null : data.optJSONArray("video_data");
                if (rows == null) break;
                for (int index = 0; index < rows.length(); index++) {
                    JSONObject item = row(rows.optJSONObject(index));
                    if (item == null) continue;
                    String id = item.getString("series_id");
                    if (item.optBoolean("released_today")) releasedToday.add(id);
                    JSONObject existing = seen.get(id);
                    if (existing == null) { seen.put(id, item); order.add(id); }
                }
                if (data.optBoolean("has_more") != true) break;
                int next = data.optInt("next_offset", -1);
                if (next <= offset) break;
                offset = next;
                sessionId = data.optString("session_id", "");
                if (seen.size() >= MAX_RESULTS) break;
            }
        }
        JSONArray out = new JSONArray();
        for (String id : order) {
            JSONObject item = seen.get(id);
            if (releasedToday.contains(id)) item.put("released_today", true);
            out.put(item);
            if (out.length() >= MAX_RESULTS) break;
        }
        return out;
    }

    /** Compact row projection; unknown shapes are skipped, never guessed. */
    static JSONObject row(JSONObject raw) { return row(raw, 0); }

    static JSONObject row(JSONObject raw, int rank) {
        if (raw == null) return null;
        String id = String.valueOf(raw.optString("series_id", ""));
        if (!id.matches("\\d{1,30}") || id.matches("0+")) return null;
        String title = clean(raw.optString("title", raw.optString("series_title", raw.optString("series_name", ""))));
        if (title.isEmpty() || title.length() > 200) return null;
        JSONObject tagInfo = raw.optJSONObject("tag_info");
        List<String> labels = new ArrayList<>();
        addLabel(labels, tagInfo == null ? "" : tagInfo.optString("text", ""));
        JSONArray subtitles = raw.optJSONArray("sub_title_list");
        for (int index = 0; subtitles != null && index < subtitles.length(); index++) {
            JSONObject entry = subtitles.optJSONObject(index);
            addLabel(labels, entry == null ? "" : entry.optString("content", ""));
        }
        boolean today = labels.remove("今日上新");
        labels.remove("新剧");
        JSONArray tags = new JSONArray();
        for (String label : labels) { tags.put(label); if (tags.length() >= 4) break; }
        JSONObject recText = raw.optJSONObject("rec_text_item");
        String heat = recText == null ? "" : clean(recText.optString("RecommendText", ""));
        if (heat.length() > 24) heat = "";
        String score = clean(raw.optString("score", ""));
        if (!score.matches("\\d+(?:\\.\\d+)?")) score = "";
        JSONObject item = new JSONObject();
        try {
            item.put("series_id", id).put("title", title).put("cover", cover(raw.optString("cover", raw.optString("series_cover", ""))))
                    .put("episode_count", Math.min(raw.optInt("episode_cnt", 0), 10000))
                    .put("description", clean(raw.optString("video_desc", raw.optString("series_intro", ""))))
                    .put("tags", tags);
            if (today) item.put("released_today", true);
            if (rank > 0) item.put("rank", rank);
            if (!heat.isEmpty()) item.put("heat", heat);
            if (!score.isEmpty()) item.put("score", score);
        } catch (JSONException invalid) { return null; }
        return item;
    }

    private static void addLabel(List<String> labels, String value) {
        String text = clean(value);
        if (!text.isEmpty() && !labels.contains(text)) labels.add(text);
    }

    private static String clean(String value) {
        String text = String.valueOf(value == null ? "" : value).replaceAll("<[^>]*>", "").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
        return text.replaceAll("\\s+", " ").trim();
    }

    private static String cover(String value) {
        if (value == null || value.length() > 2048) return "";
        // Official covers arrive http:// on known image CDNs; upgrade in place for the web view.
        if (value.startsWith("http://")) {
            java.net.URI uri;
            try { uri = new java.net.URI(value); } catch (Exception invalid) { return ""; }
            String host = uri.getHost() == null ? "" : uri.getHost();
            if (!host.endsWith(".fqnovelpic.com") && !host.endsWith(".byteimg.com") && !host.endsWith(".fqnovelstatic.com")) return "";
            value = "https://" + value.substring("http://".length());
        }
        if (!value.startsWith("https://")) return "";
        return value.indexOf(' ') >= 0 || value.indexOf('\\') >= 0 ? "" : value;
    }
}
