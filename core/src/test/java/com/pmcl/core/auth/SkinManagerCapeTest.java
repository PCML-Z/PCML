package com.pmcl.core.auth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkinManagerCapeTest {

    @Test
    void parseCapesKeepsActiveAndInactive() {
        var capes = SkinManager.parseCapes("""
                {"capes":[
                  {"id":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","alias":"Minecon","state":"ACTIVE","url":"https://textures.minecraft.net/a"},
                  {"id":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","alias":"Pan","state":"INACTIVE"}
                ]}
                """);
        assertEquals(2, capes.size());
        assertTrue(capes.get(0).active);
        assertEquals("Minecon", capes.get(0).alias);
        assertFalse(capes.get(1).active);
    }
}
