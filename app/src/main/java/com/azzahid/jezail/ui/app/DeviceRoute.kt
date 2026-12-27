package com.azzahid.jezail.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.model.UiMessage
import com.azzahid.jezail.ui.screens.device.DeviceActions
import com.azzahid.jezail.ui.screens.device.DeviceScreen
import com.azzahid.jezail.ui.screens.device.FilesActions
import com.azzahid.jezail.ui.viewmodels.DeviceViewModel
import com.azzahid.jezail.ui.viewmodels.FilesViewModel

/** Device, wired to [DeviceViewModel]: reads load when the destination opens; results and failures go to the shell's notice slot. */
@Composable
fun DeviceRoute(onMessage: (UiMessage?) -> Unit, modifier: Modifier = Modifier) {
    val vm: DeviceViewModel = viewModel()
    val state by vm.state.collectAsState()
    val files: FilesViewModel = viewModel()
    val fileState by files.state.collectAsState()
    val context = LocalContext.current
    val notice = rememberTransientNotice()
    LaunchedEffect(Unit) { vm.refresh() }
    LaunchedEffect(state.done, state.problem) {
        state.done?.let { notice.done(it) }
        state.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(fileState.done, fileState.problem) {
        fileState.done?.let { notice.done(it) }
        fileState.problem?.let { notice.problem(it) }
    }
    LaunchedEffect(state.section) { if (state.section == com.azzahid.jezail.ui.model.DeviceSection.Files) files.reload() }
    PublishMessage(notice.message, onMessage)
    DeviceScreen(
        state,
        DeviceActions(
            onSection = vm::select,
            onRefresh = { if (state.section == com.azzahid.jezail.ui.model.DeviceSection.Files) files.reload() else vm.refresh() },
            onBuffer = vm::setBuffer,
            onFilter = vm::setFilter,
            onClearLogs = vm::clearLogs,
            onKill = vm::kill,
            onSelinux = vm::toggleSelinux,
            onCopy = { label, text -> copyAndNotify(context, notice, label, text) },
        ),
        fileState,
        FilesActions(
            onGo = files::go, onUp = files::up, onView = files::view, onEdit = files::edit, onSave = files::save,
            onClose = files::close, onMkdir = files::mkdir, onRename = files::rename, onChmod = files::chmod, onDelete = files::delete,
        ),
        modifier,
    )
}
