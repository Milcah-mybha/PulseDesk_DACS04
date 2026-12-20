package com.pulsedesk.network

import com.pulsedesk.data.local.DatabaseManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

enum class EndpointSource {
    ENV_OR_FILE,
    SAVED_SETTING,
    LAN_DISCOVERY,
    MANUAL_UI,
    LOCAL_EMBEDDED
}

data class ServerEndpoint(
    val host: String = "127.0.0.1",
    val httpPort: Int = 8080,
    val tcpPort: Int = 8888,
    val udpPort: Int = 8889,
    val filePort: Int = 8890,
    val serverName: String = "PulseDesk",
    val source: EndpointSource = EndpointSource.LOCAL_EMBEDDED
)

/**
 * Cấu hình tập trung địa chỉ & các cổng kết nối tới PulseDesk Server.
 * Hỗ trợ:
 * - Biến môi trường (`PULSEDESK_SERVER_HOST`, `PULSEDESK_CLIENT_ONLY`, ...)
 * - File `pulsedesk-client.properties` tùy chọn
 * - Cấu hình đã lưu trong SQLite cục bộ
 * - Tự động dò tìm máy chủ qua UDP broadcast trong mạng LAN (port 8891)
 */
object ServerEndpointConfig {

    const val DISCOVER_REQUEST = "PULSEDESK_DISCOVER_V1"
    const val DISCOVER_RESPONSE_PREFIX = "PULSEDESK_SERVER_V1|"
    const val DEFAULT_DISCOVERY_PORT = 8891

    private const val CLIENT_PROPS_FILE = "pulsedesk-client.properties"

    private val initialized = AtomicBoolean(false)

    private val _endpoint = MutableStateFlow(ServerEndpoint())
    val endpoint: StateFlow<ServerEndpoint> = _endpoint.asStateFlow()

    val current: ServerEndpoint
        get() = _endpoint.value

    val httpOrigin: String
        get() = "http://${current.host}:${current.httpPort}"

    val apiRoot: String
        get() = "$httpOrigin/api"

    val authBaseUrl: String
        get() = "$httpOrigin/api/auth"

    val serverHealthUrl: String
        get() = "$httpOrigin/api/health/server"

    val dbHealthUrl: String
        get() = "$httpOrigin/api/health/db"

    val isLocalHost: Boolean
        get() = isLocalAddress(current.host)

    val clientOnlyMode: Boolean
        get() = System.getenv("PULSEDESK_CLIENT_ONLY").equals("true", ignoreCase = true) ||
            System.getProperty("pulsedesk.clientOnly").equals("true", ignoreCase = true)

    fun isLocalAddress(host: String): Boolean {
        val h = host.trim().lowercase()
        return h.isBlank() || h == "127.0.0.1" || h == "localhost" || h == "::1"
    }

    /**
     * Chuẩn hóa chuỗi host/URL người dùng nhập (VD: "http://192.168.1.50:8080/" -> "192.168.1.50" to 8080).
     */
    fun normalizeHost(raw: String): Pair<String, Int?> {
        var cleaned = raw.trim()
        if (cleaned.isEmpty()) return "" to null
        cleaned = cleaned.removePrefix("http://").removePrefix("https://")
        cleaned = cleaned.substringBefore("/").substringBefore("?").trim()
        // Xử lý IPv6 dạng [::1]:8080
        if (cleaned.startsWith("[")) {
            val endBracket = cleaned.indexOf(']')
            if (endBracket > 0) {
                val hostPart = cleaned.substring(1, endBracket)
                val portPart = cleaned.substring(endBracket + 1).removePrefix(":").toIntOrNull()
                return hostPart to portPart?.takeIf { it in 1..65535 }
            }
        }
        val colonIdx = cleaned.lastIndexOf(':')
        return if (colonIdx > 0 && cleaned.indexOf(':') == colonIdx) {
            val hostPart = cleaned.substring(0, colonIdx).trim()
            val portPart = cleaned.substring(colonIdx + 1).trim().toIntOrNull()
            hostPart to portPart?.takeIf { it in 1..65535 }
        } else {
            cleaned to null
        }
    }

