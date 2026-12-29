package com.azzahid.jezail.core.data

import com.azzahid.jezail.core.data.models.DiagnosticSession
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest

/** One archived session as recorded in the index. [sha256] is over the stored bytes. */
data class ArchiveEntry(
    val sessionId: String,
    val packageName: String,
    val startedAtEpochMillis: Long,
    val savedAtEpochMillis: Long,
    val sizeBytes: Long,
    val sha256: String,
    /** False for locally retained stopped sessions that have not been explicitly exported. */
    val exported: Boolean? = null,
)

/**
 * Keeps completed sessions beyond the single recovery checkpoint: one file per session, an index with a SHA-256
 * of each stored file, bounded retention and explicit deletion. Callers pass sessions that are already redacted.
 *
 * A file whose bytes no longer match its recorded digest is refused on load, not repaired. A corrupt index is
 * preserved as `index.json.corrupt` and rebuilt from the session files.
 */
class DiagnosticArchiveStore(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val gson = Gson()
    private val indexFile get() = File(dir, "index.json")

    @Synchronized
    fun save(session: DiagnosticSession, exported: Boolean = true): ArchiveEntry {
        val id = requireNotNull(session.sessionId) { "Only identified sessions can be archived" }
        require(isValidId(id)) { "Invalid session identifier" }
        require(session.stopped) { "Only completed sessions can be archived" }
        val bytes = gson.toJson(session.copy(archiveExported = exported)).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Session exceeds the archive size limit" }
        dir.mkdirs()
        writeAtomically(fileFor(id), bytes)
        val entry = ArchiveEntry(id, session.packageName, session.startedAtEpochMillis, clock(), bytes.size.toLong(), sha256(bytes), exported)
        writeIndex(readIndex().filterNot { it.sessionId == id } + entry)
        return entry
    }

    /** Newest first by save time. */
    @Synchronized
    fun list(): List<ArchiveEntry> = readIndex().sortedByDescending { it.savedAtEpochMillis }

    /** Throws if the file is missing or its bytes do not match the indexed digest. */
    @Synchronized
    fun load(sessionId: String): DiagnosticSession {
        require(isValidId(sessionId)) { "Invalid session identifier" }
        val entry = readIndex().firstOrNull { it.sessionId == sessionId } ?: error("No such archived session")
        val file = fileFor(sessionId)
        check(file.isFile) { "Archived session file is missing" }
        val bytes = file.readBytes()
        check(bytes.size.toLong() == entry.sizeBytes && sha256(bytes) == entry.sha256) {
            "Archived session failed its integrity check"
        }
        return gson.fromJson(String(bytes, Charsets.UTF_8), DiagnosticSession::class.java).copy(archiveExported = null)
    }

    @Synchronized
    fun delete(sessionId: String): Boolean {
        require(isValidId(sessionId)) { "Invalid session identifier" }
        val entries = readIndex()
        val existed = entries.any { it.sessionId == sessionId }
        val file = fileFor(sessionId)
        // A file that cannot be removed keeps its index entry, so what the archive lists is what it holds.
        if (file.exists() && !file.delete()) throw java.io.IOException("The archived session could not be deleted")
        if (existed) writeIndex(entries.filterNot { it.sessionId == sessionId })
        return existed
    }

    /** Drop sessions older than [maxAgeMillis] (when set), then the oldest beyond [maxCount]. Returns the deleted ids. */
    @Synchronized
    fun enforceRetention(
        maxCount: Int,
        maxAgeMillis: Long? = null,
        maxTotalBytes: Long = MAX_TOTAL_BYTES,
    ): List<String> {
        require(maxCount >= 0 && maxTotalBytes >= 0)
        val now = clock()
        val newestFirst = list()
        val tooOld = newestFirst.filter { maxAgeMillis != null && now - it.savedAtEpochMillis > maxAgeMillis }
        val tooMany = newestFirst.drop(maxCount)
        val deleted = linkedSetOf<String>()
        (tooOld + tooMany).map { it.sessionId }.distinct().forEach { if (delete(it)) deleted += it }
        var total = list().sumOf { it.sizeBytes }
        if (total > maxTotalBytes) {
            for (entry in list().sortedBy { it.savedAtEpochMillis }) {
                if (total <= maxTotalBytes) break
                if (delete(entry.sessionId)) {
                    deleted += entry.sessionId
                    total -= entry.sizeBytes
                }
            }
        }
        return deleted.toList()
    }

    private fun readIndex(): List<ArchiveEntry> {
        if (!indexFile.isFile) return rebuildIfSessionsExist()
        return try {
            val type = object : TypeToken<List<ArchiveEntry>>() {}.type
            val parsed: List<ArchiveEntry>? = gson.fromJson(indexFile.readText(), type)
            requireNotNull(parsed).also { entries -> require(entries.all { isValidId(it.sessionId) }) }
        } catch (_: Exception) {
            indexFile.renameTo(File(dir, "index.json.corrupt"))
            rebuildIfSessionsExist()
        }
    }

    private fun rebuildIfSessionsExist(): List<ArchiveEntry> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") && f.name != "index.json" }.orEmpty()
        val rebuilt = files.mapNotNull { file ->
            val id = file.name.removeSuffix(".json")
            if (!isValidId(id)) return@mapNotNull null
            runCatching {
                val bytes = file.readBytes()
                val session = gson.fromJson(String(bytes, Charsets.UTF_8), DiagnosticSession::class.java)
                ArchiveEntry(
                    id, session.packageName, session.startedAtEpochMillis, file.lastModified(),
                    bytes.size.toLong(), sha256(bytes), session.archiveExported,
                )
            }.getOrNull()
        }
        if (rebuilt.isNotEmpty()) writeIndex(rebuilt)
        return rebuilt
    }

    private fun writeIndex(entries: List<ArchiveEntry>) = writeAtomically(indexFile, gson.toJson(entries).toByteArray(Charsets.UTF_8))

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(dir, target.name + ".tmp")
        temp.writeBytes(bytes)
        check(temp.renameTo(target) || (target.delete() && temp.renameTo(target))) { "Could not replace ${target.name}" }
    }

    private fun fileFor(id: String) = File(dir, "$id.json")

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_BYTES = 32L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 512L * 1024 * 1024
        private val idPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

        /** Identifiers become file names, so only a canonical UUID is accepted. */
        fun isValidId(id: String) = idPattern.matches(id)
    }
}
