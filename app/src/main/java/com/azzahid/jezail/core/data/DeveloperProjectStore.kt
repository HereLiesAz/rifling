package com.azzahid.jezail.core.data

import com.azzahid.jezail.core.data.models.PatchProvenance
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One developer project as recorded in the index. [sha256] is over the stored project file's bytes. */
data class DeveloperProjectEntry(
    val id: String,
    val name: String,
    val originalArtifactName: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val sizeBytes: Long,
    val sha256: String,
)

/**
 * A developer-owned project: the original artifact's own identity (name, SHA-256; the bytes themselves are not
 * kept here), the editable patch-set text that is its change log, the provenance of the last build run from it
 * (null until one has), and free-text notes. On-device Gradle compilation is out of scope: "build" means
 * repackaging the original artifact with [patchSetText]'s operations and re-signing it, the same as the Patch
 * workspace already does for a single, non-persistent artifact.
 */
data class DeveloperProject(
    val id: String,
    val name: String,
    val createdAtEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val originalArtifactName: String,
    val originalArtifactSha256: String,
    val patchSetText: String,
    val provenance: PatchProvenance? = null,
    val notes: String = "",
)

/**
 * Keeps developer projects beyond one session: one file per project, an index with a SHA-256 of each stored file,
 * explicit deletion, no automatic retention (a developer's own named work is never deleted on their behalf).
 *
 * A file whose bytes no longer match its recorded digest is refused on load, not repaired. A corrupt index is
 * preserved as `index.json.corrupt` and rebuilt from the project files, following the same pattern as
 * [DiagnosticArchiveStore].
 */
class DeveloperProjectStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val gson = Gson()
    private val indexFile get() = File(dir, "index.json")

    @Synchronized
    fun save(project: DeveloperProject): DeveloperProjectEntry {
        require(isValidId(project.id)) { "Invalid project identifier" }
        require(project.name.isNotBlank() && project.name.length <= MAX_NAME_LENGTH) { "Invalid project name" }
        val bytes = gson.toJson(project).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Project exceeds the store's size limit" }
        dir.mkdirs()
        writeAtomically(fileFor(project.id), bytes)
        val entry = DeveloperProjectEntry(
            project.id, project.name, project.originalArtifactName,
            readIndex().firstOrNull { it.id == project.id }?.createdAtEpochMillis ?: project.createdAtEpochMillis,
            clock(), bytes.size.toLong(), sha256(bytes),
        )
        writeIndex(readIndex().filterNot { it.id == project.id } + entry)
        return entry
    }

    /** Most recently updated first. */
    @Synchronized
    fun list(): List<DeveloperProjectEntry> = readIndex().sortedByDescending { it.updatedAtEpochMillis }

    /** Throws if the file is missing or its bytes do not match the indexed digest. */
    @Synchronized
    fun load(id: String): DeveloperProject {
        require(isValidId(id)) { "Invalid project identifier" }
        val entry = readIndex().firstOrNull { it.id == id } ?: error("No such project")
        val file = fileFor(id)
        check(file.isFile) { "Project file is missing" }
        val bytes = file.readBytes()
        check(bytes.size.toLong() == entry.sizeBytes && sha256(bytes) == entry.sha256) {
            "Project file failed its integrity check"
        }
        return gson.fromJson(String(bytes, Charsets.UTF_8), DeveloperProject::class.java)
    }

    @Synchronized
    fun delete(id: String): Boolean {
        require(isValidId(id)) { "Invalid project identifier" }
        val entries = readIndex()
        val existed = entries.any { it.id == id }
        val file = fileFor(id)
        if (file.exists() && !file.delete()) throw IOException("The project could not be deleted")
        if (existed) writeIndex(entries.filterNot { it.id == id })
        return existed
    }

    private fun readIndex(): List<DeveloperProjectEntry> {
        if (!indexFile.isFile) return rebuildIfProjectsExist()
        return try {
            val type = object : TypeToken<List<DeveloperProjectEntry>>() {}.type
            val parsed: List<DeveloperProjectEntry>? = gson.fromJson(indexFile.readText(), type)
            requireNotNull(parsed).also { entries -> require(entries.all { isValidId(it.id) }) }
        } catch (_: Exception) {
            indexFile.renameTo(File(dir, "index.json.corrupt"))
            rebuildIfProjectsExist()
        }
    }

    private fun rebuildIfProjectsExist(): List<DeveloperProjectEntry> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && f.name != "index.json" }.orEmpty()
        val rebuilt = files.mapNotNull { file ->
            val id = file.name.removeSuffix(".json")
            if (!isValidId(id)) return@mapNotNull null
            runCatching {
                val bytes = file.readBytes()
                val project = gson.fromJson(String(bytes, Charsets.UTF_8), DeveloperProject::class.java)
                DeveloperProjectEntry(
                    id, project.name, project.originalArtifactName,
                    project.createdAtEpochMillis, file.lastModified(), bytes.size.toLong(), sha256(bytes),
                )
            }.getOrNull()
        }
        if (rebuilt.isNotEmpty()) writeIndex(rebuilt)
        return rebuilt
    }

    private fun writeIndex(entries: List<DeveloperProjectEntry>) =
        writeAtomically(indexFile, gson.toJson(entries).toByteArray(Charsets.UTF_8))

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(dir, target.name + ".tmp")
        temp.writeBytes(bytes)
        check(temp.renameTo(target) || (target.delete() && temp.renameTo(target))) { "Could not replace ${target.name}" }
    }

    private fun fileFor(id: String) = File(dir, "$id.json")

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_NAME_LENGTH = 100
        private val idPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

        /** Identifiers become file names, so only a canonical UUID is accepted. */
        fun isValidId(id: String) = idPattern.matches(id)
    }
}
