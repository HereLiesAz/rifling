import com.android.apksig.ApkSigner
import com.azzahid.jezail.features.managers.ApkArchive
import com.azzahid.jezail.features.managers.SplitApkMerger
import com.reandroid.apk.ApkModule
import java.io.File
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * Makes an installed app's APK debuggable: merges its split APKs into one (any mix of a single APK, a base plus splits, a directory of
 * APKs, or an .apks/.xapk/.apkm bundle), sets android:debuggable on <application>, signs the result with the debug key and, with
 * --install, reinstalls it over adb. The merge is [SplitApkMerger], the same code the app's patch workspace uses.
 */
fun main(args: Array<String>) {
    val flags = args.filter { it.startsWith("--") }
    val install = "--install" in flags
    val outIndex = args.indexOf("--out")
    val out = if (outIndex >= 0) args.getOrNull(outIndex + 1)?.let { File(it).absoluteFile } else null
    val paths = args.filterIndexed { i, a -> !a.startsWith("--") && !(outIndex >= 0 && i == outIndex + 1) }
    if (paths.isEmpty()) {
        println("Usage: MakeDebuggable <apk | split APKs... | dir of APKs | .apks/.xapk/.apkm> [--out file.apk] [--install]")
        return
    }

    val inputs = paths.flatMap { p ->
        val f = File(p).absoluteFile
        require(f.exists()) { "Not found: ${f.path}" }
        if (f.isDirectory) f.listFiles { x -> x.isFile && x.name.lowercase().let { n -> n.endsWith(".apk") || n.endsWith(".apks") || n.endsWith(".xapk") || n.endsWith(".apkm") } }!!.sorted()
        else listOf(f)
    }
    require(inputs.isNotEmpty()) { "No APKs or bundles found in ${paths.joinToString(", ")}" }

    val first = inputs.first()
    val base = first.nameWithoutExtension
    val workDir = File(first.parentFile, ".$base-work").also { it.deleteRecursively(); it.mkdirs() }
    val mergedApk = File(workDir, "merged.apk")
    val patchedRaw = File(workDir, "patched-raw.apk")
    val unsignedApk = File(workDir, "unsigned.apk")
    val signedApk = out ?: File(first.parentFile, "$base-debuggable-signed.apk")

    try {
        println("[1/4] Merging ${inputs.size} input file(s)...")
        val merged = SplitApkMerger.merge(inputs, mergedApk, File(workDir, "splits"))
        println("      ${merged.summary()}")
        merged.splits.takeIf { it.isNotEmpty() }?.let { println("      splits: ${it.joinToString(", ")}") }
        merged.notes.forEach { println("      note: $it") }

        println("[2/4] Patching binary AndroidManifest.xml with ARSCLib...")
        ApkModule.loadApkFile(mergedApk).use { module ->
            val manifest = module.androidManifestBlock ?: error("AndroidManifest.xml not found in APK")
            manifest.setDebuggable(true)
            manifest.refresh()
            module.writeApk(patchedRaw)
        }
        ApkArchive.normalize(patchedRaw, unsignedApk)

        println("[3/4] Signing with the debug key (v1, v2, v3)...")
        signWithDebugKeystore(unsignedApk, signedApk)
        println("      Signed APK: ${signedApk.path}")

        if (install) {
            println("[4/4] Reinstalling ${merged.packageName} over adb...")
            runAdb("uninstall", merged.packageName, ignoreError = true)
            runAdb("install", "-r", "-t", signedApk.path)
            println("      Installed debuggable ${merged.packageName}.")
        } else {
            println("[4/4] Not installing (add --install to uninstall and install over adb).")
        }
    } finally {
        workDir.deleteRecursively()
    }
}

private fun signWithDebugKeystore(inputApk: File, outputApk: File) {
    val keystoreFile = ensureDebugKeystore()
    val ks = KeyStore.getInstance("PKCS12").apply { keystoreFile.inputStream().use { load(it, "android".toCharArray()) } }
    val alias = "androiddebugkey"
    val privateKey = ks.getKey(alias, "android".toCharArray()) as PrivateKey
    val certChain = ks.getCertificateChain(alias).map { it as X509Certificate }
    val signerConfig = ApkSigner.SignerConfig.Builder("ANDROID_DEBUG", privateKey, certChain).build()
    ApkSigner.Builder(listOf(signerConfig))
        .setInputApk(inputApk)
        .setOutputApk(outputApk)
        .setV1SigningEnabled(true)
        .setV2SigningEnabled(true)
        .setV3SigningEnabled(true)
        .setAlignmentPreserved(true) // ApkArchive already aligned the entries (16 KiB for .so)
        .setLibraryPageAlignmentBytes(16384)
        .build()
        .sign()
}

private fun ensureDebugKeystore(): File {
    val ksFile = File(System.getProperty("user.home"), ".android/debug-auto.p12")
    if (ksFile.exists()) return ksFile
    ksFile.parentFile?.mkdirs()
    val process = ProcessBuilder(
        "keytool", "-genkeypair", "-v",
        "-keystore", ksFile.absolutePath,
        "-storetype", "PKCS12",
        "-storepass", "android",
        "-alias", "androiddebugkey",
        "-keypass", "android",
        "-keyalg", "RSA",
        "-keysize", "2048",
        "-validity", "10000",
        "-dname", "CN=Android Debug,O=Android,C=US",
    ).inheritIO().start()
    check(process.waitFor() == 0) { "Failed to generate debug keystore via keytool" }
    return ksFile
}

private fun runAdb(vararg args: String, ignoreError: Boolean = false) {
    val cmd = listOf("adb") + args
    val exitCode = ProcessBuilder(cmd).inheritIO().start().waitFor()
    if (!ignoreError && exitCode != 0) error("ADB command failed ($exitCode): ${cmd.joinToString(" ")}")
}
