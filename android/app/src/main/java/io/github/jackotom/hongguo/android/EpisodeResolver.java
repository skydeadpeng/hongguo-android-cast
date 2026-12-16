package io.github.jackotom.hongguo.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** On-demand resolver for an exact official public-web episode; no app-interface fallback. */
final class EpisodeResolver {
    private static final String ORIGIN = "https://hongguoduanju.com";
    private static final int MAX_HTML = 8 * 1024 * 1024;
    private static final Pattern ROUTER = Pattern.compile("(?:window\\.)?_ROUTER_DATA\\s*=\\s*(\\{)");
    private static final Pattern SCRIPT = Pattern.compile("<script\\b([^>]*)>([\\s\\S]*?)</script\\s*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LD_TYPE = Pattern.compile("\\btype\\s*=\\s*[\"']application/ld\\+json[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern RESERVED = Pattern.compile("(?:^|\\.)(?:localhost|local|internal|lan|home|test|invalid|example|onion)$");
    static final class ResolverException extends IOException {
        final String code;
        ResolverException(String code, String message) { super(message); this.code = code; }
    }
    private EpisodeResolver() { }
    private static ResolverException error(String code, String message) { return new ResolverException(code, message); }
    private static void requireId(String value, String label) throws ResolverException {
        if (value == null || !value.matches("[0-9]{1,30}")) throw error("INVALID_INPUT", label + "必须是 1 至 30 位数字字符串");
    }
    /** An official page's own episode id: the numeric vid, or the obfuscated token the site
     *  addresses its accessible episodes by since 2026-11-27. */
    private static final Pattern WEB_TOKEN = Pattern.compile("v[0-9]+_[A-Za-z0-9_-]{8,128}");
    private static boolean webId(String value) {
        return value != null && (value.matches("[0-9]{1,30}") || WEB_TOKEN.matcher(value).matches());
    }
    /** Accessible web ids by episode position, remembered when a series' list is loaded. The
     *  page's tokens cannot be derived from a numeric vid; playback after a process restart
     *  without a loaded list simply has no web route, like an episode the page never listed. */
    private static final int MAX_WEB_ID_SERIES = 24;
    private static final long WEB_ID_TTL_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(30);
    private static final java.util.LinkedHashMap<String, Object[]> WEB_IDS = new java.util.LinkedHashMap<>(16, 0.75f, true);
    static void rememberWebIds(String seriesId, List<String> vids, List<String> webIds) {
        if (seriesId == null || vids == null || webIds == null || webIds.isEmpty() || vids.size() > 2000 || webIds.size() > vids.size()) return;
        String[] ids = webIds.toArray(new String[0]);
        for (String id : ids) if (!webId(id)) return;
        synchronized (WEB_IDS) {
            WEB_IDS.put(seriesId, new Object[]{ System.nanoTime() + WEB_ID_TTL_NANOS, vids.toArray(new String[0]), ids });
            while (WEB_IDS.size() > MAX_WEB_ID_SERIES) WEB_IDS.remove(WEB_IDS.keySet().iterator().next());
        }
    }
    /** Records an App-only detail load whose official web detail page was unreachable or lacked
     *  _ROUTER_DATA (e.g. anti-bot challenge shell), so PlaybackSources prioritizes App resolution
     *  immediately without wasting dead web probes while keeping web fallback if App fails. */
    static void rememberAppOnlySeries(String seriesId, List<String> vids) {
        if (seriesId == null || vids == null || vids.isEmpty() || vids.size() > 2000) return;
        for (String v : vids) if (v == null || !v.matches("[0-9]{1,30}")) return;
        synchronized (WEB_IDS) {
            WEB_IDS.put(seriesId, new Object[]{ System.nanoTime() + WEB_ID_TTL_NANOS, vids.toArray(new String[0]), null });
            while (WEB_IDS.size() > MAX_WEB_ID_SERIES) WEB_IDS.remove(WEB_IDS.keySet().iterator().next());
        }
    }
    /** The official page id of this episode when its series list was loaded, else null. */
    private static String webId(String seriesId, String vid) {
        synchronized (WEB_IDS) {
            Object[] entry = WEB_IDS.get(seriesId);
            if (entry == null) return null;
            if (System.nanoTime() >= (Long) entry[0]) { WEB_IDS.remove(seriesId); return null; }
            String[] vids = (String[]) entry[1], ids = (String[]) entry[2];
            if (ids == null) return null;
            for (int i = 0; i < vids.length; i++) if (vids[i].equals(vid)) return i < ids.length ? ids[i] : null;
            return null;
        }
    }
    /** True when this series' loaded official page used obfuscated v1_ tokens for its accessible
     *  leading episodes and the requested vid is a known episode beyond those tokens (no numeric
     *  official page exists since 2026-11-27), or when the series detail had to be loaded App-only
     *  because the official web detail page served no _ROUTER_DATA. Used to prioritize App lookup
     *  without disabling fallback. */
    static boolean hasKnownNoWebRoute(String seriesId, String vid) {
        if (seriesId == null || vid == null) return false;
        synchronized (WEB_IDS) {
            Object[] entry = WEB_IDS.get(seriesId);
            if (entry == null) return false;
            if (System.nanoTime() >= (Long) entry[0]) { WEB_IDS.remove(seriesId); return false; }
            String[] vids = (String[]) entry[1], ids = (String[]) entry[2];
            if (ids == null) {
                for (String v : vids) if (v.equals(vid)) return true;
                return false;
            }
            if (ids.length == 0 || !WEB_TOKEN.matcher(ids[0]).matches()) return false;
            for (int i = 0; i < vids.length; i++) {
                if (vids[i].equals(vid)) return i >= ids.length;
            }
            return false;
        }
    }
    /** True when this series' loaded official page used obfuscated v1_ tokens for its accessible
     *  leading episodes and the requested vid is one of those leading preview episodes. Official
     *  v1_ guest fallbacks are capped at 360p (640x360), so auto resolution prioritizes the signed
     *  App route (720p/1080p) while retaining the remembered v1_ web route as a fallback. */
    static boolean hasTokenizedWebPreview(String seriesId, String vid) {
        if (seriesId == null || vid == null) return false;
        synchronized (WEB_IDS) {
            Object[] entry = WEB_IDS.get(seriesId);
            if (entry == null) return false;
            if (System.nanoTime() >= (Long) entry[0]) { WEB_IDS.remove(seriesId); return false; }
            String[] vids = (String[]) entry[1], ids = (String[]) entry[2];
            if (ids == null || ids.length == 0 || !WEB_TOKEN.matcher(ids[0]).matches()) return false;
            for (int i = 0; i < vids.length && i < ids.length; i++) {
                if (vids[i].equals(vid)) return true;
            }
            return false;
        }
    }
    /** Short first budget: a hung CDN edge must not consume the whole wait alone. */
    private static final int FIRST_BUDGET_MS = 2000, HEDGE_BUDGET_MS = 6000;
    /** Returns a lexically checked URL; the player's transport must run NetworkGuard.media before use. */
    static class GuestFailure extends IOException {
        GuestFailure(String message) { super(message); }
    }
    /** The public guest file itself uses a codec this player cannot decode (e.g. ByteVC2).
     *  Unlike other guest verdicts this is a property of the offered file, not a permission
     *  decision, so the coordinator may retry the App model chain with a fresh identity. */
    static final class GuestCodecFailure extends GuestFailure {
        GuestCodecFailure(String message) { super(message); }
    }
    /** A verified episode page has no public playback metadata, not a guest grant.
     * A caller may offer its separate App source, subject to that source's own checks. */
    static final class GuestPublicUnavailable extends GuestFailure {
        GuestPublicUnavailable() { super("官网未提供本集公开片源"); }
    }
    private static final class GuestPage {
        final String sid, vid, pageId; final double duration; final int width, height;
        GuestPage(String sid, String vid, String pageId, double duration, int width, int height) {
            this.sid=sid;this.vid=vid;this.pageId=pageId;this.duration=duration;this.width=width;this.height=height;
        }
    }
    private static final class Candidate {
        final String url; final GuestPage guest;
        Candidate(String url, GuestPage guest) { this.url=url;this.guest=guest; }
    }
    private static int boundedBudget(long deadline,int maximum) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已切换分集");
        long left=(deadline-System.nanoTime())/1000000L;
        if(left<=0)throw new java.net.SocketTimeoutException("官网取源超时");
        return (int)Math.max(1,Math.min(maximum,left));
    }
    static String resolve(String seriesId,String vid) throws Exception { return resolveInfo(seriesId,vid).getString("url"); }
    /** GET/hedging selects one checked page before the single normal guest POST. */
    static JSONObject resolveInfo(String seriesId,String vid) throws Exception {
        long deadline=System.nanoTime()+25_000_000_000L;
        Candidate chosen=resolvePage(seriesId,vid,deadline);
        if(chosen.guest!=null)return guestInfo(chosen.guest,deadline);
        boundedBudget(deadline,25000);
        return new JSONObject().put("url",chosen.url).put("vid",vid).put("seriesId",seriesId).put("source","web");
    }
    private static Candidate resolvePage(String seriesId, String vid, long deadline) throws Exception {
        requireId(seriesId, "剧集编号");
        requireId(vid, "分集编号");
        // '_' is a route placeholder, never the actual series identity accepted by the
        // response parser. Each official route gets a short budget in turn, then only
        // dual transport timeouts race both routes once more on fresh connections,
        // mirroring the desktop's hedged webpage retry. Definitive verdicts (404,
        // HTTP status, identity) stay final and keep their sequential error.
        String canonical = ORIGIN + "/player/" + seriesId + "/" + vid, underscore = ORIGIN + "/player/_/" + vid;
        Exception[] failures = new Exception[2];
        long diagAt=System.nanoTime();
        // 2026-11-27: the official page addresses an episode by an obfuscated token and answers the
        // numeric route with 404. A token known from a loaded list is the canonical route; short of
        // its own guest verdict, its failure is not more final than the numeric routes below.
        String token = webId(seriesId, vid);
        if (token != null && !token.equals(vid)) {
            String route = ORIGIN + "/player/" + seriesId + "/" + token;
            try { return attempt(route, seriesId, vid, token, boundedBudget(deadline, FIRST_BUDGET_MS), true); }
            catch (java.net.SocketTimeoutException timedOut) { failures[0] = timedOut; }
            catch (java.io.InterruptedIOException cancelled) { throw cancelled; }
            catch (GuestFailure verdict) { throw verdict; }
            catch (Exception error) { failures[0] = error; }
            // A slow page gets the same single longer retry the numeric routes get below.
            if (transportTimeout(failures[0])) {
                try { return attempt(route, seriesId, vid, token, boundedBudget(deadline, HEDGE_BUDGET_MS), true); }
                catch (java.io.InterruptedIOException | GuestFailure verdict) { throw verdict; }
                catch (Exception retry) { failures[0] = retry; }
            }
            diagAt=System.nanoTime();
        }
        // SocketTimeoutException extends InterruptedIOException, so the timeout must be
        // caught BEFORE cancellation or a hung first route aborts the whole resolution.
        try { return attempt(canonical, seriesId, vid, vid, boundedBudget(deadline, FIRST_BUDGET_MS), true); }
        catch (java.net.SocketTimeoutException timedOut) { failures[0] = timedOut; }
        catch (java.io.InterruptedIOException cancelled) { throw cancelled; }
        catch (GuestFailure denied) { throw denied; }
        catch (Exception error) { failures[0] = error; }
        trace("DIAG canonicalFailed sid="+seriesId+" vid="+vid+" ms="+(System.nanoTime()-diagAt)/1000000+" "+failures[0].getClass().getName()+": "+failures[0].getMessage());
        diagAt=System.nanoTime();
        try { return attempt(underscore, seriesId, vid, vid, boundedBudget(deadline, FIRST_BUDGET_MS), false); }
        catch (java.net.SocketTimeoutException timedOut) { failures[1] = timedOut; }
        catch (java.io.InterruptedIOException cancelled) { throw cancelled; }
        catch (GuestFailure denied) { throw denied; }
        catch (Exception error) { failures[1] = error; }
        trace("DIAG underscoreFailed sid="+seriesId+" vid="+vid+" ms="+(System.nanoTime()-diagAt)/1000000+" "+failures[1].getClass().getName()+": "+failures[1].getMessage());
        if (!transportTimeout(failures[0]) || !transportTimeout(failures[1])) throw failures[1] != null ? failures[1] : failures[0];
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "hongguo-episode-resolve");
            thread.setDaemon(true);
            return thread;
        });
        try {
            java.util.concurrent.CompletionService<Candidate> service = new java.util.concurrent.ExecutorCompletionService<>(pool);
            Exception[] hedge = new Exception[2];
            for (int index = 0; index < 2; index++) {
                final int which = index;
                final String url = index == 0 ? canonical : underscore;
                service.submit(() -> {
                    try { return attempt(url, seriesId, vid, vid, boundedBudget(deadline, HEDGE_BUDGET_MS), false); }
                    catch (Exception failure) { hedge[which] = failure; throw failure; }
                });
            }
            for (int done = 0; done < 2; done++) {
                java.util.concurrent.Future<Candidate> finished;
                try { finished = service.take(); }
                catch (InterruptedException stopped) { throw new java.io.InterruptedIOException("已切换分集"); }
                try { return finished.get(); }
                catch (java.util.concurrent.ExecutionException failed) { if (failed.getCause() instanceof GuestFailure) throw (GuestFailure) failed.getCause(); }
            }
            throw hedge[1] != null ? hedge[1] : hedge[0];
        } finally { pool.shutdownNow(); }
    }
    private static boolean transportTimeout(Exception error) {
        return error instanceof java.net.SocketTimeoutException || error instanceof java.net.ConnectException || error instanceof java.net.SocketException;
    }
    /** One diagnostic line per failed route; inert off-device (no android.util.Log). */
    static void trace(String message) {
        try { android.util.Log.i("HongguoWeb", message); } catch (Throwable ignored) { }
    }
    /** pageId is the official page's own id of this episode: the numeric vid, or its web token. */
    private static Candidate attempt(String url, String seriesId, String vid, String pageId, int budgetMs, boolean canonical) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("已切换分集");
        NetworkGuard.Reply response = NetworkGuard.get(url, budgetMs, System.currentTimeMillis() + budgetMs);
        if (response.status == 404) throw error("EPISODE_UNAVAILABLE", "该分集未向官网提供公开播放页面，请在官方 App 查看");
        if (response.status < 200 || response.status >= 300) throw error("SOURCE_HTTP", "播放页面响应 HTTP " + response.status);
        // Only a direct canonical page can report absent public metadata to the
        // caller. Alternate/hedged responses cannot supersede another page's denial.
        boolean allowMissingSeo = canonical && response.status == 200 && url.equals(response.url);
        GuestPage guest=guestPage(response.body,seriesId,vid,pageId,allowMissingSeo);
        return guest==null?new Candidate(parsePage(response.body,seriesId,pageId),null):new Candidate(null,guest);
    }
    /** Only the current official page can establish this explicit guest route.
     * Its SEO contentUrl is never used as a substitute for the server response. */
    private static GuestPage guestPage(String html,String sid,String vid,String pageId,boolean allowMissingSeo) throws Exception {
        JSONObject loaders=extractRouterData(html).optJSONObject("loaderData");
        JSONObject data=loaders==null?null:loaders.optJSONObject("player_(series_id)/(vid)/page");
        if(data==null&&loaders!=null)data=loaders.optJSONObject("player_(series_id)/page");
        if(data==null)return null;
        JSONObject detail=data.optJSONObject("seriesDetail"),seo=data.optJSONObject("publicVideoSeo"),req=data.optJSONObject("req");
        if(req!=null&&(Boolean.TRUE.equals(req.opt("pcLoginRequired"))||Boolean.TRUE.equals(req.opt("pcAuthenticatedPlayback"))))
            throw new GuestFailure("本集需要官网支持的登录播放流程，请在官方应用查看");
        if(!Boolean.TRUE.equals(data.opt("protectedPlayback")))return null;
        if(!Boolean.TRUE.equals(data.opt("isSuccess"))||!exact(data,"series_id",sid)||!exact(data,"vid",pageId)||
            !exact(detail,"series_id",sid))
            throw new GuestFailure("官网播放信息与所选分集不一致");
        // Official browser routing is isEncryptSupported && encryptedBrowserAllowed.
        // This native public-MP4 path does not host that encrypted browser player, so
        // either explicit boolean selects its normal public fallback. The capability
        // flag is not a login entitlement. Unknown metadata still fails closed; the
        // server POST and full unencrypted-file gate remain authoritative.
        if(req==null||!Boolean.FALSE.equals(req.opt("pcLoginRequired"))||!Boolean.FALSE.equals(req.opt("pcAuthenticatedPlayback"))||!(req.opt("encryptedBrowserAllowed") instanceof Boolean))
            throw new GuestFailure("官网未明确允许本集使用公开游客播放流程");
        JSONArray vids=detail.optJSONArray("vid_list");boolean present=false;
        for(int i=0;vids!=null&&i<vids.length();i++)if(pageId.equals(vids.opt(i)))present=true;
        if(!present)throw new GuestFailure("官网分集不属于当前剧集");
        if(allowMissingSeo&&!data.has("publicVideoSeo")) {
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("已切换分集");
            throw new GuestPublicUnavailable();
        }
        if(!exact(seo,"seriesId",sid)||!exact(seo,"itemId",pageId))
            throw new GuestFailure("官网播放信息与所选分集不一致");
        if(!Boolean.TRUE.equals(seo.opt("available")))throw new GuestFailure("官网暂未允许本集公开播放");
        Object raw=seo.opt("durationSeconds"),w=seo.opt("width"),h=seo.opt("height");
        if(!(raw instanceof Number)||!Double.isFinite(((Number)raw).doubleValue())||((Number)raw).doubleValue()<1||((Number)raw).doubleValue()>7200||
            !(w instanceof Number)||!(h instanceof Number))throw new GuestFailure("官网缺少可验证的分集时长或尺寸");
        double width=((Number)w).doubleValue(),height=((Number)h).doubleValue();
        if(!Double.isFinite(width)||!Double.isFinite(height)||width!=Math.rint(width)||height!=Math.rint(height)||width<1||height<1||width>16384||height>16384)
            throw new GuestFailure("官网分集尺寸无效");
        return new GuestPage(sid,vid,pageId,((Number)raw).doubleValue(),(int)width,(int)height);
    }
    private static void guestBudget(long deadline) throws Exception {
        try { boundedBudget(deadline,25000); }
        catch(java.net.SocketTimeoutException timeout) {
            GuestFailure terminal=new GuestFailure("官网游客播放请求超时，请稍后重试");terminal.initCause(timeout);throw terminal;
        }
    }
    private static JSONObject guestInfo(GuestPage page,long deadline) throws Exception {
        guestBudget(deadline);
        NetworkGuard.Reply reply;
        try { reply=NetworkGuard.guestPlaybackPost(page.pageId,deadline); }
        catch(Exception failure) {
            if(Thread.currentThread().isInterrupted() || failure instanceof java.io.InterruptedIOException && !(failure instanceof java.net.SocketTimeoutException))throw failure;
            GuestFailure terminal=new GuestFailure("官网游客播放请求未完成，请稍后重试");terminal.initCause(failure);throw terminal;
        }
        if(reply.status!=200)throw new GuestFailure("官网游客播放请求未获允许（HTTP "+reply.status+"）");
        guestBudget(deadline);
        JSONObject value;
        try {if(reply.body==null||reply.body.length()>65536)throw new IOException();Object parsed=strictJson(reply.body);if(!(parsed instanceof JSONObject))throw new IOException();value=(JSONObject)parsed;}
        catch(Exception invalid){throw new GuestFailure("官网游客播放信息格式无效");}
        JSONObject base=value.optJSONObject("base_resp");Object code=base==null?null:base.opt("StatusCode");
        if(!(code instanceof Number)||((Number)code).doubleValue()!=0)throw new GuestFailure("官网暂未允许本集游客播放");
        for(String id:new String[]{"item_id","vid"})if(value.has(id)&&!page.pageId.equals(value.opt(id)))throw new GuestFailure("官网返回的分集身份不匹配");
        for(String id:new String[]{"series_id","seriesId"})if(value.has(id)&&!page.sid.equals(value.opt(id)))throw new GuestFailure("官网返回的剧集身份不匹配");
        for(String name:new String[]{"code","Code","error_code"})if(value.has(name)&&(!(value.opt(name) instanceof Number)||((Number)value.opt(name)).doubleValue()!=0))
            throw new GuestFailure("官网暂未允许本集游客播放");
        for(String flag:new String[]{"is_trial_video","is_preview","encrypt","encrypted","login_required"})
            if(value.has(flag)&&!Boolean.FALSE.equals(value.opt(flag)))throw new GuestFailure("官网未提供可确认的完整公开片源");
        Object expiry=value.opt("url_expire");
        if(!(expiry instanceof Number))throw new GuestFailure("官网播放地址有效期无效");
        double expires=((Number)expiry).doubleValue();
        if(!Double.isFinite(expires)||expires!=Math.rint(expires)||expires<=System.currentTimeMillis()/1000L||expires>4102444800L)
            throw new GuestFailure("官网播放地址已过期或有效期无效");
        Object raw=value.opt("main_url");String url=raw instanceof String?publicHttpsUrl((String)raw):"";
        if(url.isEmpty())throw new GuestFailure("官网播放地址未通过HTTPS公网校验");
        String host=new URI(url).getHost();boolean cdn=false;
        for(String domain:new String[]{"qznovelvod.com","fqnovelvod.com","douyinvod.com"})if(host.equals(domain)||host.endsWith("."+domain))cdn=true;
        if(!cdn)throw new GuestFailure("官网返回了不受支持的媒体服务");
        guestBudget(deadline);
        return new JSONObject().put("url",url).put("vid",page.vid).put("seriesId",page.sid).put("source","web")
            .put("guestPlayback",true).put("expectedDurationSeconds",page.duration).put("width",page.width).put("height",page.height)
            .put("urlExpiresAt",(long)expires).put("requestedQuality","auto");
    }
    /** Pure parser: no DNS, HTTP, media requests, JavaScript execution or preview-count gating. */
    static String parse(String html, String seriesId, String vid) throws Exception {
        requireId(seriesId, "剧集编号");
        requireId(vid, "分集编号");
        return parsePage(html, seriesId, vid);
    }
    /** The same parser for the official page's own episode id: a numeric vid or its web token. */
    private static String parsePage(String html, String seriesId, String pageId) throws Exception {
        requireId(seriesId, "剧集编号");
        if (!webId(pageId)) throw error("INVALID_INPUT", "分集编号必须是 1 至 30 位数字字符串");
        JSONObject loaders = extractRouterData(html).optJSONObject("loaderData");
        Object raw = loaders == null ? null : loaders.opt("player_(series_id)/(vid)/page");
        if (raw == null || raw == JSONObject.NULL) raw = loaders == null ? null : loaders.opt("player_(series_id)/page");
        JSONObject data = raw instanceof JSONObject ? (JSONObject) raw : null;
        JSONObject detail = data == null ? null : data.optJSONObject("seriesDetail");
        JSONObject seo = data == null ? null : data.optJSONObject("publicVideoSeo");
        if (data == null || Boolean.FALSE.equals(data.opt("isSuccess")) || !exact(data, "series_id", seriesId) ||
                !exact(data, "vid", pageId) || !exact(detail, "series_id", seriesId) ||
                !exact(seo, "seriesId", seriesId) || !exact(seo, "itemId", pageId)) {
            throw error("IDENTITY_MISMATCH", "播放页面与请求剧集或分集不一致");
        }
        if (!Boolean.TRUE.equals(seo.opt("available"))) throw error("EPISODE_UNAVAILABLE", "该分集未向官网公开播放，请在官方 App 查看");
        // This pure legacy parser must never read a protected page's SEO media URL.
        // resolveInfo handles the separate, server-approved guest POST when explicitly eligible.
        if (Boolean.TRUE.equals(data.opt("protectedPlayback"))) throw error("PREVIEW_ONLY", "官网需要受支持的授权播放流程");
        JSONArray vids = detail.optJSONArray("vid_list");
        boolean canonicalFirst = vids != null && pageId.equals(vids.opt(0));
        boolean invalidUrl = false;
        Matcher scripts = SCRIPT.matcher(html);
        while (scripts.find()) {
            if (!LD_TYPE.matcher(scripts.group(1)).find()) continue;
            Object json;
            try { json = strictJson(scripts.group(2)); } catch (Exception ignored) { continue; }
            List<JSONObject> videos = new ArrayList<>();
            videoObjects(json, videos, 0);
            for (JSONObject video : videos) {
                Object content = video.opt("contentUrl");
                String url = content instanceof String ? publicHttpsUrl(((String) content).replaceAll("(?i)&amp;", "&")) : "";
                URI media = url.isEmpty() ? null : new URI(url);
                // Later canonical pages omit VID; only their checked, same-origin media path binds it.
                boolean officialMedia = media != null && "hongguoduanju.com".equals(media.getHost()) &&
                        media.getRawPath().startsWith("/video/public/");
                boolean boundMedia = officialMedia && media.getRawPath().startsWith("/video/public/" + pageId + "/");
                // Contradictory media identity must not borrow the legacy first-episode CDN exception.
                if (officialMedia && !boundMedia) continue;
                boolean allowCanonical = canonicalFirst || boundMedia;
                if (!matchesPlayer(video.opt("url"), seriesId, pageId, allowCanonical)) continue;
                Object id = video.opt("@id");
                if (truthy(id) && !matchesPlayer(id, seriesId, pageId, allowCanonical)) continue;
                if (!url.isEmpty()) return url;
                invalidUrl = true;
            }
        }
        throw error(invalidUrl ? "INVALID_MEDIA_URL" : "NO_PLAYABLE_URL", invalidUrl ?
                "来源播放地址未通过 HTTPS 公网地址校验" : "该分集暂无官网公开播放地址");
    }
    private static boolean exact(JSONObject object, String key, String expected) {
        return object != null && expected.equals(object.opt(key));
    }
    private static boolean truthy(Object value) {
        if (value == null || value == JSONObject.NULL || Boolean.FALSE.equals(value)) return false;
        if (value instanceof String) return !((String) value).isEmpty();
        if (value instanceof Number) return ((Number) value).doubleValue() != 0;
        return true;
    }
    static JSONObject extractRouterData(String html) throws Exception {
        if (html == null || html.trim().isEmpty() || html.length() > MAX_HTML) throw error("SOURCE_INVALID", "来源页面为空或超过大小限制");
        Matcher marker = ROUTER.matcher(html);
        if (!marker.find()) throw error("SOURCE_INVALID", "来源页面未返回目录数据");
        int start = marker.end() - 1, depth = 0;
        boolean quoted = false, escaped = false;
        for (int i = start; i < html.length(); i++) {
            char c = html.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) {
                try { return (JSONObject) strictJson(html.substring(start, i + 1)); }
                catch (Exception ignored) { throw error("SOURCE_INVALID", "来源目录数据不是有效 JSON"); }
            }
        }
        throw error("SOURCE_INVALID", "来源目录数据不完整");
    }
    private static void videoObjects(Object value, List<JSONObject> out, int depth) {
        if (depth > 256) return;
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            for (int i = 0; i < array.length(); i++) videoObjects(array.opt(i), out, depth + 1);
        } else if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            if ("VideoObject".equals(object.opt("@type"))) out.add(object);
            videoObjects(object.opt("@graph"), out, depth + 1);
        }
    }
    private static boolean matchesPlayer(Object value, String seriesId, String pageId, boolean allowCanonical) {
        if (!(value instanceof String)) return false;
        try {
            URI uri = new URI((String) value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !"hongguoduanju.com".equalsIgnoreCase(uri.getHost()) ||
                    uri.getRawUserInfo() != null || uri.getPort() != -1 && uri.getPort() != 443) return false;
            String path = normalizedPath(uri.getRawPath());
            return ("/player/" + seriesId + "/" + pageId).equals(path) || allowCanonical &&
                    (uri.getRawQuery() == null || uri.getRawQuery().isEmpty()) && ("/player/" + seriesId).equals(path);
        } catch (Exception ignored) { return false; }
    }
    /** Keep every signed query byte; decode keys only to remove Range (case-insensitively). */
    static String publicHttpsUrl(String value) {
        if (value == null || value.length() > 16_384 || hasUrlWhitespaceOrBackslash(value)) return "";
        try {
            URI uri = new URI(value);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null ||
                    uri.getPort() != -1 && uri.getPort() != 443) return "";
            host = host.toLowerCase(Locale.ROOT);
            String checkedHost = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
            if (!checkedHost.contains(".") || checkedHost.matches("[0-9.]+") || checkedHost.contains(":") || RESERVED.matcher(checkedHost).find()) return "";
            String[] labels = checkedHost.split("\\.", -1);
            for (String label : labels) if (!label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) return "";
            // WHATWG URL interprets a numerical final label as an IPv4 literal (including hex/octal).
            if (labels[labels.length - 1].matches("(?:[0-9]+|0[xX][0-9a-fA-F]+)")) return "";
            String query = uri.getRawQuery();
            List<String> kept = new ArrayList<>();
            if (query != null) for (String part : query.split("&", -1)) {
                String key = part.split("=", 2)[0];
                if (!"range".equalsIgnoreCase(decodeComponent(key))) kept.add(part);
            }
            String path = normalizedPath(uri.getRawPath());
            if (path == null || path.isEmpty()) path = "/";
            String joined = LegacyText.join("&", kept);
            String result = "https://" + host + path + (!joined.isEmpty() ? "?" + joined : "");
            return new URI(result).toASCIIString();
        } catch (Exception ignored) { return ""; }
    }
    // Scan code points directly: Android's regex engine rejects the JDK Unicode-class flag.
    private static boolean hasUrlWhitespaceOrBackslash(String value) {
        for (int offset = 0; offset < value.length();) {
            int cp = value.codePointAt(offset);
            if (cp == '\\' || cp == 0x85 || cp == 0xFEFF || Character.isWhitespace(cp) || Character.isSpaceChar(cp)) return true;
            offset += Character.charCount(cp);
        }
        return false;
    }
    // java.net.URI.normalize collapses double slashes, which can invalidate signed CDN paths.
    private static String normalizedPath(String raw) {
        if (raw == null || raw.isEmpty()) return "/";
        String[] segments = raw.split("/", -1);
        List<String> out = new ArrayList<>();
        for (int i = 1; i < segments.length; i++) {
            String segment = segments[i], dot = segment.replaceAll("(?i)%2e", ".");
            if (dot.equals(".")) {
                if (i == segments.length - 1) out.add("");
            } else if (dot.equals("..")) {
                if (!out.isEmpty()) out.remove(out.size() - 1);
                if (i == segments.length - 1) out.add("");
            } else out.add(segment);
        }
        return "/" + LegacyText.join("/", out);
    }
    private static String decodeComponent(String value) throws Exception {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length();) {
            if (value.charAt(i) != '%') { out.append(value.charAt(i++)); continue; }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            while (i < value.length() && value.charAt(i) == '%') {
                if (i + 2 >= value.length()) throw new IOException("invalid percent escape");
                int a = Character.digit(value.charAt(i + 1), 16), b = Character.digit(value.charAt(i + 2), 16);
                if (a < 0 || b < 0) throw new IOException("invalid percent escape");
                bytes.write(a * 16 + b); i += 3;
            }
            out.append(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())));
        }
        return out.toString();
    }
    private static Object strictJson(String value) throws Exception {
        new JsonSyntax(value).validate();
        return new JSONTokener(value).nextValue();
    }
    /** Android's org.json is lenient; validate JSON grammar before letting it build the object. */
    private static final class JsonSyntax {
        final String text;
        int at;
        JsonSyntax(String text) { this.text = text; }
        void validate() throws IOException { value(0); space(); if (at != text.length()) fail(); }
        void space() { while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++; }
        void fail() throws IOException { throw new IOException("invalid JSON"); }
        boolean take(char c) { if (at < text.length() && text.charAt(at) == c) { at++; return true; } return false; }
        void value(int depth) throws IOException {
            if (depth > 256) fail();
            space(); if (at >= text.length()) fail();
            char c = text.charAt(at);
            if (c == '"') { string(); return; }
            if (take('{')) {
                space(); if (take('}')) return;
                java.util.Set<String> keys=new java.util.HashSet<>();
                for (;;) {
                    space(); int keyStart=at; string();
                    try { if(!keys.add((String)new JSONTokener(text.substring(keyStart,at)).nextValue()))fail(); }
                    catch(org.json.JSONException invalid){fail();}
                    space(); if (!take(':')) fail(); value(depth + 1); space(); if (take('}')) return; if (!take(',')) fail();
                }
            }
            if (take('[')) {
                space(); if (take(']')) return;
                for (;;) { value(depth + 1); space(); if (take(']')) return; if (!take(',')) fail(); }
            }
            for (String token : new String[]{"true", "false", "null"}) if (text.startsWith(token, at)) { at += token.length(); return; }
            int start = at;
            take('-');
            if (!take('0')) { if (at >= text.length() || text.charAt(at) < '1' || text.charAt(at) > '9') fail(); digits(); }
            if (take('.')) { int before = at; digits(); if (before == at) fail(); }
            if (take('e') || take('E')) { if (!take('+')) take('-'); int before = at; digits(); if (before == at) fail(); }
            if (at == start || at-start>1024) fail();
            // org.json converts decimals through double. Never turn a nonzero
            // refusal code into zero through numeric underflow (or accept infinity).
            String number=text.substring(start,at);
            try {
                double parsed=Double.parseDouble(number);
                if(!Double.isFinite(parsed))fail();
                if(parsed==0) {
                    int exponent=number.toLowerCase(Locale.ROOT).indexOf('e');
                    String mantissa=exponent<0?number:number.substring(0,exponent);
                    for(int i=0;i<mantissa.length();i++)if(mantissa.charAt(i)>='1'&&mantissa.charAt(i)<='9')fail();
                }
            } catch(NumberFormatException invalid){fail();}
        }
        void digits() { while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') at++; }
        void string() throws IOException {
            if (!take('"')) fail();
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '"') return;
                if (c < 0x20) fail();
                if (c == '\\') {
                    if (at >= text.length()) fail();
                    char escape = text.charAt(at++);
                    if (escape == 'u') {
                        for (int i = 0; i < 4; i++) if (at >= text.length() || Character.digit(text.charAt(at++), 16) < 0) fail();
                    } else if ("\"\\/bfnrt".indexOf(escape) < 0) fail();
                }
            }
            fail();
        }
    }
}
