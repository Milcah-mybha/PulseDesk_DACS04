package com.pulsedesk.client;

import com.pulsedesk.client.service.VietnameseTelexIme;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VietnameseTelexImeTest {

    private static String typeWord(String raw) {
        StringBuilder buf = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            String replaced = VietnameseTelexIme.processKey(buf.toString(), c);
            if (replaced != null) {
                buf.setLength(0);
                buf.append(replaced);
            } else {
                buf.append(c);
            }
        }
        return buf.toString();
    }

    @Test
    void convertsCommonVietnameseTelexWords() {
        assertEquals("tiếng", typeWord("tieengs"));
        assertEquals("việt", typeWord("vieetj"));
        assertEquals("được", typeWord("dduowcj"));
        assertEquals("người", typeWord("nguowif"));
        assertEquals("chào", typeWord("chaof"));
        assertEquals("không", typeWord("khoong"));
        assertEquals("tôi", typeWord("tooi"));
        assertEquals("nhóm", typeWord("nhoms"));
        assertEquals("giúp", typeWord("giups"));
        assertEquals("quá", typeWord("quas"));
        assertEquals("của", typeWord("cuar"));
        assertEquals("tăng", typeWord("tawng"));
    }

    @Test
    void preservesUppercaseAndRemovesToneWithZ() {
        assertEquals("Đà", typeWord("DDaf"));
        assertEquals("Nẵng", typeWord("Nawngx"));
        assertEquals("VIỆT", typeWord("VIEETJ"));
        assertEquals("tiêng", VietnameseTelexIme.processKey("tiếng", 'z'));
        assertNull(VietnameseTelexIme.processKey("hello", 'z'));
    }

    @Test
    void undoesDoubleModifierKeys() {
        assertEquals("as", typeWord("ass"));
        assertEquals("ee", typeWord("eee"));
        assertEquals("dd", typeWord("ddd"));
        assertEquals("uw", typeWord("uww"));
    }

    @Test
    void skipsHandlesEmailsUrlsAndOrderCodes() {
        assertNull(VietnameseTelexIme.processKey("@lan_cskh", 's'));
        assertNull(VietnameseTelexIme.processKey("@an", 'f'));
        assertNull(VietnameseTelexIme.processKey("admin@pulsedesk.vn", 's'));
        assertNull(VietnameseTelexIme.processKey("https://a.vn", 's'));
        assertNull(VietnameseTelexIme.processKey("#DH2026", 's'));
    }
}
