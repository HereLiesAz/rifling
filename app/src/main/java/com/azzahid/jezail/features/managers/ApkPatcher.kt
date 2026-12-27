package com.azzahid.jezail.features.managers

import com.android.apksig.ApkSigner
import com.azzahid.jezail.core.data.models.AppliedPatch
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchProvenance
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.google.gson.GsonBuilder
import java.io.File
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A developer-controlled signing identity. The key is used in memory only and never stored by Rifling. */
internal class SigningConfig(val privateKey: PrivateKey, val certificates: List<X509Certificate>) {
    init {
        require(certificates.isNotEmpty()) { "A signing certificate is required" }
    }
}

/** Header fixups for a changed DEX: Android rejects a DEX whose checksum or signature no longer matches its bytes. */
internal object DexFixup {
    private const val HEADER = 112

    fun isDex(path: String) = Regex("classes[0-9]*\\.dex").matches(path)

    fun fix(dex: ByteArray): ByteArray {
        require(dex.size >= HEADER && dex[0] == 'd'.code.toByte() && dex[1] == 'e'.code.toByte() &&
            dex[2] == 'x'.code.toByte() && dex[3] == '\n'.code.toByte()) { "Not a DEX file" }
        val out = dex.copyOf()
        val sha1 = MessageDigest.getInstance("SHA-1").digest(out.copyOfRange(32, out.size))
        sha1.copyInto(out, 12)
        val adler = Adler32().apply { update(out, 12, out.size - 12) }.value
        for (i in 0..3) out[8 + i] = ((adler shr (8 * i)) and 0xff).toByte()
        return out
    }
}

/**
 * Applies a [PatchSet] to a developer-supplied APK and signs the result with a developer-supplied key.
 *
 * The input is only read. Every existing entry an operation touches is checked against the hash or bytes the patch
 * names, and any mismatch aborts without producing output. Existing signatures are dropped (they would be invalid) and
 * replaced by the supplied key's v1, v2 and v3 signatures; with no key the output is unsigned and says so. Entries keep
 * their order and compression, timestamps are fixed and stored entries are aligned, so the same inputs give the same
 * bytes on the same platform. This is not a way around platform protections: the result is a different, honestly
 * re-signed app.
 */
internal object ApkPatcher {
    const val MAX_INPUT_BYTES = StaticArtifactReader.MAX_ARCHIVE_BYTES
    const val MAX_ENTRIES = 10_000
    const val MAX_PATCHED_ENTRY_BYTES = 64L * 1024 * 1024
    private const val MAX_COPIED_ENTRY_BYTES = 256L * 1024 * 1024
    private const val TOOL = "Rifling patch workspace 1"
    private const val ZIP_ALIGN_EXTRA_ID = 0xD935

    /** Midnight 1980-01-01 in the default time zone, so the stored DOS time is the same everywhere. */
    private val fixedTime: Long = java.util.Date(80, 0, 1, 0, 0, 0).time

    private fun isSignatureEntry(name: String): Boolean {
        if (!name.startsWith("META-INF/")) return false
        val file = name.removePrefix("META-INF/")
        return file == "MANIFEST.MF" || (!file.contains('/') && listOf(".SF", ".RSA", ".DSA", ".EC").any { file.endsWith(it) })
    }

