package com.azzahid.jezail.ui.model

/** The areas of the Device destination: what the bridge's web interface shows about the phone, kept in the app. */
enum class DeviceSection(val label: String) {
    Info("Info"),
    Logs("Logs"),
    Files("Files"),
    Packages("Packages"),
    AppData("App data"),
    Certs("Certs"),
    Controls("Controls"),
    Frida("Frida"),
    Mirror("Mirror"),
    Terminal("Terminal"),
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
    val live: Boolean = false,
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

enum class PackageScope(val label: String) { User("User"), System("System"), All("All") }

data class PackageRow(val packageName: String, val name: String, val running: Boolean, val canLaunch: Boolean, val system: Boolean)

/** What the app shows for the package opened: its permissions (granted or not), whether it is debuggable, and its signing certificates. */
data class PackageDetail(
    val packageName: String,
    val debuggable: Boolean,
    val permissions: List<Pair<String, Boolean>>,
    val signatures: List<Pair<String, String>>,
    val appOps: List<String> = emptyList(),
)

data class PackagesUiState(
    val installing: Boolean = false,
    val scope: PackageScope = PackageScope.User,
    val query: String = "",
    val all: List<PackageRow> = emptyList(),
    val detail: PackageDetail? = null,
    val loading: Boolean = false,
    val problem: String? = null,
    val done: String? = null,
) {
    val shown: List<PackageRow> get() = PackageRows.filter(all, query)
}

object PackageRows {
    /** Name or package contains the query, ignoring case; running apps first, then by name. */
    fun filter(rows: List<PackageRow>, query: String): List<PackageRow> {
        val q = query.trim()
        return rows.filter { q.isEmpty() || it.name.contains(q, true) || it.packageName.contains(q, true) }
            .sortedWith(compareByDescending<PackageRow> { it.running }.thenBy { it.name.lowercase() })
    }

    /** Requested permissions with their grant state, granted first. */
    fun permissions(all: List<String>, granted: List<String>): List<Pair<String, Boolean>> {
        val g = granted.toSet()
        return all.distinct().map { it to (it in g) }.sortedWith(compareByDescending<Pair<String, Boolean>> { it.second }.thenBy { it.first })
    }
}

data class CertRow(val hash: String, val subject: String, val issuer: String, val validTo: String, val problem: String?)

/** Certificates and app data share one section each; both are plain lists, so their state is small. */
data class CertsUiState(
    val system: Boolean = false,
    val rows: List<CertRow> = emptyList(),
    val loading: Boolean = false,
    val problem: String? = null,
    val done: String? = null,
)

object CertRows {
    fun rows(raw: List<Map<String, Any?>>): List<CertRow> = raw.map { m ->
        CertRow(
            hash = m["hash"]?.toString().orEmpty(),
            subject = m["subject"]?.toString() ?: m["file"]?.toString().orEmpty(),
            issuer = m["issuer"]?.toString().orEmpty(),
            validTo = m["notAfter"]?.toString().orEmpty(),
            problem = m["error"]?.toString(),
        )
    }.sortedBy { it.subject.lowercase() }
}

data class AppDataUiState(
    val pkg: String = "",
    val prefsFiles: List<String> = emptyList(),
    val prefs: List<Pair<String, String>> = emptyList(),
    val prefsOpen: String? = null,
    val databases: List<String> = emptyList(),
    val dbOpen: String? = null,
    val tables: List<String> = emptyList(),
    val schema: String = "",
    val sql: String = "",
    val result: String = "",
    val loading: Boolean = false,
    val problem: String? = null,
    val done: String? = null,
)

enum class IntentKind(val label: String, val command: String) {
    Activity("Activity", "am start"),
    Broadcast("Broadcast", "am broadcast"),
    Service("Service", "am startservice"),
}

data class ControlsUiState(
    val text: String = "",
    val keycode: String = "",
    val clipboard: String = "",
    val kind: IntentKind = IntentKind.Activity,
    val action: String = "",
    val pkg: String = "",
    val cls: String = "",
    val data: String = "",
    val shot: ByteArray? = null,
    val output: String = "",
    val problem: String? = null,
    val done: String? = null,
) {
    // A hand-written equals/hashCode, since shot is a ByteArray (reference equality by default) compared by content.
    // The previous version called copy(shot = null) == other.copy(shot = null), which re-invokes this very equals
    // on the copies and never reaches a base case: a StackOverflowError on every comparison, every time, caught
    // from a real device crash log. Compare every field directly instead.
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ControlsUiState) return false
        return text == other.text && keycode == other.keycode && clipboard == other.clipboard &&
            kind == other.kind && action == other.action && pkg == other.pkg && cls == other.cls &&
            data == other.data && output == other.output && problem == other.problem && done == other.done &&
            (shot?.contentEquals(other.shot) ?: (other.shot == null))
    }

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + keycode.hashCode()
        result = 31 * result + clipboard.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + action.hashCode()
        result = 31 * result + pkg.hashCode()
        result = 31 * result + cls.hashCode()
        result = 31 * result + data.hashCode()
        result = 31 * result + output.hashCode()
        result = 31 * result + (problem?.hashCode() ?: 0)
        result = 31 * result + (done?.hashCode() ?: 0)
        result = 31 * result + (shot?.contentHashCode() ?: 0)
        return result
    }
}

