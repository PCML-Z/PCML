package com.pmcl.core.projection;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectionMarketTest {

    @Test
    void mcsListKeepsTitleVersionAndDownload() {
        String json = """
                {"items":[{"id":"abc","slug":"farm","title":"刷铁机","description":"第一行\\n第二行",
                "author":{"displayName":"火弦月"},
                "previewUrl":"/api/v1/blueprints/abc/versions/1/preview",
                "sourceGameVersion":{"release":"1.21"},
                "currentVersion":{"number":2,"sourceFormat":"litematica"},
                "engagement":{"downloadCount":18}}],"totalCount":3}
                """;
        ProjectionSearchPage page = McsBlueprintClient.parseList(json);
        assertEquals(3, page.getTotal());
        ProjectionListing item = page.getItems().get(0);
        assertEquals("mcs", item.getSource());
        assertEquals("刷铁机", item.getTitle());
        assertEquals("第一行", item.getSummary());
        assertEquals("火弦月", item.getAuthor());
        assertEquals("1.21", item.getGameVersion());
        assertEquals("litematica", item.getFormat());
        assertEquals(18, item.getDownloads());
        assertTrue(item.getCoverUrl().startsWith("https://www.mcschematic.top/"));
        assertEquals("https://www.mcschematic.top/api/v1/blueprints/abc/versions/2/download",
                item.getFiles().get(0).getUrl());
        assertTrue(item.getFiles().get(0).getName().endsWith(".litematic"));
    }

    @Test
    void gameFamilyDropsThePatch() {
        assertEquals("java-1.20", McsBlueprintClient.gameFamily("1.20.1"));
        assertEquals("java-1.21", McsBlueprintClient.gameFamily("java-1.21"));
        assertEquals("", McsBlueprintClient.gameFamily(""));
    }

    @Test
    void redenSearchReadsMachinesAndAttachments() {
        String json = """
                {"d":[{"type":"LitematicaShare","name":"世吞","key":"eater","summary":"无沟",
                "author":{"name":"火弦月"},"thumbnailUrl":"/img/eater.png","downloads":12,
                "versions":["1.21"],"link":"/zh_cn/litematica/eater",
                "attachments":[{"name":"eater.litematic","url":"https://redenmc.com/files/eater.litematic","size":40}]}],
                "estimatedTotalHits":9}
                """;
        ProjectionSearchPage page = RedenLitematicaClient.parseSearch(json);
        assertEquals(9, page.getTotal());
        ProjectionListing item = page.getItems().get(0);
        assertEquals("reden", item.getSource());
        assertEquals("世吞", item.getTitle());
        assertEquals("火弦月", item.getAuthor());
        assertEquals("1.21", item.getGameVersion());
        assertEquals("https://redenmc.com/files/eater.litematic", item.getFiles().get(0).getUrl());
        assertEquals("https://redenmc.com/img/eater.png", item.getCoverUrl());
    }
}
