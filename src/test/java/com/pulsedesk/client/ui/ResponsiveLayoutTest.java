package com.pulsedesk.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResponsiveLayoutTest {

    @Test
    void breakpointsClassifyCompactMediumAndWideCorrectly() {
        assertEquals(ResponsiveLayout.Breakpoint.COMPACT, ResponsiveLayout.breakpointForWidth(420));
        assertEquals(ResponsiveLayout.Breakpoint.COMPACT, ResponsiveLayout.breakpointForWidth(779));
        assertEquals(ResponsiveLayout.Breakpoint.MEDIUM, ResponsiveLayout.breakpointForWidth(780));
        assertEquals(ResponsiveLayout.Breakpoint.MEDIUM, ResponsiveLayout.breakpointForWidth(1059));
        assertEquals(ResponsiveLayout.Breakpoint.WIDE, ResponsiveLayout.breakpointForWidth(1060));
        assertEquals(ResponsiveLayout.Breakpoint.WIDE, ResponsiveLayout.breakpointForWidth(2560));
    }

    @Test
    void sidebarDockAndBubbleWidthsScaleSmoothlyAcrossWindowSizes() {
        assertEquals(0.0, ResponsiveLayout.sidebarWidthFor(480));
        assertTrue(ResponsiveLayout.sidebarWidthFor(900) >= 210 && ResponsiveLayout.sidebarWidthFor(900) <= 265);
        assertEquals(340.0, ResponsiveLayout.sidebarWidthFor(2560));

        assertEquals(58.0, ResponsiveLayout.dockTabWidthFor(480));
        assertEquals(68.0, ResponsiveLayout.dockTabWidthFor(700));
        assertEquals(78.0, ResponsiveLayout.dockTabWidthFor(1280));

        double narrowBubble = ResponsiveLayout.bubbleMaxWidthFor(320, 0.72, 190, 740);
        double midBubble = ResponsiveLayout.bubbleMaxWidthFor(760, 0.72, 190, 740);
        double ultraWideBubble = ResponsiveLayout.bubbleMaxWidthFor(2200, 0.72, 190, 740);
        assertTrue(narrowBubble >= 190 && narrowBubble <= 260);
        assertTrue(midBubble > narrowBubble && midBubble < ultraWideBubble);
        assertEquals(740.0, ultraWideBubble);
    }

    @Test
    void drawerOverlayAndModalClampRespectSmallScreens() {
        assertTrue(ResponsiveLayout.shouldOverlayDrawer(520, 760));
        assertFalse(ResponsiveLayout.shouldOverlayDrawer(800, 760));

        double dw = ResponsiveLayout.drawerWidthFor(1280);
        assertTrue(dw >= 260 && dw <= 360);

        double[] smallScreen = ResponsiveLayout.clampModalSize(540, 560, 480, 500);
        assertEquals(480 * 0.92, smallScreen[0], 0.01);
        assertEquals(500 * 0.90, smallScreen[1], 0.01);

        double[] largeScreen = ResponsiveLayout.clampModalSize(460, 560, 1920, 1080);
        assertEquals(460.0, largeScreen[0]);
        assertEquals(560.0, largeScreen[1]);
    }
}
