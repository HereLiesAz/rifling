package com.azzahid.jezail.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.model.UiMessage
import com.azzahid.jezail.ui.screens.device.DeviceActions
import com.azzahid.jezail.ui.screens.device.DeviceScreen
import com.azzahid.jezail.ui.screens.device.FilesActions
import com.azzahid.jezail.ui.viewmodels.DeviceViewModel
import com.azzahid.jezail.ui.viewmodels.FilesViewModel
import com.azzahid.jezail.ui.viewmodels.PackagesViewModel
import com.azzahid.jezail.ui.viewmodels.AppDataViewModel
import com.azzahid.jezail.ui.viewmodels.CertsViewModel
import com.azzahid.jezail.ui.viewmodels.ControlsViewModel
import com.azzahid.jezail.ui.viewmodels.FridaViewModel
import com.azzahid.jezail.ui.screens.device.FridaActions
import com.azzahid.jezail.ui.screens.device.MirrorActions
import com.azzahid.jezail.ui.screens.device.TerminalActions
import com.azzahid.jezail.ui.screens.device.ControlsActions
import com.azzahid.jezail.ui.screens.device.AppDataActions
import com.azzahid.jezail.ui.screens.device.CertsActions
import com.azzahid.jezail.ui.screens.device.PackagesActions

