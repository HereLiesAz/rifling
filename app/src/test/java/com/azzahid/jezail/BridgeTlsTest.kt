package com.azzahid.jezail

import com.azzahid.jezail.core.api.BridgeTls
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.SSLHandshakeException

/** The bridge's own certificate: made per installation, reused, renewed, and good for a real TLS handshake. */
class BridgeTlsTest {
    private lateinit var dir: File
    private val pw = "test-password".toCharArray()
    private var now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Before fun setUp() { dir = Files.createTempDirectory("tls").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun `a certificate is made once and then reused`() {
        val a = BridgeTls.ensure(dir, pw) { now }
        val b = BridgeTls.ensure(dir, pw) { now + day }
        assertEquals(a.sha256, b.sha256)
        assertTrue(File(dir, "bridge-tls.p12").isFile)
    }

    @Test fun `two installations never share a certificate`() {
        val other = Files.createTempDirectory("tls2").toFile()
        try {
            assertNotEquals(BridgeTls.ensure(dir, pw) { now }.sha256, BridgeTls.ensure(other, pw) { now }.sha256)
        } finally { other.deleteRecursively() }
    }

    @Test fun `the certificate is self-signed P-256, a server certificate, and names this device's loopback`() {
        val m = BridgeTls.ensure(dir, pw) { now }
        val cert = m.keyStore.getCertificate(m.alias) as X509Certificate
        cert.verify(cert.publicKey)
        assertEquals("EC", cert.publicKey.algorithm)
        assertEquals(-1, cert.basicConstraints)
        assertTrue(cert.extendedKeyUsage.contains("1.3.6.1.5.5.7.3.1"))
        val names = cert.subjectAlternativeNames.map { it[1].toString() }
        assertTrue(names.containsAll(listOf("localhost", "127.0.0.1")))
        assertTrue(cert.notBefore.time < now)
        assertTrue(cert.notAfter.time > now + 365 * day)
        assertTrue(Regex("^([0-9A-F]{2}:){31}[0-9A-F]{2}$").matches(m.sha256))
    }

    @Test fun `a certificate close to expiry is replaced`() {
        val a = BridgeTls.ensure(dir, pw) { now }
        val b = BridgeTls.ensure(dir, pw) { now + 3 * 365 * day - 10 * day }
        assertNotEquals(a.sha256, b.sha256)
    }

    @Test fun `an unreadable file or a wrong password is replaced, not trusted`() {
        val a = BridgeTls.ensure(dir, pw) { now }
        val b = BridgeTls.ensure(dir, "another".toCharArray()) { now }
        assertNotEquals(a.sha256, b.sha256)
        File(dir, "bridge-tls.p12").writeText("garbage")
        assertNotEquals(b.sha256, BridgeTls.ensure(dir, pw) { now }.sha256)
    }

    @Test fun `the passwords are random and long`() {
        val a = String(BridgeTls.newPassword()); val b = String(BridgeTls.newPassword())
        assertNotEquals(a, b)
        assertEquals(48, a.length)
    }

    @Test fun `a client that trusts the fingerprinted certificate completes a handshake and one that does not is refused`() {
        val m = BridgeTls.ensure(dir, pw) { now }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(m.keyStore, m.password) }
        val server = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        val https = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        https.httpsConfigurator = HttpsConfigurator(server)
        https.createContext("/") { ex -> ex.sendResponseHeaders(200, 2); ex.responseBody.use { it.write("ok".toByteArray()) } }
        https.start()
        try {
            val url = java.net.URL("https://localhost:${https.address.port}/")
            // Trusting exactly this certificate works.
            val trust = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("b", m.keyStore.getCertificate(m.alias)) }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
            val client = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
            val ok = url.openConnection() as HttpsURLConnection
            ok.sslSocketFactory = client.socketFactory
            assertEquals("ok", ok.inputStream.bufferedReader().readText())
            // The default trust store does not know it: the connection is refused.
            val strict = url.openConnection() as HttpsURLConnection
            var refused = false
            try { strict.inputStream.close() } catch (_: SSLHandshakeException) { refused = true }
            assertTrue("an untrusting client must be refused", refused)
        } finally { https.stop(0) }
        assertFalse(m.sha256.isEmpty())
    }
}