    fun apply(
        input: File,
        patch: PatchSet,
        contents: Map<String, ByteArray>,
        output: File,
        signing: SigningConfig?,
        minSdk: Int? = null,
        verifyApi: Int = 30,
        clock: () -> Long = System::currentTimeMillis,
    ): PatchProvenance {
        patch.validate()
        require(input.isFile && input.length() in 1..MAX_INPUT_BYTES) { "Unsupported input size" }
        require(input.canonicalPath != output.canonicalPath) { "The output must be a different file" }
        verifyPreconditions(input, patch)
        val inputSha = sha256(input)
        val applied = ArrayList<AppliedPatch>()
        val staged = File.createTempFile("rifling-patch-", ".apk", output.absoluteFile.parentFile)
        val existed = output.exists()
        try {
            ZipFile(input).use { zip -> rewrite(zip, patch, contents, staged, applied) }
            if (signing != null) sign(staged, output, signing, minSdk) else staged.copyTo(output, overwrite = true)
        } catch (e: Throwable) {
            // A failed build removes only a partial file it started: an earlier good output is left alone.
            if (!existed) output.delete()
            throw e
        } finally {
            staged.delete()
        }
        val certs = signing?.certificates?.map { hex(MessageDigest.getInstance("SHA-256").digest(it.encoded)) }.orEmpty()
        val verification = if (signing != null) ApkSignatureInspector.inspect(output, verifyApi) else null
        return PatchProvenance(
            tool = TOOL, patchSetId = patch.id, patchSetDescription = patch.description,
            inputName = input.name, inputSha256 = inputSha, inputBytes = input.length(),
            outputSha256 = sha256(output), outputBytes = output.length(), applied = applied,
            signed = signing != null, signerCertificateSha256 = certs, signatureVerification = verification,
            createdAtEpochMillis = clock(),
            notes = buildList {
                add("The input artifact was not modified.")
                add("Existing APK signatures were removed; they cannot remain valid after a change.")
                if (signing == null) add("Unsigned output: it cannot be installed until it is signed.")
                add("Byte-identical output is expected only on the same platform and library versions.")
            }
        )
    }

    /**
     * Patch format v2 binds every selected class to both its exact retained class-byte fingerprint and its complete
     * containing DEX. A class-only match is insufficient when the DEX has changed, and a DEX-only match is insufficient
     * when the selected class fingerprint differs.
     */
    private fun verifyPreconditions(input: File, patch: PatchSet) {
        if (patch.preconditions.isEmpty()) return
        ZipFile(input).use { zip ->
            patch.preconditions.forEach { expected ->
                val entry = zip.getEntry(expected.path)
                require(entry != null && !entry.isDirectory && entry.size in 1..MAX_PATCHED_ENTRY_BYTES) {
                    "Precondition DEX not found or outside the size limit: ${expected.path}"
                }
                val dex = readBounded(zip, entry)
                require(sha256(dex) == expected.expectedDexSha256) {
                    "Containing DEX SHA-256 changed: ${expected.path}"
                }
                val (classes, truncated) = StaticArtifactReader.dexClassBytes(
                    dex, expected.path, 512, 16 * 1024 * 1024, 192 * 1024
                )
                require(!truncated) { "Class-byte inventory is incomplete for ${expected.className}" }
                val dottedName = expected.className.substring(1, expected.className.length - 1).replace('/', '.')
                val matches = classes.filter { it.name == dottedName }
                require(matches.size == 1 && matches.single().sha256 == expected.expectedClassSha256) {
                    "Selected class fingerprint changed or is ambiguous: ${expected.className}"
                }
            }
        }
    }

    /** Write `<output>.provenance.json` next to the artifact. */
    fun writeProvenance(output: File, provenance: PatchProvenance): File {
        val file = File(output.absolutePath + ".provenance.json")
        file.writeText(GsonBuilder().setPrettyPrinting().create().toJson(provenance))
        return file
    }

