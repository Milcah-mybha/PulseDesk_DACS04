package com.pulsedesk.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChatPaneMenuPositionTest {

    @Test
    void opensBelowMoreButtonWhenSpaceAvailableAndFlipsUpNearBottom() {
        double[] normal = ChatPaneView.computeOverlayMenuPosition(
                420, 444, 200, 224,
                220, 180,
                1200, 800,
                false
        );
        assertEquals(420.0, normal[0], 0.01);
        assertEquals(226.0, normal[1], 0.01);

        // Near bottom edge (anchorMaxY=720, menuH=180, sceneH=800): must flip upward
        double[] flippedUp = ChatPaneView.computeOverlayMenuPosition(
                420, 444, 696, 720,
                220, 180,
                1200, 800,
                false
        );
        assertEquals(420.0, flippedUp[0], 0.01);
        assertEquals(696.0 - 180.0 - 4.0, flippedUp[1], 0.01);

        // Near right edge (anchorMinX=1100, anchorMaxX=1124, menuW=220, sceneW=1200): align right edge
        double[] rightAligned = ChatPaneView.computeOverlayMenuPosition(
                1100, 1124, 200, 224,
                220, 180,
                1200, 800,
                false
        );
        assertEquals(1124.0 - 220.0, rightAligned[0], 0.01);
        assertEquals(226.0, rightAligned[1], 0.01);
    }

    @Test
    void clampsRightClickPointInsideViewport() {
        double[] clamped = ChatPaneView.computeOverlayMenuPosition(
                1150, 1150, 760, 760,
                220, 180,
                1200, 800,
                true
        );
        assertEquals(1200.0 - 220.0 - 8.0, clamped[0], 0.01);
        assertEquals(800.0 - 180.0 - 8.0, clamped[1], 0.01);
    }
}
