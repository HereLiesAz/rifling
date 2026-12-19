package com.azzahid.jezail.core.api

import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Certificate
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.Extensions
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date

/** A loaded bridge certificate: the key store the server uses, and the SHA-256 fingerprint a person can check it against. */
class TlsMaterial(val keyStore: KeyStore, val alias: String, val password: CharArray, val sha256: String)

/**
 * The bridge's own TLS identity. When the bridge is reachable from the network it speaks HTTPS with a certificate that is made on this
 * device, for this installation, and that exists nowhere else: a fresh P-256 key, self-signed, kept in a PKCS#12 file in the app's
 * private storage. Nobody can have the same one, and the key never leaves the device.
 *
 * A self-signed certificate is not trusted by browsers: the first visit shows a warning. The person checks the SHA-256 fingerprint the
 * app shows against the one the browser shows (or gives it to curl as `--pinnedpubkey`/`--cacert`), and from then on the connection is
 * encrypted and tied to this device. The certificate is replaced, with a new fingerprint, only when it is about to expire or cannot be read.
 */
object BridgeTls {
    private const val ALIAS = "rifling-bridge"
    private const val FILE = "bridge-tls.p12"
    private const val VALID_DAYS = 3 * 365L
    private const val RENEW_BEFORE_DAYS = 30L
    private const val DAY_MILLIS = 24L * 60 * 60 * 1000

    /**
     * Load the certificate in [dir], or make one. [password] protects the key store file: the caller keeps it with the app's private data.
     * [now] is injectable for tests. Returns a replaced identity when the old one is missing, unreadable or close to expiry.
     */
    fun ensure(dir: File, password: CharArray, now: () -> Long = System::currentTimeMillis): TlsMaterial {
        dir.mkdirs()
        val file = File(dir, FILE)
        load(file, password, now())?.let { return it }
        val material = generate(password, now())
        val tmp = File(dir, "$FILE.tmp")
        tmp.outputStream().use { material.keyStore.store(it, password) }
        check(tmp.renameTo(file) || run { file.delete(); tmp.renameTo(file) }) { "Could not save the bridge certificate" }
        return material
    }

    private fun load(file: File, password: CharArray, now: Long): TlsMaterial? = try {
        if (!file.isFile) null else {
            val ks = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password) } }
            val cert = ks.getCertificate(ALIAS) as? X509Certificate
            if (cert == null || !ks.isKeyEntry(ALIAS) || cert.notAfter.time - now < RENEW_BEFORE_DAYS * DAY_MILLIS || cert.notBefore.time > now) null
            else TlsMaterial(ks, ALIAS, password, fingerprint(cert))
        }
    } catch (_: Exception) {
        null
    }

    private fun generate(password: CharArray, now: Long): TlsMaterial {
        val random = SecureRandom()
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
        val name = X500Name("CN=Rifling bridge")
        val sigAlg = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
        val serial = BigInteger(127, random).add(BigInteger.ONE)

        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(serial))
            setIssuer(name)
            setSubject(name)
            // Backdated a day so a phone whose clock is slightly behind the device still accepts it.
            setStartDate(Time(Date(now - DAY_MILLIS)))
            setEndDate(Time(Date(now + VALID_DAYS * DAY_MILLIS)))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
            setSignature(sigAlg)
            setExtensions(
                Extensions(
                    arrayOf(
                        Extension(Extension.basicConstraints, true, BasicConstraints(false).encoded),
                        Extension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature).encoded),
                        Extension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth).encoded),
                        // Names a browser may ask for on this device's own address; other addresses show the same self-signed warning.
                        Extension(
                            Extension.subjectAlternativeName, false,
                            GeneralNames(
                                arrayOf(
                                    GeneralName(GeneralName.dNSName, "localhost"),
                                    GeneralName(GeneralName.iPAddress, "127.0.0.1"),
                                    GeneralName(GeneralName.iPAddress, "::1"),
                                )
                            ).encoded
                        ),
                    )
                )
            )
        }.generateTBSCertificate()

        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(pair.private, random)
            update(tbs.getEncoded(ASN1Encoding.DER))
        }.sign()
        val parts = ASN1EncodableVector().apply { add(tbs); add(sigAlg); add(DERBitString(signature)) }
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(Certificate.getInstance(DERSequence(parts)).getEncoded(ASN1Encoding.DER))) as X509Certificate
        cert.verify(pair.public)

        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(ALIAS, pair.private, password, arrayOf(cert))
        }
        return TlsMaterial(ks, ALIAS, password, fingerprint(cert))
    }

    /** SHA-256 of the DER certificate, as `AB:CD:…` (the form browsers and `openssl x509 -fingerprint` print). */
    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    /** A random key-store password for the caller to keep in the app's private data. */
    fun newPassword(): CharArray {
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }.toCharArray()
    }
}
