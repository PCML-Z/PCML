package com.pmcl.core.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PastebinClientTest {

    @Test
    void mcloUrlAcceptsOnlyItsOwnHttpsLink() {
        assertEquals("https://mclo.gs/abc",
                PastebinClient.mcloUrl("{\"success\":true,\"url\":\"https://mclo.gs/abc\"}"));
        assertNull(PastebinClient.mcloUrl("{\"success\":true,\"url\":\"http://mclo.gs/abc\"}"));
        assertNull(PastebinClient.mcloUrl("{\"success\":true,\"url\":\"https://evil.example/x\"}"));
        assertNull(PastebinClient.mcloUrl("{\"success\":false,\"url\":\"https://mclo.gs/abc\"}"));
    }
}
