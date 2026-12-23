package com.quick.tvbox.util.live;

import org.junit.Test;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;

import static org.junit.Assert.*;

public class TxtSubscribeTest {
    private static final String HEADER = "\uFEFF#EXTM3U\r\n";
    private static final String NEWS = "#EXTINF:-1 group-title=\"新闻,高清\",频道,一\n";

    private LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> parse(String data) throws IOException {
        LinkedHashMap<String, LinkedHashMap<String, ArrayList<String>>> groups = new LinkedHashMap<>();
        TxtSubscribe.parse(groups, data, "https://test.invalid/iptv/index.m3u");
        return groups;
    }

    @Test public void ignoresBlankLinesCommentsAndOptionsAndKeepsCommas() throws IOException {
        var channels = parse(HEADER + NEWS + "\n#EXTVLCOPT:http-user-agent=Demo\n  # comment\nhttps://test.invalid/1.m3u8\n");
        assertEquals(Arrays.asList("https://test.invalid/1.m3u8"), channels.get("新闻,高清").get("频道,一"));
    }

    @Test public void mediaSegmentsAndVariantPlaylistsAreNotChannels() throws IOException {
        assertTrue(parse(HEADER + "#EXT-X-TARGETDURATION:5\n#EXTINF:5,part\nhttps://test.invalid/1.ts\n").isEmpty());
        assertTrue(TxtSubscribe.isMediaPlaylist(HEADER + "#EXT-X-STREAM-INF:BANDWIDTH=1400000\n1.m3u8"));
    }

    @Test public void missingOrInvalidUrlDoesNotHideLaterChannels() throws IOException {
        var channels = parse(HEADER + "#EXTINF:-1,缺地址\n" + NEWS + "./1.m3u8\n#EXTINF:-1,无效\nhttp://\n#EXTINF:-1,残缺");
        assertEquals(1, channels.size());
        assertEquals(Arrays.asList("https://test.invalid/iptv/1.m3u8"), channels.get("新闻,高清").get("频道,一"));
    }

    @Test public void txtMergesLinesAndDeduplicatesVariantsInOrder() throws IOException {
        var channels = parse("分组,#genre#\n测试,http://host/a$主线#rtsp://host/b\n测试,rtsp://host/b#invalid\n");
        assertEquals(Arrays.asList("http://host/a$主线", "rtsp://host/b"), channels.get("分组").get("测试"));
        assertEquals(1, TxtSubscribe.live2JsonArray(channels).size());
    }

    @Test public void doesNotImportCommentsOrUnsupportedUrls() throws IOException {
        assertTrue(parse(HEADER + NEWS + "\n#EXTVLCOPT:foo\n").isEmpty());
        assertTrue(parse("测试,httpsnotanaddress\n测试,http:///\n测试,file:///a.ts").isEmpty());
    }

    @Test public void liveJsonPreservesGroupedChannelsAndSourceLabels() throws IOException {
        var groups = parse("{\"lives\":[{\"group\":\" 影视 \",\"channels\":["
                + "{\"name\":\"电影\",\"urls\":[\"./hd.m3u8$高清\",\"rtsp://host/film\"]},"
                + "{\"name\":\"电影\",\"urls\":[\"rtsp://host/film\"]}]}]}");
        assertEquals(Arrays.asList("https://test.invalid/iptv/hd.m3u8$高清", "rtsp://host/film"), groups.get("影视").get("电影"));
        assertEquals(groups, parse("\uFEFF \n{\"lives\":" + TxtSubscribe.live2JsonArray(groups) + "}"));
    }

    @Test public void liveJsonSkipsNonChannelsAndDoesNotTreatWebsitesAsLists() throws IOException {
        assertTrue(parse("{\"sites\":[],\"spider\":\"https://test.invalid/a.jar\",\"lives\":[{\"url\":\"https://test.invalid/a.m3u\"}]}").isEmpty());
        var groups = parse("{\"lives\":[null,{}, {\"channels\":[null, {\"name\":{},\"urls\":[\"https://test.invalid/x\"]},"
                + "{\"name\":\"测试\",\"urls\":[null,12,{},\"file:///bad\",\"intent://bad\",\"https://test.invalid/live.m3u8\"]}]}]}");
        assertEquals(1, groups.get("未分组").size());
        assertEquals(Arrays.asList("https://test.invalid/live.m3u8"), groups.get("未分组").get("测试"));
    }

    @Test public void onlyMarkedHttpsPagesUsePageResolution() throws IOException {
        assertNull(TxtSubscribe.livePage(null));
        assertEquals("https://test.invalid/live/#/tv2", TxtSubscribe.livePage("web+https://test.invalid/live/#/tv2"));
        assertNull(TxtSubscribe.livePage("https://test.invalid/live"));
        assertNull(TxtSubscribe.livePage("web+https://user:pass@test.invalid/live"));
        assertNull(TxtSubscribe.livePage("web+https:///missing"));
        assertTrue(parse("测试,web+file:///private\n测试,web+http://example.org").isEmpty());
        assertEquals(Arrays.asList("web+https://test.invalid/live/#/tv2"),
                parse(HEADER + NEWS + "web+https://test.invalid/live/#/tv2").get("新闻,高清").get("频道,一"));
    }

    @Test public void bundledLiveConfigContainsOnlyDistinctChannelPages() throws IOException {
        var json = Files.readString(Path.of("src/main/assets/live.json"));
        var groups = parse(json);
        assertEquals(com.google.gson.JsonParser.parseString(json).getAsJsonObject().get("lives"),
                TxtSubscribe.live2JsonArray(groups));
        assertEquals(1, groups.size());
        var names = new ArrayList<>(groups.values().iterator().next().keySet());
        assertTrue(names.size() >= 38);
        for (int number = 1; number <= 17; number++) assertTrue(names.get(number - 1).startsWith("CCTV-" + number + " "));
        assertEquals("CCTV-5+ 体育赛事", names.get(17));
        assertTrue(names.contains("CCTV+ 新闻现场 1"));
        assertTrue(names.contains("江苏卫视"));
        var seen = new HashSet<String>();
        for (var group : groups.values()) for (var sources : group.values()) {
            assertEquals(1, sources.size());
            var page = TxtSubscribe.livePage(sources.get(0));
            assertNotNull(page);
            assertFalse(page.contains(".m3u8"));
            assertTrue(seen.add(page));
        }
    }
}
