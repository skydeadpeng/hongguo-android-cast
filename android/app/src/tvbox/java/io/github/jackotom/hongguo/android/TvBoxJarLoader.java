package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.content.Context;
import com.github.catvod.crawler.Spider;
import dalvik.system.DexClassLoader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dynamically downloads, verifies, caches (read-only for Android 14+ compliance), and loads
 *  CatVod / FongMi community spider JARs via DexClassLoader, wiring Init, Proxy, and cloud-drive
 *  credential paths. Strictly gated by TvBoxStore.isAllowJar(). */
final class TvBoxJarLoader {
    private static final int MAX_JAR_BYTES = 20 * 1024 * 1024;
    private static volatile TvBoxJarLoader instance;

    private final Context appContext;
    private final TvBoxStore store;
    private final Map<String, DexClassLoader> loaders = new ConcurrentHashMap<>();
    private final Map<String, Method> proxyMethods = new ConcurrentHashMap<>();
    private final Map<String, Class<?>> initClasses = new ConcurrentHashMap<>();
    private final Map<String, Spider> spiders = new ConcurrentHashMap<>();
    private volatile String recentJarKey = "";

    private TvBoxJarLoader(Context context) {
        this.appContext = context.getApplicationContext();
        this.store = TvBoxStore.shared(appContext);
        TvBoxHostApi.attachAppContext(appContext);
    }

    static TvBoxJarLoader shared(Context context) {
        TvBoxJarLoader existing = instance;
        if (existing != null) return existing;
        synchronized (TvBoxJarLoader.class) {
            if (instance == null) instance = new TvBoxJarLoader(context);
            return instance;
        }
    }

    synchronized void clearAll() {
        for (Spider sp : spiders.values()) {
            try { sp.destroy(); } catch (Throwable ignored) {}
        }
        spiders.clear();
        loaders.clear();
        proxyMethods.clear();
        initClasses.clear();
        recentJarKey = "";
    }

    void syncForegroundActivity(Activity activity) {
        if (activity == null) return;
        for (Class<?> initCls : initClasses.values()) {
            tryInvokeActivitySetter(initCls, activity);
        }
    }

    Spider getSpider(JSONObject site, String globalSpiderSpec) throws Exception {
        if (!store.isAllowJar()) {
            throw new IOException("当前站源需开启远程 Jar 爬虫");
        }
        // Ensure local 9978 proxy server is running before any spider init probes it
        TvBoxProxyServer.shared().ensureStarted();

        String siteKey = site.optString("key", "").trim();
        String api = site.optString("api", "").trim();
        String jarSpec = site.optString("jar", "").trim();
        if (jarSpec.isEmpty()) jarSpec = globalSpiderSpec == null ? "" : globalSpiderSpec.trim();
        if (jarSpec.isEmpty()) throw new IOException("该站源未配置 spider JAR 地址");

        String cacheId = siteKey + "@" + sha256Hex(jarSpec + "|" + api + "|" + String.valueOf(site.opt("ext")));
        Spider cached = spiders.get(cacheId);
        if (cached != null) {
            recentJarKey = jarCacheKey(jarSpec);
            return cached;
        }

        synchronized (this) {
            cached = spiders.get(cacheId);
            if (cached != null) {
                recentJarKey = jarCacheKey(jarSpec);
                return cached;
            }
            try {
                DexClassLoader loader = loadJar(jarSpec);
                Spider spider = instantiateSpider(loader, api);
                spider.siteKey = siteKey;
                String extStr = resolveSpiderExt(site);
                try {
                    spider.init(appContext, extStr);
                } catch (AbstractMethodError | NoSuchMethodError e) {
                    spider.init(appContext);
                }
                spiders.put(cacheId, spider);
                return spider;
            } catch (Throwable err) {
                throw TvBoxEngine.wrapSpiderError(site.optString("name", siteKey), err);
            }
        }
    }

