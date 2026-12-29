package com.sofaradio.tv;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AppVersionUtilsTest {
    @Test
    public void stableVersionIsNewerThanPreviewOfSameVersion() {
        assertTrue(AppVersionUtils.compare("0.6.0", "0.6.0-preview.162") > 0);
        assertTrue(AppVersionUtils.compare("0.6.0-preview.162", "0.6.0") < 0);
    }

    @Test
    public void previewBuildsAreOrderedNumerically() {
        assertTrue(AppVersionUtils.compare("0.6.0-preview.163", "0.6.0-preview.99") > 0);
        assertEquals(0, AppVersionUtils.compare("0.6.0-preview.163", "0.6.0-preview.163"));
    }

    @Test
    public void semanticComponentsAreComparedBeforePreviewNumber() {
        assertTrue(AppVersionUtils.compare("0.6.0-preview.1", "0.5.99-preview.999") > 0);
        assertTrue(AppVersionUtils.compare("1.0.0-preview.1", "0.99.99") > 0);
    }

    @Test
    public void previewAndStableVersionCodesDoNotOverlap() {
        assertEquals(6_000_162, AppVersionUtils.versionCodeForBuild("0.6.0", 162));
        assertEquals(6_009_999, AppVersionUtils.versionCodeForBuild("0.6.0", 9999));
        assertTrue(AppVersionUtils.versionCodeForBuild("0.6.0", 9999)
                > AppVersionUtils.versionCodeForBuild("0.6.0", 162));
        assertTrue(AppVersionUtils.versionCodeForBuild("0.6.1", 1)
                > AppVersionUtils.versionCodeForBuild("0.6.0", 9999));
    }

    @Test
    public void validatesOnlySupportedSofaVersions() {
        assertTrue(AppVersionUtils.isSupported("0.6.0"));
        assertTrue(AppVersionUtils.isSupported("0.6.0-preview.162"));
        assertFalse(AppVersionUtils.isSupported("0.6"));
        assertFalse(AppVersionUtils.isSupported("0.6.0-beta"));
        assertFalse(AppVersionUtils.isSupported("0.6.0-preview.x"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsBuildNumbersOutsideReservedRange() {
        AppVersionUtils.versionCodeForBuild("0.6.0", 10_000);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsPatchComponentsOutsideReservedRange() {
        AppVersionUtils.versionCodeForBuild("0.6.100", 1);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMajorComponentsOutsideAndroidVersionCodeRange() {
        AppVersionUtils.versionCodeForBuild("3.0.0", 1);
    }
}
