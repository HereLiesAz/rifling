package com.azzahid.jezail.features.managers

import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchProvenance
import com.google.gson.GsonBuilder
import java.io.File

/** The result of one build: the artifact and its provenance, both in private scratch storage until the operator saves them. */
internal class PatchBuild(val output: File, val provenance: PatchProvenance, val provenanceJson: String)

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
    ): PatchBuild {
        require(StaticNameOk.matches(outputName) && outputName.endsWith(".apk")) { "Unsupported output name" }
        val bundle = PatchBundleReader.read(bundleBytes)
        require((keystore == null) == (storePassphrase == null)) { "A keystore needs its passphrase" }
        val signing = keystore?.let { KeystoreSigner.load(it, requireNotNull(storePassphrase), alias?.takeIf { a -> a.isNotBlank() }) }
        scratchDir.mkdirs()
        val output = File(scratchDir, outputName)
        val provenance = ApkPatcher.apply(apk, bundle.patchSet, bundle.contents, output, signing, minSdk)
        val json = GsonBuilder().setPrettyPrinting().create().toJson(provenance)
        return PatchBuild(output, provenance, json)
    }

    private val StaticNameOk = Regex("[A-Za-z0-9_.-]{1,100}")
}
