package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.util.Base64;
import com.whl.quickjs.android.QuickJSLoader;
import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.JSObject;
import com.whl.quickjs.wrapper.ModuleLoader;
import com.whl.quickjs.wrapper.QuickJSContext;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/** QuickJS sandboxed runtime for TVBox drpy2 and CatVod ESM JavaScript spiders.
 *  Strictly isolated from Hongguo's reviewed Rhino runtime (SourceModuleRuntime).
 *  Each JS site owns a dedicated single-thread executor (QuickJS contexts are thread-affine). */
final class TvBoxJsEngine {
    private static final long CALL_TIMEOUT_MS = 22_000L;
    private static final int MAX_SCRIPT_BYTES = 4 * 1024 * 1024;
    private static final int MAX_RUNTIMES = 6;
    private static final AtomicBoolean QJS_INITIALIZED = new AtomicBoolean(false);
    private static volatile TvBoxJsEngine instance;

    private final Context appContext;
    private final TvBoxStore store;
    private final Map<String, JsSiteRuntime> runtimes = new LinkedHashMap<>(8, 0.75f, true);

    private TvBoxJsEngine(Context context) {
        this.appContext = context.getApplicationContext();
        this.store = TvBoxStore.shared(appContext);
    }

    static TvBoxJsEngine shared(Context context) {
        TvBoxJsEngine existing = instance;
        if (existing != null) return existing;
        synchronized (TvBoxJsEngine.class) {
            if (instance == null) instance = new TvBoxJsEngine(context);
            return instance;
        }
    }

    private static void ensureQuickJsLoaded() {
        if (QJS_INITIALIZED.compareAndSet(false, true)) {
            QuickJSLoader.init();
        }
    }

    synchronized void clearAll() {
        for (JsSiteRuntime rt : runtimes.values()) rt.close();
        runtimes.clear();
    }

    JSONObject home(JSONObject site) throws Exception {
        return getRuntime(site).callJson("home", new Object[]{Boolean.TRUE});
    }