    fun initialize(force: Boolean = false) {
        if (!force && !initialized.compareAndSet(false, true)) return

        // 1. Env / System Property
        val envHostRaw = (System.getProperty("pulsedesk.server.host") ?: System.getenv("PULSEDESK_SERVER_HOST") ?: "").trim()
        if (envHostRaw.isNotEmpty()) {
            val (host, parsedPort) = normalizeHost(envHostRaw)
            if (host.isNotEmpty()) {
                val httpPort = (System.getProperty("pulsedesk.http.port") ?: System.getenv("PULSEDESK_HTTP_PORT"))?.toIntOrNull() ?: parsedPort ?: 8080
                val tcpPort = (System.getProperty("pulsedesk.tcp.port") ?: System.getenv("PULSEDESK_TCP_PORT"))?.toIntOrNull() ?: 8888
                val udpPort = (System.getProperty("pulsedesk.udp.port") ?: System.getenv("PULSEDESK_UDP_PORT"))?.toIntOrNull() ?: 8889
                val filePort = (System.getProperty("pulsedesk.file.port") ?: System.getenv("PULSEDESK_FILE_PORT"))?.toIntOrNull() ?: 8890
                applyEndpoint(
                    host = host,
                    httpPort = httpPort,
                    tcpPort = tcpPort,
                    udpPort = udpPort,
                    filePort = filePort,
                    serverName = "PulseDesk-Server",
                    source = EndpointSource.ENV_OR_FILE,
                    persist = false
                )
                return
            }
        }

        // 2. Optional pulsedesk-client.properties in working dir
        val propsFile = File(CLIENT_PROPS_FILE)
        if (propsFile.isFile) {
            runCatching {
                val props = Properties()
                propsFile.inputStream().use { props.load(it) }
                val rawHost = props.getProperty("server.host", "").trim()
                val (host, parsedPort) = normalizeHost(rawHost)
                if (host.isNotEmpty()) {
                    val httpPort = props.getProperty("server.httpPort", "").toIntOrNull() ?: parsedPort ?: 8080
                    val tcpPort = props.getProperty("server.tcpPort", "").toIntOrNull() ?: 8888
                    val udpPort = props.getProperty("server.udpPort", "").toIntOrNull() ?: 8889
                    val filePort = props.getProperty("server.filePort", "").toIntOrNull() ?: 8890
                    applyEndpoint(
                        host = host,
                        httpPort = httpPort,
                        tcpPort = tcpPort,
                        udpPort = udpPort,
                        filePort = filePort,
                        serverName = props.getProperty("server.name", "PulseDesk-Server").ifBlank { "PulseDesk-Server" },
                        source = EndpointSource.ENV_OR_FILE,
                        persist = false
                    )
                    return
                }
            }
        }

        // 3. Saved SQLite setting (chỉ dùng nếu khác localhost)
        runCatching {
            val savedRaw = DatabaseManager.getSetting("server_host", "").trim()
            val (savedHost, parsedPort) = normalizeHost(savedRaw)
            if (savedHost.isNotEmpty() && !isLocalAddress(savedHost)) {
                val httpPort = DatabaseManager.getSetting("server_http_port", "").toIntOrNull() ?: parsedPort ?: 8080
                val tcpPort = DatabaseManager.getSetting("server_tcp_port", "").toIntOrNull() ?: 8888
                val udpPort = DatabaseManager.getSetting("server_udp_port", "").toIntOrNull() ?: 8889
                val filePort = DatabaseManager.getSetting("server_file_port", "").toIntOrNull() ?: 8890
                applyEndpoint(
                    host = savedHost,
                    httpPort = httpPort,
                    tcpPort = tcpPort,
                    udpPort = udpPort,
                    filePort = filePort,
                    serverName = "PulseDesk-Server",
                    source = EndpointSource.SAVED_SETTING,
                    persist = false
                )
                return
            }
        }

        // 4. Default local embedded fallback
        applyEndpoint(
            host = "127.0.0.1",
            httpPort = 8080,
            tcpPort = 8888,
            udpPort = 8889,
            filePort = 8890,
            serverName = "PulseDesk Local",
            source = EndpointSource.LOCAL_EMBEDDED,
            persist = false
        )
    }