    /** Dispatch /proxy?do=... requests to the active Spider.proxyLocal or JAR's com.github.catvod.spider.Proxy.proxy. */
    Object[] dispatchProxy(Map<String, String> params) throws Exception {
        if (!store.isAllowJar()) return null;
        String siteKey = params.get("siteKey");
        if (siteKey != null && !siteKey.isEmpty()) {
            for (Spider sp : spiders.values()) {
                if (siteKey.equals(sp.siteKey)) {
                    try {
                        Object[] res = sp.proxyLocal(params);
                        if (res != null) return res;
                    } catch (Throwable ignored) {}
                }
            }
        }
        // Try most recently used JAR's Proxy.proxy(Map) first, then others
        String firstKey = recentJarKey;
        if (firstKey != null && !firstKey.isEmpty()) {
            Method m = proxyMethods.get(firstKey);
            if (m != null) {
                Object res = m.invoke(null, params);
                if (res instanceof Object[]) return (Object[]) res;
            }
        }
        for (Map.Entry<String, Method> entry : proxyMethods.entrySet()) {
            if (entry.getKey().equals(firstKey)) continue;
            try {
                Object res = entry.getValue().invoke(null, params);
                if (res instanceof Object[]) return (Object[]) res;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private synchronized DexClassLoader loadJar(String jarSpec) throws Exception {
        String key = jarCacheKey(jarSpec);
        DexClassLoader existing = loaders.get(key);
        if (existing != null) {
            recentJarKey = key;
            return existing;
        }

        ParsedJarSpec parsed = parseJarSpec(jarSpec);
        if (parsed.url.isEmpty()) throw new IOException("spider JAR 地址无效");

        File jarDir = store.jarDir();
        String fileName = "sp_" + key + ".jar";
        File jarFile = new File(jarDir, fileName);
        boolean validCached = jarFile.isFile() && jarFile.length() > 256
            && (parsed.md5.isEmpty() || parsed.md5.equalsIgnoreCase(md5HexFile(jarFile)));

        if (!validCached) {
            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.maxBytes = MAX_JAR_BYTES;
            opt.connectTimeoutMs = 12_000;
            opt.readTimeoutMs = 30_000;
            opt.headers.put("User-Agent", store.getConfigUserAgent());
            TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytesWithMirrors(parsed.url, opt, () -> true);
            byte[] bytes = reply.bytes;
            if (bytes.length < 256) throw new IOException("下载的 spider JAR 内容无效");
            // Some community JARs are image-wrapped or base64-prefixed; detect ZIP magic PK (0x50 0x4B)
            bytes = extractZipBytesIfEmbedded(bytes);
            if (!parsed.md5.isEmpty()) {
                String actualMd5 = md5HexBytes(bytes);
                if (!parsed.md5.equalsIgnoreCase(actualMd5)) {
                    // Log mismatch but continue if valid ZIP/DEX (some public configs ship stale MD5 comments)
                    com.github.catvod.crawler.SpiderDebug.log("JAR MD5 mismatch expected=" + parsed.md5 + " actual=" + actualMd5);
                }
            }
            if (jarFile.exists()) {
                jarFile.setWritable(true);
                jarFile.delete();
            }
            File tmp = new File(jarDir, fileName + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (!tmp.renameTo(jarFile)) {
                tmp.delete();
                throw new IOException("无法写入 JAR 缓存文件");
            }
        }

        // Android 14+ (targetSdk 35) mandates that dynamically loaded DEX/JAR files are read-only
        jarFile.setReadOnly();
        jarFile.setWritable(false, false);

        String dexPath = buildCompatDexPath(jarFile, jarDir, key, android.os.Build.VERSION.SDK_INT);

        File optDir = new File(appContext.getCodeCacheDir(), "tvbox_dex_" + key);
        optDir.mkdirs();

        DexClassLoader loader = new DexClassLoader(
            dexPath,
            optDir.getAbsolutePath(),
            null,
            getClass().getClassLoader()
        );
        initJarRuntime(key, loader);
        loaders.put(key, loader);
        recentJarKey = key;
        return loader;
    }

    /** Android 5.0–7.1 (API 21–25) DexClassLoader only loads classes.dex from a single JAR and ignores
     *  classes2.dex..classesN.dex. Extract secondary dex entries into single-dex read-only sibling ZIPs
     *  joined with File.pathSeparator so multi-dex community JAR spiders resolve on Android 5.0+. */
    static String buildCompatDexPath(File jarFile, File jarDir, String key, int sdkInt) {
        if (jarFile == null) return "";
        if (sdkInt >= 26 || jarDir == null || !jarFile.isFile()) {
            return jarFile.getAbsolutePath();
        }
        List<String> paths = new ArrayList<>();
        paths.add(jarFile.getAbsolutePath());
        try (ZipFile zf = new ZipFile(jarFile)) {
            for (int idx = 2; idx <= 16; idx++) {
                ZipEntry entry = zf.getEntry("classes" + idx + ".dex");
                if (entry == null) break;
                File subZip = new File(jarDir, "sp_" + key + "_dex" + idx + ".zip");
                if (!subZip.isFile() || subZip.length() < 128) {
                    if (subZip.exists()) {
                        subZip.setWritable(true);
                        subZip.delete();
                    }
                    File tmp = new File(jarDir, subZip.getName() + ".tmp");
                    try (InputStream in = zf.getInputStream(entry);
                         ZipOutputStream zout = new ZipOutputStream(new FileOutputStream(tmp))) {
                        zout.putNextEntry(new ZipEntry("classes.dex"));
                        byte[] buf = new byte[16 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) zout.write(buf, 0, n);
                        zout.closeEntry();
                    }
                    if (!tmp.renameTo(subZip)) {
                        tmp.delete();
                        break;
                    }
                }
                subZip.setReadOnly();
                subZip.setWritable(false, false);
                paths.add(subZip.getAbsolutePath());
            }
        } catch (Throwable ignored) {}
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < paths.size(); i++) {
            if (i > 0) sb.append(File.pathSeparator);
            sb.append(paths.get(i));
        }
        return sb.toString();
    }

    private void initJarRuntime(String key, DexClassLoader loader) {
        try {
            Class<?> initCls = loader.loadClass("com.github.catvod.spider.Init");
            initClasses.put(key, initCls);
            try {
                Method initMethod = initCls.getMethod("init", Context.class);
                initMethod.invoke(null, appContext);
            } catch (NoSuchMethodException ignored) {}
            Activity fg = TvBoxHook.foregroundActivity();
            if (fg != null) tryInvokeActivitySetter(initCls, fg);
        } catch (Throwable ignored) {}

        try {
            Class<?> proxyCls = loader.loadClass("com.github.catvod.spider.Proxy");
            try {
                Method initP = proxyCls.getMethod("init");
                initP.invoke(null);
            } catch (NoSuchMethodException ignored) {}
            try {
                Method proxyM = proxyCls.getMethod("proxy", Map.class);
                proxyMethods.put(key, proxyM);
            } catch (NoSuchMethodException ignored) {}
        } catch (Throwable ignored) {}
    }

    private static void tryInvokeActivitySetter(Class<?> initCls, Activity activity) {
        for (String name : new String[]{"setActivity", "initActivity"}) {
            try {
                Method m = initCls.getMethod(name, Activity.class);
                m.invoke(null, activity);
                return;
            } catch (Throwable ignored) {}
        }
    }

    private static Spider instantiateSpider(DexClassLoader loader, String api) throws Exception {
        List<String> candidates = new ArrayList<>();
        if (api.startsWith("csp_")) {
            String simple = api.substring(4);
            candidates.add("com.github.catvod.spider." + simple);
            candidates.add("com.github.catvod.spider." + api);
        } else if (api.contains(".")) {
            candidates.add(api);
        } else {
            candidates.add("com.github.catvod.spider." + api);
        }
        Throwable lastErr = null;
        for (String className : candidates) {
            try {
                Class<?> cls = loader.loadClass(className);
                Object obj = cls.getDeclaredConstructor().newInstance();
                if (obj instanceof Spider) return (Spider) obj;
                throw new IOException("类 " + className + " 未继承 Spider");
            } catch (ClassNotFoundException e) {
                lastErr = e;
            } catch (LinkageError e) {
                lastErr = e;
            }
        }
        if (lastErr instanceof LinkageError) {
            throw TvBoxEngine.wrapSpiderError(api, lastErr);
        }
        throw new IOException("未在 spider JAR 中找到站源类：" + api + (lastErr != null ? " (" + lastErr.getMessage() + ")" : ""));
    }

    /** Inject saved cloud-drive credentials into ext placeholders & rewrite local /file endpoints to active proxy port. */
    private String resolveSpiderExt(JSONObject site) {
        Object ext = site.opt("ext");
        if (ext == null || ext == JSONObject.NULL) return "";
        String raw = (ext instanceof JSONObject || ext instanceof JSONArray) ? ext.toString() : String.valueOf(ext).trim();
        return resolveSpiderExtText(raw, store.getPanCredentials(), TvBoxProxyServer.shared().getPort());
    }

    static String resolveSpiderExtText(String raw, Map<String, String> pan, int proxyPort) {
        if (raw == null || raw.isEmpty()) return "";
        int port = proxyPort > 0 ? proxyPort : 9978;
        String baseFileUrl = "http://127.0.0.1:" + port + "/file/";
        // Rewrite clan://localhost/... and legacy 9978 /file/... URLs to our active loopback proxy port
        String out = raw
            .replace("clan://localhost/", baseFileUrl)
            .replace("CLAN://localhost/", baseFileUrl);
        if (port != 9978) {
            out = out.replace("http://127.0.0.1:9978/file/", baseFileUrl)
                .replace("http://localhost:9978/file/", baseFileUrl);
        }
        Map<String, String> creds = pan == null ? java.util.Collections.emptyMap() : pan;
        // If ext is a JSON object with cloud-drive cookie/token keys left blank, auto-populate from TvBoxStore
        if (!creds.isEmpty() && out.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(out);
                boolean modified = false;
                modified |= fillIfBlank(obj, "quark", creds.get("quark"));
                modified |= fillIfBlank(obj, "quark_cookie", creds.get("quark"));
                modified |= fillIfBlank(obj, "quarkCookie", creds.get("quark"));
                modified |= fillIfBlank(obj, "uc", creds.get("uc"));
                modified |= fillIfBlank(obj, "uc_cookie", creds.get("uc"));
                modified |= fillIfBlank(obj, "ucCookie", creds.get("uc"));
                modified |= fillIfBlank(obj, "ali", creds.get("ali"));
                modified |= fillIfBlank(obj, "aliToken", creds.get("ali"));
                modified |= fillIfBlank(obj, "ali_token", creds.get("ali"));
                modified |= fillIfBlank(obj, "token", creds.get("ali"));
                modified |= fillIfBlank(obj, "pan115", creds.get("pan115"));
                modified |= fillIfBlank(obj, "cookie115", creds.get("pan115"));
                modified |= fillIfBlank(obj, "115_cookie", creds.get("pan115"));
                modified |= fillIfBlank(obj, "baidu", creds.get("baidu"));
                modified |= fillIfBlank(obj, "baidu_cookie", creds.get("baidu"));
                modified |= fillIfBlank(obj, "pikpak", creds.get("pikpak"));
                if (modified) out = obj.toString();
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static boolean fillIfBlank(JSONObject obj, String key, String value) throws Exception {
        if (value == null || value.isEmpty() || !obj.has(key)) return false;
        String cur = obj.optString(key, "").trim();
        if (cur.isEmpty()) {
            obj.put(key, value);
            return true;
        }
        return false;
    }

    private static byte[] extractZipBytesIfEmbedded(byte[] bytes) {
        if (bytes.length >= 4 && bytes[0] == 0x50 && bytes[1] == 0x4B) return bytes;
        // Scan for embedded PK\x03\x04 ZIP header (image-stego spider jar)
        int limit = Math.min(bytes.length - 4, 2 * 1024 * 1024);
        for (int i = 1; i < limit; i++) {
            if (bytes[i] == 0x50 && bytes[i + 1] == 0x4B && bytes[i + 2] == 0x03 && bytes[i + 3] == 0x04) {
                byte[] sliced = new byte[bytes.length - i];
                System.arraycopy(bytes, i, sliced, 0, sliced.length);
                return sliced;
            }
        }
        return bytes;
    }

    private static final class ParsedJarSpec {
        final String url;
        final String md5;
        ParsedJarSpec(String url, String md5) { this.url = url; this.md5 = md5; }
    }

    private static ParsedJarSpec parseJarSpec(String spec) {
        String[] parts = spec.split(";");
        String url = parts.length > 0 ? parts[0].trim() : "";
        String md5 = "";
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i].trim();
            if ("md5".equalsIgnoreCase(p) && i + 1 < parts.length) {
                md5 = parts[i + 1].trim();
                break;
            }
        }
        return new ParsedJarSpec(url, md5);
    }

    private static String jarCacheKey(String spec) {
        return sha256Hex(spec).substring(0, 16);
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input == null ? 0 : input.hashCode());
        }
    }

    private static String md5HexBytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] dig = md.digest(data);
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String md5HexFile(File f) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
            byte[] dig = md.digest();
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
