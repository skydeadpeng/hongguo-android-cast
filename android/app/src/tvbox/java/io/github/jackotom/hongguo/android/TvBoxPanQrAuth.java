package io.github.jackotom.hongguo.android;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.json.JSONObject;

/** Native official HTTPS QR-code authentication engine for TVBox cloud drives
 *  (Quark, UC, Aliyun Drive, 115, Baidu Pan).
 *  Works on both single-phone (save QR to gallery + open official App) and TV/two-device
 *  scanning without browser CAPTCHA or WebView localStorage/cookie limitations.
 *  Never logs credentials, cookies, tickets, or tokens. */
final class TvBoxPanQrAuth {
    static final String PC_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    enum PollState { WAITING, SCANNED, CONFIRMED, EXPIRED }

    static final class Session {
        final String provider;
        final String qrContent;
        final byte[] qrImageBytes; // used by Baidu which returns an official QR PNG directly
        final String token;
        final String requestId;
        final String ck;
        final String t;
        final String sign;
        final long createdAtMs;

        Session(String provider, String qrContent, byte[] qrImageBytes,
                String token, String requestId, String ck, String t, String sign) {
            this.provider = provider;
            this.qrContent = qrContent == null ? "" : qrContent;
            this.qrImageBytes = qrImageBytes;
            this.token = token == null ? "" : token;
            this.requestId = requestId == null ? "" : requestId;
            this.ck = ck == null ? "" : ck;
            this.t = t == null ? "" : t;
            this.sign = sign == null ? "" : sign;
            this.createdAtMs = System.currentTimeMillis();
        }
    }

    static final class PollResult {
        final PollState state;
        final String credential;
        final String message;

        PollResult(PollState state, String credential, String message) {
            this.state = state;
            this.credential = credential == null ? "" : credential;
            this.message = message == null ? "" : message;
        }
    }

    private TvBoxPanQrAuth() {}

    static boolean supportsQr(String provider) {
        if (provider == null) return false;
        switch (provider.trim().toLowerCase(Locale.ROOT)) {
            case "quark":
            case "uc":
            case "ali":
            case "pan115":
            case "baidu":
                return true;
            default:
                return false;
        }
    }

    static Session startSession(String provider) throws Exception {
        if (provider == null) throw new IOException("不支持的网盘类型");
        switch (provider.trim().toLowerCase(Locale.ROOT)) {
            case "quark": return startQuark();
            case "uc": return startUc();
            case "ali": return startAli();
            case "pan115": return start115();
            case "baidu": return startBaidu();
            default: throw new IOException("暂不支持该网盘的官方扫码认证");
        }
    }

    static PollResult poll(Session session) throws Exception {
        if (session == null) return new PollResult(PollState.EXPIRED, "", "二维码会话无效");
        switch (session.provider) {
            case "quark": return pollQuark(session);
            case "uc": return pollUc(session);
            case "ali": return pollAli(session);
            case "pan115": return poll115(session);
            case "baidu": return pollBaidu(session);
            default: return new PollResult(PollState.EXPIRED, "", "不支持的网盘类型");
        }
    }

    // ---- 1. Quark ----

    private static Session startQuark() throws Exception {
        String reqId = UUID.randomUUID().toString();
        String url = "https://uop.quark.cn/cas/ajax/getTokenForQrcodeLogin?client_id=532&v=1.2&request_id=" + enc(reqId);
        JSONObject json = new JSONObject(httpGetText(url, "https://pan.quark.cn/"));
        return parseQuarkSession(json, reqId);
    }

    static Session parseQuarkSession(JSONObject json, String reqId) throws IOException {
        if (json == null || json.optInt("status", -1) != 2000000) {
            throw new IOException("夸克二维码获取失败，请重试");
        }
        JSONObject data = json.optJSONObject("data");
        JSONObject members = data == null ? null : data.optJSONObject("members");
        String token = members == null ? "" : members.optString("token", "").trim();
        if (token.isEmpty()) throw new IOException("夸克未返回二维码令牌");
        String qr = "https://su.quark.cn/4_eMHBJ?token=" + enc(token)
            + "&client_id=532&ssb=weblogin&uc_param_str=&uc_biz_str="
            + "S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400";
        return new Session("quark", qr, null, token, reqId, "", "", "");
    }

