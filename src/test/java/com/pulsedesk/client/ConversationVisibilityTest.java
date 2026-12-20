package com.pulsedesk.client;

import com.pulsedesk.client.model.ConversationItem;
import com.pulsedesk.client.ui.MainWorkspaceView;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConversationVisibilityTest {

    @Test
    void showsOnlyConversationsWithMessagesOrGroupsSpamOrUnread() {
        ConversationItem emptyDm = new ConversationItem(
                "dm_a__b", "User B", "@userb", "b@gmail.com", "User B",
                false, "", List.of("a", "b"), "Trò chuyện riêng",
                false, "", 0, 0, "", "", null
        );
        assertFalse(MainWorkspaceView.shouldShowInConversationList(emptyDm));

        ConversationItem activeDm = new ConversationItem(
                "dm_a__c", "User C", "@userc", "c@gmail.com", "User C",
                false, "", List.of("a", "c"), "Trò chuyện riêng",
                false, "", 0, 0, "Xin chào", "09:15", null
        );
        assertTrue(MainWorkspaceView.shouldShowInConversationList(activeDm));

        ConversationItem unreadDm = new ConversationItem(
                "dm_a__d", "User D", "@userd", "d@gmail.com", "User D",
                false, "", List.of("a", "d"), "Trò chuyện riêng",
                false, "", 0, 1, "", "", null
        );
        assertTrue(MainWorkspaceView.shouldShowInConversationList(unreadDm));

        ConversationItem spamDm = new ConversationItem(
                "dm_a__e", "User E", "@usere", "e@gmail.com", "User E",
                false, "", List.of("a", "e"), "Trò chuyện riêng",
                true, "Spam", 90, 0, "", "", null
        );
        assertTrue(MainWorkspaceView.shouldShowInConversationList(spamDm));

        ConversationItem emptyGroup = new ConversationItem(
                "grp_01", "Nhóm mới", "Chung", "", "Nhóm mới",
                true, "GRP1", List.of("a", "b"), "Nhóm nội bộ",
                false, "", 0, 0, "", "", null
        );
        assertTrue(MainWorkspaceView.shouldShowInConversationList(emptyGroup));
    }
}
