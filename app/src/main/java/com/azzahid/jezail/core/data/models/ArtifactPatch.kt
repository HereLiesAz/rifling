package com.azzahid.jezail.core.data.models

/**
 * One developer-supplied change to a single entry of an APK. Every operation that touches existing bytes states
 * exactly what it expects to find, so a patch written for one build cannot silently apply to another.
 * Hashes are lowercase SHA-256 hex of the entry's uncompressed bytes; byte patches use lowercase hex.
 */
sealed class PatchOp {
    abstract val path: String

    /** Replace a whole entry. [contentId] names the replacement bytes supplied alongside the patch set. */
    data class ReplaceEntry(override val path: String, val expectedOriginalSha256: String, val contentId: String) : PatchOp()

    /** Add an entry that must not already exist. */
    data class AddEntry(override val path: String, val contentId: String) : PatchOp()

    /** Remove an entry after checking it is the one expected. */
    data class RemoveEntry(override val path: String, val expectedOriginalSha256: String) : PatchOp()

    /** Overwrite bytes in place at [offset]; [expectedHex] must match exactly and the replacement has the same length. */
    data class BytePatch(override val path: String, val offset: Long, val expectedHex: String, val replacementHex: String) : PatchOp()

    /**
     * Replace whole instructions of one method in a DEX file, addressed by name instead of file offset. The method is
     * `package.Class.method` and must be unique; [unitOffset] counts 16-bit code units from the method's first
     * instruction; [expectedHex] and [replacementHex] are the code units as little-endian hex and keep their length.
     * The range must start and end on instruction boundaries. The DEX checksum and signature are recomputed. Several of
     * these may target the same DEX entry; they apply in order and cannot be mixed with other operations on it.
     */
    data class DexMethodPatch(
        override val path: String, val method: String, val unitOffset: Long, val expectedHex: String, val replacementHex: String,
    ) : PatchOp()

