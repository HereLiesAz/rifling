package com.azzahid.jezail.features.managers

/** Where an XAPK's expansion files may be copied as root: the package's own OBB or data folder, one plain file name, nothing else. */
internal object XapkPaths {
    private val roots = listOf("/sdcard", "/storage/emulated/0")
    private val pkgName = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val leaf = Regex("^[A-Za-z0-9._-]{1,200}$")

    fun isAllowedInstallPath(path: String, packageName: String): Boolean {
        if (!pkgName.matches(packageName)) return false
        for (root in roots) for (kind in listOf("obb", "data")) {
            val prefix = "$root/Android/$kind/$packageName/"
            if (path.startsWith(prefix)) {
                val rest = path.removePrefix(prefix)
                return leaf.matches(rest) && rest != "." && rest != ".."
            }
        }
        return false
    }
}
