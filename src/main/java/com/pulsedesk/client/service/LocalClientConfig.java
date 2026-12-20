package com.pulsedesk.client.service;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * Lưu cấu hình cục bộ siêu nhẹ dạng .properties cho từng hồ sơ client (không dùng SQLite phía Client).
 */
public class LocalClientConfig {

    private final File file;
    private final Properties props = new Properties();

    public LocalClientConfig() {
        this(resolveDefaultFile());
    }

    public LocalClientConfig(File file) {
        this.file = file;
        load();
    }

    public static File resolveDefaultFile() {
        String profile = System.getenv("PULSEDESK_PROFILE");
        if (profile == null || profile.isBlank()) {
            profile = System.getProperty("pulsedesk.profile", "default");
        }
        String safeProfile = profile.trim().toLowerCase().replaceAll("[^a-z0-9_-]", "_");
        if (safeProfile.isBlank()) safeProfile = "default";
        String fileName = "pulsedesk_client_" + safeProfile + ".properties";
        boolean packaged = "true".equalsIgnoreCase(System.getProperty("pulsedesk.packaged"));
        if (packaged || !new File(".").canWrite()) {
            File appDir = new File(System.getProperty("user.home", "."), ".pulsedesk");
            return new File(appDir, fileName);
        }
        return new File(fileName);
    }

    public synchronized void load() {
        props.clear();
        if (!file.isFile()) return;
        try (FileInputStream in = new FileInputStream(file)) {
            props.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    public synchronized String get(String key, String defaultValue) {
        String val = props.getProperty(key);
        return (val == null || val.isBlank()) ? defaultValue : val.trim();
    }

    public synchronized int getInt(String key, int defaultValue) {
        String raw = get(key, "");
        if (raw.isEmpty()) return defaultValue;
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public synchronized void set(String key, String value) {
        if (value == null) {
            props.remove(key);
        } else {
            props.setProperty(key, value);
        }
        save();
    }

    public synchronized void saveEndpoint(String host, int httpPort, int tcpPort, int udpPort, int filePort) {
        props.setProperty("server.host", host);
        props.setProperty("server.httpPort", String.valueOf(httpPort));
        props.setProperty("server.tcpPort", String.valueOf(tcpPort));
        props.setProperty("server.udpPort", String.valueOf(udpPort));
        props.setProperty("server.filePort", String.valueOf(filePort));
        save();
    }

    public synchronized void save() {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            props.store(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), "PulseDesk Client Config");
        } catch (IOException ignored) {
        }
    }

    public File getFile() {
        return file;
    }
}
