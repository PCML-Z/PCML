package com.pmcl.core.friend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrackShareTest {

    @Test
    void keepsAKnownHttpsPageAndDropsLocalFiles() {
        FriendProtocol.TrackShare raw = new FriendProtocol.TrackShare();
        raw.playlist = "夜晚\n";
        raw.omitted = 1;
        raw.tracks.add(track("本机", "local", "/tmp/a.mp3", ""));
        raw.tracks.add(track("夜曲", "bilibili", "https://www.bilibili.com/video/BV1xx411c7mD",
                "https://i0.hdslb.com/cover.jpg"));
        raw.tracks.add(track("坏的", "bilibili", "https://www.youtube.com/watch?v=abcdefghijk", ""));
        raw.tracks.add(track("直链", "direct", "https://user:pass@cdn.example.com/a.mp3", ""));
        raw.tracks.add(track("油管", "youtube", "https://youtu.be/abcdefghijk", ""));

        FriendProtocol.TrackShare clean = FriendProtocol.TrackShare.sanitize(raw);
        assertEquals("夜晚", clean.playlist);
        assertEquals(2, clean.omitted);
        assertEquals(2, clean.tracks.size());
        assertEquals("bilibili", clean.tracks.get(0).sourceType);
        assertEquals("https://i0.hdslb.com/cover.jpg", clean.tracks.get(0).coverUrl);
        assertEquals("youtube", clean.tracks.get(1).sourceType);
        assertFalse(clean.toJson().contains("audioUrl"));
        assertFalse(clean.toJson().contains("/tmp/a.mp3"));
        assertFalse(clean.toJson().contains("user:pass"));
    }

    @Test
    void rejectsHttpPrivateHostsAndACardWithNothingLeft() {
        FriendProtocol.TrackShare http = new FriendProtocol.TrackShare();
        http.tracks.add(track("a", "direct", "http://cdn.example.com/a.mp3", ""));
        assertNull(FriendProtocol.TrackShare.sanitize(http));

        FriendProtocol.TrackShare local = new FriendProtocol.TrackShare();
        local.tracks.add(track("内网", "direct", "https://127.0.0.1/a.mp3", ""));
        local.tracks.add(track("本机名", "direct", "https://localhost/a.mp3", ""));
        assertNull(FriendProtocol.TrackShare.sanitize(local));
    }

    @Test
    void capsTheCardAtOneHundredTracks() {
        FriendProtocol.TrackShare raw = new FriendProtocol.TrackShare();
        for (int i = 0; i < 101; i++) {
            raw.tracks.add(track("曲" + i, "acfun", "https://www.acfun.cn/v/ac" + (10000000 + i), ""));
        }
        FriendProtocol.TrackShare clean = FriendProtocol.TrackShare.sanitize(raw);
        assertEquals(100, clean.tracks.size());
        assertEquals(1, clean.omitted);
        assertTrue(clean.toJson().length() <= FriendProtocol.TrackShare.MAX_JSON_CHARS);
    }

    private static FriendProtocol.TrackShare.Track track(String title, String type, String url, String cover) {
        FriendProtocol.TrackShare.Track track = new FriendProtocol.TrackShare.Track();
        track.title = title;
        track.sourceType = type;
        track.sourceUrl = url;
        track.coverUrl = cover;
        track.uploader = "up";
        track.originalId = "BV1xx411c7mD";
        return track;
    }
}
