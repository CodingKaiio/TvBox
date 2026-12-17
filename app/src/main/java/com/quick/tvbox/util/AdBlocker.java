package com.quick.tvbox.util;

import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Locale;

public class AdBlocker {
    // 切订阅时一次发布完整快照，不打断后台已有的下载或嗅探遍历。
    private static volatile String[] hosts = new String[0];

    public static void replaceHosts(List<String> rules) {
        String[] next = new String[rules.size()];
        for (int i = 0; i < next.length; i++) next[i] = rules.get(i).toLowerCase(Locale.ROOT);
        hosts = next;
    }

    public static boolean isAd(String url) {
        url = url.toLowerCase(Locale.ROOT);
        for (String adHost : hosts) {
            if (url.contains(adHost)) {
                return true;
            }
        }
        return false;
    }

    public static WebResourceResponse createEmptyResource() {
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("".getBytes()));
    }

}
