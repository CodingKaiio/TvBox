package com.quick.tvbox.util;

public class PlayerHelper {

    public static String getPlayerName(int playType) {
        if (playType == 10) {
            return "MX";
        } else if (playType == 11) {
            return "Reex";
        } else if (playType == 12) {
            return "Kodi";
        } else {
            return "Exo";
        }
    }

    public static String getRenderName(int renderType) {
        if (renderType == 1) {
            return "SurfaceView";
        } else {
            return "TextureView";
        }
    }

    public static String getScaleName(int screenScaleType) {
        switch (screenScaleType) {
            case 1:
                return "16:9";
            case 2:
                return "4:3";
            case 3:
                return "填充";
            case 4:
                return "原始";
            case 5:
                return "裁剪";
            case 0:
            default:
                return "默认";
        }
    }

    public static String getRootCauseMessage(Throwable th) {
        if (th == null) return "未知错误";
        Throwable cur = th;
        for (int i = 0; i < 10; i++) {
            if (cur.getCause() == null) break;
            cur = cur.getCause();
        }
        String msg = cur.getLocalizedMessage();
        if (msg == null || msg.isEmpty()) {
            return cur.getClass().getSimpleName();
        }
        if (msg.contains("#EXTM3U")) {
            return "视频源拒绝访问（若手机开启了海外 VPN/代理请关闭后重试，或切换其他线路）";
        }
        if (msg.contains("Response code: 403") || msg.contains("Response code: 404")) {
            return "视频源不可用 (" + msg + "，请尝试关闭代理或切换其他线路)";
        }
        return msg;
    }
}
