package com.azzahid.jezail.features.managers

import com.azzahid.jezail.core.api.routes.isSingleSelect
import com.azzahid.jezail.core.api.routes.parseSharedPrefsXml
import com.azzahid.jezail.core.api.routes.parseSqliteJson
import com.azzahid.jezail.core.api.routes.prefKeyPattern
import com.azzahid.jezail.core.api.routes.sanitize
import com.azzahid.jezail.core.api.routes.shellExec
import com.azzahid.jezail.core.api.routes.tablePattern
import com.azzahid.jezail.core.api.routes.validateDbName
import com.azzahid.jezail.core.api.routes.validatePackage

/**
 * What the bridge's `/api/appdata` routes do, for the app's own screens. The validation and quoting are the routes' own (the same
 * functions), so a name that the bridge refuses is refused here. A query is a single SELECT run read-only; [execute] is the one writer
 * and is separate on purpose, so the screen can guard it.
 */
object AppDataManager {
    private fun base(pkg: String) = "/data/data/${validatePackage(pkg)}"

    suspend fun prefsFiles(pkg: String): List<String> =
        shellExec("ls ${sanitize(base(pkg) + "/shared_prefs/")} 2>/dev/null").out.map { it.trim() }.filter { it.endsWith(".xml") }

    suspend fun prefs(pkg: String, name: String): Map<String, Any?> {
        require(name.endsWith(".xml") && ".." !in name && '/' !in name) { "Invalid preferences file name" }
        val r = shellExec("cat ${sanitize(base(pkg) + "/shared_prefs/" + name)}")
        require(r.isSuccess) { "Failed to read preferences file: ${r.err.joinToString()}" }
        return parseSharedPrefsXml(r.out.joinToString("\n"))
    }

    suspend fun databases(pkg: String): List<String> =
        shellExec("ls ${sanitize(base(pkg) + "/databases/")} 2>/dev/null").out
            .map { it.trim() }.filter { it.isNotBlank() && !it.endsWith("-journal") && !it.endsWith("-wal") && !it.endsWith("-shm") }

    private fun db(pkg: String, name: String) = sanitize(base(pkg) + "/databases/" + validateDbName(name))

    suspend fun tables(pkg: String, name: String): List<String> {
        val r = shellExec("sqlite3 ${db(pkg, name)} '.tables'")
        require(r.isSuccess) { "Failed to list tables: ${r.err.joinToString()}" }
        return r.out.flatMap { it.split(Regex("\\s+")) }.filter { it.isNotBlank() }
    }

    suspend fun schema(pkg: String, name: String, table: String): String {
        require(tablePattern.matches(table) && table.matches(Regex("^[a-zA-Z_][a-zA-Z0-9_]*$"))) { "Invalid table name" }
        val r = shellExec("sqlite3 ${db(pkg, name)} ${sanitize(".schema $table")}")
        require(r.isSuccess) { "Failed to get schema: ${r.err.joinToString()}" }
        return r.out.joinToString("\n")
    }

    suspend fun query(pkg: String, name: String, sql: String): String {
        require(isSingleSelect(sql)) { "Only a single SELECT statement is allowed" }
        val r = shellExec("sqlite3 -readonly -json ${db(pkg, name)} ${sanitize(sql)}")
        require(r.isSuccess) { "Query failed: ${r.err.joinToString()}" }
        return parseSqliteJson(r.out.joinToString("\n")).toString()
    }

    suspend fun execute(pkg: String, name: String, sql: String) {
        require(sql.isNotBlank()) { "SQL statement cannot be empty" }
        val r = shellExec("sqlite3 ${db(pkg, name)} ${sanitize(sql)}")
        require(r.isSuccess) { r.err.joinToString("\n").ifEmpty { "Execution failed" } }
    }

    suspend fun deletePref(pkg: String, name: String, key: String) {
        require(name.endsWith(".xml") && ".." !in name && '/' !in name) { "Invalid preferences file name" }
        require(prefKeyPattern.matches(key)) { "Invalid preference key" }
        val path = base(pkg) + "/shared_prefs/" + name
        val pattern = """<(string|int|long|float|boolean)\s+name="${key.replace(".", "\\.")}"[^>]*(?:>.*?</\1>|/>)\n?"""
        val r = shellExec("sed -i -E ${sanitize("/" + pattern.replace("/", "\\/") + "/d")} ${sanitize(path)}")
        require(r.isSuccess) { "Failed to delete key: ${r.err.joinToString()}" }
    }

    private val typeNames = setOf("string", "int", "long", "float", "boolean")

    private fun escapeXml(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /**
     * Sets one value in a SharedPreferences file, adding the key when absent. The key is checked like the delete route's, the type
     * must be one of the five plain ones, a number or boolean must parse, and text is XML-escaped so a value cannot add tags.
     */
    suspend fun putPref(pkg: String, name: String, key: String, value: String, type: String) {
        require(name.endsWith(".xml") && ".." !in name && '/' !in name) { "Invalid preferences file name" }
        require(prefKeyPattern.matches(key)) { "Invalid preference key" }
        require(type in typeNames) { "Unknown value type: $type" }
        when (type) {
            "int" -> requireNotNull(value.toIntOrNull()) { "Not an int: $value" }
            "long" -> requireNotNull(value.toLongOrNull()) { "Not a long: $value" }
            "float" -> requireNotNull(value.toFloatOrNull()) { "Not a float: $value" }
            "boolean" -> requireNotNull(value.toBooleanStrictOrNull()) { "Not a boolean: $value" }
        }
        val path = base(pkg) + "/shared_prefs/" + name
        val entry = if (type == "string") """<string name="$key">${escapeXml(value)}</string>""" else """<$type name="$key" value="${escapeXml(value)}" />"""
        val read = shellExec("cat ${sanitize(path)}")
        require(read.isSuccess) { "Failed to read preferences file" }
        val xml = read.out.joinToString("\n")
        val pattern = Regex("""<(string|int|long|float|boolean)\s+name="${Regex.escape(key)}"[^>]*(?:>.*?</\1>|/>)\n?""", RegexOption.DOT_MATCHES_ALL)
        val updated = if (pattern.containsMatchIn(xml)) xml.replace(pattern, java.util.regex.Matcher.quoteReplacement(entry) + "\n")
        else xml.replace("</map>", "    $entry\n</map>")
        val write = shellExec("echo ${sanitize(updated)} > ${sanitize(path)}")
        require(write.isSuccess) { "Failed to write preferences file" }
    }
}
