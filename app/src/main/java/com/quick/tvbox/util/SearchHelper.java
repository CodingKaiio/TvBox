package com.quick.tvbox.util;

import com.quick.tvbox.api.ApiConfig;
import com.quick.tvbox.bean.SourceBean;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

public class SearchHelper {

    public static HashMap<String, String> getSourcesForSearch() {
        return getSourcesForSearch(ApiConfig.get());
    }

    public static HashMap<String, String> getSourcesForSearch(ApiConfig config) {
        HashMap<String, String> saved = null;
        try {
            HashMap<String, HashMap<String, String>> selections = Hawk.get(HawkConfig.SOURCES_FOR_SEARCH, new HashMap<>());
            saved = selections.get(config.getLoadedApiUrl());
        } catch (Exception ignored) {
        }
        return resolveSelection(saved, config.getSourceBeanList());
    }

    // 从未设置才默认全选；已保存的空表就是显式「全不选」。
    static HashMap<String, String> resolveSelection(HashMap<String, String> saved, List<SourceBean> sites) {
        HashMap<String, String> checked = new HashMap<>();
        for (SourceBean site : sites) {
            if (site.isSearchable() && (saved == null || saved.containsKey(site.getKey()))) {
                checked.put(site.getKey(), "1");
            }
        }
        return checked;
    }

    public static void putCheckedSources(HashMap<String, String> checked) {
        putCheckedSources(ApiConfig.get(), checked);
    }

    public static void putCheckedSources(ApiConfig config, HashMap<String, String> checked) {
        String api = config.getLoadedApiUrl();
        if (api.isEmpty()) return;
        HashMap<String, HashMap<String, String>> selections = Hawk.get(HawkConfig.SOURCES_FOR_SEARCH, new HashMap<>());
        selections.put(api, checked);
        Hawk.put(HawkConfig.SOURCES_FOR_SEARCH, selections);
    }

    public static void putCheckedSource(String siteKey, boolean checked) {
        ApiConfig config = ApiConfig.get();
        HashMap<String, String> selected = getSourcesForSearch(config);
        if (checked) selected.put(siteKey, "1");
        else selected.remove(siteKey);
        putCheckedSources(config, selected);
    }

    public static List<String> splitWords(String text) {
        List<String> result = new ArrayList<>();
        result.add(text);
        String[] parts = text.split("\\W+");
        if (parts.length > 1) {
            result.addAll(Arrays.asList(parts));
        }
        return result;
    }
}
