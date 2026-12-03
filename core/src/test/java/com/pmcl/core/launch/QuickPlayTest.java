package com.pmcl.core.launch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuickPlayTest {

    @Test
    void supportsModernReleasesSnapshotsAndYearVersions() {
        assertTrue(QuickPlay.supports("1.20.1"));
        assertTrue(QuickPlay.supports("1.20.1-fabric"));
        assertTrue(QuickPlay.supports("fabric-loader-0.15.7-1.20.1"));
        assertTrue(QuickPlay.supports("26.2"));
        assertTrue(QuickPlay.supports("23w14a"));
        assertFalse(QuickPlay.supports("1.19.4"));
        assertFalse(QuickPlay.supports("1.12.2"));
        assertFalse(QuickPlay.supports("23w13a"));
        assertFalse(QuickPlay.supports("0.15.7"));
    }

    @Test
    void worldNameRejectsALineBreak() {
        assertThrows(IllegalArgumentException.class, () -> QuickPlay.world("bad\nname"));
        assertEquals("New World", QuickPlay.world("New World").singleplayer);
    }
}