    fun applyEndpoint(
        host: String,
        httpPort: Int = current.httpPort,
        tcpPort: Int = current.tcpPort,
        udpPort: Int = current.udpPort,
        filePort: Int = current.filePort,
        serverName: String = current.serverName,
        source: EndpointSource,
        persist: Boolean = false
    ): ServerEndpoint {
        val (cleanHost, parsedHttpPort) = normalizeHost(host)
        val finalHost = cleanHost.ifBlank { "127.0.0.1" }
        val finalHttpPort = (parsedHttpPort ?: httpPort).takeIf { it in 1..65535 } ?: 8080
        val finalTcpPort = tcpPort.takeIf { it in 1..65535 } ?: 8888
        val finalUdpPort = udpPort.takeIf { it in 1..65535 } ?: 8889
        val finalFilePort = filePort.takeIf { it in 1..65535 } ?: 8890

        val updated = ServerEndpoint(
            host = finalHost,
            httpPort = finalHttpPort,
            tcpPort = finalTcpPort,
            udpPort = finalUdpPort,
            filePort = finalFilePort,
            serverName = serverName.ifBlank { "PulseDesk" },
            source = source
        )
        _endpoint.value = updated
        FileTransferManager.serverHost = finalHost
        FileTransferManager.serverPort = finalFilePort

        if (persist) {
            runCatching {
                DatabaseManager.saveSetting("server_host", finalHost)
                DatabaseManager.saveSetting("server_http_port", finalHttpPort.toString())
                DatabaseManager.saveSetting("server_tcp_port", finalTcpPort.toString())
                DatabaseManager.saveSetting("server_udp_port", finalUdpPort.toString())
                DatabaseManager.saveSetting("server_file_port", finalFilePort.toString())
            }
        }
        return updated
    }

    fun parseDiscoveryResponse(payload: String, senderHost: String): ServerEndpoint? {
        val trimmed = payload.trim()
        if (!trimmed.startsWith(DISCOVER_RESPONSE_PREFIX)) return null
        val cleanHost = senderHost.trim()
        if (cleanHost.isEmpty()) return null

        val parts = trimmed.removePrefix(DISCOVER_RESPONSE_PREFIX).split("|")
        if (parts.size < 4) return null
        val httpPort = parts[0].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val tcpPort = parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val udpPort = parts[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val filePort = parts[3].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val name = parts.getOrNull(4)?.trim()?.ifBlank { "PulseDesk-Server" } ?: "PulseDesk-Server"

        return ServerEndpoint(
            host = cleanHost,
            httpPort = httpPort,
            tcpPort = tcpPort,
            udpPort = udpPort,
            filePort = filePort,
            serverName = name,
            source = EndpointSource.LAN_DISCOVERY
        )
    }

    /**
     * Gửi gói UDP broadcast trên mạng LAN để tự động phát hiện PulseDesk Server đang chạy trên máy khác.
     */
    fun discoverLanServer(discoveryPort: Int = DEFAULT_DISCOVERY_PORT, timeoutMs: Long = 1300L): ServerEndpoint? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 350
            }
            val requestBytes = DISCOVER_REQUEST.toByteArray(StandardCharsets.UTF_8)
            val targets = LinkedHashSet<String>()
            targets.add("255.255.255.255")
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                if (ifaces != null) {
                    while (ifaces.hasMoreElements()) {
                        val ni = ifaces.nextElement()
                        if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                        for (ia in ni.interfaceAddresses) {
                            val bcast = ia.broadcast
                            if (bcast is Inet4Address) {
                                targets.add(bcast.hostAddress)
                            }
                        }
                    }
                }
            }

            for (target in targets) {
                runCatching {
                    val addr = InetAddress.getByName(target)
                    socket.send(DatagramPacket(requestBytes, requestBytes.size, InetSocketAddress(addr, discoveryPort)))
                }
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val recvBuf = ByteArray(512)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(recvBuf, recvBuf.size)
                    socket.receive(packet)
                    val payload = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                    val parsed = parseDiscoveryResponse(payload, packet.address.hostAddress)
                    if (parsed != null) {
                        return parsed
                    }
                } catch (_: SocketTimeoutException) {
                    // Tiếp tục chờ tới deadline
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            socket?.close()
        }
    }
}
