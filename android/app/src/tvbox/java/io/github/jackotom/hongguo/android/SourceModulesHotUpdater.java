package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Verified remote hot-updater for the 25 built-in external source modules.
 *
 * Security & Reliability Guarantees:
 * 1. Allowlist only: only IDs in SourceModuleRuntime.IDS (excluding built-in "hongguo") are accepted.
 * 2. Strict upgrade only: a remote module is applied only when its semantic version is strictly
 *    greater than the APK's bundled manifest.json version. When the user upgrades the APK later,
 *    any hot module with version <= bundled version is automatically pruned in favor of the APK.
 * 3. Pin & sandbox verification: both manifest.json and runtime.js must match 64-hex SHA-256 digests,
 *    pass SourceModuleRuntime.validateManifest (preserving adult/ordinary boundary and host syntax),
 *    and pass a zero-network Rhino sandbox dry-run checking module.exports before atomic commit.
 * 4. Automatic fallback: any corrupted file or hash mismatch on disk immediately falls back to the
 *    APK's bundled assets/source-modules/ without breaking SourceService startup.
 */
final class SourceModulesHotUpdater {
    static final String REPOSITORY = "skydeadpeng/hongguo-android-cast";
    static final String HOT_MANIFEST_PATH = "android/source-modules-hot.json";
    static final String HOT_FILES_PREFIX = "android/source-modules-hot/";
    static final String CANONICAL_RAW_BASE = "https://raw.githubusercontent.com/" + REPOSITORY + "/main/";
    static final String[] PROXY_HOSTS = {"gh-proxy.com", "v4.gh-proxy.org", "gh-proxy.org", "ghfast.top"};
    static final String[] JSDELIVR_HOSTS = {"cdn.jsdelivr.net", "fastly.jsdelivr.net", "gcore.jsdelivr.net"};

    static final int MAX_MANIFEST_BYTES = 4 * 1024 * 1024;
    static final int MAX_MODULE_FILE_BYTES = 1024 * 1024;
    static final long AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L;

    private static final String DIR_NAME = "source-modules-hot";
    private static final String INDEX_FILE = "hot-index.json";
    private static final Pattern VERSION_PATTERN = Pattern.compile("^([0-9]{1,4})\\.([0-9]{1,4})\\.([0-9]{1,4})(?:-([0-9]{1,4}))?$");
    private static final Pattern SHA256_HEX = Pattern.compile("^[a-f0-9]{64}$");

    private static volatile OkHttpClient httpClient;

    interface Transport {
        byte[] fetch(String url, int maxBytes) throws IOException;
    }

    static final class CandidateRoute {
        final String key;
        final String baseUrl;
        final boolean cacheBustQuery;

        CandidateRoute(String key, String baseUrl, boolean cacheBustQuery) {
            this.key = key;
            this.baseUrl = baseUrl;
            this.cacheBustQuery = cacheBustQuery;
        }

        String buildUrl(String repoRelativePath, long nonce) {
            String url = baseUrl + repoRelativePath;
            return cacheBustQuery && nonce > 0L ? (url + "?t=" + nonce) : url;
        }
    }

    private SourceModulesHotUpdater() {}

    static File hotRoot(Context context) {
        return new File(context.getFilesDir(), DIR_NAME);
    }

    static List<CandidateRoute> buildRoutes(String preferredKey) {
        List<CandidateRoute> all = new ArrayList<>();
        for (String proxy : PROXY_HOSTS) {
            all.add(new CandidateRoute(proxy, "https://" + proxy + "/" + CANONICAL_RAW_BASE, true));
        }
        for (String cdn : JSDELIVR_HOSTS) {
            all.add(new CandidateRoute(cdn, "https://" + cdn + "/gh/" + REPOSITORY + "@main/", false));
        }
        all.add(new CandidateRoute("direct", CANONICAL_RAW_BASE, true));
        if (preferredKey == null || preferredKey.isEmpty()) return Collections.unmodifiableList(all);
        int idx = -1;
        for (int i = 0; i < all.size(); i++) {
            if (preferredKey.equals(all.get(i).key)) { idx = i; break; }
        }
        if (idx <= 0) return Collections.unmodifiableList(all);
        List<CandidateRoute> ordered = new ArrayList<>(all.size());
        ordered.add(all.get(idx));
        for (int i = 0; i < all.size(); i++) {
            if (i != idx) ordered.add(all.get(i));
        }
        return Collections.unmodifiableList(ordered);
    }

