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
}
