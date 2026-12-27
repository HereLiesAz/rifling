package com.azzahid.jezail.features.managers

import com.azzahid.jezail.JezailApp
import com.azzahid.jezail.core.api.routes.validatePackage
import com.azzahid.jezail.core.services.withRootFSFile
import com.azzahid.jezail.core.utils.zipDirectory
import com.google.gson.Gson
import com.topjohnwu.superuser.Shell
import java.io.File
import java.util.UUID

/**
 * Builds the files the bridge's `/api/package/{package}/download` and `/backup` routes serve, for the app's own "save" screens. The
 * package name is validated first (the backup runs `tar` as root on it). The caller owns the returned file and deletes it.
 */
object PackageExport {
    private fun scratch(kind: String): File =
        File(JezailApp.appContext.getExternalFilesDir(null), "$kind/${UUID.randomUUID()}").also { it.mkdirs() }

    /** The package's APK, or a zip of its splits when it has several. [name] is the file name to offer. */
    suspend fun apks(pkg: String): Pair<File, String> {
        validatePackage(pkg)
        val paths = MyPackageManager.getApkPaths(pkg)
        check(paths.isNotEmpty()) { "No APK files found for '$pkg'" }
        val dir = scratch("apk_download")
        try {
            paths.forEach { path -> withRootFSFile(path) { src -> src.copyTo(File(dir, File(path).name), overwrite = true) } }
            val files = dir.listFiles()?.toList().orEmpty()
            if (files.size == 1) {
                val single = File(dir.parentFile, "${dir.name}.apk")
                files.first().copyTo(single, overwrite = true)
                return single to "$pkg.apk"
            }
            return zipDirectory(dir, pkg) to "$pkg.zip"
        } finally {
            dir.deleteRecursively()
        }
    }

    /** A zip of the APKs, the app's data directory (as a tarball) and a manifest, as the bridge's backup route builds it. */
    suspend fun backup(pkg: String): Pair<File, String> {
        validatePackage(pkg)
        val manifest = MyPackageManager.getBackupManifest(pkg)
        val paths = MyPackageManager.getApkPaths(pkg)
        val dir = scratch("backup")
        val apkDir = File(dir, "apk").also { it.mkdirs() }
        try {
            paths.forEach { path -> withRootFSFile(path) { src -> src.copyTo(File(apkDir, File(path).name), overwrite = true) } }
            if (manifest["dataDir"] as? String != null) {
                val tgz = File(dir, "data.tar.gz")
                val ok = Shell.cmd("tar czf ${FridaCommands.quote(tgz.absolutePath)} -C /data/data ${FridaCommands.quote(pkg)}").exec().isSuccess
                if (!ok) Shell.cmd("tar cf ${FridaCommands.quote(File(dir, "data.tar").absolutePath)} -C /data/data ${FridaCommands.quote(pkg)}").exec()
            }
            File(dir, "manifest.json").writeText(Gson().toJson(manifest))
            return zipDirectory(dir, "$pkg-backup") to "$pkg-backup.zip"
        } finally {
            dir.deleteRecursively()
        }
    }
}
