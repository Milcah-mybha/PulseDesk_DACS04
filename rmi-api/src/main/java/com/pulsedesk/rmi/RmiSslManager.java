package com.pulsedesk.rmi;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.rmi.ssl.SslRMIServerSocketFactory;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.util.Enumeration;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Trình quản lý chứng chỉ số và hạ tầng mã hóa SSL/TLS cho Java RMI (mặc định cổng 1099):
 * - Nạp KeyStore PKCS12 (Server) và TrustStore ghép CA hệ thống + chứng chỉ PulseDesk (Client & Server).
 * - Khởi tạo explicit SSLContext tách biệt hoàn toàn khỏi SSLContext.getDefault() để tránh xung đột với HttpClient.
 */
public final class RmiSslManager {

    private static final Logger log = Logger.getLogger(RmiSslManager.class.getName());
    private static final String KEYSTORE_RESOURCE = "certs/pulsedesk-rmi.p12";
    private static final String TRUSTSTORE_RESOURCE = "certs/pulsedesk-truststore.p12";

    private static volatile boolean configured = false;
    private static volatile File cachedKeyStoreFile;
    private static volatile File cachedEffectiveTrustStoreFile;
    private static volatile SSLContext cachedServerSslContext;
    private static volatile SSLContext cachedClientSslContext;

    private RmiSslManager() {
    }

    public static String resolveStorePassword() {
        String sys = System.getProperty("pulsedesk.rmi.storePassword");
        if (sys != null && !sys.isBlank()) {
            return sys.trim();
        }
        String env = System.getenv("PULSEDESK_RMI_STORE_PASSWORD");
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return "pulsedesk123";
    }

    /**
     * Nạp KeyStore/TrustStore và cập nhật System Properties tương ứng khi tệp chứng chỉ khả dụng.
     */
    public static synchronized void configureRmiSslEnvironment() {
        if (configured && cachedEffectiveTrustStoreFile != null) {
            return;
        }

        String storePass = resolveStorePassword();
        try {
            if (cachedKeyStoreFile == null || !cachedKeyStoreFile.isFile()) {
                cachedKeyStoreFile = extractResourceToTemp(KEYSTORE_RESOURCE, "pulsedesk-rmi", ".p12");
            }
            if (cachedEffectiveTrustStoreFile == null || !cachedEffectiveTrustStoreFile.isFile()) {
                File rawTrust = extractResourceToTemp(TRUSTSTORE_RESOURCE, "pulsedesk-truststore", ".p12");
                File mergedTrust = buildMergedTrustStore(rawTrust, storePass);
                cachedEffectiveTrustStoreFile = mergedTrust != null ? mergedTrust : rawTrust;
            }

            if (cachedKeyStoreFile != null && cachedKeyStoreFile.isFile()) {
                System.setProperty("javax.net.ssl.keyStore", cachedKeyStoreFile.getAbsolutePath());
                System.setProperty("javax.net.ssl.keyStorePassword", storePass);
                System.setProperty("javax.net.ssl.keyStoreType", "PKCS12");
            }
            if (cachedEffectiveTrustStoreFile != null && cachedEffectiveTrustStoreFile.isFile()) {
                System.setProperty("javax.net.ssl.trustStore", cachedEffectiveTrustStoreFile.getAbsolutePath());
                System.setProperty("javax.net.ssl.trustStorePassword", storePass);
                System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
            }

            configured = true;
        } catch (Exception ex) {
            log.log(Level.WARNING, "Không thể cấu hình đầy đủ môi trường SSL cho Java RMI: " + ex.getMessage(), ex);
        }
    }

    /**
     * Kiểm tra chứng chỉ Server + TrustStore có sẵn sàng cho RMI over SSL/TLS hay không.
     */
    public static boolean isServerSslAvailable() {
        return getServerSslContext() != null;
    }