/** Device, wired to [DeviceViewModel]: reads load when the destination opens; results and failures go to the shell's notice slot. */
@Composable
fun DeviceRoute(onMessage: (UiMessage?) -> Unit, modifier: Modifier = Modifier) {
    val vm: DeviceViewModel = viewModel()
    val state by vm.state.collectAsState()
    val files: FilesViewModel = viewModel()
    val fileState by files.state.collectAsState()
    val pkgs: PackagesViewModel = viewModel()
    val pkgState by pkgs.state.collectAsState()
    val data: AppDataViewModel = viewModel()
    val dataState by data.state.collectAsState()
    val certs: CertsViewModel = viewModel()
    val certState by certs.state.collectAsState()
    val controls: ControlsViewModel = viewModel()
    val controlState by controls.state.collectAsState()
    val mirror: com.azzahid.jezail.ui.viewmodels.MirrorViewModel = viewModel()
    val mirrorState by mirror.state.collectAsState()
    val terminal: com.azzahid.jezail.ui.viewmodels.TerminalViewModel = viewModel()
    val terminalState by terminal.state.collectAsState()
    var pendingFolder by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var pendingExport by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Pair<String, Boolean>?>(null) }
    val saveFolder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val path = pendingFolder
        pendingFolder = null
        if (uri != null && path != null) files.downloadFolder(path, uri)
    }
    val saveExport = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val job = pendingExport
        pendingExport = null
        if (uri != null && job != null) pkgs.export(job.first, job.second, uri)
    }
    val frida: FridaViewModel = viewModel()
    val fridaState by frida.state.collectAsState()
    val context = LocalContext.current
    val notice = rememberTransientNotice()
    var pendingDownload by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val pickUpload = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) files.upload(uri)
    }
    val saveCopy = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val path = pendingDownload
        pendingDownload = null
        if (uri != null && path != null) files.download(path, uri)
    }
    val pickInstall = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pkgs.install(uri, force = true, grant = false)
    }
    val pickCert = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { readCapped(it, 64 * 1024 + 1) } }.getOrNull()
            if (bytes == null || bytes.isEmpty() || bytes.size > 64 * 1024) notice.problem("That file is not a readable certificate (at most 64 KiB).") else certs.install(bytes)
        }
    }
    LaunchedEffect(Unit) { vm.refresh() }
    LaunchedEffect(state.done, state.problem) {
        state.done?.let { notice.done(it) }
        state.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(fileState.done, fileState.problem) {
        fileState.done?.let { notice.done(it) }
        fileState.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(pkgState.done, pkgState.problem) {
        pkgState.done?.let { notice.done(it) }
        pkgState.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(dataState.done, dataState.problem) {
        dataState.done?.let { notice.done(it) }
        dataState.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(controlState.done, controlState.problem) {
        controlState.done?.let { notice.done(it) }
        controlState.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(fridaState.done, fridaState.problem) {
        fridaState.done?.let { notice.done(it) }
        fridaState.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(certState.done, certState.problem) {
        certState.done?.let { notice.done(it) }
        certState.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(state.section) {
        if (state.section != com.azzahid.jezail.ui.model.DeviceSection.Mirror) mirror.stop()
        when (state.section) {
            com.azzahid.jezail.ui.model.DeviceSection.Packages -> pkgs.reload()
            com.azzahid.jezail.ui.model.DeviceSection.Certs -> certs.reload()
            com.azzahid.jezail.ui.model.DeviceSection.Frida -> frida.refresh()
            else -> Unit
        }
    }
    LaunchedEffect(state.section) { if (state.section == com.azzahid.jezail.ui.model.DeviceSection.Files) files.reload() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { mirror.stop(); terminal.close(); vm.stopLive() } }
    PublishMessage(notice.message, onMessage)
    DeviceScreen(
        state,
        DeviceActions(
            onSection = vm::select,
            onRefresh = {
                when (state.section) {
                    com.azzahid.jezail.ui.model.DeviceSection.Files -> files.reload()
                    com.azzahid.jezail.ui.model.DeviceSection.Packages -> pkgs.reload()
                    com.azzahid.jezail.ui.model.DeviceSection.Certs -> certs.reload()
                    com.azzahid.jezail.ui.model.DeviceSection.Frida -> frida.refresh()
                    com.azzahid.jezail.ui.model.DeviceSection.AppData -> data.load()
                    else -> vm.refresh()
                }
            },
            onBuffer = vm::setBuffer,
            onFilter = vm::setFilter,
            onClearLogs = vm::clearLogs,
            onKill = vm::kill,
            onSelinux = vm::toggleSelinux,
            onSetProxy = vm::setProxy, onClearProxy = vm::clearProxy, onSetDns = vm::setDns, onClearDns = vm::clearDns,
            onSetProperty = vm::setProperty, onLive = { on -> if (on) vm.startLive() else vm.stopLive() },
            onCopy = { label, text -> copyAndNotify(context, notice, label, text) },
        ),
        fileState,
        FilesActions(
            onGo = files::go, onUp = files::up, onView = files::view, onEdit = files::edit, onSave = files::save,
            onClose = files::close, onMkdir = files::mkdir, onRename = files::rename, onChmod = files::chmod, onDelete = files::delete,
            onUpload = { pickUpload.launch(arrayOf("*/*")) },
            onDownload = { path -> pendingDownload = path; saveCopy.launch(path.substringAfterLast('/')) },
            onDownloadFolder = { path -> pendingFolder = path; saveFolder.launch(path.trimEnd('/').substringAfterLast('/') + ".zip") },
        ),
        pkgState,
        PackagesActions(
            onScope = pkgs::setScope, onQuery = pkgs::setQuery, onOpen = pkgs::open, onClose = pkgs::close, onLaunch = pkgs::launch,
            onStop = pkgs::stop, onClearData = pkgs::clearData, onClearCache = pkgs::clearCache, onUninstall = pkgs::uninstall,
            onGrant = pkgs::grant, onRevoke = pkgs::revoke,
            onInstall = { pickInstall.launch(arrayOf("*/*")) }, onSetAppOp = pkgs::setAppOp, onResetAppOps = pkgs::resetAppOps,
            onSaveApk = { pkg -> pendingExport = pkg to false; saveExport.launch("$pkg.apk") },
            onBackup = { pkg -> pendingExport = pkg to true; saveExport.launch("$pkg-backup.zip") },
        ),
        dataState,
        AppDataActions(
            onPackage = data::setPackage, onLoad = data::load, onOpenPrefs = data::openPrefs, onDeletePref = data::deletePref,
            onOpenDb = data::openDb, onPutPref = data::putPref, onSchema = data::showSchema, onSql = data::setSql, onQuery = data::query, onExecute = data::execute,
        ),
        certState,
        CertsActions(onScope = certs::setSystem, onInstall = { pickCert.launch(arrayOf("*/*")) }, onRemove = certs::remove),
        controlState,
        ControlsActions(
            onEdit = controls::edit, onKey = controls::key, onType = controls::type, onKeycode = controls::sendKeycode, onReadClipboard = controls::readClipboard,
            onWriteClipboard = controls::writeClipboard, onClearClipboard = controls::clearClipboard, onScreenshot = controls::screenshot,
            onSendIntent = controls::sendIntent,
        ),
        fridaState,
        FridaActions(onStart = frida::start, onStop = frida::stop, onInstall = frida::install, onUpdate = frida::update),
        mirrorState,
        MirrorActions(onStart = mirror::start, onStop = mirror::stop, onQuality = mirror::setQuality, onScale = mirror::setScale),
        terminalState,
        TerminalActions(onOpen = terminal::open, onClose = terminal::close, onCommand = terminal::setCommand, onRun = terminal::run),
        modifier,
    )
}

/** Reads at most [limit] bytes, so a huge file picked by mistake is never loaded whole. */
private fun readCapped(input: java.io.InputStream, limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = input.read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
