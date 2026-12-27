package com.azzahid.jezail.ui.model

/** The areas of the Device destination: what the bridge's web interface shows about the phone, kept in the app. */
enum class DeviceSection(val label: String) {
    Info("Info"),
    Logs("Logs"),
    Files("Files"),
    Processes("Processes"),
    System("System"),
}

/** The log buffers the bridge serves, in the order it lists them. */
enum class LogBuffer(val label: String) {
    Main("Main"),
    System("System"),
    Kernel("Kernel"),
    Radio("Radio"),
    Crash("Crash"),
    Events("Events"),
}

data class ProcessRow(val pid: Int, val user: String, val name: String, val rssKb: Long?)

/** A titled group of name/value rows: one block of the Info or System section. */
data class DeviceGroup(val title: String, val rows: List<Pair<String, String>>)

data class DeviceUiState(
    val section: DeviceSection = DeviceSection.Info,
    val loading: Boolean = false,
    val groups: List<DeviceGroup> = emptyList(),
    val buffer: LogBuffer = LogBuffer.Main,
    val filter: String = "",
    val lines: List<String> = emptyList(),
    val processes: List<ProcessRow> = emptyList(),
    val problem: String? = null,
    val done: String? = null,
)

/** Turns the nested maps the managers return into flat name/value rows, as the web interface shows them. Pure, so it is tested. */
object DeviceRows {
    fun flatten(map: Map<String, Any?>, prefix: String = ""): List<Pair<String, String>> =
        map.entries.flatMap { (key, value) ->
            val name = if (prefix.isEmpty()) key else "$prefix.$key"
            when (value) {
                null -> listOf(name to "—")
                is Map<*, *> -> flatten(value.entries.associate { it.key.toString() to it.value }, name)
                is Iterable<*> -> value.mapIndexed { i, item ->
                    if (item is Map<*, *>) flatten(item.entries.associate { it.key.toString() to it.value }, "$name[$i]") else listOf("$name[$i]" to item.toString())
                }.flatten()
                else -> listOf(name to value.toString())
            }
        }

    /** Process rows from the manager's maps; a row without a pid is dropped, and the list is ordered by memory, largest first. */
    fun processes(raw: List<Map<String, Any?>>): List<ProcessRow> =
        raw.mapNotNull { m ->
            val pid = (m["pid"] as? Number)?.toInt() ?: return@mapNotNull null
            ProcessRow(pid, m["user"]?.toString().orEmpty(), m["name"]?.toString().orEmpty(), (m["rss"] as? Number)?.toLong())
        }.sortedByDescending { it.rssKb ?: -1L }
}

/** One entry of a directory listing. [mode] is the symbolic mode as the bridge reports it (for example `drwxr-xr-x`). */
data class FileRow(val name: String, val path: String, val directory: Boolean, val size: String, val mode: String, val owner: String, val modified: String)

/** The Files section: where the browser is, what is listed, and the text file open for viewing or editing, if any. */
data class FilesUiState(
    val path: String = "/sdcard",
    val entries: List<FileRow> = emptyList(),
    val open: String? = null,
    val content: String = "",
    val dirty: Boolean = false,
    val loading: Boolean = false,
    val problem: String? = null,
    val done: String? = null,
)

object FileRows {
    fun rows(raw: List<Map<String, Any?>>): List<FileRow> = raw.mapNotNull { m ->
        val path = m["path"]?.toString() ?: return@mapNotNull null
        FileRow(
            name = m["name"]?.toString() ?: path.substringAfterLast('/'),
            path = path,
            directory = m["isDirectory"] == true,
            size = m["sizeFormatted"]?.toString().orEmpty(),
            mode = m["permissions"]?.toString().orEmpty(),
            owner = listOfNotNull(m["owner"], m["group"]).joinToString(":"),
            modified = m["lastModifiedFormatted"]?.toString().orEmpty(),
        )
    }

    /** The parent of [path]; the root is its own parent. */
    fun parent(path: String): String {
        val trimmed = path.trimEnd('/')
        val up = trimmed.substringBeforeLast('/', "")
        return if (up.isEmpty()) "/" else up
    }

    fun child(dir: String, name: String): String = if (dir == "/") "/$name" else "${dir.trimEnd('/')}/$name"

    /** A bare name only: no separator, not `.` or `..`, so a rename or new folder cannot leave the directory shown. */
    fun validName(name: String): Boolean = name.isNotBlank() && '/' !in name && name != "." && name != ".." && '\u0000' !in name
}
