package com.pulsedesk.network

import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * UDP Heartbeat Client gửi gói tin hiện diện nhị phân 91 bytes bảo mật cao lên PulseDesk Server (Cổng 8889):
 * - Tần suất: 5 giây/lần.
 * - Chuẩn Protocol v2: Magic (4B) + Ver (1B) + Type (1B) + Seq (4B) + Time (8B) + User (32B) + Status (1B) + CRC32 (8B) + HMAC-SHA256 Token (32B).
 * - Chống UDP Spoofing (giả mạo IP/danh tính) và chống Tampering (chỉnh sửa gói tin) tuyệt đối.
 * - Kiểm tra tính toàn vẹn gói ACK phản hồi từ Server.
 */
object PulseUdpHeartbeatClient {

    private const val SERVER_HOST = "127.0.0.1"
    private const val SERVER_PORT = 8889
    private const val PACKET_SIZE_V2 = 91

    private val sequenceCounter = AtomicInteger(1)
    private var heartbeatJob: Job? = null
    private var isRunning = false

    private val MAGIC = byteArrayOf('P'.code.toByte(), 'D'.code.toByte(), 'S'.code.toByte(), 'K'.code.toByte())
    private const val VERSION_V2: Byte = 0x02
    private const val TYPE_HEARTBEAT: Byte = 0x01
    private const val STATUS_ONLINE: Byte = 0x01

    private val UDP_SECRET = "PulseDesk-Secure-UDP-Key-2026!".toByteArray(StandardCharsets.UTF_8)

    /**
     * Bắt đầu gửi nhịp tim định kỳ trong coroutine background.
     */
    fun startHeartbeat(userId: String) {
        if (isRunning) return
        isRunning = true

        heartbeatJob = CoroutineScope(Dispatchers.IO).launch {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                socket.soTimeout = 2500
                val serverAddress = InetAddress.getByName(SERVER_HOST)

                while (isActive && isRunning) {
                    try {
                        val seq = sequenceCounter.getAndIncrement()
                        val packetBytes = buildSecurePresencePacket(
                            type = TYPE_HEARTBEAT,
                            sequence = seq,
                            userId = userId,
                            status = STATUS_ONLINE
                        )

                        val sendPacket = DatagramPacket(packetBytes, packetBytes.size, serverAddress, SERVER_PORT)
                        socket.send(sendPacket)

                        // Chờ nhận gói tin ACK 91 bytes xác nhận từ Server
                        val receiveBuffer = ByteArray(128)
                        val ackPacket = DatagramPacket(receiveBuffer, receiveBuffer.size)
                        socket.receive(ackPacket)

                        if (ackPacket.length >= PACKET_SIZE_V2) {
                            val isValidAck = verifyAckPacket(ackPacket.data, ackPacket.length)
                            if (isValidAck) {
                                // println("[UDP-Heartbeat] Nhận ACK v2 hợp lệ từ Server cho Seq $seq")
                            }
                        }
                    } catch (_: Exception) {
                        // UDP timeout hoặc mất gói nhẹ không làm crash ứng dụng
                    }

                    delay(5000) // Nhịp 5 giây/lần
                }
            } catch (e: Exception) {
                println("[UDP-Heartbeat] Lỗi Socket: ${e.message}")
            } finally {
                socket?.close()
                isRunning = false
            }
        }
    }

    /**
     * Dừng luồng gửi Heartbeat khi đăng xuất hoặc tắt app.
     */
    fun stopHeartbeat() {
        isRunning = false
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    /**
     * Đóng gói mảng byte nhị phân 91 bytes chuẩn giao thức PulseDesk v2 kèm HMAC-SHA256 Token.
     */
    private fun buildSecurePresencePacket(type: Byte, sequence: Int, userId: String, status: Byte): ByteArray {
        val buffer = ByteBuffer.allocate(PACKET_SIZE_V2)
        buffer.put(MAGIC)
        buffer.put(VERSION_V2)
        buffer.put(type)
        buffer.putInt(sequence)
        buffer.putLong(System.currentTimeMillis())

        val userBytes = userId.toByteArray(StandardCharsets.UTF_8)
        val paddedUser = ByteArray(32)
        System.arraycopy(userBytes, 0, paddedUser, 0, minOf(userBytes.size, 32))
        buffer.put(paddedUser)

        buffer.put(status)

        // 1. Tính CRC32 Checksum trên 51 bytes đầu
        val crc = CRC32()
        crc.update(buffer.array(), 0, 51)
        val checksum = crc.value
        buffer.putLong(checksum)

        // 2. Tính HMAC-SHA256 Token trên 59 bytes đầu
        val hmacToken = computeHmacSha256(buffer.array(), 0, 59, UDP_SECRET)
        buffer.put(hmacToken)

        return buffer.array()
    }

    private fun verifyAckPacket(data: ByteArray, length: Int): Boolean {
        if (length < PACKET_SIZE_V2) return false
        val buffer = ByteBuffer.wrap(data, 0, length)
        val magic = ByteArray(4)
        buffer.get(magic)
        if (!magic.contentEquals(MAGIC)) return false

        val ver = buffer.get()
        if (ver != VERSION_V2) return false

        // Kiểm tra CRC32
        val crc = CRC32()
        crc.update(data, 0, 51)
        val expectedCrc = crc.value

        buffer.position(51)
        val receivedCrc = buffer.long
        if (expectedCrc != receivedCrc) return false

        // Kiểm tra HMAC-SHA256 Token
        val receivedHmac = ByteArray(32)
        buffer.get(receivedHmac)
        val expectedHmac = computeHmacSha256(data, 0, 59, UDP_SECRET)
        return MessageDigest.isEqual(receivedHmac, expectedHmac)
    }

    private fun computeHmacSha256(data: ByteArray, offset: Int, length: Int, key: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(data, offset, length)
        return mac.doFinal()
    }
}
