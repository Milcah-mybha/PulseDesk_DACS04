package com.pulsedesk.network

import com.pulsedesk.server.PulseDeskServerApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

enum class BackendStatus {
    STARTING,
    READY_CLOUD,
    READY_DB_OFFLINE,
    FAILED
}

data class EmbeddedServerSnapshot(
    val status: BackendStatus = BackendStatus.STARTING,
    val isHttpReady: Boolean = false,
    val isMongoConnected: Boolean = false,
    val ownedByDesktop: Boolean = false,
    val summaryText: String = "Đang tìm kiếm PulseDesk Server...",
    val detailMessage: String? = null
)

/**
 * Điều phối kết nối tới PulseDesk Server (ưu tiên tự dò tìm Server trong mạng LAN hoặc IP cấu hình sẵn)
 * và chỉ tự động khởi động Spring Boot Backend Server nhúng khi chạy độc lập trên 1 máy.
 */
object EmbeddedServerManager {
    private val startedOnce = AtomicBoolean(false)
    private val monitorActive = AtomicBoolean(false)

    @Volatile
    private var shuttingDown = false

    private val _state = MutableStateFlow(EmbeddedServerSnapshot())
    val state: StateFlow<EmbeddedServerSnapshot> = _state.asStateFlow()

    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(1200))
        .build()

    fun startIfNeeded() {
        if (!startedOnce.compareAndSet(false, true)) return
        shuttingDown = false
        ServerEndpointConfig.initialize()
        val initialEp = ServerEndpointConfig.current

        _state.value = EmbeddedServerSnapshot(
            status = BackendStatus.STARTING,
            isHttpReady = false,
            isMongoConnected = false,
            ownedByDesktop = false,
            summaryText = if (!ServerEndpointConfig.isLocalHost) {
                "Đang kết nối tới máy chủ ${initialEp.host}:${initialEp.httpPort}..."
            } else {
                "Đang dò tìm PulseDesk Server trong mạng LAN..."
            }
        )

        thread(isDaemon = true, name = "PulseDesk-BackendBootstrap") {
            bootstrapServerConnection()
        }
    }

    private fun bootstrapServerConnection() {
        try {
            val initialEp = ServerEndpointConfig.current

            // Case 1: Đã có IP máy chủ từ xa (env / properties / saved SQLite)
            if (!ServerEndpointConfig.isLocalHost) {
                if (tryConnectCurrentEndpoint(attempts = 2)) {
                    return
                }
                // Nếu là IP lưu cũ không còn liên lạc được (VD đổi IP DHCP), thử tự dò lại LAN 1 lần
                if (initialEp.source == EndpointSource.SAVED_SETTING) {
                    val discovered = ServerEndpointConfig.discoverLanServer(timeoutMs = 1200L)
                    if (discovered != null) {
                        ServerEndpointConfig.applyEndpoint(
                            host = discovered.host,
                            httpPort = discovered.httpPort,
                            tcpPort = discovered.tcpPort,
                            udpPort = discovered.udpPort,
                            filePort = discovered.filePort,
                            serverName = discovered.serverName,
                            source = EndpointSource.LAN_DISCOVERY,
                            persist = true
                        )
                        if (tryConnectCurrentEndpoint(attempts = 2)) {
                            return
                        }
                    }
                }
                if (!shuttingDown) {
                    val target = ServerEndpointConfig.current
                    _state.value = EmbeddedServerSnapshot(
                        status = BackendStatus.FAILED,
                        isHttpReady = false,
                        isMongoConnected = false,
                        ownedByDesktop = false,
                        summaryText = "Không kết nối được máy chủ ${target.host}:${target.httpPort}",
                        detailMessage = "Kiểm tra máy chủ đã bật, tường lửa mở cổng 8080/8888/8889/8890 hoặc bấm Tìm LAN."
                    )
                }
                return
            }

            // Case 2: Mặc định -> thử tự dò máy chủ trong mạng LAN trước
            val discovered = ServerEndpointConfig.discoverLanServer(timeoutMs = 1200L)
            if (discovered != null) {
                ServerEndpointConfig.applyEndpoint(
                    host = discovered.host,
                    httpPort = discovered.httpPort,
                    tcpPort = discovered.tcpPort,
                    udpPort = discovered.udpPort,
                    filePort = discovered.filePort,
                    serverName = discovered.serverName,
                    source = EndpointSource.LAN_DISCOVERY,
                    persist = false
                )
                if (tryConnectCurrentEndpoint(attempts = 2)) {
                    return
                }
                // Nếu discovery trả về IP nhưng probe bị lỗi -> quay về fallback hợp lệ
                if (ServerEndpointConfig.clientOnlyMode) {
                    if (!shuttingDown) {
                        _state.value = EmbeddedServerSnapshot(
                            status = BackendStatus.FAILED,
                            isHttpReady = false,
                            isMongoConnected = false,
                            ownedByDesktop = false,
                            summaryText = "Không kết nối được máy chủ ${discovered.host}:${discovered.httpPort}",
                            detailMessage = "Đã thấy máy chủ trong LAN nhưng không truy cập được cổng HTTP ${discovered.httpPort} (kiểm tra tường lửa)."
                        )
                    }
                    return
                }
            }

            // Case 3: Chế độ chỉ chạy Client (run-client.sh) -> không tự khởi chạy Backend nhúng
            if (ServerEndpointConfig.clientOnlyMode) {
                if (!shuttingDown) {
                    _state.value = EmbeddedServerSnapshot(
                        status = BackendStatus.FAILED,
                        isHttpReady = false,
                        isMongoConnected = false,
                        ownedByDesktop = false,
                        summaryText = "Chưa tìm thấy PulseDesk Server trong mạng LAN",
                        detailMessage = "Chưa tìm thấy PulseDesk Server trong mạng LAN. Hãy kiểm tra máy chủ hoặc nhập IP máy chủ."
                    )
                }
                return
            }

            // Case 4: Fallback chạy đơn máy (Single-PC) -> kiểm tra localhost hoặc khởi chạy Spring Boot nhúng
            ServerEndpointConfig.applyEndpoint(
                host = "127.0.0.1",
                httpPort = 8080,
                tcpPort = 8888,
                udpPort = 8889,
                filePort = 8890,
                serverName = "PulseDesk Local",
                source = EndpointSource.LOCAL_EMBEDDED,
                persist = false
            )
            if (tryConnectCurrentEndpoint(attempts = 1)) {
                return
            }

            _state.value = EmbeddedServerSnapshot(
                status = BackendStatus.STARTING,
                isHttpReady = false,
                isMongoConnected = false,
                ownedByDesktop = false,
                summaryText = "Đang tự động khởi động Backend Server (8080/8888)..."
            )

            thread(isDaemon = true, name = "EmbeddedPulseDeskServer") {
                try {
                    PulseDeskServerApplication.ensureEmbeddedStarted()
                } catch (t: Throwable) {
                    if (!shuttingDown) {
                        val rootMsg = generateSequence(t) { it.cause }
                            .lastOrNull()?.message ?: t.message ?: "Lỗi khởi động Spring Boot"
                        println("[PulseDesk] Embedded Server failed: $rootMsg")
                        _state.value = EmbeddedServerSnapshot(
                            status = BackendStatus.FAILED,
                            isHttpReady = false,
                            isMongoConnected = false,
                            ownedByDesktop = false,
                            summaryText = "Lỗi khởi động Backend Server",
                            detailMessage = rootMsg
                        )
                    }
                }
            }

            val deadlineMs = System.currentTimeMillis() + 30_000L
            while (!shuttingDown && System.currentTimeMillis() < deadlineMs) {
                if (_state.value.status == BackendStatus.FAILED) {
                    return
                }
                val (up, _) = probeServerHealth()
                if (up) {
                    val (dbOk, dbMsg) = probeDbHealth()
                    updateReadyState(mongoConnected = dbOk, ownedByDesktop = true, dbMessage = dbMsg)
                    if (!dbOk) {
                        startOfflineMonitorLoop()
                    }
                    return
                }
                Thread.sleep(250)
            }

            if (!shuttingDown && _state.value.status == BackendStatus.STARTING) {
                _state.value = EmbeddedServerSnapshot(
                    status = BackendStatus.FAILED,
                    isHttpReady = false,
                    isMongoConnected = false,
                    ownedByDesktop = PulseDeskServerApplication.isEmbeddedRunning(),
                    summaryText = "Backend Server khởi động quá thời gian",
                    detailMessage = "Không nhận được phản hồi từ ${ServerEndpointConfig.serverHealthUrl} sau 30 giây."
                )
            }
        } catch (t: Throwable) {
            if (!shuttingDown) {
                _state.value = EmbeddedServerSnapshot(
                    status = BackendStatus.FAILED,
                    isHttpReady = false,
                    isMongoConnected = false,
                    ownedByDesktop = false,
                    summaryText = "Lỗi kết nối Backend Server",
                    detailMessage = t.message
                )
            }
        }
    }

    private fun tryConnectCurrentEndpoint(attempts: Int): Boolean {
        for (i in 0 until attempts) {
            if (shuttingDown) return false
            val (up, cachedMongo) = probeServerHealth()
            if (up) {
                val (dbOk, dbMsg) = if (cachedMongo) true to null else probeDbHealth()
                updateReadyState(mongoConnected = dbOk, ownedByDesktop = false, dbMessage = dbMsg)
                if (!dbOk) {
                    startOfflineMonitorLoop()
                }
                return true
            }
            if (i + 1 < attempts) {
                Thread.sleep(300)
            }
        }
        return false
    }

    /**
     * Kết nối tới máy chủ từ xa theo IP/tên miền người dùng nhập (không khởi động server nhúng).
     */
    fun connectToRemote(
        rawHost: String,
        httpPort: Int? = null,
        tcpPort: Int? = null,
        persist: Boolean = true
    ) {
        val (cleanHost, parsedHttpPort) = ServerEndpointConfig.normalizeHost(rawHost)
        if (cleanHost.isBlank()) return

        shuttingDown = false
        monitorActive.set(false)
        startedOnce.set(true)

        val currentEp = ServerEndpointConfig.current
        val targetHttpPort = parsedHttpPort ?: httpPort ?: currentEp.httpPort
        val targetTcpPort = tcpPort ?: currentEp.tcpPort

        val updated = ServerEndpointConfig.applyEndpoint(
            host = cleanHost,
            httpPort = targetHttpPort,
            tcpPort = targetTcpPort,
            udpPort = currentEp.udpPort,
            filePort = currentEp.filePort,
            serverName = currentEp.serverName,
            source = EndpointSource.MANUAL_UI,
            persist = persist
        )

        _state.value = EmbeddedServerSnapshot(
            status = BackendStatus.STARTING,
            isHttpReady = false,
            isMongoConnected = false,
            ownedByDesktop = _state.value.ownedByDesktop,
            summaryText = "Đang kết nối tới máy chủ ${updated.host}:${updated.httpPort}..."
        )

        thread(isDaemon = true, name = "PulseDesk-RemoteConnect") {
            val ok = tryConnectCurrentEndpoint(attempts = 2)
            if (!ok && !shuttingDown) {
                _state.value = EmbeddedServerSnapshot(
                    status = BackendStatus.FAILED,
                    isHttpReady = false,
                    isMongoConnected = false,
                    ownedByDesktop = _state.value.ownedByDesktop,
                    summaryText = "Không kết nối được máy chủ ${updated.host}:${updated.httpPort}",
                    detailMessage = "Không thể kết nối tới ${ServerEndpointConfig.serverHealthUrl}. Hãy kiểm tra IP máy chủ và tường lửa."
                )
            }
        }
    }

    /**
     * Chủ động quét lại mạng LAN để tìm PulseDesk Server đang chạy và tự động kết nối.
     */
    fun rediscoverLanAndConnect(onResult: ((ServerEndpoint?) -> Unit)? = null) {
        shuttingDown = false
        monitorActive.set(false)
        startedOnce.set(true)

        _state.value = EmbeddedServerSnapshot(
            status = BackendStatus.STARTING,
            isHttpReady = false,
            isMongoConnected = false,
            ownedByDesktop = _state.value.ownedByDesktop,
            summaryText = "Đang quét tìm PulseDesk Server trong mạng LAN..."
        )

        thread(isDaemon = true, name = "PulseDesk-LanRediscover") {
            val discovered = ServerEndpointConfig.discoverLanServer(timeoutMs = 1500L)
            if (discovered == null) {
                if (!shuttingDown) {
                    _state.value = EmbeddedServerSnapshot(
                        status = BackendStatus.FAILED,
                        isHttpReady = false,
                        isMongoConnected = false,
                        ownedByDesktop = _state.value.ownedByDesktop,
                        summaryText = "Chưa tìm thấy PulseDesk Server trong mạng LAN",
                        detailMessage = "Hãy đảm bảo máy chủ đã chạy ./run-server.sh cùng mạng LAN hoặc nhập IP thủ công."
                    )
                }
                onResult?.invoke(null)
                return@thread
            }

            ServerEndpointConfig.applyEndpoint(
                host = discovered.host,
                httpPort = discovered.httpPort,
                tcpPort = discovered.tcpPort,
                udpPort = discovered.udpPort,
                filePort = discovered.filePort,
                serverName = discovered.serverName,
                source = EndpointSource.LAN_DISCOVERY,
                persist = true
            )

            val ok = tryConnectCurrentEndpoint(attempts = 2)
            if (!ok && !shuttingDown) {
                _state.value = EmbeddedServerSnapshot(
                    status = BackendStatus.FAILED,
                    isHttpReady = false,
                    isMongoConnected = false,
                    ownedByDesktop = _state.value.ownedByDesktop,
                    summaryText = "Đã thấy ${discovered.host} nhưng kết nối HTTP thất bại",
                    detailMessage = "Kiểm tra tường lửa máy chủ đã mở cổng ${discovered.httpPort}/tcp chưa."
                )
            }
            onResult?.invoke(if (ok) ServerEndpointConfig.current else null)
        }
    }

    suspend fun awaitHttpReady(timeoutMs: Long = 12_000L): Boolean = withContext(Dispatchers.IO) {
        if (_state.value.isHttpReady) return@withContext true
        if (_state.value.status == BackendStatus.FAILED) return@withContext false

        val deadline = System.currentTimeMillis() + timeoutMs
        while (!shuttingDown && System.currentTimeMillis() < deadline) {
            val snap = _state.value
            if (snap.isHttpReady) return@withContext true
            if (snap.status == BackendStatus.FAILED) return@withContext false
            delay(150)
        }

        val (up, _) = probeServerHealth()
        if (up && !_state.value.isHttpReady) {
            val (dbOk, dbMsg) = probeDbHealth()
            updateReadyState(mongoConnected = dbOk, ownedByDesktop = PulseDeskServerApplication.isEmbeddedRunning(), dbMessage = dbMsg)
            if (!dbOk) startOfflineMonitorLoop()
        }
        _state.value.isHttpReady
    }

    suspend fun recheckMongoNow(): EmbeddedServerSnapshot = withContext(Dispatchers.IO) {
        if (_state.value.status == BackendStatus.FAILED) {
            retryStart()
            return@withContext _state.value
        }
        val (up, _) = probeServerHealth()
        if (!up) {
            retryStart()
            return@withContext _state.value
        }
        val (dbOk, dbMsg) = probeDbHealth()
        updateReadyState(
            mongoConnected = dbOk,
            ownedByDesktop = _state.value.ownedByDesktop,
            dbMessage = dbMsg
        )
        if (!dbOk) {
            startOfflineMonitorLoop()
        }
        _state.value
    }

    fun markDbOffline(detail: String?) {
        val current = _state.value
        if (current.status == BackendStatus.FAILED) return
        val ep = ServerEndpointConfig.current
        _state.value = EmbeddedServerSnapshot(
            status = BackendStatus.READY_DB_OFFLINE,
            isHttpReady = true,
            isMongoConnected = false,
            ownedByDesktop = current.ownedByDesktop,
            summaryText = "Đã kết nối máy chủ ${ep.host}:${ep.httpPort} • Chờ MongoDB Atlas",
            detailMessage = detail
        )
        startOfflineMonitorLoop()
    }

    fun retryStart() {
        val current = _state.value
        if (current.status == BackendStatus.FAILED || !current.isHttpReady) {
            startedOnce.set(false)
            startIfNeeded()
        }
    }

    fun shutdownIfOwned() {
        shuttingDown = true
        monitorActive.set(false)
        if (_state.value.ownedByDesktop || PulseDeskServerApplication.isEmbeddedRunning()) {
            try {
                PulseDeskServerApplication.stopEmbedded()
            } catch (_: Exception) {}
        }
    }

    private fun updateReadyState(mongoConnected: Boolean, ownedByDesktop: Boolean, dbMessage: String? = null) {
        val ep = ServerEndpointConfig.current
        _state.value = if (mongoConnected) {
            EmbeddedServerSnapshot(
                status = BackendStatus.READY_CLOUD,
                isHttpReady = true,
                isMongoConnected = true,
                ownedByDesktop = ownedByDesktop,
                summaryText = "Đã kết nối máy chủ ${ep.host}:${ep.httpPort} • MongoDB Atlas",
                detailMessage = dbMessage
            )
        } else {
            EmbeddedServerSnapshot(
                status = BackendStatus.READY_DB_OFFLINE,
                isHttpReady = true,
                isMongoConnected = false,
                ownedByDesktop = ownedByDesktop,
                summaryText = "Đã kết nối máy chủ ${ep.host}:${ep.httpPort} • Chờ MongoDB Atlas",
                detailMessage = dbMessage
            )
        }
    }

    private fun startOfflineMonitorLoop() {
        if (!monitorActive.compareAndSet(false, true)) return
        thread(isDaemon = true, name = "PulseDesk-MongoHealthMonitor") {
            try {
                while (!shuttingDown) {
                    val snap = _state.value
                    if (!snap.isHttpReady || snap.isMongoConnected) {
                        break
                    }
                    // Ngủ 10 giây chia nhỏ theo từng giây để phản hồi tắt app ngay lập tức
                    for (step in 0 until 10) {
                        if (shuttingDown || _state.value.isMongoConnected) return@thread
                        Thread.sleep(1000)
                    }
                    val (httpUp, _) = probeServerHealth()
                    if (!httpUp) {
                        break
                    }
                    val (dbOk, dbMsg) = probeDbHealth()
                    updateReadyState(
                        mongoConnected = dbOk,
                        ownedByDesktop = _state.value.ownedByDesktop,
                        dbMessage = dbMsg
                    )
                    if (dbOk) {
                        break
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                monitorActive.set(false)
            }
        }
    }

    private fun probeServerHealth(): Pair<Boolean, Boolean> {
        return try {
            val req = HttpRequest.newBuilder()
                .uri(URI.create(ServerEndpointConfig.serverHealthUrl))
                .timeout(Duration.ofMillis(1200))
                .GET()
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() == 200) {
                val json = runCatching { JSONObject(res.body()) }.getOrNull()
                if (json != null) {
                    val ep = ServerEndpointConfig.current
                    val httpPort = json.optInt("httpPort", ep.httpPort).takeIf { it in 1..65535 } ?: ep.httpPort
                    val tcpPort = json.optInt("tcpPort", ep.tcpPort).takeIf { it in 1..65535 } ?: ep.tcpPort
                    val udpPort = json.optInt("udpPort", ep.udpPort).takeIf { it in 1..65535 } ?: ep.udpPort
                    val filePort = json.optInt("filePort", ep.filePort).takeIf { it in 1..65535 } ?: ep.filePort
                    if (httpPort != ep.httpPort || tcpPort != ep.tcpPort || udpPort != ep.udpPort || filePort != ep.filePort) {
                        ServerEndpointConfig.applyEndpoint(
                            host = ep.host,
                            httpPort = httpPort,
                            tcpPort = tcpPort,
                            udpPort = udpPort,
                            filePort = filePort,
                            serverName = ep.serverName,
                            source = ep.source,
                            persist = false
                        )
                    }
                }
                val mongoOk = json?.optBoolean("mongoConnected", false) ?: false
                true to mongoOk
            } else {
                false to false
            }
        } catch (_: Exception) {
            false to false
        }
    }

    private fun probeDbHealth(): Pair<Boolean, String?> {
        return try {
            val req = HttpRequest.newBuilder()
                .uri(URI.create(ServerEndpointConfig.dbHealthUrl))
                .timeout(Duration.ofMillis(4500))
                .GET()
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            val json = runCatching { JSONObject(res.body()) }.getOrNull()
            val ok = json?.optBoolean("success", res.statusCode() == 200) ?: (res.statusCode() == 200)
            val msg = json?.optString("message", "")?.ifBlank { null }
            ok to msg
        } catch (e: Exception) {
            false to e.message
        }
    }
}
