package com.quick.tvbox.util;

import android.util.Log;

import com.quick.tvbox.event.AppEventBus;

/**
 * @author pj567
 * @date :2020/12/18
 * @description:
 */
public class LOG {
    private static String TAG = "TVBox";

    public static void e(Throwable t) {
        Log.e(TAG, t.getMessage(), t);
        AppEventBus.postLog(String.format("【E/%s】=>>>", TAG) + Log.getStackTraceString(t));
    }

    public static void e(String tag, Throwable t) {
        Log.e(tag, t.getMessage(), t);
        AppEventBus.postLog(String.format("【E/%s】=>>>", tag) + Log.getStackTraceString(t));
    }

    public static void e(String msg) {
        Log.e(TAG, "" + msg);
        AppEventBus.postLog(String.format("【E/%s】=>>>", TAG) + msg);
    }

    public static void e(String tag, String msg) {
        Log.e(tag, msg);
        AppEventBus.postLog(String.format("【E/%s】=>>>", tag) + msg);
    }

    public static void i(String msg) {
        Log.i(TAG, msg);
        AppEventBus.postLog(String.format("【I/%s】=>>>", TAG) + msg);
    }

    public static void i(String tag, String msg) {
        Log.i(tag, msg);
        AppEventBus.postLog(String.format("【I/%s】=>>>", tag) + msg);
    }
}