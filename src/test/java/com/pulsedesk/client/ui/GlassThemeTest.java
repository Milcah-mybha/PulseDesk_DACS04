package com.pulsedesk.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GlassThemeTest {

    @Test
    void exposesSixBalancedLightAndDarkThemesWithValidPartners() {
        GlassTheme[] all = GlassTheme.values();
        assertEquals(6, all.length);

        long lightCount = java.util.Arrays.stream(all).filter(t -> !t.isDark()).count();
        long darkCount = java.util.Arrays.stream(all).filter(GlassTheme::isDark).count();
        assertEquals(3, lightCount);
        assertEquals(3, darkCount);

        for (GlassTheme t : all) {
            GlassTheme partner = t.toggledPartner();
            assertNotEquals(t.isDark(), partner.isDark(), "Partner of " + t + " should flip Light/Dark");
            assertEquals(t, partner.toggledPartner(), "Partner toggle should be reversible for " + t);
            assertEquals(t, GlassTheme.fromId(t.id()));
            assertEquals(t, GlassTheme.fromId(t.id().toLowerCase()));
        }

        assertEquals(GlassTheme.PEARL_AURORA, GlassTheme.fromId("unknown_theme"));
        assertEquals(GlassTheme.PEARL_AURORA, GlassTheme.fromId(null));
    }

    @Test
    void luminanceThresholdDistinguishesDarkAndLightBackdrops() {
        assertTrue(GlassTheme.isLuminanceDark(0.08));
        assertTrue(GlassTheme.isLuminanceDark(0.49));
        assertFalse(GlassTheme.isLuminanceDark(0.50));
        assertFalse(GlassTheme.isLuminanceDark(0.92));
    }

    @Test
    void clampsAndSnapsUiScaleToSafeFivePercentSteps() {
        assertEquals(0.80, GlassThemeManager.clampAndSnapScale(0.50));
        assertEquals(0.80, GlassThemeManager.clampAndSnapScale(0.80));
        assertEquals(0.85, GlassThemeManager.clampAndSnapScale(0.87));
        assertEquals(1.00, GlassThemeManager.clampAndSnapScale(1.00));
        assertEquals(1.10, GlassThemeManager.clampAndSnapScale(1.12));
        assertEquals(1.15, GlassThemeManager.clampAndSnapScale(1.13));
        assertEquals(1.40, GlassThemeManager.clampAndSnapScale(1.90));
        assertEquals(1.00, GlassThemeManager.clampAndSnapScale(Double.NaN));
        assertEquals(1.00, GlassThemeManager.clampAndSnapScale(Double.POSITIVE_INFINITY));
        assertEquals(10.40, GlassThemeManager.baseFontSizePx(0.80));
        assertEquals(13.00, GlassThemeManager.baseFontSizePx(1.00));
        assertEquals(18.20, GlassThemeManager.baseFontSizePx(1.40));
    }
}
