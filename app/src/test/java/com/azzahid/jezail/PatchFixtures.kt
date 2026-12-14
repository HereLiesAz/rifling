package com.azzahid.jezail

import com.azzahid.jezail.features.managers.SigningConfig
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Shared fixtures for patch tests: an APK-shaped zip and a throwaway signing identity built without a certificate library. */
internal object PatchFixtures {
    fun dex(): ByteArray {
        val data = ByteArray(152)
        "dex\n035\u0000".toByteArray().copyInto(data)
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(32, 152)
        for (i in 112 until 152) data[i] = (i % 7).toByte()
        return data
    }

    fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    val arsc = ByteArray(1000) { 3 }
    val lib = ByteArray(5000) { 5 }
    val asset = "hello assets".toByteArray()
    val manifest = byteArrayOf(3, 0, 8, 0, 1, 2, 3, 4)

    /** An APK-shaped zip with stored and deflated entries and leftover signature files. */
    fun apk(dir: File, name: String = "app.apk"): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(n: String, data: ByteArray, stored: Boolean) {
                val e = ZipEntry(n)
                if (stored) {
                    e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    e.crc = CRC32().apply { update(data) }.value
                }
                zip.putNextEntry(e); zip.write(data); zip.closeEntry()
            }
            put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n".toByteArray(), false)
            put("META-INF/CERT.SF", "Signature-Version: 1.0\n".toByteArray(), false)
            put("AndroidManifest.xml", manifest, false)
            put("classes.dex", dex(), false)
            put("resources.arsc", arsc, true)
            put("lib/arm64-v8a/libx.so", lib, true)
            put("assets/a.txt", asset, false)
        }
        return file
    }

    fun readEntry(file: File, name: String): ByteArray? = ZipFile(file).use { z -> z.getEntry(name)?.let { z.getInputStream(it).readBytes() } }
    fun names(file: File): List<String> = ZipFile(file).use { z -> z.entries().toList().map { it.name } }

    fun der(tag: Int, content: ByteArray): ByteArray {
        val len = content.size
        val header = when {
            len < 128 -> byteArrayOf(tag.toByte(), len.toByte())
            len < 256 -> byteArrayOf(tag.toByte(), 0x81.toByte(), len.toByte())
            else -> byteArrayOf(tag.toByte(), 0x82.toByte(), (len shr 8).toByte(), len.toByte())
        }
        return header + content
    }

    fun seq(vararg parts: ByteArray) = der(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })

    /** A minimal self-signed RSA certificate built by hand, so tests need no certificate library. */
    fun testIdentity(cn: String = "Rifling Test"): SigningConfig {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val sigAlg = seq(der(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)), der(0x05, ByteArray(0)))
        val name = seq(der(0x31, seq(der(0x06, byteArrayOf(0x55, 0x04, 0x03)), der(0x0C, cn.toByteArray()))))
        val validity = seq(der(0x17, "100101000000Z".toByteArray()), der(0x17, "491231235959Z".toByteArray()))
        val tbs = seq(
            der(0xA0, der(0x02, byteArrayOf(2))), der(0x02, BigInteger.valueOf(1).toByteArray()),
            sigAlg, name, validity, name, kp.public.encoded
        )
        val signature = Signature.getInstance("SHA256withRSA").apply { initSign(kp.private); update(tbs) }.sign()
        val cert = seq(tbs, sigAlg, der(0x03, byteArrayOf(0) + signature))
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()) as X509Certificate
        return SigningConfig(kp.private as PrivateKey, listOf(certificate))
    }

}
