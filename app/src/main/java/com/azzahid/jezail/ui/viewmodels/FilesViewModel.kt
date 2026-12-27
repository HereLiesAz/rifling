package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import android.provider.OpenableColumns
import com.azzahid.jezail.JezailApp
import com.azzahid.jezail.core.services.withRootFSFile
import com.azzahid.jezail.features.managers.FileManager
import com.azzahid.jezail.ui.model.FileRows
import com.azzahid.jezail.ui.model.FilesUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The file browser: the same [FileManager] the bridge's `/api/files` routes use, so root access and its limits are identical. */
class FilesViewModel : ViewModel() {
    private val _state = MutableStateFlow(FilesUiState())
    val state: StateFlow<FilesUiState> = _state

    fun go(path: String) {
        _state.update { it.copy(loading = true, problem = null, done = null) }
        viewModelScope.launch {
            runCatching { FileRows.rows(FileManager.listDirectory(path)) }
                .onSuccess { rows -> _state.update { it.copy(path = path, entries = rows, loading = false, open = null, content = "", dirty = false) } }
                .onFailure { e -> _state.update { it.copy(loading = false, problem = "Could not open $path: ${e.message ?: e::class.java.simpleName}") } }
        }
    }

    fun up() = go(FileRows.parent(_state.value.path))
    fun reload() = go(_state.value.path)

    fun view(path: String) {
        viewModelScope.launch {
            runCatching { FileManager.readFile(path) }
                .onSuccess { text -> _state.update { it.copy(open = path, content = text, dirty = false, problem = null) } }
                .onFailure { e -> _state.update { it.copy(problem = "Could not read $path: ${e.message ?: e::class.java.simpleName}") } }
        }
    }

    fun edit(text: String) = _state.update { it.copy(content = text, dirty = true) }
    fun close() = _state.update { it.copy(open = null, content = "", dirty = false) }

    fun save() {
        val s = _state.value
        val path = s.open ?: return
        run("Saved ${path.substringAfterLast('/')}.", "Could not save $path") { FileManager.writeFile(path, s.content); _state.update { it.copy(dirty = false) } }
    }

    fun mkdir(name: String) {
        if (!FileRows.validName(name)) return problem("A folder name cannot be empty or contain a slash.")
        run("Created $name.", "Could not create $name", reload = true) { FileManager.createDirectory(FileRows.child(_state.value.path, name)) }
    }

    fun rename(from: String, to: String) {
        if (!FileRows.validName(to)) return problem("A name cannot be empty or contain a slash.")
        run("Renamed to $to.", "Could not rename", reload = true) { FileManager.renameFile(from, FileRows.child(FileRows.parent(from), to)) }
    }

    fun delete(path: String) = run("Deleted ${path.substringAfterLast('/')}.", "Could not delete $path", reload = true) { FileManager.removeFile(path) }

    fun chmod(path: String, octal: String) {
        if (!octal.matches(Regex("[0-7]{3,4}"))) return problem("A mode is three or four octal digits, for example 644.")
        run("Mode of ${path.substringAfterLast('/')} is now $octal.", "Could not change the mode", reload = true) { FileManager.changePermissions(path, octal) }
    }

    /** Copies the chosen document into the folder shown. An existing file is never overwritten, as with the bridge's upload. */
    fun upload(uri: Uri) {
        val dir = _state.value.path
        run("Uploaded.", "Could not upload", reload = true) {
            val resolver = JezailApp.appContext.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }.orEmpty()
            require(FileRows.validName(name)) { "The chosen file has no usable name" }
            val target = FileRows.child(dir, name)
            withRootFSFile(target) { df ->
                require(!df.exists()) { "File exists: $target" }
                val input = requireNotNull(resolver.openInputStream(uri)) { "The chosen file cannot be read" }
                input.use { i -> df.newOutputStream().use { o -> i.copyTo(o) } }
            }
        }
    }

    /** Copies one file out to the chosen document. A folder is refused: the web interface zips it, the app does not. */
    fun download(path: String, uri: Uri) = run("Saved ${path.substringAfterLast('/')}.", "Could not save $path") {
        withRootFSFile(path) { src ->
            require(src.isFile) { "Only a single file can be saved; a folder is not zipped here" }
            val out = requireNotNull(JezailApp.appContext.contentResolver.openOutputStream(uri)) { "The destination cannot be written" }
            src.newInputStream().use { i -> out.use { o -> i.copyTo(o) } }
        }
    }

    /**
     * Saves a folder as a zip to the chosen document, as the bridge's download route does. The folder is copied out first and refused
     * above [MAX_FOLDER_BYTES], so a huge tree cannot fill the phone.
     */
    fun downloadFolder(path: String, uri: Uri) = run("Saved ${path.substringAfterLast('/')}.zip.", "Could not save $path") {
        val ctx = JezailApp.appContext
        val tmp = java.io.File(ctx.cacheDir, "folder_${System.nanoTime()}").also { it.mkdirs() }
        try {
            withRootFSFile(path) { src ->
                require(src.isDirectory) { "Not a folder" }
                val total = src.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                require(total <= MAX_FOLDER_BYTES) { "The folder is ${total / (1024 * 1024)} MiB; the limit is ${MAX_FOLDER_BYTES / (1024 * 1024)} MiB" }
                src.copyRecursively(java.io.File(tmp, "x"), overwrite = true)
            }
            val out = requireNotNull(ctx.contentResolver.openOutputStream(uri)) { "The destination cannot be written" }
            java.util.zip.ZipOutputStream(out.buffered()).use { zos ->
                val root = java.io.File(tmp, "x")
                root.walkTopDown().filter { it.isFile }.forEach { f ->
                    zos.putNextEntry(java.util.zip.ZipEntry(f.relativeTo(root).path))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    private companion object { const val MAX_FOLDER_BYTES = 512L * 1024 * 1024 }

    private fun problem(text: String) = _state.update { it.copy(problem = text, done = null) }

    private fun run(ok: String, bad: String, reload: Boolean = false, block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }
                .onSuccess { _state.update { it.copy(done = ok, problem = null) }; if (reload) reload() }
                .onFailure { e -> problem("$bad: ${e.message ?: e::class.java.simpleName}") }
        }
    }
}
