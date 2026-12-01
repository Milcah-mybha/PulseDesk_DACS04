package com.pulsedesk.server.rmi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.rmi.ssl.SslRMIClientSocketFactory;
import javax.rmi.ssl.SslRMIServerSocketFactory;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Enumeration;

/**
 * Trình quản lý chứng chỉ số và hạ tầng mã hóa SSL/TLS cho Java RMI (Cổng 1099):
 * - Tự động thiết lập KeyStore (PKCS12) và TrustStore cho JVM.
 * - Cung cấp SslRMIClientSocketFactory và SslRMIServerSocketFactory.
 * - Đảm bảo mọi lời gọi hàm phân tán (Remote Procedure Call) đều được mã hóa bằng TLS 1.2/1.3 chống Packet Sniffing & MITM.
 */
public final class RmiSslManager {

    private static final Logger log = LoggerFactory.getLogger(RmiSslManager.class);
    private static final String STORE_PASS = "pulsedesk123";
    private static volatile boolean initialized = false;

    private RmiSslManager() {}

    /**
     * Nạp chứng chỉ bảo mật và cấu hình môi trường SSL cho Java RMI.
     */
    public static synchronized void configureRmiSslEnvironment() {
        if (initialized) return;

        try {
            File keyStoreFile = extractResourceToTemp("certs/pulsedesk-rmi.p12", "pulsedesk-rmi", ".p12");
            File rmiTrustStoreFile = extractResourceToTemp("certs/pulsedesk-truststore.p12", "pulsedesk-truststore", ".p12");
            File mergedTrustStoreFile = buildMergedTrustStore(rmiTrustStoreFile);
            File effectiveTrustStoreFile = mergedTrustStoreFile != null ? mergedTrustStoreFile : rmiTrustStoreFile;

            if (keyStoreFile != null && effectiveTrustStoreFile != null) {
                System.setProperty("javax.net.ssl.keyStore", keyStoreFile.getAbsolutePath());
                System.setProperty("javax.net.ssl.keyStorePassword", STORE_PASS);
                System.setProperty("javax.net.ssl.keyStoreType", "PKCS12");

                System.setProperty("javax.net.ssl.trustStore", effectiveTrustStoreFile.getAbsolutePath());
                System.setProperty("javax.net.ssl.trustStorePassword", STORE_PASS);
                System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");

                initialized = true;
                log.info("🔐 Đã nạp Keystore & Merged TrustStore SSL (bảo toàn CA hệ thống + RMI).");
            } else {
                log.warn("Không tìm thấy file chứng chỉ SSL trong resources, giữ cấu hình mặc định.");
            }
        } catch (Exception e) {
            log.warn("Lưu ý khi cấu hình SSL cho RMI: {}", e.getMessage());
        }
    }

    private static File buildMergedTrustStore(File rmiTrustStoreFile) {
        if (rmiTrustStoreFile == null || !rmiTrustStoreFile.exists()) {
            return null;
        }
        try {
            KeyStore mergedStore = KeyStore.getInstance("PKCS12");
            mergedStore.load(null, STORE_PASS.toCharArray());

            int copiedDefault = 0;
            Path cacertsPath = Path.of(System.getProperty("java.home"), "lib", "security", "cacerts");
            if (Files.isRegularFile(cacertsPath)) {
                KeyStore defaultCaStore = loadKeyStoreCandidate(cacertsPath.toFile(), "changeit".toCharArray(), KeyStore.getDefaultType(), "JKS", "PKCS12");
                if (defaultCaStore != null) {
                    copiedDefault = copyCertificates(defaultCaStore, mergedStore, "cacerts_");
                }
            }

            int copiedRmi = 0;
            KeyStore rmiStore = loadKeyStoreCandidate(rmiTrustStoreFile, STORE_PASS.toCharArray(), "PKCS12", "JKS");
            if (rmiStore != null) {
                copiedRmi = copyCertificates(rmiStore, mergedStore, "pulsedesk_");
            }

            if (copiedRmi == 0) {
                return null;
            }

            File mergedFile = File.createTempFile("pulsedesk-merged-truststore", ".p12");
            mergedFile.deleteOnExit();
            try (FileOutputStream fos = new FileOutputStream(mergedFile)) {
                mergedStore.store(fos, STORE_PASS.toCharArray());
            }
            log.debug("Đã ghép {} CA mặc định + {} chứng chỉ RMI vào {}", copiedDefault, copiedRmi, mergedFile.getAbsolutePath());
            return mergedFile;
        } catch (Exception e) {
            log.warn("Không thể ghép TrustStore mặc định JVM với RMI TrustStore: {}", e.getMessage());
            return null;
        }
    }

    private static KeyStore loadKeyStoreCandidate(File file, char[] password, String... types) {
        for (String type : types) {
            try (FileInputStream fis = new FileInputStream(file)) {
                KeyStore ks = KeyStore.getInstance(type);
                ks.load(fis, password);
                return ks;
            } catch (Exception ignored) {}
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

    public static SslRMIClientSocketFactory createClientSocketFactory() {
        configureRmiSslEnvironment();
        return new SslRMIClientSocketFactory();
    }

    public static SslRMIServerSocketFactory createServerSocketFactory() {
        configureRmiSslEnvironment();
        return new SslRMIServerSocketFactory(null, null, false);
    }

    private static File extractResourceToTemp(String resourcePath, String prefix, String suffix) {
        try {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            InputStream is = cl.getResourceAsStream(resourcePath);
            if (is == null) {
                // Thử tìm đường dẫn trực tiếp trên ổ đĩa
                File localFile = new File("server/src/main/resources/" + resourcePath);
                if (localFile.exists()) {
                    return localFile;
                }
                return null;
            }
            File tempFile = File.createTempFile(prefix, suffix);
            tempFile.deleteOnExit();
            Files.copy(is, tempFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return tempFile;
        } catch (Exception e) {
            return null;
        }
    }
}