    private static PollResult pollQuark(Session s) throws Exception {
        String url = "https://uop.quark.cn/cas/ajax/getServiceTicketByQrcodeToken?client_id=532&v=1.2&token="
            + enc(s.token) + "&request_id=" + enc(s.requestId);
        JSONObject json = new JSONObject(httpGetText(url, "https://pan.quark.cn/"));
        int stCode = json.optInt("status", -1);
        if (stCode == 50004001) return new PollResult(PollState.WAITING, "", "等待夸克 App 扫码确认…");
        if (stCode == 50004002) return new PollResult(PollState.EXPIRED, "", "二维码已过期，请点刷新");
        if (stCode != 2000000) return new PollResult(PollState.WAITING, "", "等待夸克 App 确认…");
        JSONObject data = json.optJSONObject("data");
        JSONObject members = data == null ? null : data.optJSONObject("members");
        String ticket = members == null ? "" : members.optString("service_ticket", "").trim();
        if (ticket.isEmpty()) return new PollResult(PollState.WAITING, "", "正在等待夸克凭证…");

        Map<String, String> cookies = new LinkedHashMap<>();
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("Referer", "https://pan.quark.cn/");
        fetchCollectingCookies("https://pan.quark.cn/account/info?st=" + enc(ticket) + "&lw=scan", cookies, hdrs, 4);
        String merged = enrichQuarkCookie(formatCookies(cookies));
        if (merged.isEmpty()) throw new IOException("夸克登录成功但未换取到有效 Cookie，请重试");
        return new PollResult(PollState.CONFIRMED, merged, "夸克网盘凭证已获取");
    }

    /** Ensure a Quark cookie contains __puus by calling drive-pc.quark.cn when missing. */
    static String enrichQuarkCookie(String rawCookie) {
        Map<String, String> cookies = parseCookieString(rawCookie);
        if (cookies.isEmpty()) return "";
        if (!hasNonEmpty(cookies, "__puus")) {
            Map<String, String> hdrs = new LinkedHashMap<>();
            hdrs.put("Referer", "https://pan.quark.cn/");
            hdrs.put("Origin", "https://pan.quark.cn");
            try {
                fetchCollectingCookies("https://drive-pc.quark.cn/1/clouddrive/config?pr=ucpro&fr=pc", cookies, hdrs, 2);
            } catch (Exception ignored) {}
            if (!hasNonEmpty(cookies, "__puus")) {
                try {
                    fetchCollectingCookies("https://drive-pc.quark.cn/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid=0&_page=1&_size=1&_fetch_total=0&_fetch_sub_dirs=0", cookies, hdrs, 2);
                } catch (Exception ignored) {}
            }
        }
        String merged = formatCookies(cookies);
        return (hasNonEmpty(cookies, "__pus") || hasNonEmpty(cookies, "__puus")) ? merged : "";
    }

    // ---- 2. UC Drive ----

    private static Session startUc() throws Exception {
        String reqId = UUID.randomUUID().toString();
        String url = "https://api.open.uc.cn/cas/ajax/getTokenForQrcodeLogin?client_id=381&v=1.2&request_id=" + enc(reqId);
        JSONObject json = new JSONObject(httpGetText(url, "https://drive.uc.cn/"));
        return parseUcSession(json, reqId);
    }

    static Session parseUcSession(JSONObject json, String reqId) throws IOException {
        if (json == null || json.optInt("status", -1) != 2000000) {
            throw new IOException("UC 网盘二维码获取失败，请重试");
        }
        JSONObject data = json.optJSONObject("data");
        JSONObject members = data == null ? null : data.optJSONObject("members");
        String token = members == null ? "" : members.optString("token", "").trim();
        if (token.isEmpty()) throw new IOException("UC 网盘未返回二维码令牌");
        String qr = "https://su.uc.cn/1_n0ZCv?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token="
            + enc(token) + "&client_id=381&uc_biz_str=S%3Acustom%7CC%3Atitlebar_fix";
        return new Session("uc", qr, null, token, reqId, "", "", "");
    }

