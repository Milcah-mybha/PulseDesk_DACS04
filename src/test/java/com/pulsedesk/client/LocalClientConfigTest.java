package com.pulsedesk.client;

import com.pulsedesk.client.service.FileTransferClient;
import com.pulsedesk.client.service.LocalClientConfig;
import com.pulsedesk.client.service.ServerEndpointConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LocalClientConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsBooleanAndStringSetsAcrossReloads() {
        File props = tempDir.resolve("client_pref.properties").toFile();
        LocalClientConfig cfg = new LocalClientConfig(props);

        assertTrue(cfg.getBoolean("pref.enterToSend", true));
        assertFalse(cfg.getBoolean("pref.missing", false));

        cfg.setBoolean("pref.enterToSend", false);
        assertFalse(cfg.getBoolean("pref.enterToSend", true));

        assertTrue(cfg.toggleInSet("pinned.conversations", "grp_123456"));
        assertTrue(cfg.toggleInSet("pinned.conversations", "dm_a__b"));
        assertEquals(Set.of("grp_123456", "dm_a__b"), cfg.getStringSet("pinned.conversations"));

        // Toggle off existing entry
        assertFalse(cfg.toggleInSet("pinned.conversations", "grp_123456"));
        assertEquals(Set.of("dm_a__b"), cfg.getStringSet("pinned.conversations"));

        // Reload from disk verifies persistence
        LocalClientConfig reloaded = new LocalClientConfig(props);
        assertFalse(reloaded.getBoolean("pref.enterToSend", true));
        assertEquals(Set.of("dm_a__b"), reloaded.getStringSet("pinned.conversations"));

        reloaded.setStringSet("pinned.conversations", List.of());
        assertTrue(reloaded.getStringSet("pinned.conversations").isEmpty());
    }

    @Test
    void resolvesCustomDownloadDirAndFallsBackToSystemDefault() {
        LocalClientConfig original = ServerEndpointConfig.getLocalConfig();
        try {
            File props = tempDir.resolve("dl_pref.properties").toFile();
            LocalClientConfig tempCfg = new LocalClientConfig(props);
            ServerEndpointConfig.setLocalConfig(tempCfg);

            assertEquals(
                    FileTransferClient.systemDefaultDownloadDir().getAbsolutePath(),
                    FileTransferClient.defaultDownloadDir().getAbsolutePath()
            );

            File customDir = tempDir.resolve("custom-downloads").toFile();
            tempCfg.set("downloads.dir", customDir.getAbsolutePath());
            assertEquals(
                    customDir.getAbsolutePath(),
                    FileTransferClient.defaultDownloadDir().getAbsolutePath()
            );

            tempCfg.set("downloads.dir", null);
            assertEquals(
                    FileTransferClient.systemDefaultDownloadDir().getAbsolutePath(),
                    FileTransferClient.defaultDownloadDir().getAbsolutePath()
            );
        } finally {
            ServerEndpointConfig.setLocalConfig(original);
        }
    }
}
