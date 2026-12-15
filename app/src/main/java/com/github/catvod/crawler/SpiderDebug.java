package com.github.catvod.crawler;

import android.util.Log;

/**
 * 外部第三方爬虫 JAR (csp.jar) 强绑定的日志契约类。
 */
public class SpiderDebug {
    public static void log(Throwable th) {
        try {
            Log.d("SpiderLog", th != null ? th.getMessage() : "null", th);
        } catch (Throwable ignored) {
        }
    }

    public static void log(String msg) {
        try {
            Log.d("SpiderLog", msg != null ? msg : "");
        } catch (Throwable ignored) {
        }
    }

    public static String ec(int i) {
        return "";
    }
}
