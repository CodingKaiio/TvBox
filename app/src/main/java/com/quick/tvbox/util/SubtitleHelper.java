package com.quick.tvbox.util;

import android.app.Activity;
import android.content.Context;

import com.orhanobut.hawk.Hawk;
import com.quick.tvbox.R;

public class SubtitleHelper {
    private static int[][] subtitleTextColor = null;

    public static void initSubtitleColor(Context context) {
        int[] subtitleColor = context.getApplicationContext().getResources().getIntArray(R.array.subtitle_text_color);
        int[] shadowColor = context.getApplicationContext().getResources().getIntArray(R.array.subtitle_text_shadow_color);
        SubtitleHelper.subtitleTextColor = new int[][]{subtitleColor, shadowColor};
    }

    public static int[][] getSubtitleTextColor() {
        return subtitleTextColor;
    }

    public static int getSubtitleTextAutoSize(Activity activity) {
        double screenSqrt = ScreenUtils.getSqrt(activity);
        int subtitleTextSize = 20;
        if (screenSqrt > 7.0 && screenSqrt <= 13.0) {
            subtitleTextSize = 24;
        } else if (screenSqrt > 13.0 && screenSqrt <= 50.0) {
            subtitleTextSize = 36;
        } else if (screenSqrt > 50.0) {
            subtitleTextSize = 46;
        }
        return subtitleTextSize;
    }

    public static int getTextSize(Activity activity) {
        int autoSize = getSubtitleTextAutoSize(activity);
        return Hawk.get(HawkConfig.SUBTITLE_TEXT_SIZE, autoSize);
    }

    public static void setTextSize(int size) {
        Hawk.put(HawkConfig.SUBTITLE_TEXT_SIZE, size);
    }

    public static int getTimeDelay() {
        return Hawk.get(HawkConfig.SUBTITLE_TIME_DELAY, 0);
    }

    public static void setTimeDelay(int delay) {
        Hawk.put(HawkConfig.SUBTITLE_TIME_DELAY, delay);
    }

    public static int getTextStyle() {
        return Hawk.get(HawkConfig.SUBTITLE_TEXT_STYLE, 0);
    }

    public static int getTextStyleSize() {
        if (subtitleTextColor == null) return 1;
        return Math.min(subtitleTextColor[0].length, subtitleTextColor[1].length);
    }
}
