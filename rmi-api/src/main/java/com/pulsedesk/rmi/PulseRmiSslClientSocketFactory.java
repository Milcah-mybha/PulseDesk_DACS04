package com.pulsedesk.rmi;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.io.Serializable;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.rmi.server.RMIClientSocketFactory;

/**
 * Client Socket Factory sử dụng explicit SSLContext (nạp TrustStore của PulseDesk)
 * để kết nối Java RMI qua kênh TLS có timeout kết nối rõ ràng và tránh xung đột SSLContext.getDefault().
 */
public final class PulseRmiSslClientSocketFactory implements RMIClientSocketFactory, Serializable {

    private static final long serialVersionUID = 1L;
    private static final int CONNECT_TIMEOUT_MS = 3500;
    private static final int SO_TIMEOUT_MS = 5000;

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        SSLSocketFactory factory = RmiSslManager.getClientSslSocketFactory();
        if (factory == null) {
            throw new IOException("Không thể khởi tạo SSLSocketFactory cho Java RMI Client.");
        }

        Socket raw = factory.createSocket();
        try {
            if (raw instanceof SSLSocket sslSocket) {
                sslSocket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
                sslSocket.setSoTimeout(SO_TIMEOUT_MS);
                sslSocket.startHandshake();
                return sslSocket;
            }
            raw.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            raw.setSoTimeout(SO_TIMEOUT_MS);
            return raw;
        } catch (IOException ex) {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
            throw ex;
        }
    }

    @Override
    public boolean equals(Object obj) {
        return obj != null && obj.getClass() == this.getClass();
    }

    @Override
    public int hashCode() {
        return PulseRmiSslClientSocketFactory.class.hashCode();
    }
}
