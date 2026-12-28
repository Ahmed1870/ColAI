package me.gomaaintelligence.browser.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ImportedExitTest {

    private fun key(byte: Int): String =
        Base64.getEncoder().encodeToString(ByteArray(32) { byte.toByte() })

    private fun validWireGuard(
        privateKey: String = key(1),
        publicKey: String = key(2),
        extraInterface: String = "",
        extraPeer: String = ""
    ): String = """
        [Interface]
        PrivateKey = $privateKey
        Address = 10.0.0.2/32
        DNS = 1.1.1.1
        $extraInterface
        [Peer]
        PublicKey = $publicKey
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = vpn.example.com:51820
        PersistentKeepalive = 25
        $extraPeer
    """.trimIndent()

    @Test
    fun validWireGuardParses() {
        val result = ImportedExitParser.parse(validWireGuard(), "سيرفري", "de")
        assertTrue(result is ImportResult.Ok)
        val exit = (result as ImportResult.Ok).exit as ImportedExit.WireGuard
        assertEquals("DE", exit.declaredCountry)
        assertEquals("vpn.example.com", exit.endpointHost)
        assertEquals(51820, exit.endpointPort)
        assertEquals(listOf("0.0.0.0/0", "::/0"), exit.allowedIps)
        assertFalse(exit.toString().contains(key(1)))
    }

    @Test
    fun wireGuardRejectsShellHooksAndBadKeys() {
        val hook = ImportedExitParser.parse(
            validWireGuard(extraInterface = "PostUp = rm -rf /"), "x", "DE"
        )
        assertTrue(hook is ImportResult.Rejected)

        val sameKeys = ImportedExitParser.parse(
            validWireGuard(privateKey = key(7), publicKey = key(7)), "x", "DE"
        )
        assertTrue(sameKeys is ImportResult.Rejected)

        val hexKey = ImportedExitParser.parse(
            validWireGuard(privateKey = "a".repeat(64)), "x", "DE"
        )
        assertTrue(hexKey is ImportResult.Rejected)

        val noEndpoint = ImportedExitParser.parse(
            validWireGuard().replace("Endpoint = vpn.example.com:51820", ""), "x", "DE"
        )
        assertTrue(noEndpoint is ImportResult.Rejected)

        val duplicate = ImportedExitParser.parse(
            validWireGuard(extraPeer = "Endpoint = other.example.com:51820"), "x", "DE"
        )
        assertTrue(duplicate is ImportResult.Rejected)
    }

    @Test
    fun socks5hParsesAndSocks5RejectedForDnsLeak() {
        val ok = ImportedExitParser.parse(
            "socks5h://user:p%40ss@proxy.example.com:1080", "بروكسي", "NL"
        )
        assertTrue(ok is ImportResult.Ok)
        val exit = (ok as ImportResult.Ok).exit as ImportedExit.Socks5
        assertEquals("p@ss", exit.password)
        assertTrue(exit.remoteDns)
        assertFalse(exit.toString().contains("p@ss"))

        val leak = ImportedExitParser.parse(
            "socks5://user:pass@proxy.example.com:1080", "بروكسي", "NL"
        )
        assertTrue(leak is ImportResult.Rejected)

        val path = ImportedExitParser.parse(
            "socks5h://proxy.example.com:1080/path", "بروكسي", "NL"
        )
        assertTrue(path is ImportResult.Rejected)

        val noPort = ImportedExitParser.parse(
            "socks5h://proxy.example.com", "بروكسي", "NL"
        )
        assertTrue(noPort is ImportResult.Rejected)
    }

    @Test
    fun singBoxConfigRoutesByAuthUserAndRejectsRest() {
        val exit = (ImportedExitParser.parse(validWireGuard(), "سيرفري", "DE")
            as ImportResult.Ok).exit
        val config = SingBoxConfig.build(exit, 18082, "imported-de", "local-secret")
        assertTrue(config.contains("\"type\": \"wireguard\""))
        assertTrue(config.contains("\"auth_user\": [\"imported-de\"]"))
        assertTrue(config.contains("\"final\": \"block\""))
        assertTrue(config.contains("\"listen\": \"127.0.0.1\""))
        // Config is for the engine only; it carries the private key by design.
        assertTrue(config.contains(key(1)))
    }

    @Test
    fun badNameOrCountryRejected() {
        assertTrue(
            ImportedExitParser.parse(validWireGuard(), "  ", "DE")
                is ImportResult.Rejected
        )
        assertTrue(
            ImportedExitParser.parse(validWireGuard(), "x", "DEU")
                is ImportResult.Rejected
        )
        assertTrue(
            ImportedExitParser.parse("hello", "x", "DE") is ImportResult.Rejected
        )
    }
}
