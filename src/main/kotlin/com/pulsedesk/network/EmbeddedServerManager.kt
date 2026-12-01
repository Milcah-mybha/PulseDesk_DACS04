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
    val summaryText: String = "Đang tự động khởi động Backend Server (8080/8888)...",
    val detailMessage: String? = null
)

/**
 * Điều phối khởi động tự động, theo dõi trạng thái sẵn sàng và đóng an toàn Spring Boot Backend Server nhúng
 * cùng vòng đời với ứng dụng Desktop.
 */
object EmbeddedServerManager {
    private const val SERVER_HEALTH_URL = "http://127.0.0.1:8080/api/health/server"
    private const val DB_HEALTH_URL = "http://127.0.0.1:8080/api/health/db"

    private val startedOnce = AtomicBoolean(false)
    private val monitorActive = AtomicBoolean(false)

    @Volatile
    private var shuttingDown = false

    private val _state = MutableStateFlow(EmbeddedServerSnapshot())
    val state: StateFlow<EmbeddedServerSnapshot> = _state.asStateFlow()

    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(700))
        .build()

    fun startIfNeeded() {
        if (!startedOnce.compareAndSet(false, true)) return
        shuttingDown = false
        _state.value = EmbeddedServerSnapshot(
            status = BackendStatus.STARTING,
            isHttpReady = false,
            isMongoConnected = false,
            ownedByDesktop = false,
            summaryText = "Đang tự động khởi động Backend Server (8080/8888)..."
        )

        thread(isDaemon = true, name = "PulseDesk-BackendBootstrap") {
            try {
                val (alreadyUp, cachedMongo) = probeServerHealth()
                if (alreadyUp) {
                    val (dbOk, dbMsg) = if (cachedMongo) true to null else probeDbHealth()
                    updateReadyState(mongoConnected = dbOk, ownedByDesktop = false, dbMessage = dbMsg)
                    if (!dbOk) {
                        startOfflineMonitorLoop()
                    }
                    return@thread
                }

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
                        return@thread
                    }
                    val (up, _) = probeServerHealth()
                    if (up) {
                        val (dbOk, dbMsg) = probeDbHealth()
                        updateReadyState(mongoConnected = dbOk, ownedByDesktop = true, dbMessage = dbMsg)
                        if (!dbOk) {
                            startOfflineMonitorLoop()
                        }
                        return@thread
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
                        detailMessage = "Không nhận được phản hồi từ http://127.0.0.1:8080/api/health/server sau 30 giây."
                    )
                }
            } catch (t: Throwable) {
                if (!shuttingDown) {
                    _state.value = EmbeddedServerSnapshot(
                        status = BackendStatus.FAILED,
                        isHttpReady = false,
                        isMongoConnected = false,
                        ownedByDesktop = false,
                        summaryText = "Lỗi khởi động Backend Server",
                        detailMessage = t.message
                    )
                }
            }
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
        _state.value = EmbeddedServerSnapshot(
            status = BackendStatus.READY_DB_OFFLINE,
            isHttpReady = true,
            isMongoConnected = false,
            ownedByDesktop = current.ownedByDesktop,
            summaryText = "Server đã tự chạy (8080/8888) • Chờ MongoDB Atlas",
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
        _state.value = if (mongoConnected) {
            EmbeddedServerSnapshot(
                status = BackendStatus.READY_CLOUD,
                isHttpReady = true,
                isMongoConnected = true,
                ownedByDesktop = ownedByDesktop,
                summaryText = "Backend Server Sẵn sàng (8080/8888) • MongoDB Atlas",
                detailMessage = dbMessage
            )
        } else {
            EmbeddedServerSnapshot(
                status = BackendStatus.READY_DB_OFFLINE,
                isHttpReady = true,
                isMongoConnected = false,
                ownedByDesktop = ownedByDesktop,
                summaryText = "Server đã tự chạy (8080/8888) • Chờ MongoDB Atlas",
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
                .uri(URI.create(SERVER_HEALTH_URL))
                .timeout(Duration.ofMillis(700))
                .GET()
                .build()
            val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
            if (res.statusCode() == 200) {
                val json = runCatching { JSONObject(res.body()) }.getOrNull()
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
                .uri(URI.create(DB_HEALTH_URL))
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
