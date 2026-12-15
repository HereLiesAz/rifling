import androidx.compose.runtime.Composable
import com.azzahid.jezail.ui.components.RiflingShell
import com.azzahid.jezail.ui.model.*
import com.azzahid.jezail.ui.screens.patch.PatchActions
import com.azzahid.jezail.ui.screens.patch.PatchScreen

@Composable fun PatchCase(state: PatchUiState) {
    RiflingShell(Destination.Patch, {}, emptyList(), null) { PatchScreen(state, PatchActions({}, {}, {}, {}, {}, {}, {})) }
}

fun patchPreviews() {
    val empty = PatchUiState(null, null, null, null, false, null, null, false)
    renderPng("patch-empty", height = 1500) { PatchCase(empty) }
    val built = PatchUiState(
        PickedFile("app-release.apk"), PatchSetUi("debuggable-variant", 3, "Turns on debuggable and adds INTERNET."), null, PickedFile("release.p12"),
        false, null,
        PatchResultUi(3, true, "Verified (v2, v3)", "7ae15b266b58c51b1b4765a573e4dd609d5a14908bb9eb6662e8fbc6797317b1", 18_204_331, listOf("Manifest: debuggable false to true", "Permissions: +android.permission.INTERNET")),
        true,
    )
    renderPng("patch-merging", height = 1500) { PatchCase(empty.copy(task = PatchTaskUi(PatchTaskKind.Apk, "Copying 2 of 3", 0.31f))) }
    renderPng("patch-built", height = 2300) { PatchCase(built) }
}
