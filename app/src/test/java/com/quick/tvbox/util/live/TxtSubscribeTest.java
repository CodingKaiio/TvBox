package com.quick.tvbox.util.live;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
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
}
