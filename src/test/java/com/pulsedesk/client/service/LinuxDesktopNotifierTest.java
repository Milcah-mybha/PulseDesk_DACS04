package com.pulsedesk.client.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class LinuxDesktopNotifierTest {

    @Test
    void skipsWhenNotLinuxOrMissingBinary() {
        List<List<String>> calls = new ArrayList<>();
        LinuxDesktopNotifier win = new LinuxDesktopNotifier(
                () -> "Windows 11", "/usr/bin/notify-send",
                (cmd, t) -> { calls.add(cmd); return new LinuxDesktopNotifier.CommandResult(0, ""); },
                () -> 1000L, 1200L, () -> "", null
        );
        assertFalse(win.isSupported());
        assertFalse(win.notifyIncoming("conv_1", "Alice", "Xin chào", null));
        assertTrue(calls.isEmpty());

        LinuxDesktopNotifier noBin = new LinuxDesktopNotifier(
                () -> "Linux", "",
                (cmd, t) -> { calls.add(cmd); return new LinuxDesktopNotifier.CommandResult(0, ""); },
                () -> 1000L, 1200L, () -> "", null
        );
        assertFalse(noBin.isSupported());
        assertFalse(noBin.notifyIncoming("conv_1", "Alice", "Xin chào", null));
        assertTrue(calls.isEmpty());
    }

    @Test
    void buildsSafeNotifySendArgsDebouncesAndHandlesOpenAction() {
        List<List<String>> calls = new ArrayList<>();
        AtomicLong clock = new AtomicLong(10_000L);
        AtomicBoolean opened = new AtomicBoolean(false);

        LinuxDesktopNotifier notifier = new LinuxDesktopNotifier(
                () -> "Linux", "/usr/bin/notify-send",
                (cmd, t) -> {
                    calls.add(cmd);
                    return new LinuxDesktopNotifier.CommandResult(0, "open\n");
                },
                clock::get, 1200L, () -> "/tmp/logo.png", null
        );

        assertTrue(notifier.isSupported());
        // Message starting with "-" must follow "--" to avoid option injection
        assertTrue(notifier.notifyIncoming("grp_1", "Nhóm Alpha • Alice", "-evil\n\tmessage", () -> opened.set(true)));
        assertTrue(opened.get());
        assertEquals(1, calls.size());

        List<String> cmd = calls.get(0);
        int sepIdx = cmd.indexOf("--");
        assertTrue(sepIdx > 0);
        assertEquals("Nhóm Alpha • Alice", cmd.get(sepIdx + 1));
        assertEquals("-evil message", cmd.get(sepIdx + 2));
        assertTrue(cmd.contains("--action=open=Mở"));
        assertTrue(cmd.contains("/tmp/logo.png"));

        // Debounced within 1200ms on same conversation
        clock.set(10_500L);
        assertFalse(notifier.notifyIncoming("grp_1", "Nhóm Alpha • Bob", "Ping 2", null));
        assertEquals(1, calls.size());

        // Allowed after cooldown expires
        clock.set(11_300L);
        assertTrue(notifier.notifyIncoming("grp_1", "Nhóm Alpha • Bob", "Ping 3", null));
        assertEquals(2, calls.size());
    }

    @Test
    void fallsBackWithoutActionWhenNotifySendRejectsActionFlag() {
        List<List<String>> calls = new ArrayList<>();
        LinuxDesktopNotifier notifier = new LinuxDesktopNotifier(
                () -> "Linux", "/usr/bin/notify-send",
                (cmd, t) -> {
                    calls.add(cmd);
                    if (cmd.stream().anyMatch(a -> a.startsWith("--action="))) {
                        return new LinuxDesktopNotifier.CommandResult(1, "");
                    }
                    return new LinuxDesktopNotifier.CommandResult(0, "");
                },
                () -> 5000L, 0L, () -> "", null
        );

        assertTrue(notifier.notifyIncoming("conv_2", "Staff", "Hỗ trợ xong", () -> {}));
        assertEquals(2, calls.size());
        assertTrue(calls.get(0).stream().anyMatch(a -> a.startsWith("--action=")));
        assertTrue(calls.get(1).stream().noneMatch(a -> a.startsWith("--action=")));
    }

    @Test
    void sanitizesControlCharsAndTruncatesLongBody() {
        String raw = "Xin\u0000\nchào " + "a".repeat(250);
        String out = LinuxDesktopNotifier.sanitizeText(raw, 180, "fallback");
        assertFalse(out.contains("\u0000"));
        assertFalse(out.contains("\n"));
        assertEquals(180, out.length());
        assertTrue(out.endsWith("…"));
    }
}