    /**
     * Set one boolean `android:` attribute of the compiled manifest, adding it when absent. Only the allowlisted
     * attributes on `application` ([com.azzahid.jezail.features.managers.AxmlEditor.BOOLEAN_ATTRIBUTES]) can be set, and
     * the manifest must be the exact one named by [expectedOriginalSha256].
     */
    data class SetManifestBoolean(
        val expectedOriginalSha256: String, val element: String, val attribute: String, val value: Boolean,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /**
     * Set one integer attribute of the compiled manifest ([com.azzahid.jezail.features.managers.AxmlEditor.INTEGER_ATTRIBUTES]:
     * `minSdkVersion`, `targetSdkVersion`, `maxSdkVersion` on `uses-sdk`, `versionCode` on `manifest`), adding it when absent.
     * The manifest must be the exact one named by [expectedOriginalSha256]. Changing these changes how Android treats the
     * app; use it on an artifact you own.
     */
    data class SetManifestInt(
        val expectedOriginalSha256: String, val element: String, val attribute: String, val value: Int,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /**
     * Set one string attribute of the compiled manifest ([com.azzahid.jezail.features.managers.AxmlEditor.STRING_ATTRIBUTES]:
     * `label` on `application`, `versionName` on `manifest`), adding it when absent. Printable ASCII, up to 200 characters.
     */
    data class SetManifestString(
        val expectedOriginalSha256: String, val element: String, val attribute: String, val value: String,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /**
     * Declare, change or drop one `<meta-data android:name=[name] android:value=...>` inside `<application>`: a non-null
     * [value] adds the element or changes the string value of the existing one (the same value is refused); null removes
     * it (it must exist). The manifest must be the exact one named by [expectedOriginalSha256].
     */
    data class SetManifestMetaData(
        val expectedOriginalSha256: String, val name: String, val value: String?,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /**
     * Declare ([present] true) or drop (false) one `<uses-permission android:name="...">` in the compiled manifest. The
     * change must be a real one: declaring a permission that is already declared, or dropping one that is not, is
     * refused. The manifest must be the exact one named by [expectedOriginalSha256]. Several manifest operations may
     * share the manifest; they apply in order and all name the same original hash.
     */
    data class SetManifestPermission(
        val expectedOriginalSha256: String, val name: String, val present: Boolean,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /** Add, replace or remove one exact intent-filter on an existing uniquely named manifest component. */
    data class SetManifestIntentFilter(
        val expectedOriginalSha256: String,
        val componentType: String,
        val componentName: String,
        val filterIndex: Int,
        val mode: String,
        val actions: List<String>,
        val categories: List<String>,
        val dataRules: List<Map<String, String>>,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /** Enable or disable one uniquely named existing activity, service, receiver or provider. */
    data class SetManifestComponentEnabled(
        val expectedOriginalSha256: String, val componentType: String, val componentName: String, val enabled: Boolean,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /** Add, update or remove an exact activity-alias declaration. */
    data class SetManifestActivityAlias(
        val expectedOriginalSha256: String,
        val mode: String,
        val name: String,
        val targetActivity: String?,
        val enabled: Boolean?,
        val exported: Boolean?,
        val label: String?,
        val permission: String?,
    ) : PatchOp() {
        override val path: String get() = MANIFEST_PATH
    }

    /**
     * Assemble Smali into a DEX file: with [replace] the class [className] (a descriptor such as `Lcom/example/A;`) must
     * exist and is replaced by [smali]; without it the class must not exist and is added. The DEX is disassembled,
     * changed and reassembled, so methods can grow, shrink or be added. [smali] must declare exactly [className]. The
     * DEX must be the one named by [expectedOriginalSha256]. Several of these may target one DEX entry (each class once,
     * the same original hash); they cannot be mixed with other operations on it.
     */
    data class SmaliClassPatch(
        override val path: String, val expectedOriginalSha256: String, val className: String, val replace: Boolean, val smali: String,
    ) : PatchOp()

    companion object {
        const val MANIFEST_PATH = "AndroidManifest.xml"
    }
}

/** A class and its containing DEX must both match before a v2 patch is applied. */
data class PatchPrecondition(
    val path: String,
    val className: String,
    val expectedDexSha256: String,
    val expectedClassSha256: String,
)

/** An ordered, self-describing set of changes. The original artifact is never modified; applying it creates a new one. */
data class PatchSet(
    val id: String,
    val description: String,
    val ops: List<PatchOp>,
    val formatVersion: Int = 1,
    val preconditions: List<PatchPrecondition> = emptyList(),
) {

    /** Reject anything that could escape the archive, touch signatures or make the result ambiguous. */
    fun validate() {
        require(id.matches(ID) && description.length <= MAX_DESCRIPTION) { "Invalid patch set identity" }
        require(formatVersion in 1..2) { "Unsupported patch set version" }
        require(ops.size in 1..MAX_OPS) { "A patch set needs between 1 and $MAX_OPS operations" }
        require(preconditions.size <= MAX_PRECONDITIONS) { "Too many patch preconditions" }
        if (formatVersion == 1) require(preconditions.isEmpty()) { "Patch format v1 cannot contain preconditions" }
        if (formatVersion == 2) require(preconditions.isNotEmpty()) { "Patch format v2 needs class and DEX preconditions" }
        require(preconditions.map { it.path to it.className }.distinct().size == preconditions.size) {
            "Duplicate class precondition"
        }
        preconditions.forEach { precondition ->
            require(Regex("classes[0-9]*\\.dex").matches(precondition.path)) { "Class preconditions apply to classes*.dex" }
            require(CLASS_DESCRIPTOR.matches(precondition.className)) { "Invalid precondition class descriptor" }
            require(precondition.expectedDexSha256.matches(SHA) && precondition.expectedClassSha256.matches(SHA)) {
                "Invalid class or DEX SHA-256 precondition"
            }
        }
        if (formatVersion == 2) {
            val guardedClasses = preconditions.map { it.path to it.className }.toSet()
            ops.filterIsInstance<PatchOp.SmaliClassPatch>().forEach { op ->
                require((op.path to op.className) in guardedClasses) {
                    "Every v2 Smali class patch needs a matching class and DEX precondition"
                }
            }
        }
        ops.groupBy { it.path }.forEach { (path, onPath) ->
            require(
                onPath.size == 1 || onPath.all { it is PatchOp.DexMethodPatch } || onPath.all { it is PatchOp.SmaliClassPatch } ||
                    onPath.all { manifestSha(it) != null }
            ) {
                "Each entry may be changed by one operation only (several method patches, Smali classes or manifest changes may share one entry of their kind): $path"
            }
            val manifestShas = onPath.mapNotNull { manifestSha(it) }
            require(manifestShas.distinct().size <= 1) { "Manifest operations must all name the same original manifest" }
            val smali = onPath.filterIsInstance<PatchOp.SmaliClassPatch>()
            require(smali.map { it.expectedOriginalSha256 }.distinct().size <= 1) { "Smali operations on one DEX must name the same original hash" }
            require(smali.map { it.className }.distinct().size == smali.size) { "A class may be changed once per DEX: $path" }
        }
        ops.forEach { op ->
            require(validPath(op.path)) { "Unsupported entry path: ${op.path}" }
            when (op) {
                is PatchOp.ReplaceEntry -> {
                    require(op.expectedOriginalSha256.matches(SHA) && op.contentId.matches(CONTENT_ID)) { "Invalid replace operation" }
                }
                is PatchOp.AddEntry -> require(op.contentId.matches(CONTENT_ID)) { "Invalid add operation" }
                is PatchOp.RemoveEntry -> require(op.expectedOriginalSha256.matches(SHA)) { "Invalid remove operation" }
                is PatchOp.DexMethodPatch -> {
                    require(Regex("classes[0-9]*\\.dex").matches(op.path)) { "Method patches apply to classes*.dex" }
                    require(op.method.length <= 160 && METHOD.matches(op.method)) { "Invalid method name" }
                    require(op.unitOffset in 0..MAX_UNIT_OFFSET) { "Invalid code unit offset" }
                    require(op.expectedHex.matches(HEX) && op.replacementHex.matches(HEX)) { "Method patches must be even-length hex" }
                    require(op.expectedHex.length % 4 == 0) { "Method patches are whole 16-bit code units" }
                    require(op.expectedHex.length == op.replacementHex.length) { "Method patches must keep the length" }
                    require(op.expectedHex.length / 2 <= MAX_PATCH_BYTES) { "Method patch too large" }
                    require(op.expectedHex != op.replacementHex) { "Method patch changes nothing" }
                }
                is PatchOp.SetManifestInt -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(com.azzahid.jezail.features.managers.AxmlEditor.INTEGER_ATTRIBUTES[op.element]?.containsKey(op.attribute) == true) { "Unsupported manifest attribute" }
                    require(op.value in 0..MAX_MANIFEST_INT) { "Invalid integer value" }
                }
                is PatchOp.SetManifestString -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(com.azzahid.jezail.features.managers.AxmlEditor.STRING_ATTRIBUTES[op.element]?.containsKey(op.attribute) == true) { "Unsupported manifest attribute" }
                    require(op.value.length in 1..200 && op.value.all { it.code in 32..126 }) { "Invalid string value" }
                }
                is PatchOp.SetManifestMetaData -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(op.name.length <= 127 && META_NAME.matches(op.name)) { "Invalid meta-data name" }
                    require(op.value == null || (op.value.length in 1..200 && op.value.all { it.code in 32..126 })) { "Invalid meta-data value" }
                }
                is PatchOp.SetManifestPermission -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(op.name.length <= 128 && PERMISSION.matches(op.name)) { "Invalid permission name" }
                }
                is PatchOp.SetManifestActivityAlias -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(op.mode in setOf("add", "update", "remove")) { "Invalid activity-alias operation" }
                    fun validClass(value: String): Boolean {
                        if (value.length !in 1..255) return false
                        val qualified = value.removePrefix(".")
                        if (qualified.isEmpty() || qualified.startsWith(".") || qualified.endsWith(".")) return false
                        return qualified.split('.').all { part ->
                            part.isNotEmpty() && part.first().isJavaIdentifierStart() && part.drop(1).all { it.isJavaIdentifierPart() }
                        }
                    }
                    require(validClass(op.name)) { "Invalid activity-alias name" }
                    require(op.targetActivity == null || validClass(op.targetActivity)) { "Invalid target activity name" }
                    require(op.label == null || (op.label.length in 1..200 && op.label.all { it.code in 32..126 })) {
                        "Invalid activity-alias label"
                    }
                    require(op.permission == null || (op.permission.length in 1..128 && op.permission.matches(Regex("[A-Za-z0-9_.]+")))) {
                        "Invalid activity-alias permission"
                    }
                    when (op.mode) {
                        "add" -> require(op.targetActivity != null) { "An activity-alias needs a target activity" }
                        "update" -> require(op.targetActivity != null || op.enabled != null || op.exported != null ||
                            op.label != null || op.permission != null) { "An activity-alias update needs at least one attribute" }
                        "remove" -> require(op.targetActivity == null && op.enabled == null && op.exported == null &&
                            op.label == null && op.permission == null) { "Removing an alias cannot carry replacement attributes" }
                    }
                }
                is PatchOp.SetManifestIntentFilter -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(op.componentType in setOf("activity", "activity-alias", "service", "receiver", "provider")) { "Unsupported component type" }
                    require(op.componentName.length in 1..255 && op.componentName.split('.').all { part ->
                        part.isNotEmpty() && part.first().isJavaIdentifierStart() && part.drop(1).all { it.isJavaIdentifierPart() }
                    }) { "Invalid component name" }
                    require(op.filterIndex in 0..100) { "Invalid intent-filter index" }
                    require(op.mode in setOf("add", "replace", "remove")) { "Invalid intent-filter operation" }
                    require(op.actions.size <= 32 && op.actions.distinct().size == op.actions.size &&
                        op.actions.all { it.length in 1..127 && it.matches(INTENT_VALUE) }) { "Invalid intent-filter actions" }
                    require(op.categories.size <= 32 && op.categories.distinct().size == op.categories.size &&
                        op.categories.all { it.length in 1..127 && it.matches(INTENT_VALUE) }) { "Invalid intent-filter categories" }
                    require(op.dataRules.size <= 16 && op.dataRules.distinct().size == op.dataRules.size) { "Invalid intent-filter data rules" }
                    val allowedData = setOf("mimeType", "scheme", "host", "port", "path", "pathPrefix", "pathPattern", "schemeSpecificPart", "sspPrefix", "sspPattern", "pathAdvancedPattern", "pathSuffix", "sspAdvancedPattern", "sspSuffix")
                    op.dataRules.forEach { rule ->
                        require(rule.isNotEmpty() && rule.keys.all { it in allowedData } &&
                            rule.values.all { it.length in 1..127 && it.all { ch -> ch.code in 33..126 } }) {
                            "Invalid intent-filter data rule"
                        }
                    }
                    if (op.mode == "remove") {
                        require(op.actions.isEmpty() && op.categories.isEmpty() && op.dataRules.isEmpty()) {
                            "Removing an intent filter cannot carry replacement contents"
                        }
                    } else {
                        require(op.actions.isNotEmpty()) { "An intent filter needs at least one action" }
                    }
                }
                is PatchOp.SetManifestComponentEnabled -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(op.componentType in setOf("activity", "service", "receiver", "provider", "activity-alias")) { "Unsupported component type" }
                    require(op.componentName.length in 1..255 && op.componentName.split('.').all { part -> part.isNotEmpty() && part.first().isJavaIdentifierStart() && part.drop(1).all { it.isJavaIdentifierPart() } }) { "Invalid component name" }
                }
                is PatchOp.SmaliClassPatch -> {
                    require(Regex("classes[0-9]*\\.dex").matches(op.path)) { "Smali classes apply to classes*.dex" }
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid Smali operation" }
                    require(CLASS_DESCRIPTOR.matches(op.className)) { "Invalid class descriptor" }
                    require(op.smali.length in 1..MAX_SMALI_CHARS) { "Smali source must be 1 to $MAX_SMALI_CHARS characters" }
                    require(declaredClass(op.smali) == op.className) { "The Smali must declare exactly ${op.className}" }
                }
                is PatchOp.SetManifestBoolean -> {
                    require(op.expectedOriginalSha256.matches(SHA)) { "Invalid manifest operation" }
                    require(op.element in com.azzahid.jezail.features.managers.AxmlEditor.ELEMENTS &&
                        op.attribute in com.azzahid.jezail.features.managers.AxmlEditor.BOOLEAN_ATTRIBUTES) { "Unsupported manifest attribute" }
                }
                is PatchOp.BytePatch -> {
                    require(op.offset >= 0) { "Negative offset" }
                    require(op.expectedHex.matches(HEX) && op.replacementHex.matches(HEX)) { "Byte patches must be even-length hex" }
                    require(op.expectedHex.length == op.replacementHex.length) { "Byte patches must keep the length" }
                    require(op.expectedHex.length / 2 <= MAX_PATCH_BYTES) { "Byte patch too large" }
                    require(op.expectedHex != op.replacementHex) { "Byte patch changes nothing" }
                }
            }
        }
        PatchDependencyResolver.validate(this)
    }

