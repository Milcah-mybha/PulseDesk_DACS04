package com.pulsedesk

import com.pulsedesk.network.EndpointSource
import com.pulsedesk.network.FileTransferManager
import com.pulsedesk.network.ServerEndpointConfig
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ServerEndpointConfigTest {

    @AfterTest
    fun resetEndpoint() {
        ServerEndpointConfig.applyEndpoint(
            host = "127.0.0.1",
            httpPort = 8080,
            tcpPort = 8888,
            udpPort = 8889,
            filePort = 8890,
            serverName = "PulseDesk",
            source = EndpointSource.LOCAL_EMBEDDED,
            persist = false
        )
    }

    @Test
    fun normalizeHostHandlesRawIpUrlAndPort() {
        assertEquals("192.168.1.50" to null, ServerEndpointConfig.normalizeHost("192.168.1.50"))
        assertEquals("192.168.1.50" to 8080, ServerEndpointConfig.normalizeHost("http://192.168.1.50:8080/"))
        assertEquals("api.pulsedesk.local" to 9000, ServerEndpointConfig.normalizeHost("https://api.pulsedesk.local:9000/api"))
        assertEquals("pulsedesk-srv" to null, ServerEndpointConfig.normalizeHost("  pulsedesk-srv  "))
        assertEquals("::1" to 8080, ServerEndpointConfig.normalizeHost("[::1]:8080"))
    }

    @Test
    fun parseDiscoveryResponseExtractsAllPortsAndName() {
        val parsed = ServerEndpointConfig.parseDiscoveryResponse(
            "PULSEDESK_SERVER_V1|8080|8888|8889|8890|PulseDesk-Office",
            "192.168.1.25"
        )
        assertNotNull(parsed)
        assertEquals("192.168.1.25", parsed.host)
        assertEquals(8080, parsed.httpPort)
        assertEquals(8888, parsed.tcpPort)
        assertEquals(8889, parsed.udpPort)
        assertEquals(8890, parsed.filePort)
        assertEquals("PulseDesk-Office", parsed.serverName)
        assertEquals(EndpointSource.LAN_DISCOVERY, parsed.source)

        assertNull(ServerEndpointConfig.parseDiscoveryResponse("INVALID|8080|8888|8889|8890", "192.168.1.25"))
        assertNull(ServerEndpointConfig.parseDiscoveryResponse("PULSEDESK_SERVER_V1|bad|8888|8889|8890", "192.168.1.25"))
    }

    @Test
    fun applyEndpointUpdatesAllDerivedUrlsAndFileTransferTarget() {
        ServerEndpointConfig.applyEndpoint(
            host = "http://10.0.0.12:8085/",
            tcpPort = 9888,
            udpPort = 9889,
            filePort = 9890,
            serverName = "Office-Server",
            source = EndpointSource.MANUAL_UI,
            persist = false
        )

        assertEquals("http://10.0.0.12:8085", ServerEndpointConfig.httpOrigin)
        assertEquals("http://10.0.0.12:8085/api", ServerEndpointConfig.apiRoot)
        assertEquals("http://10.0.0.12:8085/api/auth", ServerEndpointConfig.authBaseUrl)
        assertEquals("http://10.0.0.12:8085/api/health/server", ServerEndpointConfig.serverHealthUrl)
        assertEquals("http://10.0.0.12:8085/api/health/db", ServerEndpointConfig.dbHealthUrl)
        assertEquals("10.0.0.12", FileTransferManager.serverHost)
        assertEquals(9890, FileTransferManager.serverPort)
    }
}
