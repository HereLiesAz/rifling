package com.azzahid.jezail.features.managers

import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Rewrites an APK so Android will install it. A merged or edited archive often leaves `resources.arsc` and the native libraries
 * compressed, and a compressed `resources.arsc` (target SDK 30 and up) or a compressed `.so` in an app that does not extract its
 * libraries is refused at install time. So here `resources.arsc` and every `.so` under `lib/` are stored uncompressed, stored entries start on
 * a 4-byte boundary (16384 for `.so`, which Android maps straight from the file), the old signature files are dropped because they
 * cannot be valid for a changed archive, and timestamps are fixed so the same input gives the same bytes.
 */
internal object ApkArchive {
    private const val ZIP_ALIGN_EXTRA_ID = 0xD935

    /** Midnight 1980-01-01 in the default time zone, so the stored DOS time is the same everywhere. */
    private val fixedTime: Long = java.util.Date(80, 0, 1, 0, 0, 0).time

    fun isSignatureEntry(name: String): Boolean {
        if (!name.startsWith("META-INF/")) return false
        val file = name.removePrefix("META-INF/")
        return file == "MANIFEST.MF" || (!file.contains('/') && listOf(".SF", ".RSA", ".DSA", ".EC").any { file.endsWith(it) })
    }

    private fun mustBeStored(name: String) = name == "resources.arsc" || (name.startsWith("lib/") && name.endsWith(".so"))

    private fun alignment(name: String): Int = if (name.endsWith(".so")) 16384 else 4

    /** Write [input] to [output] normalised as described above. Returns the number of entries written. */
    fun normalize(input: File, output: File): Int {
        require(input.canonicalPath != output.canonicalPath) { "The output must be a different file" }
        var written = 0
        ZipFile(input).use { zip ->
            output.outputStream().buffered().use { raw ->
                val counting = Counting(raw)
                ZipOutputStream(counting).use { zos ->
                    zos.setLevel(6)
                    for (entry in zip.entries().asSequence().filter { !isSignatureEntry(it.name) }) {
                        zos.closeEntry() // the previous entry's trailer must be written before the position is read
                        val stored = entry.isDirectory || mustBeStored(entry.name) || entry.method == ZipEntry.STORED
                        val out = ZipEntry(entry.name)
                        out.time = fixedTime
                        if (entry.isDirectory) {
                            out.method = ZipEntry.STORED
                            out.size = 0; out.compressedSize = 0; out.crc = 0
                            zos.putNextEntry(out); zos.closeEntry()
                            written++
                            continue
                        }
                        if (stored) {
                            val bytes = zip.getInputStream(entry).use { it.readBytes() }
                            out.method = ZipEntry.STORED
                            out.size = bytes.size.toLong(); out.compressedSize = bytes.size.toLong()
                            out.crc = CRC32().apply { update(bytes) }.value
                            extra(entry.name, counting.count)?.let { out.extra = it }
                            zos.putNextEntry(out)
                            zos.write(bytes)
                        } else {
                            out.method = ZipEntry.DEFLATED
                            zos.putNextEntry(out)
                            zip.getInputStream(entry).use { it.copyTo(zos) }
                        }
                        zos.closeEntry()
                        written++
                    }
                }
            }
        }
        return written
    }

    /** Pad the local header's extra field so a stored entry's data starts on the alignment boundary. */
    private fun extra(name: String, position: Long): ByteArray? {
        val align = alignment(name)
        val header = 30L + name.toByteArray(Charsets.UTF_8).size
        var pad = ((align - (position + header) % align) % align).toInt()
        if (pad == 0) return null
        if (pad < 4) pad += align
        val extra = ByteArray(pad)
        extra[0] = (ZIP_ALIGN_EXTRA_ID and 0xff).toByte()
        extra[1] = (ZIP_ALIGN_EXTRA_ID shr 8).toByte()
        extra[2] = ((pad - 4) and 0xff).toByte()
        extra[3] = ((pad - 4) shr 8).toByte()
        return extra
    }

    private class Counting(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b); count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len); count += len
        }
    }
}
