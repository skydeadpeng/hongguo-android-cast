package com.github.catvod;

import io.github.jackotom.hongguo.android.TvBoxHostApi;

/** Host-side Proxy port/URL accessor for CatVod / FongMi spiders. */
public class Proxy {
    private static int overridePort = -1;

    public static int getPort() {
        return overridePort > 0 ? overridePort : TvBoxHostApi.getProxyPort();
    }

    public static void set(int port) {
        if (port > 0) overridePort = port;
    }

    public static String getUrl() {
        return "http://127.0.0.1:" + getPort() + "/proxy";
    }

    public static String getUrl(boolean local) {
        return getUrl();
    }

    public static String getUrl(String siteKey, String param) {
        String base = getUrl() + "?do=py&siteKey=" + siteKey;
        return (param == null || param.isEmpty()) ? base : (base + "&" + param);
    }
}
