package com.quick.tvbox.util.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** TXT / IPTV M3U / 分组 JSON 频道表。HLS 媒体或多码率索引不是频道表。 */
public final class TxtSubscribe {
    private static final String WEB_PREFIX = "web+https://";

    /** 仅显式标记的 HTTPS 频道页才加载网页；不猜测无扩展名的普通直链。 */
    public static String livePage(String url) {
        if (url == null || !url.startsWith(WEB_PREFIX)) return null;
        try {
            URI page = URI.create(url.substring(4));
            return page.getHost() != null && page.getRawUserInfo() == null ? page.toString() : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static final Pattern GROUP = Pattern.compile("\\bgroup-title\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern HLS = Pattern.compile(
            "(?im)^\\s*#EXT-X-(?:TARGETDURATION|STREAM-INF|MEDIA-SEQUENCE|I-FRAME-STREAM-INF|ENDLIST|PART-INF)\\b");

    private TxtSubscribe() {}

    public static boolean isMediaPlaylist(String text) {
        return HLS.matcher(text).find();
    }

    public static void parse(LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> groups,
                             String text, String baseUrl) throws IOException {
        int start = 0;
        while (start < text.length() && (text.charAt(start) == '\uFEFF' || Character.isWhitespace(text.charAt(start)))) start++;
        if (text.startsWith("{", start)) {
            // 只取内联频道数据，不激活点播配置或加载其中的脚本、JAR。
            for (JsonElement group : array(JsonParser.parseString(text.substring(start)), "lives")) {
                String label = string(group, "group");
                for (JsonElement channel : array(group, "channels")) {
                    String name = string(channel, "name");
                    for (JsonElement url : array(channel, "urls")) {
                        if (url.isJsonPrimitive() && url.getAsJsonPrimitive().isString()) {
                            add(groups, label, name, resolve(url.getAsString().trim(), baseUrl));
                        }
                    }
                }
            }
            return;
        }
        if (isMediaPlaylist(text)) return;
        try (BufferedReader reader = new BufferedReader(new StringReader(text))) {
            String group = "未分组";
            String channel = null;
            boolean m3u = false;
            String raw;
            while ((raw = reader.readLine()) != null) {
                String line = raw.trim();
                if (line.startsWith("\uFEFF")) line = line.substring(1).trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("#EXTM3U")) {
                    m3u = true;
                } else if (line.startsWith("#EXTINF:")) {
                    m3u = true;
                    Matcher matcher = GROUP.matcher(line);
                    group = matcher.find() ? matcher.group(1).trim() : "未分组";
                    channel = channelName(line);
                } else if (line.startsWith("#EXTGRP:") && channel != null) {
                    group = line.substring(8).trim();
                } else if (line.startsWith("#")) {
                    // #EXTVLCOPT、#KODIPROP、注释等不应占用下一条频道地址。
                    continue;
                } else if (m3u) {
                    if (channel == null) continue;
                    add(groups, group, channel, resolve(line, baseUrl));
                    channel = null;
                } else {
                    int comma = line.indexOf(',');
                    if (comma <= 0) continue;
                    String name = line.substring(0, comma).trim();
                    String value = line.substring(comma + 1).trim();
                    if (value.startsWith("#genre#")) group = name;
                    else for (String url : value.split("#")) add(groups, group, name, url.trim());
                }
            }
        }
    }

    private static JsonArray array(JsonElement obj, String key) {
        JsonElement value = obj.isJsonObject() ? obj.getAsJsonObject().get(key) : null;
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : new JsonArray();
    }

    private static String string(JsonElement obj, String key) {
        JsonElement value = obj.isJsonObject() ? obj.getAsJsonObject().get(key) : null;
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString().trim() : "";
    }

    private static String resolve(String line, String baseUrl) {
        if (baseUrl != null && (line.startsWith("/") || line.startsWith("./") || line.startsWith("../"))) {
            try {
                return URI.create(baseUrl).resolve(line).toString();
            } catch (IllegalArgumentException ignored) {
                // 相对路径无效时由 add 过滤，不丢弃其他频道。
            }
        }
        return line;
    }

    private static String channelName(String info) {
        boolean quoted = false;
        for (int i = 0; i < info.length(); i++) {
            char c = info.charAt(i);
            if (c == '"') quoted = !quoted;
            if (c == ',' && !quoted) return info.substring(i + 1).trim();
        }
        return "";
    }

    private static void add(LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> groups,
                            String group, String name, String address) {
        if (name.isEmpty() || address.isEmpty()) return;
        // 保留 TVBox 的 $线路名 后缀，仅检查实际播放地址。
        int suffix = address.indexOf('$');
        String url = suffix < 0 ? address : address.substring(0, suffix);
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme();
            if (uri.getRawAuthority() == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                    || "rtsp".equalsIgnoreCase(scheme) || "rtmp".equalsIgnoreCase(scheme) || "proxy".equals(scheme)
                    || livePage(url) != null)) return;
        } catch (IllegalArgumentException e) {
            return;
        }
        if (group.isEmpty()) group = "未分组";
        LinkedHashMap<String, ArrayList<String>> channels = groups.get(group);
        if (channels == null) {
            channels = new LinkedHashMap<>();
            groups.put(group, channels);
        }
        ArrayList<String> urls = channels.get(name);
        if (urls == null) {
            urls = new ArrayList<>();
            channels.put(name, urls);
        }
        if (!urls.contains(address)) urls.add(address);
    }

    public static JsonArray live2JsonArray(LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> groups) {
        JsonArray result = new JsonArray();
        for (Map.Entry<String, LinkedHashMap<String, ArrayList<String>>> group : groups.entrySet()) {
            JsonArray channels = new JsonArray();
            for (Map.Entry<String, ArrayList<String>> channel : group.getValue().entrySet()) {
                JsonArray urls = new JsonArray();
                for (String url : channel.getValue()) urls.add(url);
                JsonObject item = new JsonObject();
                item.addProperty("name", channel.getKey());
                item.add("urls", urls);
                channels.add(item);
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("group", group.getKey());
            entry.add("channels", channels);
            result.add(entry);
        }
        return result;
    }
}