    /**
     * Tạo/trả về explicit SSLContext phía Server (có KeyStore private key + TrustStore).
     */
    public static synchronized SSLContext getServerSslContext() {
        if (cachedServerSslContext != null) {
            return cachedServerSslContext;
        }
        configureRmiSslEnvironment();
        if (cachedKeyStoreFile == null || !cachedKeyStoreFile.isFile()) {
            return null;
        }

        char[] passChars = resolveStorePassword().toCharArray();
        try {
            KeyStore ks = loadKeyStoreCandidate(cachedKeyStoreFile, passChars, "PKCS12", "JKS");
            if (ks == null) {
                return null;
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, passChars);

            TrustManagerFactory tmf = buildTrustManagerFactory(cachedEffectiveTrustStoreFile, passChars);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf.getKeyManagers(), tmf != null ? tmf.getTrustManagers() : null, new SecureRandom());
            cachedServerSslContext = ctx;
            return ctx;
        } catch (Exception ex) {
            log.log(Level.WARNING, "Không thể khởi tạo Server SSLContext cho RMI: " + ex.getMessage(), ex);
            return null;
        }
    }

    /**
     * Tạo/trả về explicit SSLContext phía Client (chỉ cần TrustStore, không cần private key Server).
     */
    public static synchronized SSLContext getClientSslContext() {
        if (cachedClientSslContext != null) {
            return cachedClientSslContext;
        }
        configureRmiSslEnvironment();
        if (cachedEffectiveTrustStoreFile == null || !cachedEffectiveTrustStoreFile.isFile()) {
            return null;
        }

        char[] passChars = resolveStorePassword().toCharArray();
        try {
            TrustManagerFactory tmf = buildTrustManagerFactory(cachedEffectiveTrustStoreFile, passChars);
            if (tmf == null) {
                return null;
            }
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), new SecureRandom());
            cachedClientSslContext = ctx;
            return ctx;
        } catch (Exception ex) {
            log.log(Level.WARNING, "Không thể khởi tạo Client SSLContext cho RMI: " + ex.getMessage(), ex);
            return null;
        }
    }

    public static SSLSocketFactory getClientSslSocketFactory() {
        SSLContext ctx = getClientSslContext();
        return ctx != null ? ctx.getSocketFactory() : null;
    }

    public static PulseRmiSslClientSocketFactory createClientSocketFactory() {
        configureRmiSslEnvironment();
        return new PulseRmiSslClientSocketFactory();
    }

    public static SslRMIServerSocketFactory createServerSocketFactory() {
        configureRmiSslEnvironment();
        SSLContext ctx = getServerSslContext();
        if (ctx == null) {
            throw new IllegalStateException("Chứng chỉ RMI Server SSL (certs/pulsedesk-rmi.p12) chưa khả dụng.");
        }
        return new SslRMIServerSocketFactory(ctx, null, null, false);
    }

    private static TrustManagerFactory buildTrustManagerFactory(File trustFile, char[] passChars) throws Exception {
        if (trustFile == null || !trustFile.isFile()) {
            return null;
        }
        KeyStore ts = loadKeyStoreCandidate(trustFile, passChars, "PKCS12", "JKS");
        if (ts == null) {
            return null;
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ts);
        return tmf;
    }

    private static File buildMergedTrustStore(File rmiTrustStoreFile, String storePass) {
        if (rmiTrustStoreFile == null || !rmiTrustStoreFile.isFile()) {
            return null;
        }
        try {
            char[] passChars = storePass.toCharArray();
            KeyStore mergedStore = KeyStore.getInstance("PKCS12");
            mergedStore.load(null, passChars);

            Path cacertsPath = Path.of(System.getProperty("java.home"), "lib", "security", "cacerts");
            if (Files.isRegularFile(cacertsPath)) {
                KeyStore defaultCaStore = loadKeyStoreCandidate(
                        cacertsPath.toFile(),
                        "changeit".toCharArray(),
                        KeyStore.getDefaultType(),
                        "JKS",
                        "PKCS12"
                );
                if (defaultCaStore != null) {
                    copyCertificates(defaultCaStore, mergedStore, "cacerts_");
                }
            }

            KeyStore rmiStore = loadKeyStoreCandidate(rmiTrustStoreFile, passChars, "PKCS12", "JKS");
            int copiedRmi = 0;
            if (rmiStore != null) {
                copiedRmi = copyCertificates(rmiStore, mergedStore, "pulsedesk_");
            }
            if (copiedRmi == 0) {
                return null;
            }

            File mergedFile = File.createTempFile("pulsedesk-merged-truststore", ".p12");
            mergedFile.deleteOnExit();
            try (FileOutputStream fos = new FileOutputStream(mergedFile)) {
                mergedStore.store(fos, passChars);
            }
            return mergedFile;
        } catch (Exception ex) {
            log.log(Level.WARNING, "Không thể ghép JVM cacerts với RMI TrustStore: " + ex.getMessage());
            return null;
        }
    }

    private static KeyStore loadKeyStoreCandidate(File file, char[] password, String... types) {
        for (String type : types) {
            try (FileInputStream fis = new FileInputStream(file)) {
                KeyStore ks = KeyStore.getInstance(type);
                ks.load(fis, password);
                return ks;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static int copyCertificates(KeyStore source, KeyStore target, String collisionPrefix) throws Exception {
        int count = 0;
        Enumeration<String> aliases = source.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (source.isCertificateEntry(alias)) {
                Certificate cert = source.getCertificate(alias);
                if (cert != null) {
                    String targetAlias = target.containsAlias(alias) ? collisionPrefix + alias : alias;
                    target.setCertificateEntry(targetAlias, cert);
                    count++;
                }
            }
        }
        return count;
    }

    private static File extractResourceToTemp(String resourcePath, String prefix, String suffix) {
        try {
            InputStream is = openResourceStream(resourcePath);
            if (is == null) {
                for (String diskPrefix : new String[]{
                        "server/src/main/resources/",
                        "rmi-api/src/main/resources/",
                        "../server/src/main/resources/",
                        "../rmi-api/src/main/resources/"
                }) {
                    File localFile = new File(diskPrefix + resourcePath);
                    if (localFile.isFile()) {
                        return localFile;
                    }
                }
                return null;
            }
            try (is) {
                File tempFile = File.createTempFile(prefix, suffix);
                tempFile.deleteOnExit();
                Files.copy(is, tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                return tempFile;
            }
        } catch (Exception ex) {
            return null;
        }
    }

    private static InputStream openResourceStream(String resourcePath) {
        ClassLoader cl = RmiSslManager.class.getClassLoader();
        if (cl != null) {
            InputStream is = cl.getResourceAsStream(resourcePath);
            if (is != null) {
                return is;
            }
        }
        ClassLoader contextCl = Thread.currentThread().getContextClassLoader();
        return contextCl != null ? contextCl.getResourceAsStream(resourcePath) : null;
    }
}
