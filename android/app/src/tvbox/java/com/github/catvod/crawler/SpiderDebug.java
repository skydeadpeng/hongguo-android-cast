package com.github.catvod.crawler;

import android.util.Log;

/** Standard CatVod debug logger used by community spider JARs. */
public class SpiderDebug {
    private static final String TAG = "TvBoxSpider";

    public static void log(Throwable th) {
        if (th != null) Log.d(TAG, th.getMessage() == null ? th.getClass().getSimpleName() : th.getMessage());
    }

    public static void log(String msg) {
        if (msg != null) Log.d(TAG, msg.length() > 300 ? msg.substring(0, 300) : msg);
    }
}