    private static PollResult pollUc(Session s) throws Exception {
        String url = "https://api.open.uc.cn/cas/ajax/getServiceTicketByQrcodeToken?client_id=381&v=1.2&token="
            + enc(s.token) + "&request_id=" + enc(s.requestId);
        JSONObject json = new JSONObject(httpGetText(url, "https://drive.uc.cn/"));
        int stCode = json.optInt("status", -1);
        if (stCode == 50004001) return new PollResult(PollState.WAITING, "", "等待 UC 浏览器扫码确认…");
        if (stCode == 50004002) return new PollResult(PollState.EXPIRED, "", "二维码已过期，请点刷新");
        if (stCode != 2000000) return new PollResult(PollState.WAITING, "", "等待 UC 确认…");
        JSONObject data = json.optJSONObject("data");
        JSONObject members = data == null ? null : data.optJSONObject("members");
        String ticket = members == null ? "" : members.optString("service_ticket", "").trim();
        if (ticket.isEmpty()) return new PollResult(PollState.WAITING, "", "正在等待 UC 凭证…");

        Map<String, String> cookies = new LinkedHashMap<>();
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("Referer", "https://drive.uc.cn/");
        fetchCollectingCookies("https://drive.uc.cn/account/info?st=" + enc(ticket) + "&fr=pc&platform=pc", cookies, hdrs, 4);
        String merged = enrichUcCookie(formatCookies(cookies));
        if (merged.isEmpty()) throw new IOException("UC 登录成功但未换取到有效 Cookie，请重试");
        return new PollResult(PollState.CONFIRMED, merged, "UC 网盘凭证已获取");
    }

    static String enrichUcCookie(String rawCookie) {
        Map<String, String> cookies = parseCookieString(rawCookie);
        if (cookies.isEmpty()) return "";
        if (!hasNonEmpty(cookies, "__puus")) {
            Map<String, String> hdrs = new LinkedHashMap<>();
            hdrs.put("Referer", "https://drive.uc.cn/");
            hdrs.put("Origin", "https://drive.uc.cn");
            try {
                fetchCollectingCookies("https://pc-api.uc.cn/1/clouddrive/config?pr=UCBrowser&fr=pc", cookies, hdrs, 2);
            } catch (Exception ignored) {}
            if (!hasNonEmpty(cookies, "__puus")) {
                try {
                    fetchCollectingCookies("https://pc-api.uc.cn/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid=0&_page=1&_size=1&_fetch_total=0&_fetch_sub_dirs=0", cookies, hdrs, 2);
                } catch (Exception ignored) {}
            }
        }
        String merged = formatCookies(cookies);
        return (hasNonEmpty(cookies, "__pus") || hasNonEmpty(cookies, "__puus")) ? merged : "";
    }

    // ---- 3. Aliyun Drive (Alipan) ----

    private static Session startAli() throws Exception {
        String url = "https://passport.aliyundrive.com/newlogin/qrcode/generate.do"
            + "?appName=aliyun_drive&fromSite=52&appEntrance=web&isMobile=false&lang=zh_CN&returnUrl=&bizParams=&_bx-v=2.2.3";
        JSONObject json = new JSONObject(httpGetText(url, "https://www.alipan.com/"));
        return parseAliSession(json);
    }

    static Session parseAliSession(JSONObject json) throws IOException {
        JSONObject content = json == null ? null : json.optJSONObject("content");
        JSONObject data = content == null ? null : content.optJSONObject("data");
        if (data == null || !content.optBoolean("success", false)) {
            throw new IOException("阿里云盘二维码获取失败，请重试");
        }
        String qr = data.optString("codeContent", "").trim();
        String ck = data.optString("ck", "").trim();
        String t = String.valueOf(data.optLong("t", 0L));
        if (qr.isEmpty() || ck.isEmpty() || "0".equals(t)) {
            throw new IOException("阿里云盘返回二维码参数不完整");
        }
        return new Session("ali", qr, null, "", "", ck, t, "");
    }

