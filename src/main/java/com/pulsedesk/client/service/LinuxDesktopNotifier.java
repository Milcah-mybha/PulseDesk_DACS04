package com.pulsedesk.client.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Đẩy thông báo tin nhắn đến desktop Linux qua {@code notify-send} (freedesktop Notifications / D-Bus).
 * An toàn đa nền tảng: trên macOS/Windows hoặc máy thiếu {@code notify-send} sẽ tự bỏ qua không gây lỗi.
 */
public class LinuxDesktopNotifier {

    public static final String KEY_DESKTOP_NOTIF = "pref.desktopNotification";
    public static final String KEY_DESKTOP_NOTIF_ONLY_UNFOCUSED = "pref.desktopNotificationOnlyUnfocused";

    private static final String APP_NAME = "PulseDesk";
    private static final String OPEN_ACTION = "open";
    private static final int EXPIRE_MS = 5000;
    private static final int MAX_TITLE_LEN = 80;
    private static final int MAX_BODY_LEN = 180;
    private static final long DEFAULT_COOLDOWN_MS = 1200L;

    public record CommandResult(int exitCode, String stdout) {}

    @FunctionalInterface
    public interface CommandRunner {
        CommandResult run(List<String> command, long timeoutSeconds) throws IOException, InterruptedException;
    }

    private final Supplier<String> osNameSupplier;
    private final String notifySendBinary;
    private final CommandRunner commandRunner;
    private final LongSupplier clockMs;
    private final long cooldownMs;
    private final Supplier<String> iconPathSupplier;
    private final ConcurrentHashMap<String, Long> lastSentByConversation = new ConcurrentHashMap<>();
    private final ExecutorService executor;

    public LinuxDesktopNotifier() {
        this(
                () -> System.getProperty("os.name", ""),
                findNotifySendBinary(),
                LinuxDesktopNotifier::runProcess,
                System::currentTimeMillis,
                DEFAULT_COOLDOWN_MS,
                LinuxDesktopNotifier::resolveCachedIconPath,
                Executors.newCachedThreadPool(r -> {
                    Thread t = new Thread(r, "pulsedesk-linux-notify");
                    t.setDaemon(true);
                    return t;
                })
        );
    }

    LinuxDesktopNotifier(
            Supplier<String> osNameSupplier,
            String notifySendBinary,
            CommandRunner commandRunner,
            LongSupplier clockMs,
            long cooldownMs,
            Supplier<String> iconPathSupplier,
            ExecutorService executor
    ) {
        this.osNameSupplier = osNameSupplier;
        this.notifySendBinary = notifySendBinary;
        this.commandRunner = commandRunner;
        this.clockMs = clockMs;
        this.cooldownMs = Math.max(0L, cooldownMs);
        this.iconPathSupplier = iconPathSupplier;
        this.executor = executor;
    }

    public boolean isSupported() {
        String os = osNameSupplier.get();
        return os != null
                && os.toLowerCase(Locale.ROOT).contains("linux")
                && notifySendBinary != null
                && !notifySendBinary.isBlank();
    }

    /**
     * Gửi thông báo desktop cho tin nhắn đến (bất đồng bộ trên daemon thread).
     *
     * @param conversationId mã hội thoại (dùng chống spam popup liên tiếp trong 1 hội thoại)
     * @param title          tiêu đề thông báo (người gửi / nhóm)
     * @param body           nội dung tóm tắt tin nhắn
     * @param onOpenClicked  callback chạy khi người dùng bấm nút "Mở" trên thông báo (có thể null)
     * @return true nếu đã đưa vào hàng đợi gửi thông báo, false nếu bị bỏ qua do không hỗ trợ hoặc đang cooldown
     */
    public boolean notifyIncoming(String conversationId, String title, String body, Runnable onOpenClicked) {
        if (!isSupported()) return false;
        String safeConvKey = conversationId == null ? "" : conversationId.trim();
        if (!safeConvKey.isEmpty() && cooldownMs > 0L) {
            long now = clockMs.getAsLong();
            Long prev = lastSentByConversation.get(safeConvKey);
            if (prev != null && (now - prev) < cooldownMs) {
                return false;
            }
            lastSentByConversation.put(safeConvKey, now);
        }

        String safeTitle = sanitizeText(title, MAX_TITLE_LEN, "Tin nhắn mới");
        String safeBody = sanitizeText(body, MAX_BODY_LEN, "Bạn có tin nhắn mới trên PulseDesk.");
        String iconPath = iconPathSupplier != null ? iconPathSupplier.get() : "";
        boolean withAction = onOpenClicked != null;

        Runnable task = () -> dispatch(safeTitle, safeBody, iconPath, withAction, onOpenClicked);
        if (executor != null) {
            executor.submit(task);
        } else {
            task.run();
        }
        return true;
    }

