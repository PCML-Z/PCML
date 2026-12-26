package com.pmcl.music.lyrics;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LyricsProviderTest {

    @Test
    void prefersSyncedLRCLibLyrics() {
        var root = JsonParser.parseString("""
                {
                  "syncedLyrics": "[00:12.34]First line\\n[00:15.00]Second line",
                  "plainLyrics": "First line\\nSecond line"
                }
                """).getAsJsonObject();

        List<LyricsLine> lines = LyricsProvider.parseLRCLib(root);

        assertEquals(2, lines.size());
        assertEquals(12340L, lines.get(0).timeMs);
        assertEquals("First line", lines.get(0).text);
    }

    @Test
    void fallsBackToPlainLRCLibLyrics() {
        var root = JsonParser.parseString("""
                {"syncedLyrics":"","plainLyrics":"Plain first\\nPlain second"}
                """).getAsJsonObject();

        List<LyricsLine> lines = LyricsProvider.parseLRCLib(root);

        assertEquals(2, lines.size());
        assertTrue(lines.stream().allMatch(line -> line.timeMs == -1L));
    }

    @Test
    void rejectsEmptyLRCLibPayload() {
        var root = JsonParser.parseString("""
                {"syncedLyrics":"","plainLyrics":null}
                """).getAsJsonObject();

        assertTrue(LyricsProvider.parseLRCLib(root).isEmpty());
    }
}