    private static PollResult pollAli(Session s) throws Exception {
        String url = "https://passport.aliyundrive.com/newlogin/qrcode/query.do?appName=aliyun_drive&fromSite=52&_bx-v=2.2.3";
        String body = "t=" + enc(s.t) + "&ck=" + enc(s.ck)
            + "&appName=aliyun_drive&appEntrance=web&isMobile=false&lang=zh_CN&returnUrl=&fromSite=52&bizParams=&navlanguage=zh-CN&navPlatform=MacIntel";
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.method = "POST";
        opt.contentType = "application/x-www-form-urlencoded; charset=UTF-8";
        opt.body = body.getBytes(StandardCharsets.UTF_8);
        opt.headers.put("User-Agent", PC_UA);
        opt.headers.put("Referer", "https://passport.aliyundrive.com/");
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = 12_000;
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(url, opt, () -> true);
        return parseAliPollResponse(new JSONObject(reply.text()));
    }

    static PollResult parseAliPollResponse(JSONObject json) throws IOException {
        JSONObject content = json == null ? null : json.optJSONObject("content");
        JSONObject data = content == null ? null : content.optJSONObject("data");
        if (data == null) return new PollResult(PollState.WAITING, "", "等待阿里云盘扫码…");
        String status = data.optString("qrCodeStatus", "").trim().toUpperCase(Locale.ROOT);
        if ("NEW".equals(status)) return new PollResult(PollState.WAITING, "", "等待阿里云盘 App 扫码确认…");
        if ("SCANED".equals(status) || "SCANNED".equals(status)) {
            return new PollResult(PollState.SCANNED, "", "已扫码，请在阿里云盘 App 点「确认登录」");
        }
        if ("EXPIRED".equals(status) || "CANCELED".equals(status)) {
            return new PollResult(PollState.EXPIRED, "", "二维码已过期或取消，请点刷新");
        }
        if ("CONFIRMED".equals(status)) {
            String bizExt = data.optString("bizExt", "").trim();
            String token = extractAliRefreshTokenFromBizExt(bizExt);
            if (token.isEmpty()) throw new IOException("阿里云盘已确认登录，但未解析到 Refresh Token");
            return new PollResult(PollState.CONFIRMED, token, "阿里云盘 Refresh Token 已获取");
        }
        return new PollResult(PollState.WAITING, "", "等待阿里云盘确认…");
    }