    private fun rewrite(zip: ZipFile, patch: PatchSet, contents: Map<String, ByteArray>, staged: File, applied: MutableList<AppliedPatch>) {
        val entries = zip.entries().toList()
        require(entries.size <= MAX_ENTRIES) { "Too many entries" }
        require(entries.map { it.name }.distinct().size == entries.size) { "Duplicate entry names" }
        val byName = entries.associateBy { it.name }
        val opsByPath = patch.ops.groupBy { it.path }
        for (op in patch.ops) {
            val entry = byName[op.path]
            if (op is PatchOp.AddEntry) {
                require(entry == null) { "Entry already exists: ${op.path}" }
                require(contents.containsKey(op.contentId)) { "Missing content: ${op.contentId}" }
            } else {
                require(entry != null && !entry.isDirectory) { "Entry not found: ${op.path}" }
                require(entry.size in 0..MAX_PATCHED_ENTRY_BYTES) { "Entry too large to patch: ${op.path}" }
            }
            if (op is PatchOp.ReplaceEntry) require(contents.containsKey(op.contentId)) { "Missing content: ${op.contentId}" }
        }
        staged.outputStream().buffered().use { raw ->
            val counting = CountingOutputStream(raw)
            ZipOutputStream(counting).use { zos ->
                zos.setLevel(6)
                for (entry in entries) {
                    if (isSignatureEntry(entry.name)) continue
                    when (val op = opsByPath[entry.name]?.first()) {
                        null -> copy(zip, entry, zos, counting)
                        is PatchOp.RemoveEntry -> {
                            val before = sha256(readBounded(zip, entry))
                            require(before == op.expectedOriginalSha256) { "Unexpected content: ${op.path}" }
                            applied += AppliedPatch("remove", op.path, before, null)
                        }
                        is PatchOp.ReplaceEntry -> {
                            val before = sha256(readBounded(zip, entry))
                            require(before == op.expectedOriginalSha256) { "Unexpected content: ${op.path}" }
                            val replacement = contents.getValue(op.contentId)
                            write(zos, counting, entry.name, replacement, entry.method)
                            applied += AppliedPatch("replace", op.path, before, sha256(replacement))
                        }
                        is PatchOp.BytePatch -> {
                            val original = readBounded(zip, entry)
                            val expected = unhex(op.expectedHex)
                            val replacement = unhex(op.replacementHex)
                            val end = op.offset + expected.size
                            require(end <= original.size) { "Patch is outside the entry: ${op.path}" }
                            val start = op.offset.toInt()
                            require(original.copyOfRange(start, start + expected.size).contentEquals(expected)) {
                                "Bytes at ${op.offset} in ${op.path} are not the expected ones"
                            }
                            var patched = original.copyOf().also { replacement.copyInto(it, start) }
                            val dex = DexFixup.isDex(op.path)
                            if (dex) patched = DexFixup.fix(patched)
                            write(zos, counting, entry.name, patched, entry.method)
                            applied += AppliedPatch(
                                "bytes", op.path, sha256(original), sha256(patched),
                                "offset ${op.offset}, ${expected.size} bytes" + if (dex) ", DEX checksum and signature updated" else ""
                            )
                        }
                        is PatchOp.DexMethodPatch -> {
                            val original = readBounded(zip, entry)
                            var current = original
                            val details = ArrayList<String>()
                            for (m in opsByPath.getValue(entry.name).filterIsInstance<PatchOp.DexMethodPatch>()) {
                                val locations = StaticArtifactReader.dexMethodCode(current, m.method)
                                require(locations.size == 1) {
                                    if (locations.isEmpty()) "No method with code named ${m.method} in ${op.path}"
                                    else "${m.method} is ambiguous in ${op.path}: ${locations.size} overloads have code"
                                }
                                val location = locations.single()
                                val expected = unhex(m.expectedHex)
                                val replacement = unhex(m.replacementHex)
                                val units = expected.size / 2L
                                require(m.unitOffset + units <= location.unitCount) { "Patch is outside ${m.method}" }
                                val starts = requireNotNull(StaticArtifactReader.dexInstructionStarts(current, location)) {
                                    "Cannot walk the instructions of ${m.method}; refusing to patch it"
                                }
                                require(m.unitOffset in starts && (m.unitOffset + units) in starts) {
                                    "The patch for ${m.method} does not start and end on instruction boundaries"
                                }
                                val at = (location.firstUnitOffset + m.unitOffset * 2).toInt()
                                require(current.copyOfRange(at, at + expected.size).contentEquals(expected)) {
                                    "Code of ${m.method} at unit ${m.unitOffset} is not the expected one"
                                }
                                current = current.copyOf().also { replacement.copyInto(it, at) }
                                details += "${m.method} @${m.unitOffset} (${units} units)"
                            }
                            val patched = DexFixup.fix(current)
                            write(zos, counting, entry.name, patched, entry.method)
                            applied += AppliedPatch(
                                "dex-method", op.path, sha256(original), sha256(patched),
                                details.joinToString("; ") + ", DEX checksum and signature updated"
                            )
                        }
                        is PatchOp.SetManifestBoolean, is PatchOp.SetManifestInt, is PatchOp.SetManifestString, is PatchOp.SetManifestMetaData, is PatchOp.SetManifestPermission, is PatchOp.SetManifestComponentEnabled, is PatchOp.SetManifestIntentFilter, is PatchOp.SetManifestActivityAlias -> {
                            val original = readBounded(zip, entry)
                            val before = sha256(original)
                            var current = original
                            val details = ArrayList<String>()
                            for (m in opsByPath.getValue(entry.name)) {
                                when (m) {
                                    is PatchOp.SetManifestBoolean -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        val edited = AxmlEditor.setBoolean(current, m.element, m.attribute, m.value)
                                        current = edited.bytes
                                        details += "<${m.element}> android:${m.attribute} = ${m.value}" +
                                            if (edited.inserted) " (added)" else " (was ${edited.before})"
                                    }
                                    is PatchOp.SetManifestInt -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        val edited = AxmlEditor.setInt(current, m.element, m.attribute, m.value)
                                        current = edited.bytes
                                        details += "<${m.element}> android:${m.attribute} = ${m.value}" +
                                            if (edited.inserted) " (added)" else " (was ${edited.before})"
                                    }
                                    is PatchOp.SetManifestString -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        val edited = AxmlEditor.setString(current, m.element, m.attribute, m.value)
                                        current = edited.bytes
                                        details += "<${m.element}> android:${m.attribute} = \"${m.value}\"" +
                                            if (edited.inserted) " (added)" else " (was ${edited.before})"
                                    }
                                    is PatchOp.SetManifestMetaData -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        current = AxmlEditor.setMetaData(current, m.name, m.value)
                                        details += "<meta-data ${m.name}> " + if (m.value == null) "removed" else "= \"${m.value}\""
                                    }
                                    is PatchOp.SetManifestPermission -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        current = AxmlEditor.setPermission(current, m.name, m.present)
                                        details += "<uses-permission ${m.name}> " + if (m.present) "added" else "removed"
                                    }
                                    is PatchOp.SetManifestActivityAlias -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        val edited = AxmlEditor.setActivityAlias(
                                            current, m.mode, m.name, m.targetActivity, m.enabled, m.exported, m.label, m.permission,
                                        )
                                        current = edited.bytes
                                        details += "activity-alias ${m.name} ${m.mode}" +
                                            if (edited.inserted) " (created)" else " (${edited.before})"
                                    }
                                    is PatchOp.SetManifestIntentFilter -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        val edited = AxmlEditor.setIntentFilter(
                                            current, m.componentType, m.componentName, m.filterIndex, m.mode,
                                            m.actions, m.categories, m.dataRules,
                                        )
                                        current = edited.bytes
                                        details += "<${m.componentType} ${m.componentName}> intent-filter[${m.filterIndex}] ${m.mode}" +
                                            if (edited.inserted) " (appended)" else " (${edited.before})"
                                    }
                                    is PatchOp.SetManifestComponentEnabled -> {
                                        require(before == m.expectedOriginalSha256) { "Unexpected content: ${m.path}" }
                                        val edited = AxmlEditor.setComponentEnabled(current, m.componentType, m.componentName, m.enabled)
                                        current = edited.bytes
                                        details += "<${m.componentType} ${m.componentName}> android:enabled = ${m.enabled}" +
                                            if (edited.inserted) " (added)" else " (was ${edited.before})"
                                    }
                                    else -> error("unreachable")
                                }
                            }
                            write(zos, counting, entry.name, current, entry.method)
                            applied += AppliedPatch("manifest", op.path, before, sha256(current), details.joinToString("; "))
                        }
                        is PatchOp.SmaliClassPatch -> {
                            val original = readBounded(zip, entry)
                            val before = sha256(original)
                            val group = opsByPath.getValue(entry.name).filterIsInstance<PatchOp.SmaliClassPatch>()
                            require(before == group.first().expectedOriginalSha256) { "Unexpected content: ${op.path}" }
                            val result = DexSmali.apply(original, group)
                            write(zos, counting, entry.name, result.bytes, entry.method)
                            applied += AppliedPatch(
                                "dex-smali", op.path, before, sha256(result.bytes),
                                buildList {
                                    if (result.replaced.isNotEmpty()) add("replaced ${result.replaced.joinToString(", ")}")
                                    if (result.added.isNotEmpty()) add("added ${result.added.joinToString(", ")}")
                                    add("DEX reassembled from Smali")
                                }.joinToString("; ")
                            )
                        }
                        is PatchOp.AddEntry -> error("unreachable")
                    }
                }
                for (op in patch.ops.filterIsInstance<PatchOp.AddEntry>().sortedBy { it.path }) {
                    val content = contents.getValue(op.contentId)
                    write(zos, counting, op.path, content, if (op.path.endsWith(".so")) ZipEntry.STORED else ZipEntry.DEFLATED)
                    applied += AppliedPatch("add", op.path, null, sha256(content))
                }
            }
        }
    }

    private fun sign(staged: File, output: File, signing: SigningConfig, minSdk: Int?) {
        val signer = ApkSigner.SignerConfig.Builder("rifling", signing.privateKey, signing.certificates).build()
        val builder = ApkSigner.Builder(listOf(signer))
            .setInputApk(staged).setOutputApk(output)
            .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .setAlignmentPreserved(true).setLibraryPageAlignmentBytes(16 * 1024)
        if (minSdk != null) builder.setMinSdkVersion(minSdk)
        builder.build().sign()
    }

    private fun readBounded(zip: ZipFile, entry: ZipEntry): ByteArray = zip.getInputStream(entry).use { readBounded(it) }

    private fun readBounded(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(out.size() + n <= MAX_PATCHED_ENTRY_BYTES) { "Entry exceeds the size limit" }
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun alignmentFor(name: String, method: Int) = when {
        method != ZipEntry.STORED -> 0
        name.endsWith(".so") -> 16384
        else -> 4
    }

    /** Pad the local header's extra field so a stored entry's data starts on the alignment boundary. */
    private fun extraFor(name: String, method: Int, position: Long): ByteArray? {
        val align = alignmentFor(name, method)
        if (align == 0) return null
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

    private fun begin(zos: ZipOutputStream, counting: CountingOutputStream, name: String, method: Int): ZipEntry {
        zos.closeEntry() // the previous entry's trailer must be written before the position is read
        val entry = ZipEntry(name)
        entry.method = method
        entry.time = fixedTime
        extraFor(name, method, counting.count)?.let { entry.extra = it }
        return entry
    }

    private fun write(zos: ZipOutputStream, counting: CountingOutputStream, name: String, bytes: ByteArray, method: Int) {
        val entry = begin(zos, counting, name, method)
        if (method == ZipEntry.STORED) {
            entry.size = bytes.size.toLong()
            entry.compressedSize = bytes.size.toLong()
            entry.crc = CRC32().apply { update(bytes) }.value
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun copy(zip: ZipFile, source: ZipEntry, zos: ZipOutputStream, counting: CountingOutputStream) {
        if (source.isDirectory) {
            val dir = begin(zos, counting, source.name, ZipEntry.STORED)
            dir.size = 0; dir.compressedSize = 0; dir.crc = 0
            zos.putNextEntry(dir)
            zos.closeEntry()
            return
        }
        val method = if (source.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
        val entry = begin(zos, counting, source.name, method)
        if (method == ZipEntry.STORED) {
            entry.size = source.size
            entry.compressedSize = source.size
            entry.crc = source.crc
        }
        zos.putNextEntry(entry)
        var total = 0L
        zip.getInputStream(source).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= MAX_COPIED_ENTRY_BYTES) { "Entry exceeds the size limit: ${source.name}" }
                zos.write(buffer, 0, n)
            }
        }
        zos.closeEntry()
    }

    private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b); count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len); count += len
        }
    }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return hex(digest.digest())
    }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    fun unhex(hex: String): ByteArray = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