    public void shutdown() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    List<String> buildCommand(String title, String body, String iconPath, boolean withAction) {
        List<String> cmd = new ArrayList<>();
        cmd.add(notifySendBinary);
        cmd.add("-a");
        cmd.add(APP_NAME);
        cmd.add("-c");
        cmd.add("im.received");
        cmd.add("-u");
        cmd.add("normal");
        cmd.add("-t");
        cmd.add(String.valueOf(EXPIRE_MS));
        if (iconPath != null && !iconPath.isBlank()) {
            cmd.add("-i");
            cmd.add(iconPath);
        }
        if (withAction) {
            cmd.add("--action=" + OPEN_ACTION + "=Mở");
        }
        // Dấu "--" ngăn nội dung tin nhắn bắt đầu bằng "-" bị hiểu nhầm là tùy chọn CLI.
        cmd.add("--");
        cmd.add(title);
        cmd.add(body);
        return cmd;
    }

    private void dispatch(String title, String body, String iconPath, boolean withAction, Runnable onOpenClicked) {
        try {
            List<String> cmd = buildCommand(title, body, iconPath, withAction);
            long timeoutSec = withAction ? 15L : 5L;
            CommandResult result = commandRunner.run(cmd, timeoutSec);
            if (withAction && result.exitCode() == 0 && OPEN_ACTION.equals(result.stdout().trim())) {
                onOpenClicked.run();
                return;
            }
            if (withAction && result.exitCode() != 0) {
                // Fallback cho bản notify-send cũ không hỗ trợ --action
                commandRunner.run(buildCommand(title, body, iconPath, false), 5L);
            }
        } catch (Exception ignored) {
        }
    }

    static String sanitizeText(String raw, int maxLen, String fallback) {
        if (raw == null) return fallback;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') {
                sb.append(' ');
            } else if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        String collapsed = sb.toString().trim().replaceAll("\\s{2,}", " ");
        if (collapsed.isEmpty()) return fallback;
        if (collapsed.length() <= maxLen) return collapsed;
        return collapsed.substring(0, Math.max(1, maxLen - 1)).trim() + "…";
    }

    private static String findNotifySendBinary() {
        String[] candidates = {"/usr/bin/notify-send", "/bin/notify-send", "/usr/local/bin/notify-send"};
        for (String c : candidates) {
            if (Files.isExecutable(Path.of(c))) return c;
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(":")) {
                if (dir == null || dir.isBlank()) continue;
                Path candidate = Path.of(dir, "notify-send");
                if (Files.isExecutable(candidate)) return candidate.toString();
            }
        }
        return "";
    }

    private static volatile String cachedIconPath;

    private static String resolveCachedIconPath() {
        String cached = cachedIconPath;
        if (cached != null) return cached;
        synchronized (LinuxDesktopNotifier.class) {
            if (cachedIconPath != null) return cachedIconPath;
            try (InputStream is = LinuxDesktopNotifier.class.getResourceAsStream("/assets/logo.png")) {
                if (is == null) {
                    cachedIconPath = "";
                    return "";
                }
                Path cacheDir = Path.of(System.getProperty("user.home", System.getProperty("java.io.tmpdir")), ".cache", "pulsedesk");
                Files.createDirectories(cacheDir);
                Path iconFile = cacheDir.resolve("logo.png");
                Files.copy(is, iconFile, StandardCopyOption.REPLACE_EXISTING);
                cachedIconPath = iconFile.toAbsolutePath().toString();
            } catch (IOException ex) {
                cachedIconPath = "";
            }
            return cachedIconPath;
        }
    }

    private static CommandResult runProcess(List<String> command, long timeoutSeconds) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = pb.start();
        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return new CommandResult(-1, "");
        }
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new CommandResult(process.exitValue(), stdout);
    }
}