    static String extractAliRefreshTokenFromBizExt(String bizExtBase64) {
        if (bizExtBase64 == null || bizExtBase64.trim().isEmpty()) return "";
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(bizExtBase64.trim());
        } catch (IllegalArgumentException e) {
            return "";
        }
        Charset[] charsets = new Charset[]{StandardCharsets.UTF_8, safeCharset("GBK")};
        for (Charset cs : charsets) {
            if (cs == null) continue;
            try {
                String text = new String(decoded, cs);
                JSONObject obj = new JSONObject(text);
                JSONObject pds = obj.optJSONObject("pds_login_result");
                if (pds != null) {
                    String rt = pds.optString("refreshToken", "").trim();
                    if (rt.length() >= 16) return rt;
                }
                String rtDirect = obj.optString("refreshToken", obj.optString("refresh_token", "")).trim();
                if (rtDirect.length() >= 16) return rtDirect;
            } catch (Exception ignored) {}
        }
        return "";
    }

    // ---- 4. 115 Pan ----

    private static Session start115() throws Exception {
        String url = "https://qrcodeapi.115.com/api/1.0/web/1.0/token/";
        JSONObject json = new JSONObject(httpGetText(url, "https://115.com/"));
        return parse115Session(json);
    }

    static Session parse115Session(JSONObject json) throws IOException {
        JSONObject data = json == null ? null : json.optJSONObject("data");
        if (data == null || json.optInt("state", 0) != 1) {
            throw new IOException("115 网盘二维码获取失败，请重试");
        }
        String uid = data.optString("uid", "").trim();
        String time = String.valueOf(data.optLong("time", 0L));
        String sign = data.optString("sign", "").trim();
        String qr = data.optString("qrcode", "").trim();
        if (uid.isEmpty() || sign.isEmpty() || qr.isEmpty()) {
            throw new IOException("115 网盘返回二维码参数不完整");
        }
        return new Session("pan115", qr, null, uid, "", "", time, sign);
    }

    private static PollResult poll115(Session s) throws Exception {
        String url = "https://qrcodeapi.115.com/get/status/?uid=" + enc(s.token)
            + "&time=" + enc(s.t) + "&sign=" + enc(s.sign) + "&_=" + System.currentTimeMillis();
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.headers.put("User-Agent", PC_UA);
        opt.headers.put("Referer", "https://115.com/");
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = 28_000; // 115 status uses server-side long-polling
        String raw;
        try {
            raw = TvBoxHttp.fetchBytes(url, opt, () -> true).text();
        } catch (SocketTimeoutException timeout) {
            return new PollResult(PollState.WAITING, "", "等待 115 App 扫码确认…");
        }
        JSONObject json = new JSONObject(raw);
        if (json.optInt("state", 0) == 0) {
            return new PollResult(PollState.EXPIRED, "", "115 二维码已过期，请点刷新");
        }
        JSONObject data = json.optJSONObject("data");
        int status = data == null ? 0 : data.optInt("status", 0);
        if (status == 0) return new PollResult(PollState.WAITING, "", "等待 115 App 扫码确认…");
        if (status == 1) return new PollResult(PollState.SCANNED, "", "已扫码，请在 115 App 点「确认登录」");
        if (status < 0) return new PollResult(PollState.EXPIRED, "", "115 二维码已过期或取消，请点刷新");
        if (status == 2) {
            TvBoxHttp.Options loginOpt = new TvBoxHttp.Options();
            loginOpt.method = "POST";
            loginOpt.contentType = "application/x-www-form-urlencoded; charset=UTF-8";
            loginOpt.body = ("account=" + enc(s.token) + "&app=web").getBytes(StandardCharsets.UTF_8);
            loginOpt.headers.put("User-Agent", PC_UA);
            loginOpt.headers.put("Referer", "https://115.com/");
            TvBoxHttp.BytesReply loginReply = TvBoxHttp.fetchBytes("https://passportapi.115.com/app/1.0/web/1.0/login/qrcode/", loginOpt, () -> true);
            String cookie = parse115LoginCookie(new JSONObject(loginReply.text()), loginReply.headers);
            if (cookie.isEmpty()) throw new IOException("115 已确认登录但未返回完整 Cookie，请重试");
            return new PollResult(PollState.CONFIRMED, cookie, "115 网盘凭证已获取");
        }
        return new PollResult(PollState.WAITING, "", "等待 115 确认…");
    }

    static String parse115LoginCookie(JSONObject json, Map<String, List<String>> respHeaders) {
        Map<String, String> cookies = new LinkedHashMap<>();
        collectSetCookies(respHeaders, cookies);
        JSONObject data = json == null ? null : json.optJSONObject("data");
        JSONObject ckObj = data == null ? null : data.optJSONObject("cookie");
        if (ckObj != null) {
            Iterator<String> it = ckObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = ckObj.optString(k, "").trim();
                if (!k.isEmpty() && !v.isEmpty()) cookies.put(k, v);
            }
        }
        if (hasNonEmpty(cookies, "UID") && hasNonEmpty(cookies, "CID") && hasNonEmpty(cookies, "SEID")) {
            return formatCookies(cookies);
        }
        return "";
    }

    // ---- 5. Baidu Pan ----

    private static Session startBaidu() throws Exception {
        String url = "https://passport.baidu.com/v2/api/getqrcode?lp=pc&qrloginfrom=pc&apiver=v3&tt="
            + System.currentTimeMillis() + "&tpl=netdisk";
        JSONObject json = new JSONObject(httpGetText(url, "https://pan.baidu.com/"));
        if (json.optInt("errno", -1) != 0) throw new IOException("百度网盘二维码获取失败，请重试");
        String sign = json.optString("sign", "").trim();
        String imgUrl = json.optString("imgurl", "").trim();
        if (sign.isEmpty() || imgUrl.isEmpty()) throw new IOException("百度网盘返回二维码参数不完整");
        if (!imgUrl.startsWith("http://") && !imgUrl.startsWith("https://")) {
            imgUrl = "https://" + imgUrl;
        }
        TvBoxHttp.Options imgOpt = new TvBoxHttp.Options();
        imgOpt.headers.put("User-Agent", PC_UA);
        imgOpt.headers.put("Referer", "https://pan.baidu.com/");
        TvBoxHttp.BytesReply imgReply = TvBoxHttp.fetchBytes(imgUrl, imgOpt, () -> true);
        if (imgReply.code < 200 || imgReply.code >= 300 || imgReply.bytes.length < 64) {
            throw new IOException("百度网盘二维码图片下载失败");
        }
        return new Session("baidu", imgUrl, imgReply.bytes, "", "", "", "", sign);
    }

    private static PollResult pollBaidu(Session s) throws Exception {
        long now = System.currentTimeMillis();
        String url = "https://passport.baidu.com/channel/unicast?channel_id=" + enc(s.sign)
            + "&tpl=netdisk&apiver=v3&tt=" + now + "&_=" + now;
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.headers.put("User-Agent", PC_UA);
        opt.headers.put("Referer", "https://pan.baidu.com/");
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = 20_000;
        String raw;
        try {
            raw = TvBoxHttp.fetchBytes(url, opt, () -> true).text();
        } catch (SocketTimeoutException timeout) {
            return new PollResult(PollState.WAITING, "", "等待百度网盘 / 百度 App 扫码确认…");
        }
        PollResult parsed = parseBaiduUnicast(raw);
        if (parsed.state != PollState.CONFIRMED) return parsed;

        // Exchange temporary bdussd -> BDUSS + STOKEN via qrbdusslogin & pan.baidu.com
        Map<String, String> cookies = new LinkedHashMap<>();
        Map<String, String> hdrs = new LinkedHashMap<>();
        hdrs.put("Referer", "https://pan.baidu.com/");
        String exchangeUrl = "https://passport.baidu.com/v3/login/main/qrbdusslogin?v=" + System.currentTimeMillis()
            + "&bduss=" + enc(parsed.credential)
            + "&u=" + enc("https://pan.baidu.com/disk/main")
            + "&loginVersion=v4&qrcode=1&tpl=netdisk&apiver=v3";
        fetchCollectingCookies(exchangeUrl, cookies, hdrs, 6);
        String merged = enrichBaiduCookie(formatCookies(cookies));
        if (merged.isEmpty()) throw new IOException("百度已确认登录但未获取到 BDUSS，请重试或改用网页登录");
        return new PollResult(PollState.CONFIRMED, merged, "百度网盘凭证已获取");
    }

    static PollResult parseBaiduUnicast(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new PollResult(PollState.WAITING, "", "等待百度网盘扫码确认…");
        }
        String trimmed = raw.trim();
        int brace = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (brace < 0 || end <= brace) return new PollResult(PollState.WAITING, "", "等待百度网盘扫码确认…");
        try {
            JSONObject obj = new JSONObject(trimmed.substring(brace, end + 1));
            int errno = obj.optInt("errno", 1);
            if (errno == 1) return new PollResult(PollState.WAITING, "", "等待百度网盘扫码确认…");
            if (errno != 0) return new PollResult(PollState.EXPIRED, "", "百度二维码已过期，请点刷新");
            String cv = obj.optString("channel_v", "").trim();
            if (cv.isEmpty()) return new PollResult(PollState.WAITING, "", "等待百度网盘确认…");
            JSONObject vObj = new JSONObject(cv);
            int status = vObj.optInt("status", -1);
            if (status == 1) return new PollResult(PollState.SCANNED, "", "已扫码，请在百度网盘 / 百度 App 点「确认登录」");
            if (status == 2) return new PollResult(PollState.EXPIRED, "", "百度二维码已过期或取消，请点刷新");
            if (status == 0) {
                String bdussd = vObj.optString("v", "").trim();
                if (!bdussd.isEmpty()) return new PollResult(PollState.CONFIRMED, bdussd, "");
            }
        } catch (Exception ignored) {}
        return new PollResult(PollState.WAITING, "", "等待百度网盘确认…");
    }

    static String enrichBaiduCookie(String rawCookie) {
        Map<String, String> cookies = parseCookieString(rawCookie);
        if (!hasNonEmpty(cookies, "BDUSS")) return "";
        if (!hasNonEmpty(cookies, "STOKEN")) {
            Map<String, String> hdrs = new LinkedHashMap<>();
            hdrs.put("Referer", "https://pan.baidu.com/");
            try {
                fetchCollectingCookies("https://pan.baidu.com/api/loginStatus?clienttype=0&app_id=250528&web=1", cookies, hdrs, 3);
            } catch (Exception ignored) {}
            if (!hasNonEmpty(cookies, "STOKEN")) {
                try {
                    fetchCollectingCookies("https://pan.baidu.com/disk/main", cookies, hdrs, 4);
                } catch (Exception ignored) {}
            }
        }
        return formatCookies(cookies);
    }

    // ---- Shared HTTP & Cookie helpers ----

    private static String httpGetText(String url, String referer) throws IOException {
        TvBoxHttp.Options opt = new TvBoxHttp.Options();
        opt.headers.put("User-Agent", PC_UA);
        if (referer != null && !referer.isEmpty()) opt.headers.put("Referer", referer);
        opt.connectTimeoutMs = 10_000;
        opt.readTimeoutMs = 12_000;
        TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(url, opt, () -> true);
        if (reply.code < 200 || reply.code >= 300) {
            throw new IOException("网盘认证接口返回 HTTP " + reply.code);
        }
        return reply.text();
    }

    private static void fetchCollectingCookies(String startUrl, Map<String, String> cookies,
                                               Map<String, String> extraHeaders, int maxHops) throws IOException {
        String current = startUrl;
        for (int hop = 0; hop <= maxHops; hop++) {
            URI uri = TvBoxHttp.validateUri(current, false);
            if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())) break;
            TvBoxHttp.Options opt = new TvBoxHttp.Options();
            opt.followRedirects = false;
            opt.connectTimeoutMs = 10_000;
            opt.readTimeoutMs = 12_000;
            opt.headers.put("User-Agent", PC_UA);
            if (extraHeaders != null) opt.headers.putAll(extraHeaders);
            String ck = formatCookies(cookies);
            if (!ck.isEmpty()) opt.headers.put("Cookie", ck);
            TvBoxHttp.BytesReply reply = TvBoxHttp.fetchBytes(current, opt, () -> true);
            collectSetCookies(reply.headers, cookies);
            if (reply.code == 301 || reply.code == 302 || reply.code == 303 || reply.code == 307 || reply.code == 308) {
                String loc = reply.firstHeader("Location").trim();
                if (loc.isEmpty()) break;
                try {
                    URI next = uri.resolve(loc);
                    if (!"https".equalsIgnoreCase(next.getScheme())) break;
                    current = next.toString();
                    continue;
                } catch (Exception ignored) {
                    break;
                }
            }
            break;
        }
    }

    static void collectSetCookies(Map<String, List<String>> headers, Map<String, String> out) {
        if (headers == null || out == null) return;
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey()) || e.getValue() == null) continue;
            for (String sc : e.getValue()) {
                if (sc == null || sc.trim().isEmpty()) continue;
                int semi = sc.indexOf(';');
                String pair = semi > 0 ? sc.substring(0, semi) : sc;
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String k = pair.substring(0, eq).trim();
                String v = pair.substring(eq + 1).trim();
                if (k.isEmpty()) continue;
                if (v.isEmpty() || "deleted".equalsIgnoreCase(v) || sc.toLowerCase(Locale.ROOT).contains("max-age=0")) {
                    continue;
                }
                out.put(k, v);
            }
        }
    }

    static Map<String, String> parseCookieString(String raw) {
        Map<String, String> map = new LinkedHashMap<>();
        if (raw == null || raw.trim().isEmpty()) return map;
        for (String pair : raw.split(";")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq).trim();
            String v = pair.substring(eq + 1).trim();
            if (!k.isEmpty() && !v.isEmpty()) map.put(k, v);
        }
        return map;
    }

    static String formatCookies(Map<String, String> map) {
        if (map == null || map.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null || e.getValue().isEmpty()) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static boolean hasNonEmpty(Map<String, String> map, String key) {
        String v = map.get(key);
        return v != null && !v.isEmpty();
    }

    private static String enc(String s) {
        if (s == null) return "";
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static Charset safeCharset(String name) {
        try { return Charset.forName(name); } catch (Exception e) { return null; }
    }
}
