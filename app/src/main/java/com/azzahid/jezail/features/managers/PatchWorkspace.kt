package com.azzahid.jezail.features.managers

import com.azzahid.jezail.core.data.models.BuildComparison
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchProvenance
import com.azzahid.jezail.core.data.models.StaticArtifactReader
import com.google.gson.GsonBuilder
import java.io.File

/** The result of one build: the artifact and its provenance, both in private scratch storage until the operator saves them. */
internal class PatchBuild(
    val output: File,
    val provenance: PatchProvenance,
    val provenanceJson: String,
    /** The input and output compared by the same build comparison used for supplied builds; null if it could not be made. */
    val comparison: BuildComparison? = null,
)

/**
 * Runs one patch build from files already copied into private storage. The caller owns the passphrase array and
 * clears it; the keystore file should be deleted by the caller once this returns.
 */
internal object PatchWorkspace {

    fun build(
        apk: File,
        bundleBytes: ByteArray,
        keystore: File?,
        storePassphrase: CharArray?,
        alias: String?,
        scratchDir: File,
        outputName: String = "patched.apk",
        minSdk: Int? = null,
        gadget: FridaGadgetRequest? = null,
    ): PatchBuild {
        require(StaticNameOk.matches(outputName) && outputName.endsWith(".apk")) { "Unsupported output name" }
        val suppliedBundle = PatchBundleReader.read(bundleBytes)
        val bundle = gadget?.let { FridaGadgetPatcher.prepare(apk, suppliedBundle, it) } ?: suppliedBundle
        require((keystore == null) == (storePassphrase == null)) { "A keystore needs its passphrase" }
        val signing = keystore?.let { KeystoreSigner.load(it, requireNotNull(storePassphrase), alias?.takeIf { a -> a.isNotBlank() }) }
        scratchDir.mkdirs()
        val output = File(scratchDir, outputName)
        val baseProvenance = ApkPatcher.apply(apk, bundle.patchSet, bundle.contents, output, signing, minSdk)
        val provenance = if (gadget == null) baseProvenance else baseProvenance.copy(
            notes = baseProvenance.notes + buildList {
                add("Frida Gadget ${FridaGadgetAssets.VERSION} was injected into ${gadget.applicationClass}.")
                add("Selected lifecycle hooks: ${gadget.hooks.map { it.kind.name + "@" + it.classDescriptor }.sorted().joinToString(", ").ifEmpty { "Application.attachBaseContext@" + gadget.applicationClass }}.")
                add("Selected Gadget ABIs: ${gadget.abis.sorted().joinToString(", ")}.")
                gadget.abis.sorted().forEach { abi ->
                    add("Frida Gadget ${abi} release archive SHA-256: ${FridaGadgetAssets.assetFor(abi).sha256}.")
                }
                add("Gadget configuration: address=${gadget.settings.address}, port=${gadget.settings.port}, on_port_conflict=${gadget.settings.onPortConflict}, on_load=${gadget.settings.onLoad}, teardown=${gadget.settings.teardown}, runtime=${gadget.settings.runtime}.")
                add("Gadget configuration is libgadget.config.so using the documented listen mode.")
            }
        )
        val gson = GsonBuilder().setPrettyPrinting().create()
        val comparison = runCatching {
            BuildComparison.compare(StaticArtifactReader.fingerprint(apk), StaticArtifactReader.fingerprint(output))
        }.getOrNull()
        val tree = gson.toJsonTree(provenance).asJsonObject
        if (comparison != null) tree.add("buildComparison", gson.toJsonTree(comparison))
        return PatchBuild(output, provenance, gson.toJson(tree), comparison)
    }

    private val StaticNameOk = Regex("[A-Za-z0-9_.-]{1,100}")
}