    JSONObject category(JSONObject site, String tid, String page, Map<String, String> filters) throws Exception {
        JSONObject ext = new JSONObject();
        if (filters != null) {
            for (Map.Entry<String, String> e : filters.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) ext.put(e.getKey(), e.getValue());
            }
        }
        return getRuntime(site).callJson("category", new Object[]{tid == null ? "" : tid, page == null ? "1" : page, Boolean.TRUE, ext.toString()});
    }

    JSONObject detail(JSONObject site, String vodId) throws Exception {
        return getRuntime(site).callJson("detail", new Object[]{vodId == null ? "" : vodId});
    }

    JSONObject search(JSONObject site, String keyword, String page) throws Exception {
        return getRuntime(site).callJson("search", new Object[]{keyword == null ? "" : keyword, Boolean.FALSE, page == null ? "1" : page});
    }

    JSONObject play(JSONObject site, String flag, String id) throws Exception {
        return getRuntime(site).callJson("play", new Object[]{flag == null ? "" : flag, id == null ? "" : id, "[]"});
    }

    Object[] dispatchProxy(Map<String, String> params) {
        String siteKey = params.get("siteKey");
        if (siteKey == null || siteKey.isEmpty()) return null;
        List<JsSiteRuntime> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(runtimes.values());
        }
        for (JsSiteRuntime rt : snapshot) {
            if (siteKey.equals(rt.siteKey) && !rt.closed) {
                try { return rt.callProxy(params); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private JsSiteRuntime getRuntime(JSONObject site) throws Exception {
        ensureQuickJsLoaded();
        String key = site.optString("key", "");
        String api = site.optString("api", "").trim();
        String ext = extToString(site.opt("ext"));
        String cacheKey = key + "|" + api + "|" + ext;
        synchronized (this) {
            JsSiteRuntime existing = runtimes.get(cacheKey);
            if (existing != null && !existing.closed) return existing;
            JsSiteRuntime created = new JsSiteRuntime(key, api, ext, store);
            try {
                created.init();
            } catch (Exception err) {
                created.close();
                throw err;
            }
            if (runtimes.size() >= MAX_RUNTIMES) {
                Iterator<Map.Entry<String, JsSiteRuntime>> it = runtimes.entrySet().iterator();
                if (it.hasNext()) {
                    JsSiteRuntime oldest = it.next().getValue();
                    it.remove();
                    if (oldest != null) oldest.close();
                }
            }
            runtimes.put(cacheKey, created);
            return created;
        }
    }

    private static String extToString(Object ext) {
        if (ext == null || ext == JSONObject.NULL) return "";
        return (ext instanceof JSONObject || ext instanceof JSONArray) ? ext.toString() : String.valueOf(ext).trim();
    }

    private static final class JsSiteRuntime {
        final String siteKey;
        final String apiUrl;
        final String ext;
        final TvBoxStore store;
        final ExecutorService executor;
        volatile boolean closed;
        private QuickJSContext ctx;

        JsSiteRuntime(String siteKey, String apiUrl, String ext, TvBoxStore store) {
            this.siteKey = siteKey;
            this.apiUrl = apiUrl;
            this.ext = ext;
            this.store = store;
            this.executor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "tvbox-qjs-" + siteKey);
                t.setDaemon(true);
                return t;
            });
        }

        void init() throws Exception {
            runOnJsThread(() -> {
                ctx = QuickJSContext.create();
                ctx.setMemoryLimit(48 * 1024 * 1024);
                ctx.setMaxStackSize(2 * 1024 * 1024);
                installHostBindings(ctx, siteKey, apiUrl, store);
                ctx.setModuleLoader(new TvBoxModuleLoader(apiUrl, store));

                String scriptCode = fetchCachedScript(apiUrl, store);
                if (scriptCode.trim().isEmpty()) throw new IOException("JS 站源脚本为空");

                // Support both ESM ("export default" / "__jsEvalReturn") and classic drpy2 scripts
                if (scriptCode.contains("export default") || scriptCode.contains("export function") || scriptCode.contains("export ")) {
                    // Wrap ESM export into globalThis.__spider__ (loaded via TvBoxModuleLoader from cached apiUrl)
                    ctx.evaluateModule(
                        "import * as __mod__ from " + JSONObject.quote(apiUrl) + ";\n"
                        + "globalThis.__spider__ = __mod__.default || (__mod__.__jsEvalReturn ? __mod__.__jsEvalReturn() : __mod__);\n",
                        "__boot__.js"
                    );
                } else {
                    ctx.evaluate(scriptCode, apiUrl);
                    ctx.evaluate("globalThis.__spider__ = (typeof __jsEvalReturn === 'function') ? __jsEvalReturn() : (globalThis.default || globalThis);");
                }

                // Invoke spider.init(ext), supporting both sync and Promise returns
                String initJs = "(function(){\n"
                    + "  var sp = globalThis.__spider__;\n"
                    + "  if (!sp) return 'missing';\n"
                    + "  if (typeof sp.init === 'function') {\n"
                    + "    var r = sp.init(" + JSONObject.quote(ext) + ");\n"
                    + "    if (r && typeof r.then === 'function') {\n"
                    + "      globalThis.__initErr = null;\n"
                    + "      r.then(function(){}, function(e){ globalThis.__initErr = String(e && e.message ? e.message : e); });\n"
                    + "      return '__PROMISE__';\n"
                    + "    }\n"
                    + "  }\n"
                    + "  return 'ok';\n"
                    + "})();";
                Object initRes = ctx.evaluate(initJs);
                if ("__PROMISE__".equals(String.valueOf(initRes))) {
                    Object initErr = ctx.evaluate("globalThis.__initErr || ''");
                    if (initErr != null && !String.valueOf(initErr).isEmpty()) {
                        throw new IOException("JS init 失败：" + initErr);
                    }
                }
                return "{}";
            });
        }

        JSONObject callJson(String method, Object[] args) throws Exception {
            String raw = runOnJsThread(() -> {
                StringBuilder argList = new StringBuilder();
                for (int i = 0; i < args.length; i++) {
                    if (i > 0) argList.append(',');
                    Object a = args[i];
                    if (a instanceof Boolean || a instanceof Number) argList.append(String.valueOf(a));
                    else if ("[]".equals(a)) argList.append("[]");
                    else if (a instanceof String && ((String) a).startsWith("{") && method.equals("category") && i == 3) {
                        argList.append("JSON.parse(").append(JSONObject.quote((String) a)).append(")");
                    } else {
                        argList.append(JSONObject.quote(a == null ? "" : String.valueOf(a)));
                    }
                }
                // Support both synchronous returns and Promise returns (drpyS / async CatVod JS)
                String callScript = "(function(){\n"
                    + "  var sp = globalThis.__spider__;\n"
                    + "  if (!sp) throw new Error('JS spider not initialized');\n"
                    + "  var fn = sp[" + JSONObject.quote(method) + "];\n"
                    + "  if (typeof fn !== 'function') {\n"
                    + "    if (" + JSONObject.quote(method) + " === 'home' && typeof sp.homeContent === 'function') fn = sp.homeContent;\n"
                    + "    else if (" + JSONObject.quote(method) + " === 'category' && typeof sp.categoryContent === 'function') fn = sp.categoryContent;\n"
                    + "    else if (" + JSONObject.quote(method) + " === 'detail' && typeof sp.detailContent === 'function') fn = sp.detailContent;\n"
                    + "    else if (" + JSONObject.quote(method) + " === 'search' && typeof sp.searchContent === 'function') fn = sp.searchContent;\n"
                    + "    else if (" + JSONObject.quote(method) + " === 'play' && typeof sp.playerContent === 'function') fn = sp.playerContent;\n"
                    + "  }\n"
                    + "  if (typeof fn !== 'function') return '{}';\n"
                    + "  var r = fn.call(sp, " + argList + ");\n"
                    + "  if (r && typeof r.then === 'function') {\n"
                    + "    globalThis.__asyncRes = null; globalThis.__asyncErr = null; globalThis.__asyncDone = false;\n"
                    + "    r.then(function(v){ globalThis.__asyncRes = typeof v === 'string' ? v : JSON.stringify(v || {}); globalThis.__asyncDone = true; },\n"
                    + "           function(e){ globalThis.__asyncErr = String(e && e.message ? e.message : e); globalThis.__asyncDone = true; });\n"
                    + "    return '__PROMISE__';\n"
                    + "  }\n"
                    + "  return typeof r === 'string' ? r : JSON.stringify(r || {});\n"
                    + "})();";
                Object res = ctx.evaluate(callScript);
                String text = res == null ? "{}" : String.valueOf(res);
                if ("__PROMISE__".equals(text)) {
                    // Drain QuickJS job queue synchronously (all host I/O inside req() is synchronous)
                    Object settled = ctx.evaluate("globalThis.__asyncErr ? ('__ERR__:' + globalThis.__asyncErr) : (globalThis.__asyncRes || '{}')");
                    text = settled == null ? "{}" : String.valueOf(settled);
                    if (text.startsWith("__ERR__:")) throw new IOException(text.substring(8));
                }
                return text;
            });
            if (raw == null || raw.trim().isEmpty()) return new JSONObject();
            return new JSONObject(raw.trim());
        }

        Object[] callProxy(Map<String, String> params) throws Exception {
            String raw = runOnJsThread(() -> {
                JSONObject pObj = new JSONObject(params);
                String js = "(function(){ var sp = globalThis.__spider__; if (!sp || typeof sp.proxy !== 'function') return '';"
                    + "var r = sp.proxy(JSON.parse(" + JSONObject.quote(pObj.toString()) + "));"
                    + "if (r && typeof r.then === 'function') {"
                    + "  globalThis.__proxyRes = ''; globalThis.__proxyErr = null;"
                    + "  r.then(function(v){ globalThis.__proxyRes = v ? JSON.stringify(v) : ''; }, function(e){ globalThis.__proxyErr = String(e); });"
                    + "  return '__PROMISE__';"
                    + "}"
                    + "return r ? JSON.stringify(r) : ''; })();";
                Object res = ctx.evaluate(js);
                String text = res == null ? "" : String.valueOf(res);
                if ("__PROMISE__".equals(text)) {
                    Object settled = ctx.evaluate("globalThis.__proxyRes || ''");
                    text = settled == null ? "" : String.valueOf(settled);
                }
                return text;
            });
            if (raw == null || raw.isEmpty()) return null;
            JSONArray arr = new JSONArray(raw);
            if (arr.length() < 3) return null;
            int code = arr.optInt(0, 200);
            String mime = arr.optString(1, "application/octet-stream");
            String body = arr.optString(2, "");
            return new Object[]{code, mime, body.getBytes(StandardCharsets.UTF_8)};
        }

        private String runOnJsThread(java.util.concurrent.Callable<String> task) throws Exception {
            if (closed) throw new IOException("JS 运行时已关闭");
            Future<String> future = executor.submit(task);
            try {
                return future.get(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                future.cancel(true);
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                if (cause instanceof Exception) throw (Exception) cause;
                throw new IOException("JS 站源执行失败：" + cause.getMessage());
            }
        }

        void close() {
            closed = true;
            executor.submit(() -> {
                if (ctx != null) {
                    try { ctx.destroy(); } catch (Throwable ignored) {}
                    ctx = null;
                }
            });
            executor.shutdown();
        }
    }

    private static void installHostBindings(QuickJSContext ctx, String siteKey, String baseUrl, TvBoxStore store) {
        JSObject global = ctx.getGlobalObject();

        // Standard CatVod / drpy HTTP req(url, options)
        global.setProperty("req", (JSCallFunction) args -> {
            String url = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String optJson = args.length > 1 && args[1] != null ? toJsonString(ctx, args[1]) : "{}";
            return hostReq(ctx, url, optJson);
        });

        // Jsoup-backed pdfh / pdfa / pd selectors
        global.setProperty("pdfh", (JSCallFunction) args -> {
            String html = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String expr = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "";
            return evalPdfh(html, expr, "");
        });
        global.setProperty("pd", (JSCallFunction) args -> {
            String html = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String expr = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "";
            String base = args.length > 2 && args[2] != null ? String.valueOf(args[2]) : baseUrl;
            return evalPdfh(html, expr, base);
        });
        global.setProperty("pdfa", (JSCallFunction) args -> {
            String html = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String expr = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "";
            return ctx.parseJSON(evalPdfaJson(html, expr));
        });
        global.setProperty("joinUrl", (JSCallFunction) args -> {
            String parent = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String child = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "";
            return joinRelativeUrl(parent, child);
        });
        global.setProperty("getProxy", (JSCallFunction) args -> TvBoxProxyServer.shared().getProxyBaseUrl());
        global.setProperty("base64Encode", (JSCallFunction) args -> {
            String s = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            return Base64.encodeToString(s.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        });
        global.setProperty("base64Decode", (JSCallFunction) args -> {
            String s = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            try { return new String(Base64.decode(s, Base64.DEFAULT), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
        });
        global.setProperty("md5X", (JSCallFunction) args -> md5Hex(args.length > 0 && args[0] != null ? String.valueOf(args[0]) : ""));
        global.setProperty("aesX", (JSCallFunction) args -> {
            String mode = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "AES/CBC/PKCS5Padding";
            boolean encrypt = args.length > 1 && Boolean.TRUE.equals(args[1]);
            String data = args.length > 2 && args[2] != null ? String.valueOf(args[2]) : "";
            boolean inBase64 = args.length > 3 && Boolean.TRUE.equals(args[3]);
            String key = args.length > 4 && args[4] != null ? String.valueOf(args[4]) : "";
            String iv = args.length > 5 && args[5] != null ? String.valueOf(args[5]) : "";
            boolean outBase64 = args.length > 6 && Boolean.TRUE.equals(args[6]);
            return evalAesX(mode, encrypt, data, inBase64, key, iv, outBase64);
        });

        // Per-site local storage: local.get(rule, key), local.set(rule, key, value), local.delete(rule, key)
        File kvFile = new File(store.jsCacheDir(), "local_" + siteKey.replaceAll("[^a-zA-Z0-9_-]", "_") + ".json");
        JSObject localObj = ctx.createNewJSObject();
        localObj.setProperty("get", (JSCallFunction) args -> {
            String r = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String k = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "";
            return readLocalKv(kvFile).optString(r + "::" + k, "");
        });
        localObj.setProperty("set", (JSCallFunction) args -> {
            String r = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String k = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "";
            String v = args.length > 2 && args[2] != null ? String.valueOf(args[2]) : "";
            JSONObject obj = readLocalKv(kvFile);
            try { obj.put(r + "::" + k, v); writeLocalKv(kvFile, obj); } catch (Exception ignored) {}
            return null;
        });
        localObj.setProperty("delete", (JSCallFunction) args -> {
            String r = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
            String k = args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "";
            JSONObject obj = readLocalKv(kvFile);
            obj.remove(r + "::" + k);
            writeLocalKv(kvFile, obj);
            return null;
        });
        global.setProperty("local", localObj);

        // Minimal console + setTimeout shim + common global helpers
        ctx.evaluate(
            "globalThis.console = globalThis.console || { log:function(){}, warn:function(){}, error:function(){} };\n"
            + "globalThis.print = globalThis.console.log;\n"
            + "globalThis.jsp = { pdfh: pdfh, pdfa: pdfa, pd: pd };\n"
            + "globalThis.atob = base64Decode; globalThis.btoa = base64Encode;\n"
            + "globalThis.request = function(url, opt){ var r = req(url, opt || {}); return r ? (r.content || '') : ''; };\n"
        );
    }

    private static Object hostReq(QuickJSContext ctx, String url, String optJson) {
        try {
            JSONObject optObj = (optJson == null || optJson.isEmpty()) ? new JSONObject() : new JSONObject(optJson);
            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.method = optObj.optString("method", "GET").toUpperCase(Locale.ROOT);
            opt.followRedirects = optObj.optInt("redirect", 1) != 0;
            int timeoutSec = optObj.optInt("timeout", 15);
            opt.readTimeoutMs = Math.max(3000, Math.min(25_000, timeoutSec > 100 ? timeoutSec : timeoutSec * 1000));
            opt.connectTimeoutMs = Math.min(10_000, opt.readTimeoutMs);
            opt.allowLoopback = TvBoxProxyServer.shared().isOwnProxyEndpoint(url);

            JSONObject hdr = optObj.optJSONObject("headers");
            if (hdr != null) {
                Iterator<String> keys = hdr.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    opt.headers.put(k, hdr.optString(k, ""));
                }
            }
            if (!"GET".equals(opt.method) && !"HEAD".equals(opt.method)) {
                String postType = optObj.optString("postType", "");
                Object data = optObj.has("body") ? optObj.opt("body") : optObj.opt("data");
                if ("form".equalsIgnoreCase(postType) && data instanceof JSONObject) {
                    opt.contentType = "application/x-www-form-urlencoded; charset=utf-8";
                    StringBuilder form = new StringBuilder();
                    JSONObject obj = (JSONObject) data;
                    Iterator<String> ks = obj.keys();
                    while (ks.hasNext()) {
                        String k = ks.next();
                        if (form.length() > 0) form.append('&');
                        form.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(obj.optString(k, ""), "UTF-8"));
                    }
                    opt.body = form.toString().getBytes(StandardCharsets.UTF_8);
                } else if (data instanceof JSONObject || data instanceof JSONArray) {
                    opt.contentType = "application/json; charset=utf-8";
                    opt.body = data.toString().getBytes(StandardCharsets.UTF_8);
                } else if (data != null && data != JSONObject.NULL) {
                    opt.body = String.valueOf(data).getBytes(StandardCharsets.UTF_8);
                }
            }

            TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(url, opt, () -> true);
            JSONObject respHeaders = new JSONObject();
            for (Map.Entry<String, List<String>> e : reply.headers.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) continue;
                String lk = e.getKey().toLowerCase(Locale.ROOT);
                if (e.getValue().size() == 1) respHeaders.put(lk, e.getValue().get(0));
                else respHeaders.put(lk, new JSONArray(e.getValue()));
            }
            int bufferMode = optObj.optInt("buffer", 0);
            String charset = optObj.optString("charset", "");
            String content;
            if (bufferMode == 2) {
                content = Base64.encodeToString(reply.bytes, Base64.NO_WRAP);
            } else {
                content = charset.isEmpty() ? reply.text() : reply.text(charset);
            }
            JSONObject out = new JSONObject()
                .put("code", reply.code)
                .put("headers", respHeaders)
                .put("content", content);
            return ctx.parseJSON(out.toString());
        } catch (Exception e) {
            try {
                return ctx.parseJSON(new JSONObject().put("code", 0).put("headers", new JSONObject()).put("content", "").put("error", String.valueOf(e.getMessage())).toString());
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    /** Evaluate drpy/CatVod pdfh selector: "sel1&&sel2&&attr" with || fallback and -- exclusions. */
    static String evalPdfh(String html, String expr, String baseUrl) {
        if (html == null || html.isEmpty() || expr == null || expr.isEmpty()) return "";
        Document doc = Jsoup.parse(html, baseUrl == null ? "" : baseUrl);
        for (String branch : expr.split("\\|\\|")) {
            String[] steps = branch.trim().split("&&");
            if (steps.length == 0) continue;
            String attr = steps.length >= 2 ? steps[steps.length - 1].trim() : "Text";
            int selCount = steps.length >= 2 ? steps.length - 1 : 1;
            Element current = doc;
            for (int i = 0; i < selCount && current != null; i++) {
                current = selectSingle(current, steps[i].trim());
            }
            if (current == null) continue;
            String val = extractAttr(current, attr, baseUrl);
            if (!val.isEmpty()) return val;
        }
        return "";
    }

    static String evalPdfaJson(String html, String expr) {
        JSONArray out = new JSONArray();
        if (html == null || html.isEmpty() || expr == null || expr.isEmpty()) return "[]";
        Document doc = Jsoup.parse(html);
        String[] steps = expr.trim().split("&&");
        Elements current = new Elements(doc);
        for (int i = 0; i < steps.length; i++) {
            String step = steps[i].trim();
            if (step.isEmpty()) continue;
            Elements next = new Elements();
            for (Element el : current) {
                if (i == steps.length - 1) {
                    next.addAll(selectAll(el, step));
                } else {
                    Element one = selectSingle(el, step);
                    if (one != null) next.add(one);
                }
            }
            current = next;
        }
        for (Element el : current) out.put(el.outerHtml());
        return out.toString();
    }

    private static Element selectSingle(Element root, String selector) {
        Elements all = selectAll(root, selector);
        return all.isEmpty() ? null : all.first();
    }

    private static Elements selectAll(Element root, String rawSelector) {
        if (root == null || rawSelector == null || rawSelector.isEmpty()) return new Elements();
        String[] excl = rawSelector.split("--");
        String sel = excl[0].trim();
        int eqIdx = -9999;
        int eqPos = sel.lastIndexOf(":eq(");
        if (eqPos >= 0 && sel.endsWith(")")) {
            try {
                eqIdx = Integer.parseInt(sel.substring(eqPos + 4, sel.length() - 1).trim());
                sel = sel.substring(0, eqPos).trim();
            } catch (Exception ignored) {}
        }
        Elements found;
        try {
            found = sel.isEmpty() ? new Elements(root) : root.select(sel);
        } catch (Exception ignored) {
            return new Elements();
        }
        if (excl.length > 1) {
            for (Element el : found) {
                for (int i = 1; i < excl.length; i++) {
                    try { el.select(excl[i].trim()).remove(); } catch (Exception ignored) {}
                }
            }
        }
        if (eqIdx != -9999) {
            if (eqIdx < 0) eqIdx = found.size() + eqIdx;
            if (eqIdx >= 0 && eqIdx < found.size()) return new Elements(found.get(eqIdx));
            return new Elements();
        }
        return found;
    }

    private static String extractAttr(Element el, String attr, String baseUrl) {
        if ("Text".equalsIgnoreCase(attr)) return el.text().trim();
        if ("Html".equalsIgnoreCase(attr)) return el.html();
        String val = el.attr(attr).trim();
        if (val.isEmpty() && "src".equalsIgnoreCase(attr)) val = el.attr("data-original").trim();
        if (baseUrl != null && !baseUrl.isEmpty() && ("href".equalsIgnoreCase(attr) || "src".equalsIgnoreCase(attr) || "data-original".equalsIgnoreCase(attr))) {
            return joinRelativeUrl(baseUrl, val);
        }
        return val;
    }

    private static String joinRelativeUrl(String base, String child) {
        if (child == null || child.isEmpty()) return "";
        if (child.startsWith("http://") || child.startsWith("https://")) return child;
        if (child.startsWith("//")) return "https:" + child;
        if (base == null || base.isEmpty()) return child;
        try { return URI.create(base).resolve(child).toASCIIString(); } catch (Exception ignored) { return child; }
    }

    private static String toJsonString(QuickJSContext ctx, Object val) {
        if (val instanceof JSObject) return ctx.stringify((JSObject) val);
        return String.valueOf(val);
    }

    private static String fetchCachedScript(String url, TvBoxStore store) throws IOException {
        File cacheFile = new File(store.jsCacheDir(), "script_" + md5Hex(url) + ".js");
        if (cacheFile.isFile() && cacheFile.length() > 16 && (System.currentTimeMillis() - cacheFile.lastModified()) < 6 * 3600_000L) {
            return readTextFile(cacheFile);
        }
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.maxBytes = MAX_SCRIPT_BYTES;
        opt.headers.put("User-Agent", store.getConfigUserAgent());
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytesWithMirrors(url, opt, () -> true);
        String code = reply.text();
        writeTextFile(cacheFile, code);
        return code;
    }

    private static final class TvBoxModuleLoader extends ModuleLoader {
        private final String baseUrl;
        private final TvBoxStore store;
        TvBoxModuleLoader(String baseUrl, TvBoxStore store) { this.baseUrl = baseUrl; this.store = store; }
        @Override public boolean isBytecodeMode() { return false; }
        @Override public byte[] getModuleBytecode(String moduleName) { return null; }
        @Override public String getModuleStringCode(String moduleName) {
            if (moduleName == null) return "";
            if (moduleName.startsWith("assets://")) {
                return builtinShim(moduleName);
            }
            String resolved = joinRelativeUrl(baseUrl, moduleName);
            try { return fetchCachedScript(resolved, store); }
            catch (IOException e) { return ""; }
        }
    }

    /** Lightweight built-in shims for common CatVod JS "assets://js/lib/..." imports. */
    private static String builtinShim(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("cat.js")) {
            return "export function _(v){ return v; } export default { pdfh, pdfa, pd, req, local };";
        }
        if (lower.contains("uri")) {
            return "export default function URI(u){ this._u = String(u||''); this.toString = () => this._u; }";
        }
        return "export default {};";
    }

    private static String evalAesX(String mode, boolean encrypt, String data, boolean inB64, String key, String iv, boolean outB64) {
        try {
            byte[] input = inB64 ? Base64.decode(data, Base64.DEFAULT) : data.getBytes(StandardCharsets.UTF_8);
            byte[] kBytes = key.getBytes(StandardCharsets.UTF_8);
            Cipher cipher = Cipher.getInstance(mode);
            if (mode.toUpperCase(Locale.ROOT).contains("/ECB/")) {
                cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(kBytes, "AES"));
            } else {
                cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(kBytes, "AES"), new IvParameterSpec(iv.getBytes(StandardCharsets.UTF_8)));
            }
            byte[] out = cipher.doFinal(input);
            return outB64 ? Base64.encodeToString(out, Base64.NO_WRAP) : new String(out, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] dig = md.digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception ignored) {
            return Integer.toHexString(s == null ? 0 : s.hashCode());
        }
    }

    private static JSONObject readLocalKv(File f) {
        if (!f.isFile()) return new JSONObject();
        try { return new JSONObject(readTextFile(f)); } catch (Exception ignored) { return new JSONObject(); }
    }

    private static void writeLocalKv(File f, JSONObject obj) {
        try { writeTextFile(f, obj.toString()); } catch (Exception ignored) {}
    }

    private static String readTextFile(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(f.length(), 65536));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void writeTextFile(File f, String text) throws IOException {
        File p = f.getParentFile();
        if (p != null) p.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
        }
    }
}