    static int compareVersions(String left, String right) {
        int[] a = parseVersionParts(left);
        int[] b = parseVersionParts(right);
        if (a == null || b == null) return 0;
        for (int i = 0; i < 4; i++) {
            if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
        }
        return 0;
    }

    static boolean isValidVersion(String version) {
        return parseVersionParts(version) != null;
    }

    private static int[] parseVersionParts(String raw) {
        if (raw == null) return null;
        java.util.regex.Matcher m = VERSION_PATTERN.matcher(raw.trim());
        if (!m.matches()) return null;
        try {
            int major = Integer.parseInt(m.group(1));
            int minor = Integer.parseInt(m.group(2));
            int patch = Integer.parseInt(m.group(3));
            int hot = m.group(4) == null ? 0 : Integer.parseInt(m.group(4));
            return new int[]{major, minor, patch, hot};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String sha256Hex(byte[] data) throws Exception {
        return SourceRuntimeSupport.hex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    /**
     * Reads a verified hot-updated module bundle {manifestJson, runtimeJs} if one exists and is
     * strictly newer than bundledVersion. Returns null when no hot override exists or when any
     * integrity check fails (cleaning up stale/corrupted files automatically).
     */
    static synchronized String[] readVerifiedHotBundle(Context context, String sourceId, String bundledVersion) {
        if (context == null) return null;
        return readVerifiedHotBundle(hotRoot(context), sourceId, bundledVersion);
    }

    static synchronized String[] readVerifiedHotBundle(File root, String sourceId, String bundledVersion) {
        if (root == null || sourceId == null || "hongguo".equals(sourceId) || !SourceModuleRuntime.IDS.contains(sourceId)) {
            return null;
        }
        File indexFile = new File(root, INDEX_FILE);
        if (!indexFile.isFile()) return null;
        try {
            JSONObject index = readJsonFile(indexFile, 256 * 1024);
            JSONObject modules = index.optJSONObject("modules");
            if (modules == null) return null;
            JSONObject entry = modules.optJSONObject(sourceId);
            if (entry == null) return null;

            String hotVersion = entry.optString("version", "");
            if (!isValidVersion(hotVersion) || (isValidVersion(bundledVersion) && compareVersions(hotVersion, bundledVersion) <= 0)) {
                pruneModuleLocked(root, index, indexFile, sourceId);
                return null;
            }
            String expectedManifestSha = entry.optString("manifestSha256", "").toLowerCase(Locale.ROOT);
            String expectedRuntimeSha = entry.optString("runtimeSha256", "").toLowerCase(Locale.ROOT);
            if (!SHA256_HEX.matcher(expectedManifestSha).matches() || !SHA256_HEX.matcher(expectedRuntimeSha).matches()) {
                pruneModuleLocked(root, index, indexFile, sourceId);
                return null;
            }
            File modDir = new File(root, sourceId);
            File manifestFile = new File(modDir, "manifest.json");
            File runtimeFile = new File(modDir, "runtime.js");
            if (!manifestFile.isFile() || !runtimeFile.isFile()) {
                pruneModuleLocked(root, index, indexFile, sourceId);
                return null;
            }
            byte[] manifestBytes = readFileBytes(manifestFile, MAX_MODULE_FILE_BYTES);
            byte[] runtimeBytes = readFileBytes(runtimeFile, MAX_MODULE_FILE_BYTES);
            if (!expectedManifestSha.equals(sha256Hex(manifestBytes)) || !expectedRuntimeSha.equals(sha256Hex(runtimeBytes))) {
                pruneModuleLocked(root, index, indexFile, sourceId);
                return null;
            }
            String manifestJson = new String(manifestBytes, StandardCharsets.UTF_8);
            String runtimeJs = new String(runtimeBytes, StandardCharsets.UTF_8);
            JSONObject parsedManifest = new JSONObject(manifestJson);
            if (!hotVersion.equals(parsedManifest.optString("version", ""))) {
                pruneModuleLocked(root, index, indexFile, sourceId);
                return null;
            }
            SourceModuleRuntime.validateManifestForHotUpdate(sourceId, parsedManifest);
            return new String[]{manifestJson, runtimeJs};
        } catch (Exception corrupted) {
            deleteRecursively(new File(root, sourceId));
            return null;
        }
    }

    static synchronized JSONObject statusJson(Context context) {
        Map<String, String> bundled = Collections.emptyMap();
        try { bundled = SourceModuleRuntime.readBundledVersions(context); } catch (Exception ignored) {}
        return statusJson(hotRoot(context), bundled);
    }

    static synchronized JSONObject statusJson(File root, Map<String, String> bundledVersions) {
        JSONObject out = new JSONObject();
        try {
            JSONObject index = readIndexOrEmpty(root);
            JSONObject modules = index.optJSONObject("modules");
            JSONArray activeIds = new JSONArray();
            JSONObject activeVersions = new JSONObject();
            if (modules != null) {
                for (String id : SourceModuleRuntime.IDS) {
                    if ("hongguo".equals(id) || !modules.has(id)) continue;
                    String bundledVer = bundledVersions == null ? "" : bundledVersions.getOrDefault(id, "");
                    if (readVerifiedHotBundle(root, id, bundledVer) != null) {
                        JSONObject item = modules.optJSONObject(id);
                        String ver = item == null ? "" : item.optString("version", "");
                        activeIds.put(id);
                        activeVersions.put(id, ver);
                    }
                }
            }
            long checkedAt = index.optLong("checkedAt", 0L);
            out.put("ok", true);
            out.put("checkedAt", checkedAt);
            out.put("route", index.optString("route", ""));
            out.put("remoteUpdatedAt", index.optString("remoteUpdatedAt", ""));
            out.put("activeCount", activeIds.length());
            out.put("activeIds", activeIds);
            out.put("activeVersions", activeVersions);
        } catch (Exception e) {
            try {
                out.put("ok", false).put("activeCount", 0).put("activeIds", new JSONArray());
            } catch (Exception ignored) {}
        }
        return out;
    }

    static JSONObject checkAndApply(Context context) throws Exception {
        Map<String, String> bundledVersions = SourceModuleRuntime.readBundledVersions(context);
        return checkAndApply(hotRoot(context), bundledVersions, SourceModulesHotUpdater::fetchNetworkBytes);
    }

    static JSONObject checkAndApply(File root, Map<String, String> bundledVersions, Transport transport) throws Exception {
        if (root == null) throw new IOException("热更新目录不可用");
        if (transport == null) throw new IOException("热更新传输层不可用");
        String preferredRoute = "";
        synchronized (SourceModulesHotUpdater.class) {
            preferredRoute = readIndexOrEmpty(root).optString("route", "");
        }
        long nonce = Math.max(1L, System.currentTimeMillis() / 15_000L);
        List<CandidateRoute> routes = buildRoutes(preferredRoute);
        JSONObject remoteManifest = null;
        CandidateRoute winningRoute = null;
        IOException lastError = null;

        for (CandidateRoute route : routes) {
            try {
                byte[] raw = transport.fetch(route.buildUrl(HOT_MANIFEST_PATH, nonce), MAX_MANIFEST_BYTES);
                JSONObject candidate = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                if (candidate.optInt("schema", 0) != 1 || !(candidate.opt("modules") instanceof JSONArray)) {
                    throw new IOException("远端热更新清单格式无效");
                }
                remoteManifest = candidate;
                winningRoute = route;
                break;
            } catch (Exception e) {
                lastError = e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e);
            }
        }
        if (remoteManifest == null || winningRoute == null) {
            throw lastError != null ? lastError : new IOException("无法连接热更新镜像源，请检查网络后重试");
        }

        JSONArray remoteModules = remoteManifest.getJSONArray("modules");
        if (remoteModules.length() > SourceModuleRuntime.IDS.size()) {
            throw new IOException("远端模块条目数超出上限");
        }

        Set<String> seenIds = new HashSet<>();
        Map<String, StagedModule> staged = new LinkedHashMap<>();
        int skippedUpToDate = 0;
        int rejectedCount = 0;

        for (int i = 0; i < remoteModules.length(); i++) {
            JSONObject item = remoteModules.optJSONObject(i);
            if (item == null) { rejectedCount++; continue; }
            String id = item.optString("id", "").trim();
            if ("hongguo".equals(id) || !SourceModuleRuntime.IDS.contains(id) || !seenIds.add(id)) {
                rejectedCount++;
                continue;
            }
            String remoteVer = item.optString("version", "").trim();
            if (!isValidVersion(remoteVer)) {
                rejectedCount++;
                continue;
            }
            String bundledVer = bundledVersions == null ? "" : bundledVersions.getOrDefault(id, "");
            if (isValidVersion(bundledVer) && compareVersions(remoteVer, bundledVer) <= 0) {
                skippedUpToDate++;
                continue;
            }
            JSONObject shaObj = item.optJSONObject("sha256");
            if (shaObj == null) { rejectedCount++; continue; }
            String expManifestSha = shaObj.optString("manifest.json", "").trim().toLowerCase(Locale.ROOT);
            String expRuntimeSha = shaObj.optString("runtime.js", "").trim().toLowerCase(Locale.ROOT);
            if (!SHA256_HEX.matcher(expManifestSha).matches() || !SHA256_HEX.matcher(expRuntimeSha).matches()) {
                rejectedCount++;
                continue;
            }

            try {
                byte[] manifestBytes = resolveModuleBytes(item, "manifestJson", id + "/manifest.json", winningRoute, nonce, transport);
                byte[] runtimeBytes = resolveModuleBytes(item, "runtimeJs", id + "/runtime.js", winningRoute, nonce, transport);
                if (!expManifestSha.equals(sha256Hex(manifestBytes)) || !expRuntimeSha.equals(sha256Hex(runtimeBytes))) {
                    rejectedCount++;
                    continue;
                }
                String manifestJson = new String(manifestBytes, StandardCharsets.UTF_8);
                String runtimeJs = new String(runtimeBytes, StandardCharsets.UTF_8);
                JSONObject parsedManifest = new JSONObject(manifestJson);
                if (!remoteVer.equals(parsedManifest.optString("version", "").trim())) {
                    rejectedCount++;
                    continue;
                }
                SourceModuleRuntime.verifyHotBundle(id, parsedManifest, runtimeJs);
                staged.put(id, new StagedModule(id, remoteVer, expManifestSha, expRuntimeSha, manifestBytes, runtimeBytes));
            } catch (Exception badModule) {
                rejectedCount++;
            }
        }

        int updatedCount = 0;
        synchronized (SourceModulesHotUpdater.class) {
            if (!root.exists() && !root.mkdirs()) {
                throw new IOException("无法创建热更新缓存目录");
            }
            JSONObject index = readIndexOrEmpty(root);
            JSONObject modulesMap = index.optJSONObject("modules");
            if (modulesMap == null) modulesMap = new JSONObject();

            // Prune any existing local hot overrides that are now <= APK bundled version
            for (String id : SourceModuleRuntime.IDS) {
                if ("hongguo".equals(id) || !modulesMap.has(id)) continue;
                String bVer = bundledVersions == null ? "" : bundledVersions.getOrDefault(id, "");
                JSONObject oldEntry = modulesMap.optJSONObject(id);
                String oldVer = oldEntry == null ? "" : oldEntry.optString("version", "");
                if (!isValidVersion(oldVer) || (isValidVersion(bVer) && compareVersions(oldVer, bVer) <= 0)) {
                    modulesMap.remove(id);
                    deleteRecursively(new File(root, id));
                }
            }

            long now = System.currentTimeMillis();
            for (StagedModule m : staged.values()) {
                JSONObject existing = modulesMap.optJSONObject(m.id);
                boolean alreadySame = existing != null
                    && m.version.equals(existing.optString("version", ""))
                    && m.manifestSha256.equals(existing.optString("manifestSha256", ""))
                    && m.runtimeSha256.equals(existing.optString("runtimeSha256", ""))
                    && new File(new File(root, m.id), "manifest.json").isFile()
                    && new File(new File(root, m.id), "runtime.js").isFile();
                if (!alreadySame) {
                    File modDir = new File(root, m.id);
                    if (!modDir.exists() && !modDir.mkdirs()) throw new IOException("无法写入模块热更新目录");
                    writeAtomic(new File(modDir, "manifest.json"), m.manifestBytes);
                    writeAtomic(new File(modDir, "runtime.js"), m.runtimeBytes);
                    updatedCount++;
                }
                modulesMap.put(m.id, new JSONObject()
                    .put("version", m.version)
                    .put("manifestSha256", m.manifestSha256)
                    .put("runtimeSha256", m.runtimeSha256)
                    .put("updatedAt", now));
            }

            index.put("schema", 1);
            index.put("checkedAt", now);
            index.put("route", winningRoute.key);
            index.put("remoteUpdatedAt", remoteManifest.optString("updatedAt", ""));
            index.put("modules", modulesMap);
            writeAtomic(new File(root, INDEX_FILE), index.toString(2).getBytes(StandardCharsets.UTF_8));

            JSONObject status = statusJson(root, bundledVersions);
            status.put("updatedCount", updatedCount);
            status.put("skippedUpToDate", skippedUpToDate);
            status.put("rejectedCount", rejectedCount);
            status.put("changed", updatedCount > 0);
            int activeCount = status.optInt("activeCount", 0);
            String msg;
            if (updatedCount > 0) {
                msg = "已热更新 " + updatedCount + " 个来源模块（当前生效 " + activeCount + " 个热补丁）";
            } else if (activeCount > 0) {
                msg = "已是最新（当前生效 " + activeCount + " 个来源热补丁）";
            } else {
                msg = "全部 25 个影视来源模块均已是最新版本";
            }
            status.put("message", msg);
            return status;
        }
    }

    static synchronized JSONObject resetAll(Context context) {
        Map<String, String> bundled = Collections.emptyMap();
        try { bundled = SourceModuleRuntime.readBundledVersions(context); } catch (Exception ignored) {}
        return resetAll(hotRoot(context), bundled);
    }

    static synchronized JSONObject resetAll(File root, Map<String, String> bundledVersions) {
        deleteRecursively(root);
        JSONObject status = statusJson(root, bundledVersions);
        try {
            status.put("changed", true);
            status.put("message", "已恢复全部 25 个内置默认来源模块");
        } catch (Exception ignored) {}
        return status;
    }

    static boolean isAutomaticCheckDue(Context context) {
        if (context == null) return false;
        synchronized (SourceModulesHotUpdater.class) {
            long checkedAt = readIndexOrEmpty(hotRoot(context)).optLong("checkedAt", 0L);
            long now = System.currentTimeMillis();
            return checkedAt <= 0L || checkedAt > now || (now - checkedAt) >= AUTO_CHECK_INTERVAL_MS;
        }
    }

    private static byte[] resolveModuleBytes(JSONObject item, String inlineKey, String relativeFile,
                                             CandidateRoute route, long nonce, Transport transport) throws IOException {
        if (item.opt(inlineKey) instanceof String) {
            String inline = item.optString(inlineKey, "");
            byte[] bytes = inline.getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length > MAX_MODULE_FILE_BYTES) {
                throw new IOException("内联模块体积超出限制");
            }
            return bytes;
        }
        return transport.fetch(route.buildUrl(HOT_FILES_PREFIX + relativeFile, nonce), MAX_MODULE_FILE_BYTES);
    }

    private static byte[] fetchNetworkBytes(String url, int maxBytes) throws IOException {
        OkHttpClient client = sharedHttpClient();
        Request req = new Request.Builder()
            .url(url)
            .header("User-Agent", "HongguoAndroid/" + REPOSITORY)
            .header("Accept", "application/json, text/javascript, */*")
            .get()
            .build();
        try (Response resp = client.newCall(req).execute()) {
            if (!resp.isSuccessful()) {
                throw new IOException("HTTP " + resp.code());
            }
            ResponseBody body = resp.body();
            if (body == null) throw new IOException("空响应");
            long len = body.contentLength();
            if (len > maxBytes) throw new IOException("远端文件超出大小上限");
            try (InputStream in = body.byteStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > maxBytes) throw new IOException("远端文件超出大小上限");
                    out.write(buf, 0, n);
                }
                if (total == 0) throw new IOException("远端文件为空");
                return out.toByteArray();
            }
        }
    }

    private static OkHttpClient sharedHttpClient() {
        if (httpClient != null) return httpClient;
        synchronized (SourceModulesHotUpdater.class) {
            if (httpClient != null) return httpClient;
            OkHttpClient.Builder b = new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS);
            LegacyTlsCompat.configure(b);
            httpClient = b.build();
            return httpClient;
        }
    }

    private static JSONObject readIndexOrEmpty(File root) {
        if (root == null) return new JSONObject();
        File f = new File(root, INDEX_FILE);
        if (!f.isFile()) return new JSONObject();
        try { return readJsonFile(f, 256 * 1024); } catch (Exception ignored) { return new JSONObject(); }
    }

    private static void pruneModuleLocked(File root, JSONObject index, File indexFile, String sourceId) {
        deleteRecursively(new File(root, sourceId));
        JSONObject modules = index.optJSONObject("modules");
        if (modules != null && modules.has(sourceId)) {
            modules.remove(sourceId);
            try { writeAtomic(indexFile, index.toString(2).getBytes(StandardCharsets.UTF_8)); } catch (Exception ignored) {}
        }
    }

    private static JSONObject readJsonFile(File file, int maxBytes) throws Exception {
        return new JSONObject(new String(readFileBytes(file, maxBytes), StandardCharsets.UTF_8));
    }

    private static byte[] readFileBytes(File file, int maxBytes) throws IOException {
        long len = file.length();
        if (len <= 0L || len > maxBytes) throw new IOException("文件大小无效");
        try (InputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream((int) len)) {
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("文件大小超限");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void writeAtomic(File target, byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("创建父目录失败");
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(bytes);
            fos.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            if (target.exists() && !target.delete()) {
                tmp.delete();
                throw new IOException("覆盖旧热更新文件失败");
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
                throw new IOException("原子提交热更新文件失败");
            }
        }
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        f.delete();
    }

    private static final class StagedModule {
        final String id;
        final String version;
        final String manifestSha256;
        final String runtimeSha256;
        final byte[] manifestBytes;
        final byte[] runtimeBytes;

        StagedModule(String id, String version, String manifestSha256, String runtimeSha256,
                     byte[] manifestBytes, byte[] runtimeBytes) {
            this.id = id;
            this.version = version;
            this.manifestSha256 = manifestSha256;
            this.runtimeSha256 = runtimeSha256;
            this.manifestBytes = manifestBytes;
            this.runtimeBytes = runtimeBytes;
        }
    }
}