object IntentFields {
    /** The `intent` map the bridge's `buildAmCommand` takes: blank fields are left out, so an empty form builds nothing. */
    fun toMap(s: ControlsUiState): Map<String, Any?> = buildMap {
        s.action.trim().takeIf { it.isNotEmpty() }?.let { put("action", it) }
        s.pkg.trim().takeIf { it.isNotEmpty() }?.let { put("package", it) }
        s.cls.trim().takeIf { it.isNotEmpty() }?.let { put("class", it) }
        s.data.trim().takeIf { it.isNotEmpty() }?.let { put("data", it) }
    }
}

data class FridaUiState(
    val running: Boolean = false,
    val port: String = "",
    val version: String = "",
    val installPath: String = "",
    val busy: String? = null,
    val problem: String? = null,
    val done: String? = null,
)

/** The live screen: the latest JPEG frame, and how it is captured. */
data class MirrorUiState(
    val running: Boolean = false,
    val frame: ByteArray? = null,
    val frames: Int = 0,
    val quality: Int = 50,
    val scale: Float = 0.5f,
    val problem: String? = null,
) {
    override fun equals(other: Any?) = other is MirrorUiState && running == other.running && frames == other.frames && quality == other.quality && scale == other.scale && problem == other.problem
    override fun hashCode() = frames * 31 + quality
}

/** The root shell: what it has printed (bounded), the command being typed, and whether the shell is open. */
data class TerminalUiState(
    val open: Boolean = false,
    val output: String = "",
    val command: String = "",
    val cwd: String = "",
    val problem: String? = null,
)

object LiveLog {
    const val MAX_LINES = 500

    /** Keeps the newest [MAX_LINES]: a live stream never grows without bound. */
    fun append(lines: List<String>, line: String): List<String> = (lines + line).takeLast(MAX_LINES)
}

object TerminalText {
    const val MAX_CHARS = 30_000
    const val MARKER = "__RIFLING_PWD__"

    /** Appends shell output, drops what exceeds the cap from the front, and pulls the working-directory marker out of the text. */
    fun append(output: String, chunk: String): Pair<String, String?> {
        val re = Regex(Regex.escape(MARKER) + "(.*?)" + Regex.escape(MARKER))
        val cwd = re.findAll(chunk).lastOrNull()?.groupValues?.get(1)
        val clean = re.replace(chunk, "")
        return (output + clean).takeLast(MAX_CHARS) to cwd
    }
}
