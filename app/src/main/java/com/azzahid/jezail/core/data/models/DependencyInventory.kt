package com.azzahid.jezail.core.data.models

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipFile

/**
 * A library the APK declares through a metadata file it carries: a Maven `pom.properties` or an AndroidX-style
 * `META-INF/<name>.version` file. Absence from this list does not mean absence from the app: shaded, obfuscated or
 * statically linked code carries no such file.
 */
data class DeclaredDependency(val group: String?, val name: String, val version: String?, val source: String) {
    /** A package URL only when the identity came from Maven coordinates. */
    fun purl(): String? =
        if (source == SOURCE_POM && group != null && version != null) "pkg:maven/$group/$name@$version" else null

    companion object {
        const val SOURCE_POM = "maven pom.properties"
        const val SOURCE_VERSION_FILE = "library version file"
    }
}

internal object DependencyScanner {
    const val MAX_DEPENDENCIES = 512
    private const val MAX_FILE_BYTES = 4096
    private val pom = Regex("META-INF/maven/([A-Za-z0-9_.-]{1,128})/([A-Za-z0-9_.-]{1,128})/pom\\.properties")
    private val versionFile = Regex("META-INF/([A-Za-z0-9_.-]{1,128})\\.version")
    private val dots = setOf(".", "..")
    private val ident = Regex("[A-Za-z0-9_.-]{1,128}")
    private val version = Regex("[A-Za-z0-9_.+~-]{1,64}")

    fun scan(apk: File): List<DeclaredDependency> {
        val found = linkedSetOf<DeclaredDependency>()
        ZipFile(apk).use { zip ->
            var seen = 0
            val entries = zip.entries()
            while (entries.hasMoreElements() && found.size < MAX_DEPENDENCIES) {
                val entry = entries.nextElement()
                if (++seen > 100_000) break
                if (entry.isDirectory || entry.size !in 1..MAX_FILE_BYTES.toLong()) continue
                val name = entry.name
                pom.matchEntire(name)?.takeIf { m -> m.groupValues[1] !in dots && m.groupValues[2] !in dots }?.let { m ->
                    val props = parse(zip.getInputStream(entry).use { it.readNBytesBounded() })
                    val group = props["groupId"]?.takeIf { ident.matches(it) } ?: m.groupValues[1]
                    val artifact = props["artifactId"]?.takeIf { ident.matches(it) } ?: m.groupValues[2]
                    found += DeclaredDependency(group, artifact, props["version"]?.takeIf { version.matches(it) }, DeclaredDependency.SOURCE_POM)
                    return@let
                }
                versionFile.matchEntire(name)?.let { m ->
                    val text = String(zip.getInputStream(entry).use { it.readNBytesBounded() }, Charsets.UTF_8).trim()
                    found += DeclaredDependency(null, m.groupValues[1], text.takeIf { version.matches(it) }, DeclaredDependency.SOURCE_VERSION_FILE)
                }
            }
        }
        return found.sortedWith(compareBy({ it.group ?: "" }, { it.name }, { it.version ?: "" }))
    }

    private fun java.io.InputStream.readNBytesBounded(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (out.size() < MAX_FILE_BYTES) {
            val n = read(buffer, 0, minOf(buffer.size, MAX_FILE_BYTES - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private fun parse(bytes: ByteArray): Map<String, String> =
        String(bytes, Charsets.UTF_8).lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains('=') }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
}

/** CycloneDX 1.5 JSON from the declared-dependency list. It is an inventory of declarations, not a vulnerability report. */
object SbomExporter {
    const val SPEC_VERSION = "1.5"

    fun timestamp(epochMillis: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(epochMillis))

    fun cycloneDx(
        packageName: String,
        artifactSha256: String,
        dependencies: List<DeclaredDependency>,
        nativeLibraries: List<String>,
        timestamp: String,
        serialNumber: String,
        scope: String = "the supplied APK",
    ): JsonObject {
        fun prop(name: String, value: String) = JsonObject().apply { addProperty("name", name); addProperty("value", value) }
        val root = JsonObject()
        root.addProperty("bomFormat", "CycloneDX")
        root.addProperty("specVersion", SPEC_VERSION)
        root.addProperty("serialNumber", "urn:uuid:$serialNumber")
        root.addProperty("version", 1)
        val metadata = JsonObject()
        metadata.addProperty("timestamp", timestamp)
        metadata.add("tools", JsonArray().apply {
            add(JsonObject().apply { addProperty("vendor", "Rifling"); addProperty("name", "Rifling static analysis") })
        })
        metadata.add("component", JsonObject().apply {
            addProperty("type", "application")
            addProperty("bom-ref", "app:$packageName")
            addProperty("name", packageName)
            add("hashes", JsonArray().apply {
                add(JsonObject().apply { addProperty("alg", "SHA-256"); addProperty("content", artifactSha256) })
            })
        })
        metadata.add("properties", JsonArray().apply {
            add(prop("rifling:basis", "Declared metadata files and native library entries in $scope only"))
            add(prop("rifling:limitations", "Not a complete dependency list: shaded, obfuscated or statically linked code carries no metadata. No vulnerability data."))
        })
        root.add("metadata", metadata)
        val components = JsonArray()
        dependencies.forEach { d ->
            components.add(JsonObject().apply {
                addProperty("type", "library")
                addProperty("bom-ref", "dep:" + (d.group?.let { "$it:" } ?: "") + d.name + (d.version?.let { "@$it" } ?: ""))
                d.group?.let { addProperty("group", it) }
                addProperty("name", d.name)
                d.version?.let { addProperty("version", it) }
                d.purl()?.let { addProperty("purl", it) }
                add("properties", JsonArray().apply { add(prop("rifling:source", d.source)) })
            })
        }
        nativeLibraries.distinct().sorted().forEach { lib ->
            components.add(JsonObject().apply {
                addProperty("type", "library")
                addProperty("bom-ref", "native:$lib")
                addProperty("name", lib)
                add("properties", JsonArray().apply { add(prop("rifling:source", "native library entry; no version known")) })
            })
        }
        root.add("components", components)
        return root
    }
}
