package com.azzahid.jezail.core.data.models

import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.value.ValueType
import com.reandroid.graphics.AndroidColor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One concrete configuration of a named string or color resource. */
data class ResourceValueCandidate(
    val packageName: String,
    val type: String,
    val name: String,
    val qualifiers: String,
    val value: String,
) {
    val key: String get() = "$packageName:$type/$name [$qualifiers]"
}

/** Replaces one exact resource-table value, retaining its resource ID and configuration. */
@OptIn(ExperimentalEncodingApi::class)
object ResourceTablePatchSetGenerator {
    const val PATH = "resources.arsc"
    const val MAX_TABLE_BYTES = 8 * 1024 * 1024
    const val MAX_CANDIDATES = 2_000
    const val MAX_VALUE_CHARS = 4_096

    fun discover(apk: File): List<ResourceValueCandidate> {
        val bytes = readTable(apk)
        val table = TableBlock.load(ByteArrayInputStream(bytes))
        val candidates = ArrayList<ResourceValueCandidate>()
        for (pkg in table.getPackages().asSequence()) {
            for (type in listOf("string", "color")) {
                for (resource in pkg.getResources(type).asSequence()) {
                    val name = resource.getName() ?: continue
                    for (entry in resource.asSequence()) {
                        if (entry.isComplex()) continue
                        val value = entry.getResValue()?.let { raw ->
                            when (type) {
                                "string" -> if (raw.getValueType() == ValueType.STRING) raw.getValueAsString() else null
                                "color" -> if (raw.getValueType() == ValueType.COLOR_ARGB8) "#%08x".format(raw.getData()) else null
                                else -> null
                            }
                        } ?: continue
                        val qualifiers = entry.getResConfig()?.getQualifiers().orEmpty()
                        candidates += ResourceValueCandidate(pkg.getName(), type, name, qualifiers, value)
                        require(candidates.size <= MAX_CANDIDATES) { "The APK has too many string and color variants to list safely" }
                    }
                }
            }
        }
        return candidates.sortedWith(compareBy({ it.packageName }, { it.type }, { it.name }, { it.qualifiers }))
    }

    fun render(apk: File, candidate: ResourceValueCandidate, replacement: String): String {
        require(candidate.type == "string" || candidate.type == "color") { "Only string and color resources can be edited here" }
        require(replacement.length in 1..MAX_VALUE_CHARS) { "The replacement must be between 1 and $MAX_VALUE_CHARS characters" }
        if (candidate.type == "color") {
            require(Regex("#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})").matches(replacement)) {
                "Use a color in #RGB, #ARGB, #RRGGBB or #AARRGGBB format"
            }
        }
        val original = readTable(apk)
        val table = TableBlock.load(ByteArrayInputStream(original))
        val packages = table.getPackages(candidate.packageName).asSequence().toList()
        require(packages.size == 1) { "The resource package is missing or ambiguous" }
        val resource = requireNotNull(packages.single().getResource(candidate.type, candidate.name)) {
            "The selected resource no longer exists"
        }
        val matches = resource.asSequence().filter { it.getResConfig()?.getQualifiers().orEmpty() == candidate.qualifiers }.toList()
        require(matches.size == 1) { "The selected resource configuration is missing or ambiguous" }
        val entry = matches.single()
        require(!entry.isComplex()) { "The selected resource is no longer a plain value" }
        val raw = requireNotNull(entry.getResValue()) { "The selected resource has no value" }
        val current = when (candidate.type) {
            "string" -> {
                require(raw.getValueType() == ValueType.STRING) {
                    "The selected string is referenced or no longer a plain string"
                }
                raw.getValueAsString()
            }
            else -> {
                require(raw.getValueType() == ValueType.COLOR_ARGB8) { "The selected color is no longer an ARGB color literal" }
                "#%08x".format(raw.getData())
            }
        }
        require(current == candidate.value) { "The selected resource changed after it was discovered; choose it again" }
        require(current != replacement) { "The resource already has this value" }
        when (candidate.type) {
            "string" -> entry.setValueAsString(replacement)
            "color" -> entry.setValueAsRaw(ValueType.COLOR_ARGB8, parseArgbColor(replacement))
        }
        table.refreshFull()
        val patched = table.getBytes()
        require(patched.size in 1..PatchBundleReader.MAX_CONTENT_BYTES) {
            "The edited resources.arsc exceeds the patch content limit"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        val root = buildJsonObject {
            put("format", PatchBundleReader.FORMAT)
            put("id", "native-resource-value")
            put("description", "One hash-bound compiled string or color resource value edit.")
            put("ops", JsonArray(listOf(buildJsonObject {
                put("type", "replace")
                put("path", PATH)
                put("expectedSha256", digest)
                put("content", Base64.encode(patched))
            })))
        }
        val text = root.toString()
        require(text.toByteArray(Charsets.UTF_8).size <= PatchBundleReader.MAX_BYTES) {
            "The generated patch set exceeds the document limit"
        }
        val bundle = PatchBundleReader.read(text.toByteArray(Charsets.UTF_8))
        require(bundle.patchSet.ops.single() is PatchOp.ReplaceEntry)
        require(bundle.contents.values.single().contentEquals(patched)) { "The edited resource table failed patch-set validation" }
        return text
    }

    private fun parseArgbColor(value: String): Int {
        val digits = value.removePrefix("#")
        val expanded = when (digits.length) {
            3 -> "ff" + digits.map { "$it$it" }.joinToString("")
            4 -> digits.map { "$it$it" }.joinToString("")
            6 -> "ff$digits"
            8 -> digits
            else -> throw IllegalArgumentException("Invalid color value")
        }
        return expanded.toLong(16).toInt()
    }

    private fun readTable(apk: File): ByteArray = ZipFile(apk).use { zip ->
        var match: java.util.zip.ZipEntry? = null
        val entries = zip.entries()
        var count = 0
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            require(++count <= 10_000) { "The APK has too many entries to inspect" }
            if (entry.name == PATH) {
                require(match == null) { "The APK contains duplicate resources.arsc entries" }
                match = entry
            }
        }
        val entry = requireNotNull(match) { "The APK has no compiled resources.arsc table" }
        require(entry.size in 1..MAX_TABLE_BYTES.toLong()) { "The compiled resource table is empty or exceeds 8 MiB" }
        zip.getInputStream(entry).use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val countRead = input.read(buffer)
                if (countRead < 0) break
                require(output.size().toLong() + countRead <= MAX_TABLE_BYTES) { "The compiled resource table exceeds 8 MiB" }
                output.write(buffer, 0, countRead)
            }
            output.toByteArray()
        }
    }
}
