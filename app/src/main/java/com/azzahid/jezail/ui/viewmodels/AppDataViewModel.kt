package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.features.managers.AppDataManager
import com.azzahid.jezail.ui.model.AppDataUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** App data: shared preferences and databases of one package, through [AppDataManager] (the bridge routes' own validation and quoting). */
class AppDataViewModel : ViewModel() {
    private val _state = MutableStateFlow(AppDataUiState())
    val state: StateFlow<AppDataUiState> = _state

    fun setPackage(pkg: String) = _state.update { it.copy(pkg = pkg.trim().take(200)) }
    fun setSql(sql: String) = _state.update { it.copy(sql = sql.take(2000)) }

    private fun run(bad: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, problem = null, done = null) }
            runCatching { block() }
                .onFailure { e -> _state.update { it.copy(problem = "$bad: ${e.message ?: e::class.java.simpleName}") } }
            _state.update { it.copy(loading = false) }
        }
    }

    fun load() = run("Could not read the app's data") {
        val pkg = _state.value.pkg
        val files = AppDataManager.prefsFiles(pkg)
        val dbs = AppDataManager.databases(pkg)
        _state.update { it.copy(prefsFiles = files, databases = dbs, prefs = emptyList(), prefsOpen = null, dbOpen = null, tables = emptyList(), schema = "", result = "") }
    }

    fun openPrefs(name: String) = run("Could not read $name") {
        val map = AppDataManager.prefs(_state.value.pkg, name)
        _state.update { it.copy(prefsOpen = name, prefs = map.map { (k, v) -> k to (v?.toString() ?: "—") }.sortedBy { it.first }) }
    }

    fun deletePref(key: String) {
        val s = _state.value
        val name = s.prefsOpen ?: return
        run("Could not delete $key") {
            AppDataManager.deletePref(s.pkg, name, key)
            val map = AppDataManager.prefs(s.pkg, name)
            _state.update { it.copy(done = "Deleted $key.", prefs = map.map { (k, v) -> k to (v?.toString() ?: "—") }.sortedBy { p -> p.first }) }
        }
    }

    fun putPref(key: String, value: String, type: String) {
        val s = _state.value
        val name = s.prefsOpen ?: return
        run("Could not set $key") {
            AppDataManager.putPref(s.pkg, name, key.trim(), value, type)
            val map = AppDataManager.prefs(s.pkg, name)
            _state.update { it.copy(done = "Set $key.", prefs = map.map { (k, v) -> k to (v?.toString() ?: "—") }.sortedBy { p -> p.first }) }
        }
    }

    fun openDb(name: String) = run("Could not open $name") {
        val tables = AppDataManager.tables(_state.value.pkg, name)
        _state.update { it.copy(dbOpen = name, tables = tables, schema = "", result = "") }
    }

    fun showSchema(table: String) = run("Could not read the schema of $table") {
        val s = _state.value
        val text = AppDataManager.schema(s.pkg, s.dbOpen ?: return@run, table)
        _state.update { it.copy(schema = text) }
    }

    fun query() = run("Query failed") {
        val s = _state.value
        val out = AppDataManager.query(s.pkg, s.dbOpen ?: return@run, s.sql)
        _state.update { it.copy(result = out.take(20_000)) }
    }

    fun execute() = run("Statement failed") {
        val s = _state.value
        AppDataManager.execute(s.pkg, s.dbOpen ?: return@run, s.sql)
        _state.update { it.copy(done = "Executed.") }
    }
}
