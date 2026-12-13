package com.pmcl.core.update;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateVersionsTest {

    @Test
    void letterSuffixIsNewerThanBareNumeric() {
        assertTrue(UpdateVersions.isNewer("1.3.0c", "1.3.0"));
        assertFalse(UpdateVersions.isNewer("1.3.0", "1.3.0c"));
    }

    @Test
    void equalVersionsAreNotNewer() {
        assertFalse(UpdateVersions.isNewer("1.3.0", "1.3.0"));
        assertFalse(UpdateVersions.isNewer("1.3.0c", "1.3.0c"));
    }

    @Test
    void higherPatchBeatsLetterSuffix() {
        assertTrue(UpdateVersions.isNewer("1.3.1", "1.3.0c"));
        assertFalse(UpdateVersions.isNewer("1.3.0c", "1.3.1"));
    }

    @Test
    void twoPartLetterReleaseIsNewerThanThePreviousBuild() {
        assertTrue(UpdateVersions.isNewer("2.2a", "2.1.11b"));
        assertFalse(UpdateVersions.isNewer("2.1.11b", "2.2a"));
    }

    @Test
    void letterSuffixesCompareLexicographically() {
        assertTrue(UpdateVersions.isNewer("1.3.0c", "1.3.0a"));
        assertFalse(UpdateVersions.isNewer("1.3.0a", "1.3.0c"));
    }

    @Test
    void nullsAreNotNewer() {
        assertFalse(UpdateVersions.isNewer(null, "1.0.0"));
        assertFalse(UpdateVersions.isNewer("1.0.0", null));
    }

    @Test
    void olderReleaseIsNotAnUpdate() {
        assertFalse(UpdateVersions.isNewer("2.10.4", "2.11.0"));
        assertFalse(UpdateVersions.isNewer("2.11.0", "2.11.0"));
        assertTrue(UpdateVersions.isNewer("2.11.1", "2.11.0"));
    }

    @Test
    void plusTitleDoesNotChangeTheNumericVersion() {
        String named = "3.0+Proxima Centauri: Praevisio Probationis(EB-1213:AC1216)";
        assertTrue(UpdateVersions.isNewer(named, "2.15.55"));
        assertTrue(UpdateVersions.isNewer(named, "2.15.555"));
        assertFalse(UpdateVersions.isNewer("2.15.555", named));
        assertFalse(UpdateVersions.isNewer("3.0", named));
        assertFalse(UpdateVersions.isNewer(named, "3.0"));
        assertTrue(UpdateVersions.isNewer("3.0.1", named));
    }

    @Test
    void blankInstalledVersionIsNotUpdated() {
        assertFalse(UpdateVersions.isNewer("2.10.4", ""));
        assertFalse(UpdateVersions.isNewer("2.10.4", "   "));
    }
}
