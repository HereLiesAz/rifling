package com.azzahid.jezail.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.azzahid.jezail.ui.viewmodels.PatchWorkspaceViewModel
import compose.conveyance.ConveyWeight
import compose.conveyance.foundation.ConveyOffer
import compose.conveyance.foundation.ConveyOfferPhase
import compose.conveyance.foundation.ConveyOutcome

/**
 * Apply a developer-supplied patch set to a developer-owned or authorized APK, sign it with a supplied key, and save
 * the result with its provenance. The original file is never modified; nothing is installed.
 */
@Composable
fun PatchWorkspaceSection(model: PatchWorkspaceViewModel = viewModel()) {
    val state by model.state.collectAsState()
    var passphrase by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("") }
    val any = arrayOf("*/*")
    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.chooseApk(uri) }
    val bundlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.chooseBundle(uri) }
    val keystorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) model.chooseKeystore(uri) }
    val apkSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) {
        uri -> if (uri != null) model.saveApk(uri)
    }
    val provenanceSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        uri -> if (uri != null) model.saveProvenance(uri)
    }
    val phase = if (state.busy) ConveyOfferPhase.Progress else ConveyOfferPhase.Invite

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Patch workspace")
        Text("For apps you own or are authorized to test. Patches must name the exact bytes they replace; the original APK is never modified and nothing is installed.")
        ConveyOffer(
            purpose = "Choose the APK to patch",
            phase = phase,
            weight = ConveyWeight.Secondary,
            outcome = ConveyOutcome.StateChange("Copy the chosen APK to private scratch storage"),
            onInvoke = { apkPicker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "application/zip")) }
        ) { Text(state.apkName?.let { "APK: $it · Choose another" } ?: "Choose APK") }
        ConveyOffer(
            purpose = "Choose the patch-set document",
            phase = phase,
            weight = ConveyWeight.Secondary,
            outcome = ConveyOutcome.StateChange("Read and validate the patch-set document"),
            onInvoke = { bundlePicker.launch(any) }
        ) { Text(state.bundleSummary ?: "Choose patch set (JSON)") }
        state.bundleError?.let { Text("Patch set rejected: $it") }
        ConveyOffer(
            purpose = "Choose a PKCS#12 signing keystore (optional)",
            phase = phase,
            weight = ConveyWeight.Supporting,
            outcome = ConveyOutcome.StateChange("Copy the keystore to private scratch storage until the build ends"),
            onInvoke = { keystorePicker.launch(any) }
        ) { Text(state.keystoreName?.let { "Keystore: $it · Choose another" } ?: "Choose signing keystore (leave empty for an unsigned build)") }
        if (state.keystoreName != null) {
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text("Keystore passphrase") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = alias,
                onValueChange = { alias = it },
                label = { Text("Key alias (only if the keystore holds several)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        ConveyOffer(
            purpose = "Apply the patch set and build the patched APK",
            phase = phase,
            weight = ConveyWeight.Secondary,
            outcome = ConveyOutcome.StateChange("Create a new patched APK in scratch storage; the original is untouched"),
            onInvoke = {
                val chars = passphrase.toCharArray()
                passphrase = ""
                model.build(chars, alias)
            }
        ) { Text(if (state.busy) "Working" else "Build patched APK") }
        state.error?.let { Text("Failed: $it") }
        state.result?.let { Text(it) }
        if (state.canSave) {
            ConveyOffer(
                purpose = "Save the patched APK",
                phase = phase,
                weight = ConveyWeight.Secondary,
                outcome = ConveyOutcome.StateChange("Write the patched APK to a document you choose"),
                onInvoke = { apkSaver.launch("patched.apk") }
            ) { Text("Save patched APK") }
            ConveyOffer(
                purpose = "Save the provenance record",
                phase = phase,
                weight = ConveyWeight.Supporting,
                outcome = ConveyOutcome.StateChange("Write the provenance JSON to a document you choose"),
                onInvoke = { provenanceSaver.launch("patched.apk.provenance.json") }
            ) { Text("Save provenance") }
        }
        ConveyOffer(
            purpose = "Discard the workspace",
            phase = ConveyOfferPhase.Invite,
            weight = ConveyWeight.Supporting,
            outcome = ConveyOutcome.StateChange("Delete all scratch files and clear the selections"),
            onInvoke = { passphrase = ""; alias = ""; model.clear() }
        ) { Text("Discard workspace") }
    }
}
