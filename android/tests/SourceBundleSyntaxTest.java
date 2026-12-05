import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/** Evaluates packaged scripts with only in-memory host replies, never with a network host. */
public final class SourceBundleSyntaxTest {
    private static final String FIXTURE = """
        var module = {exports: {}};
        var categoryFixture = "离线分类";
        var fixtureCache = {};
        host.hexDecode = function (value) {
          return new Uint8Array(value.match(/../g).map(function (pair) { return parseInt(pair, 16); }));
        };
        host.utf8Encode = function (value) {
          var encoded = unescape(encodeURIComponent(value)), result = [];
          for (var i = 0; i < encoded.length; i++) result.push(encoded.charCodeAt(i));
          return new Uint8Array(result);
        };
        host.utf8Decode = function (bytes) {
          return decodeURIComponent(escape(String.fromCharCode.apply(null, Array.from(bytes))));
        };
        host.hexEncode = function (bytes) {
          return Array.from(bytes).map(function (byte) { return ("0" + byte.toString(16)).slice(-2); }).join("");
        };
        host.base64Decode = function () { return new Uint8Array(16); };
        host.dramaId = function (id) { return host.source + ":" + id; };
        host.chapterId = function (id, part) { return host.source + ":" + id + ":" + part; };
        host.randomBytes = function (count) { return new Uint8Array(count); };
        host.sha256 = function () { return new Uint8Array(32); };
        host.cacheGet = function (key) {
          if (host.source === "yeguo" && key === "access") {
            return JSON.stringify({base: "https://fixture.invalid", site: "https://fixture.invalid", identifier: "fixture"});
          }
          if (host.source === "huangguo-old" && key === "access") {
            return JSON.stringify({interfaceKey: "0123456789abcdef", paramKey: "0123456789abcdef", paramIV: "0123456789abcdef", token: "fixture", deviceId: "00000000000000001700000000000", anonymous: true});
          }
          if (host.source === "huangguo-old" && key === "apiBase") {
            return "https://fixture.invalid";
          }
          return Object.prototype.hasOwnProperty.call(fixtureCache, key) ? fixtureCache[key] : null;
        };
        host.cacheSet = function (key, body) { fixtureCache[key] = body; };
        host.loadState = function () { return ""; };
        host.saveState = function () {};
        host.log = function () {};
        host.retries = function () { return 1; };
        host.exclusive = function (callback) { return callback(); };
        host.preserveIntegers = function (value) { return value; };
        host.parseUrl = function (value) {
          var match = /^([a-z]+):[/][/](?:([^/@]+)@)?([^:/?#]+)(?::([0-9]+))?([^?#]*)(?:[?]([^#]*))?(?:[#](.*))?$/i.exec(value);
          if (!match) throw new Error("offline fixture URL shape");
          return {scheme: match[1], userInfo: !!match[2], host: match[3] + (match[4] ? ":" + match[4] : ""),
            hostname: match[3], port: match[4] || "", path: match[5] || "/", query: match[6] || "", fragment: match[7] || "", href: value};
        };
        host.resolveUrl = function (value, reference) {
          if (reference.indexOf("https://") === 0) return reference;
          var base = host.parseUrl(value);
          return base.scheme + "://" + base.host + (reference.charAt(0) === "/" ? reference : "/" + reference);
        };
        host.fetchText = function (request) {
          var body = "";
          if (host.source === "huangguo-video") body = '<a href="https://fixture.invalid/videos?category=1">' + categoryFixture + '</a>';
          else if (host.source === "missav") body = '<a href="https://fixture.invalid/cn/genres/fixture">' + categoryFixture + '</a>';
          else if (request.url.indexOf("/api.php/provide/vod/") !== -1) body = JSON.stringify({code: 1, "class": [{type_id: 1, type_name: categoryFixture}]});
          return {status: 200, body: body, url: request.url};
        };
        host.parseHtml = function () {
          var href = "/index.php/vod/type/id/1.html";
          if (host.source === "hanime1") href = "/search?genre=Offline";
          if (host.source === "missav") href = "https://fixture.invalid/cn/genres/fixture";
          return { tag: "html", children: [{
            tag: "a", attrs: { href: href, "class": "nav-desktop-items" }, children: [{text: categoryFixture}]
          }] };
        };
        host.fetch = function (request) {
          var data;
          if (host.source === "beabox" && request.url.indexOf("/configs?") !== -1) {
            data = {code: 200, data: {home_tags: categoryFixture}};
          } else if (host.source === "huangguoai" && request.url.indexOf("/api/site/categories/video") !== -1) {
            data = {status: 1, data: {items: [{route: "ai-duanju", name: categoryFixture}]}};
          } else if (host.source === "huangguo-old" && request.url.indexOf("/api/app/playlet-tab/all") !== -1) {
            data = {code: 200, hash: false, data: [{id: "1", name: categoryFixture}]};
          } else if (host.source === "duanju-one") {
            return {status: 200, url: request.url, body: "<html></html>", headers: {}};
          } else if (host.source === "chaoliu") {
            return {status: 200, url: request.url, body: "<html></html>", headers: {}};
          } else if (host.source === "huangju" && /\\/auth\\/guest$/.test(request.url)) {
            data = {token: "offline-fixture"};
          } else if (host.source === "huangju" && /\\/categories$/.test(request.url)) {
            data = [{slug: "fixture", name: categoryFixture}];
          } else if (host.source === "jinguoduanju" && /\\/auth\\/device$/.test(request.url)) {
            data = {token: "offline-fixture"};
          } else if (host.source === "jinguoduanju" && /\\/top-navigation$/.test(request.url)) {
            data = [];
          } else if (host.source === "jinguoduanju" && /\\/filter-config$/.test(request.url)) {
            data = {};
          } else if (host.source === "yeguo" && request.url.indexOf("/api/home/contentOptions?") !== -1) {
            data = {status: 1, data: {video_filter: {theme: {list: [{value: "1", name: categoryFixture}]}}}};
          } else {
            throw new Error("offline fixture has no host response");
          }
          return {status: 200, url: request.url, body: JSON.stringify(data), headers: {}};
        };
        """;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        // Modules return incrementally, one verified source at a time.
        check(args.length >= 2, "expected the assets directory and at least one module ID");
        var assets = Path.of(args[0]);
        Set<String> seen = new HashSet<>();
        int categories = 0;
        for (int i = 1; i < args.length; i++) {
            String id = args[i];
            check(id.matches("[a-z][a-z0-9-]{1,30}") && seen.add(id), "unrecognized module ID");
            var file = assets.resolve(id).resolve("runtime.js");
            String code = Files.readString(file, StandardCharsets.UTF_8);
            long deadline = System.nanoTime() + 8_000_000_000L;
            ContextFactory engine = new ContextFactory() {
                @Override protected Context makeContext() {
                    Context cx = super.makeContext();
                    cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
                    cx.setInterpretedMode(true);
                    cx.setClassShutter(name -> false);
                    cx.setInstructionObserverThreshold(10000);
                    return cx;
                }
                @Override protected void observeInstructionCount(Context context, int count) {
                    if (System.nanoTime() > deadline) throw new AssertionError("offline module timeout");
                }
            };
            int count = engine.call(cx -> {
                Scriptable global = cx.initSafeStandardObjects();
                Scriptable host = cx.newObject(global);
                ScriptableObject.putProperty(host, "source", id);
                ScriptableObject.putProperty(global, "host", host);
                cx.evaluateString(global, FIXTURE, "offline-fixture", 1, null);
                cx.evaluateString(global, "'use strict';\n" + code, id + "/runtime.js", 1, null);
                Object result = cx.evaluateString(global, """
                    (function () {
                      var api = module.exports;
                      if (["categories", "catalogPage", "detail", "resolveMedia"].some(function (key) {
                        return typeof api[key] !== "function";
                      })) return -1;
                      var response = api.categories(false);
                      if (response && !Array.isArray(response) && response.items === null && response.incomplete === true) {
                        return 1;
                      }
                      var categories = Array.isArray(response) ? response : response.items;
                      if (!Array.isArray(categories) || !categories.length || !categories.every(function (row) {
                        return typeof row.id === "string" && typeof row.name === "string" && row.name.length > 0;
                      })) return -2;
                      return categories.length;
                    }())
                    """, "offline-contract", 1, null);
                return (int) Context.toNumber(result);
            });
            check(count > 0, "module " + id + " did not return offline categories (" + count + ")");
            categories++;
        }
        System.out.println("ANDROID_SOURCE_RHINO_PASS modules=" + seen.size() + " categories=" + categories + " networkRequests=0");
    }
}