    companion object {
        const val MAX_OPS = 256
        const val MAX_PRECONDITIONS = 64
        const val MAX_DESCRIPTION = 500
        const val MAX_PATCH_BYTES = 4096
        const val MAX_UNIT_OFFSET = 200_000L
        const val MAX_SMALI_CHARS = 1_000_000
        const val MAX_MANIFEST_INT = 2_147_483_647

        /** The original-manifest hash a manifest operation names, or null for any other operation. */
        private fun manifestSha(op: PatchOp): String? = when (op) {
            is PatchOp.SetManifestBoolean -> op.expectedOriginalSha256
            is PatchOp.SetManifestInt -> op.expectedOriginalSha256
            is PatchOp.SetManifestString -> op.expectedOriginalSha256
            is PatchOp.SetManifestPermission -> op.expectedOriginalSha256
            is PatchOp.SetManifestMetaData -> op.expectedOriginalSha256
            is PatchOp.SetManifestComponentEnabled -> op.expectedOriginalSha256
            is PatchOp.SetManifestIntentFilter -> op.expectedOriginalSha256
            is PatchOp.SetManifestActivityAlias -> op.expectedOriginalSha256
            else -> null
        }
        private val META_NAME = Regex("[A-Za-z0-9_.:-]+")
        private val INTENT_VALUE = Regex("[A-Za-z0-9_.:-]+")
        private val PERMISSION = Regex("[A-Za-z0-9_.]+")
                private val CLASS_DESCRIPTOR = Regex("L[A-Za-z0-9_$/]{1,200};")
        private val METHOD = Regex("[A-Za-z0-9_.$<>]+")
        private val ID = Regex("[A-Za-z0-9_.-]{1,64}")
        private val CONTENT_ID = Regex("[A-Za-z0-9_.-]{1,64}")
        private val SHA = Regex("[a-f0-9]{64}")
        private val HEX = Regex("([0-9a-f]{2})+")

        /** The class a Smali source declares: the last token of its first `.class` directive, or null. */
        fun declaredClass(smali: String): String? =
            smali.lineSequence().map { it.trim() }.firstOrNull { it.startsWith(".class ") || it == ".class" }
                ?.split(Regex("\\s+"))?.lastOrNull()

        /** Plain relative paths only; signature files are regenerated by signing and cannot be patched. */
        fun validPath(path: String): Boolean =
            path.length in 1..256 && !path.startsWith("/") && !path.endsWith("/") && !path.contains("\\") &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
                path.none { it.isISOControl() } && !path.startsWith("META-INF/")
    }
}

/** What one operation did, with the hashes needed to audit or reproduce it. */
data class AppliedPatch(
    val type: String,
    val path: String,
    val beforeSha256: String?,
    val afterSha256: String?,
    val detail: String? = null,
)

/** A record of how an artifact was produced from another; written next to the output. */
data class PatchProvenance(
    val tool: String,
    val patchSetId: String,
    val patchSetDescription: String,
    val inputName: String,
    val inputSha256: String,
    val inputBytes: Long,
    val outputSha256: String,
    val outputBytes: Long,
    val applied: List<AppliedPatch>,
    val signed: Boolean,
    val signerCertificateSha256: List<String>,
    val signatureVerification: ApkSignatureVerification?,
    val createdAtEpochMillis: Long,
    val notes: List<String>,
)
