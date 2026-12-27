package com.azzahid.jezail.features.managers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sets one boolean `android:` attribute on one element of a compiled (binary) AndroidManifest.xml.
 *
 * Only the pieces that must change are touched: the attribute value, or, when the attribute is absent, a new attribute
 * entry plus its name in the string pool and resource map (every string index that follows is renumbered). Everything
 * else is copied byte for byte. Nothing is guessed: a manifest this editor does not fully understand (styled strings,
 * truncated chunks, an unknown encoding) is refused rather than rewritten. The attribute must be on the allowlist
 * ([BOOLEAN_ATTRIBUTES]) and carry the framework's own resource id.
 */
internal object AxmlEditor {
    const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    /** The boolean attributes this editor may set, with their framework resource ids. */
    val BOOLEAN_ATTRIBUTES: Map<String, Int> = mapOf(
        "debuggable" to 0x0101000f,
        "allowBackup" to 0x01010280,
        "usesCleartextTraffic" to 0x010104ec,
        "extractNativeLibs" to 0x010104ea,
        "testOnly" to 0x01010272,
    )

    /** The elements an attribute may be set on; every allowlisted attribute lives on `application`. */
    val ELEMENTS: Set<String> = setOf("application")

    private const val RES_XML = 0x0003
    private const val POOL = 0x0001
    private const val RESOURCE_MAP = 0x0180
    private const val START_NAMESPACE = 0x0100
    private const val END_NAMESPACE = 0x0101
    private const val START_ELEMENT = 0x0102
    private const val END_ELEMENT = 0x0103
    private const val CDATA = 0x0104
    private const val UTF8_FLAG = 0x100
    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_STRING = 0x03
    private const val TYPE_BOOLEAN = 0x12
    private const val NONE = -1
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_STRINGS = 100_000
    private const val MAX_COMPONENTS = 500
    private const val ATTRIBUTE_BYTES = 20

    /** [before] is the previous value when the attribute existed and was a boolean; [inserted] is true when it was added. */
    class Edited(val bytes: ByteArray, val before: Boolean?, val inserted: Boolean)

    /** [before] describes the previous value when the attribute existed ("12", "App"); [inserted] is true when it was added. */
    class EditedValue(val bytes: ByteArray, val before: String?, val inserted: Boolean)

    /** Integer attributes by element: the elements and framework resource ids this editor may set. */
    val INTEGER_ATTRIBUTES: Map<String, Map<String, Int>> = mapOf(
        "uses-sdk" to mapOf("minSdkVersion" to 0x0101020c, "targetSdkVersion" to 0x01010270, "maxSdkVersion" to 0x01010271),
        "manifest" to mapOf("versionCode" to 0x0101021b),
    )

    /** String attributes by element: the elements and framework resource ids this editor may set. */
    val STRING_ATTRIBUTES: Map<String, Map<String, Int>> = mapOf(
        "application" to mapOf("label" to 0x01010001),
        "manifest" to mapOf("versionName" to 0x0101021c),
    )

    private class Chunk(val type: Int, var bytes: ByteArray)

    private class Pool(var strings: MutableList<ByteArray>, val utf8: Boolean, val header: ByteArray) {
        fun text(index: Int): String? = strings.getOrNull(index)?.let { decode(it, utf8) }
    }

    private const val TYPE_INT_DEC = 0x10
    private const val ENABLED_ID = 0x0101000e
    private val PATCHABLE_COMPONENT_TYPES = setOf("activity", "activity-alias", "service", "receiver", "provider")
    private const val MAX_STRING_VALUE = 200

    private class Raw(val bytes: ByteArray, val beforeType: Int?, val beforeData: Int, val beforeText: String?, val inserted: Boolean)

    private class Document(manifest: ByteArray) {
        val chunks = readChunks(manifest)
        val poolChunk = chunks.firstOrNull { it.type == POOL } ?: throw IllegalArgumentException("No string pool")
        val pool = readPool(poolChunk.bytes)
        val mapChunk = chunks.firstOrNull { it.type == RESOURCE_MAP }
        val ids = mapChunk?.let { readMap(it.bytes) } ?: mutableListOf()
        private var poolChanged = false

        fun uri(): Int = (0 until pool.strings.size).firstOrNull { pool.text(it) == ANDROID_NS }
            ?: throw IllegalArgumentException("The manifest does not declare the android namespace")

        fun nameIndexOf(resourceId: Int, attribute: String): Int? = (0 until minOf(ids.size, pool.strings.size)).firstOrNull {
            ids[it] == resourceId && pool.text(it) == attribute
        }

        /** The pool index of an attribute name, adding it (and its resource id) and renumbering what follows when absent. */
        fun ensureAttributeName(resourceId: Int, attribute: String): Int {
            require(attribute.length in 1..127 && attribute.matches(Regex("[A-Za-z_][A-Za-z0-9_.:-]*"))) {
                "Unsupported attribute name"
            }
            nameIndexOf(resourceId, attribute)?.let { return it }
            require(mapChunk != null) { "The manifest has no resource map; refusing to add an attribute name" }
            require(pool.strings.size < MAX_STRINGS) { "String pool too large" }
            val at = ids.size
            require(at <= pool.strings.size) { "Resource map is longer than the string pool" }
            pool.strings.add(at, encode(attribute, pool.utf8))
            ids.add(at, resourceId)
            for (chunk in chunks) {
                if (chunk.type in START_NAMESPACE..CDATA) chunk.bytes = renumber(chunk.bytes, at)
            }
            poolChanged = true
            return at
        }

        /** The pool index of a string value, appending it when absent (nothing is renumbered). */
        fun stringIndex(text: String): Int {
            (0 until pool.strings.size).firstOrNull { pool.text(it) == text }?.let { return it }
            require(pool.strings.size < MAX_STRINGS) { "String pool too large" }
            pool.strings.add(encode(text, pool.utf8))
            poolChanged = true
            return pool.strings.size - 1
        }

        /** The edited document; the pool and map are rewritten only when a string was added. */
        fun toBytes(): ByteArray {
            if (poolChanged) {
                poolChunk.bytes = writePool(pool)
                mapChunk?.bytes = writeMap(ids)
            }
            return write(chunks)
        }
    }

    fun setBoolean(manifest: ByteArray, element: String, attribute: String, value: Boolean): Edited {
        val resourceId = requireNotNull(BOOLEAN_ATTRIBUTES[attribute]) { "Attribute not allowed: $attribute" }
        require(element in ELEMENTS) { "Element not allowed: $element" }
        val raw = setTyped(manifest, element, attribute, resourceId, TYPE_BOOLEAN, if (value) -1 else 0, null)
        return Edited(raw.bytes, if (raw.beforeType == TYPE_BOOLEAN) raw.beforeData != 0 else null, raw.inserted)
    }

    /** Set an allowlisted integer attribute ([INTEGER_ATTRIBUTES]), adding it when absent. */
    fun setInt(manifest: ByteArray, element: String, attribute: String, value: Int): EditedValue {
        val resourceId = requireNotNull(INTEGER_ATTRIBUTES[element]?.get(attribute)) { "Attribute not allowed: $element $attribute" }
        require(value >= 0) { "Negative integer" }
        val raw = setTyped(manifest, element, attribute, resourceId, TYPE_INT_DEC, value, null)
        return EditedValue(raw.bytes, if (raw.beforeType == TYPE_INT_DEC) raw.beforeData.toString() else raw.beforeType?.let { "type 0x%02x".format(it) }, raw.inserted)
    }

    /** Set an allowlisted string attribute ([STRING_ATTRIBUTES]), adding it when absent. */
    fun setString(manifest: ByteArray, element: String, attribute: String, value: String): EditedValue {
        val resourceId = requireNotNull(STRING_ATTRIBUTES[element]?.get(attribute)) { "Attribute not allowed: $element $attribute" }
        require(value.length in 1..MAX_STRING_VALUE && value.all { it.code in 32..126 }) { "Unsupported string value" }
        val raw = setTyped(manifest, element, attribute, resourceId, TYPE_STRING, 0, value)
        return EditedValue(raw.bytes, if (raw.beforeType == TYPE_STRING) raw.beforeText else raw.beforeType?.let { "type 0x%02x".format(it) }, raw.inserted)
    }

    private fun setTyped(
        manifest: ByteArray, element: String, attribute: String, resourceId: Int, type: Int, data: Int, text: String?,
        componentName: String? = null,
    ): Raw {
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val doc = Document(manifest)
        val chunks = doc.chunks
        val pool = doc.pool
        val ids = doc.ids
        val uri = doc.uri()
        val componentPackage = componentName?.let {
            requireNotNull(applicationDeclaration(manifest).packageName) { "The manifest package name is missing" }
        }

        val candidates = chunks.indices.filter { index ->
            val chunk = chunks[index]
            if (chunk.type != START_ELEMENT || pool.text(buffer(chunk.bytes).getInt(20)) != element) return@filter false
            if (componentName == null) return@filter true
            val nameAttribute = findAttribute(chunk.bytes, uri, NAME_ID, ids, pool, "name") ?: return@filter false
            val at = 16 + attributeStart(chunk.bytes) + nameAttribute * ATTRIBUTE_BYTES
            if ((chunk.bytes[at + 15].toInt() and 255) != TYPE_STRING) return@filter false
            val rawName = pool.text(buffer(chunk.bytes).getInt(at + 16)) ?: return@filter false
            val packageName = requireNotNull(componentPackage)
            val resolvedName = when {
                rawName.startsWith(".") -> packageName + rawName
                '.' !in rawName -> "$packageName.$rawName"
                else -> rawName
            }
            resolvedName == componentName
        }
        require(candidates.isNotEmpty()) { if (componentName == null) "No <$element> element" else "No <$element> named $componentName" }
        require(candidates.size == 1) { "The <$element> named $componentName is ambiguous" }
        val target = candidates.single()

        // Existing attribute: change only its typed value.
        val existing = findAttribute(chunks[target].bytes, uri, resourceId, ids, pool, attribute)
        if (existing != null) {
            val copy = chunks[target].bytes.copyOf()
            val at = 16 + attributeStart(copy) + existing * ATTRIBUTE_BYTES
            val b = buffer(copy)
            val beforeType = copy[at + 15].toInt() and 255
            val beforeData = b.getInt(at + 16)
            val beforeText = if (beforeType == TYPE_STRING) pool.text(beforeData) else null
            val valueIndex = if (text != null) doc.stringIndex(text) else NONE
            b.putInt(at + 8, if (text != null) valueIndex else NONE)  // a string keeps its raw index; other types have no raw text
            b.putShort(at + 12, 8)               // Res_value size
            copy[at + 14] = 0                    // res0
            copy[at + 15] = type.toByte()
            b.putInt(at + 16, if (text != null) valueIndex else data)
            chunks[target].bytes = copy
            return Raw(doc.toBytes(), beforeType, beforeData, beforeText, inserted = false)
        }

        // New attribute: make sure its name is in the pool and resource map, renumbering what follows if it is not.
        val nameIndex = doc.ensureAttributeName(resourceId, attribute)
        val newUri = doc.uri()
        val valueIndex = if (text != null) doc.stringIndex(text) else NONE
        chunks[target].bytes = insertAttribute(
            chunks[target].bytes, newUri, nameIndex, resourceId, type, if (text != null) valueIndex else NONE,
            if (text != null) valueIndex else data, ids
        )
        return Raw(doc.toBytes(), null, 0, null, inserted = true)
    }

    /** The framework resource id of `android:name`. */
    const val NAME_ID = 0x01010003
    private const val DRAWABLE_ID = 0x01010119

    data class ApplicationDeclaration(val packageName: String?, val className: String?, val classNamePresent: Boolean)

    /** Read only the manifest package and application android:name; resource references remain unresolved. */
    fun applicationDeclaration(manifest: ByteArray): ApplicationDeclaration {
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val doc = Document(manifest)
        val pool = doc.pool
        val androidUri = (0 until pool.strings.size).firstOrNull { pool.text(it) == ANDROID_NS }
            ?: throw IllegalArgumentException("The manifest does not declare the android namespace")
        fun attribute(element: ByteArray, name: String, namespace: Int): Pair<Boolean, String?> {
            val b = buffer(element)
            val start = 16 + attributeStart(element)
            val stride = b.getShort(26).toInt() and 0xffff
            val count = b.getShort(28).toInt() and 0xffff
            require(stride == ATTRIBUTE_BYTES && start + count * stride <= element.size)
            for (i in 0 until count) {
                val at = start + i * stride
                if (b.getInt(at) != namespace || pool.text(b.getInt(at + 4)) != name) continue
                if ((element[at + 15].toInt() and 255) != TYPE_STRING) return true to null
                return true to pool.text(b.getInt(at + 16))
            }
            return false to null
        }
        val manifestElement = doc.chunks.firstOrNull {
            it.type == START_ELEMENT && pool.text(buffer(it.bytes).getInt(20)) == "manifest"
        } ?: throw IllegalArgumentException("No <manifest> element")
        val applicationElement = doc.chunks.firstOrNull {
            it.type == START_ELEMENT && pool.text(buffer(it.bytes).getInt(20)) == "application"
        } ?: throw IllegalArgumentException("No <application> element")
        val packageName = attribute(manifestElement.bytes, "package", NONE).second
        val appName = attribute(applicationElement.bytes, "name", androidUri)
        return ApplicationDeclaration(packageName, appName.second, appName.first)
    }
    data class PatchableManifestComponent(val type: String, val name: String, val enabled: Boolean)

    /** Existing literal components that can be safely toggled by their exact manifest class name. */
    fun patchableComponentDeclarations(manifest: ByteArray): List<PatchableManifestComponent> {
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val doc = Document(manifest)
        val pool = doc.pool
        val androidUri = doc.uri()
        val packageName = requireNotNull(applicationDeclaration(manifest).packageName) { "The manifest package name is missing" }

        fun attribute(element: ByteArray, name: String): Pair<Int, String?>? {
            val b = buffer(element)
            val start = 16 + attributeStart(element)
            val stride = b.getShort(26).toInt() and 0xffff
            val count = b.getShort(28).toInt() and 0xffff
            require(stride == ATTRIBUTE_BYTES && start + count * stride <= element.size) { "Unexpected manifest attribute layout" }
            for (i in 0 until count) {
                val at = start + i * stride
                if (b.getInt(at) != androidUri || pool.text(b.getInt(at + 4)) != name) continue
                val type = element[at + 15].toInt() and 255
                val value = when (type) {
                    TYPE_STRING -> pool.text(b.getInt(at + 16))
                    TYPE_BOOLEAN -> (b.getInt(at + 16) != 0).toString()
                    else -> null
                }
                return type to value
            }
            return null
        }

        val components = doc.chunks.mapNotNull { chunk ->
            if (chunk.type != START_ELEMENT) return@mapNotNull null
            val type = pool.text(buffer(chunk.bytes).getInt(20)) ?: return@mapNotNull null
            if (type !in PATCHABLE_COMPONENT_TYPES) return@mapNotNull null
            val rawName = attribute(chunk.bytes, "name")?.takeIf { it.first == TYPE_STRING }?.second ?: return@mapNotNull null
            val name = when {
                rawName.startsWith(".") -> packageName + rawName
                '.' !in rawName -> "$packageName.$rawName"
                else -> rawName
            }
            val enabledValue = attribute(chunk.bytes, "enabled")
            val enabled = when (enabledValue?.first) {
                null -> true
                TYPE_BOOLEAN -> enabledValue.second?.toBooleanStrictOrNull() ?: return@mapNotNull null
                else -> return@mapNotNull null
            }
            PatchableManifestComponent(type, name, enabled)
        }
        require(components.size <= MAX_COMPONENTS) { "Too many manifest components to edit safely" }
        return components
    }

    /** Change android:enabled on one unique existing activity, service, receiver or provider. */
    fun setComponentEnabled(manifest: ByteArray, componentType: String, componentName: String, enabled: Boolean): Edited {
        require(componentType in PATCHABLE_COMPONENT_TYPES) { "Unsupported manifest component type" }
        require(componentName.length in 1..255 && componentName.all { it.isLetterOrDigit() || it in "_.$" }) {
            "Unsupported component class name"
        }
        val existing = patchableComponentDeclarations(manifest).filter { it.type == componentType && it.name == componentName }
        require(existing.size == 1) { if (existing.isEmpty()) "No supported <$componentType> named $componentName" else "The <$componentType> named $componentName is ambiguous" }
        require(existing.single().enabled != enabled) { "The component already has the requested enabled state" }
        val raw = setTyped(manifest, componentType, "enabled", ENABLED_ID, TYPE_BOOLEAN, if (enabled) -1 else 0, null, componentName)
        return Edited(raw.bytes, if (raw.beforeType == TYPE_BOOLEAN) raw.beforeData != 0 else null, raw.inserted)
    }

    private const val TARGET_ACTIVITY_ID = 0x01010202
    private const val EXPORTED_ID = 0x01010010
    private const val LABEL_ID = 0x01010001
    private const val PERMISSION_ID = 0x01010006

    /** Add, update or remove an activity-alias while preserving its existing intent filters on updates. */
    fun setActivityAlias(
        manifest: ByteArray, mode: String, name: String, targetActivity: String?,
        enabled: Boolean?, exported: Boolean?, label: String?, permission: String?,
    ): EditedValue {
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        require(mode in setOf("add", "update", "remove")) { "Unsupported activity-alias operation" }
        fun validClass(value: String): Boolean {
            if (value.length !in 1..255) return false
            val qualified = value.removePrefix(".")
            if (qualified.isEmpty() || qualified.startsWith(".") || qualified.endsWith(".")) return false
            return qualified.split('.').all { part ->
                part.isNotEmpty() && part.first().isJavaIdentifierStart() && part.drop(1).all { it.isJavaIdentifierPart() }
            }
        }
        val packageName = requireNotNull(applicationDeclaration(manifest).packageName) { "The manifest package name is missing" }
        require(validClass(name)) { "Invalid activity-alias name" }
        val resolvedName = when {
            name.startsWith(".") -> packageName + name
            '.' !in name -> "$packageName.$name"
            else -> name
        }
        val resolvedTarget = targetActivity?.let {
            require(validClass(it)) { "Invalid target activity name" }
            when {
                it.startsWith(".") -> packageName + it
                '.' !in it -> "$packageName.$it"
                else -> it
            }
        }
        require(label == null || (label.length in 1..200 && label.all { it.code in 32..126 })) { "Invalid activity-alias label" }
        require(permission == null || (permission.length in 1..128 && permission.matches(Regex("[A-Za-z0-9_.]+")))) {
            "Invalid activity-alias permission"
        }
        if (mode == "remove") require(targetActivity == null && enabled == null && exported == null && label == null && permission == null) {
            "Removing an alias cannot carry replacement attributes"
        }
        if (mode == "add") requireNotNull(resolvedTarget) { "An activity-alias needs a target activity" }
        if (mode == "update") require(resolvedTarget != null || enabled != null || exported != null || label != null || permission != null) {
            "An activity-alias update needs at least one changed attribute"
        }
        fun requireTargetExists(bytes: ByteArray, target: String) {
            val activities = patchableComponentDeclarations(bytes).filter { it.type == "activity" && it.name == target }
            require(activities.size == 1) { if (activities.isEmpty()) "No target activity named $target" else "Target activity $target is ambiguous" }
        }
        if (resolvedTarget != null) requireTargetExists(manifest, resolvedTarget)

        val aliases = patchableComponentDeclarations(manifest).filter { it.type == "activity-alias" && it.name == resolvedName }
        return when (mode) {
            "add" -> {
                require(aliases.isEmpty() && patchableComponentDeclarations(manifest).none { it.name == resolvedName }) {
                    "An activity component named $resolvedName already exists"
                }
                val doc = Document(manifest)
                doc.ensureAttributeName(NAME_ID, "name")
                doc.ensureAttributeName(TARGET_ACTIVITY_ID, "targetActivity")
                val uri = doc.uri()
                val nameIndex = requireNotNull(doc.nameIndexOf(NAME_ID, "name"))
                val targetIndex = requireNotNull(doc.nameIndexOf(TARGET_ACTIVITY_ID, "targetActivity"))
                val tagIndex = doc.stringIndex("activity-alias")
                val attributes = listOf(
                    IntentAttribute(nameIndex, NAME_ID, doc.stringIndex(resolvedName)),
                    IntentAttribute(targetIndex, TARGET_ACTIVITY_ID, doc.stringIndex(requireNotNull(resolvedTarget))),
                ).sortedBy { it.resourceId }
                val applicationStarts = doc.chunks.indices.filter { index ->
                    val chunk = doc.chunks[index]
                    chunk.type == START_ELEMENT && doc.pool.text(buffer(chunk.bytes).getInt(20)) == "application"
                }
                require(applicationStarts.size == 1) { "The manifest application element is missing or ambiguous" }
                val applicationEnd = matchingElementEnd(doc.chunks, applicationStarts.single(), doc.pool)
                val chunks = listOf(
                    Chunk(START_ELEMENT, startElementChunk(tagIndex, NONE, uri, attributes)),
                    Chunk(END_ELEMENT, endElementChunk(tagIndex)),
                )
                doc.chunks.addAll(applicationEnd, chunks)
                var result = doc.toBytes()
                if (enabled != null) result = setTyped(result, "activity-alias", "enabled", ENABLED_ID, TYPE_BOOLEAN, if (enabled) -1 else 0, null, resolvedName).bytes
                if (exported != null) result = setTyped(result, "activity-alias", "exported", EXPORTED_ID, TYPE_BOOLEAN, if (exported) -1 else 0, null, resolvedName).bytes
                if (label != null) result = setTyped(result, "activity-alias", "label", LABEL_ID, TYPE_STRING, 0, label, resolvedName).bytes
                if (permission != null) result = setTyped(result, "activity-alias", "permission", PERMISSION_ID, TYPE_STRING, 0, permission, resolvedName).bytes
                EditedValue(result, null, inserted = true)
            }
            "update" -> {
                require(aliases.size == 1) { if (aliases.isEmpty()) "No activity-alias named $resolvedName" else "Activity-alias $resolvedName is ambiguous" }
                var result = manifest
                val changed = mutableListOf<String>()
                if (resolvedTarget != null) {
                    result = setTyped(result, "activity-alias", "targetActivity", TARGET_ACTIVITY_ID, TYPE_STRING, 0, resolvedTarget, resolvedName).bytes
                    changed += "targetActivity"
                }
                if (enabled != null) {
                    result = setTyped(result, "activity-alias", "enabled", ENABLED_ID, TYPE_BOOLEAN, if (enabled) -1 else 0, null, resolvedName).bytes
                    changed += "enabled"
                }
                if (exported != null) {
                    result = setTyped(result, "activity-alias", "exported", EXPORTED_ID, TYPE_BOOLEAN, if (exported) -1 else 0, null, resolvedName).bytes
                    changed += "exported"
                }
                if (label != null) {
                    result = setTyped(result, "activity-alias", "label", LABEL_ID, TYPE_STRING, 0, label, resolvedName).bytes
                    changed += "label"
                }
                if (permission != null) {
                    result = setTyped(result, "activity-alias", "permission", PERMISSION_ID, TYPE_STRING, 0, permission, resolvedName).bytes
                    changed += "permission"
                }
                EditedValue(result, "updated " + changed.joinToString(), inserted = false)
            }
            else -> {
                require(aliases.size == 1) { if (aliases.isEmpty()) "No activity-alias named $resolvedName" else "Activity-alias $resolvedName is ambiguous" }
                val doc = Document(manifest)
                val starts = doc.chunks.indices.filter { index ->
                    val chunk = doc.chunks[index]
                    if (chunk.type != START_ELEMENT || doc.pool.text(buffer(chunk.bytes).getInt(20)) != "activity-alias") return@filter false
                    val nameIndex = findAttribute(chunk.bytes, doc.uri(), NAME_ID, doc.ids, doc.pool, "name") ?: return@filter false
                    val at = 16 + attributeStart(chunk.bytes) + nameIndex * ATTRIBUTE_BYTES
                    doc.pool.text(buffer(chunk.bytes).getInt(at + 16)) == resolvedName
                }
                require(starts.size == 1) { "Activity-alias $resolvedName is ambiguous" }
                val start = starts.single()
                val end = matchingElementEnd(doc.chunks, start, doc.pool)
                doc.chunks.subList(start, end + 1).clear()
                EditedValue(doc.toBytes(), "removed activity-alias $resolvedName", inserted = false)
            }
        }
    }

    private val INTENT_DATA_ATTRIBUTES = mapOf(
        "mimeType" to 0x01010026, "scheme" to 0x01010027, "host" to 0x01010028, "port" to 0x01010029,
        "path" to 0x0101002a, "pathPrefix" to 0x0101002b, "pathPattern" to 0x0101002c,
        "schemeSpecificPart" to 0x0101002d, "sspPrefix" to 0x01010539, "sspPattern" to 0x0101053a,
        "pathAdvancedPattern" to 0x0101053b, "pathSuffix" to 0x0101053c, "sspAdvancedPattern" to 0x0101053d,
        "sspSuffix" to 0x0101053e,
    )

    private data class IntentAttribute(val nameIndex: Int, val resourceId: Int, val valueIndex: Int)

    /** Add, replace or remove one intent-filter at an exact index on one unique existing component. */
    fun setIntentFilter(
        manifest: ByteArray, componentType: String, componentName: String, filterIndex: Int, mode: String,
        actions: List<String>, categories: List<String>, dataRules: List<Map<String, String>>,
    ): EditedValue {
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        require(componentType in PATCHABLE_COMPONENT_TYPES) { "Unsupported manifest component type" }
        require(componentName.length in 1..255 && componentName.split('.').all { part ->
            part.isNotEmpty() && part.first().isJavaIdentifierStart() && part.drop(1).all { it.isJavaIdentifierPart() }
        }) { "Unsupported component class name" }
        require(mode in setOf("add", "replace", "remove")) { "Unsupported intent-filter operation" }
        require(filterIndex in 0..100) { "Invalid intent-filter index" }
        require(actions.size <= 32 && actions.distinct().size == actions.size &&
            actions.all { it.length in 1..127 && it.matches(Regex("[A-Za-z0-9_.:-]+")) }) { "Invalid intent-filter actions" }
        require(categories.size <= 32 && categories.distinct().size == categories.size &&
            categories.all { it.length in 1..127 && it.matches(Regex("[A-Za-z0-9_.:-]+")) }) { "Invalid intent-filter categories" }
        require(dataRules.size <= 16 && dataRules.distinct().size == dataRules.size) { "Invalid intent-filter data rules" }
        dataRules.forEach { rule ->
            require(rule.isNotEmpty() && rule.keys.all { it in INTENT_DATA_ATTRIBUTES } &&
                rule.values.all { it.length in 1..127 && it.all { ch -> ch.code in 33..126 } }) { "Invalid intent-filter data rule" }
        }
        if (mode == "remove") {
            require(actions.isEmpty() && categories.isEmpty() && dataRules.isEmpty()) { "Removing a filter cannot carry new contents" }
        } else {
            require(actions.isNotEmpty()) { "An intent filter needs at least one action" }
        }

        val doc = Document(manifest)
        val pool = doc.pool
        val uri = doc.uri()
        val packageName = requireNotNull(applicationDeclaration(manifest).packageName) { "The manifest package name is missing" }
        val componentStarts = doc.chunks.indices.filter { index ->
            val chunk = doc.chunks[index]
            if (chunk.type != START_ELEMENT || pool.text(buffer(chunk.bytes).getInt(20)) != componentType) return@filter false
            val nameIndex = findAttribute(chunk.bytes, uri, NAME_ID, doc.ids, pool, "name") ?: return@filter false
            val at = 16 + attributeStart(chunk.bytes) + nameIndex * ATTRIBUTE_BYTES
            if ((chunk.bytes[at + 15].toInt() and 255) != TYPE_STRING) return@filter false
            val rawName = pool.text(buffer(chunk.bytes).getInt(at + 16)) ?: return@filter false
            val resolved = when {
                rawName.startsWith(".") -> packageName + rawName
                '.' !in rawName -> "$packageName.$rawName"
                else -> rawName
            }
            resolved == componentName
        }
        require(componentStarts.size == 1) {
            if (componentStarts.isEmpty()) "No <$componentType> named $componentName" else "The <$componentType> named $componentName is ambiguous"
        }
        val componentStart = componentStarts.single()
        val componentEnd = matchingElementEnd(doc.chunks, componentStart, pool)
        val filterStarts = mutableListOf<Int>()
        var depth = 0
        for (index in componentStart + 1 until componentEnd) {
            val chunk = doc.chunks[index]
            when (chunk.type) {
                START_ELEMENT -> {
                    if (depth == 0 && pool.text(buffer(chunk.bytes).getInt(20)) == "intent-filter") filterStarts += index
                    depth++
                }
                END_ELEMENT -> depth--
            }
        }
        if (mode == "add") require(filterIndex == filterStarts.size) { "New intent filters must be appended at index ${filterStarts.size}" }
        else require(filterIndex in filterStarts.indices) { "No intent-filter exists at index $filterIndex" }

        val replacement = if (mode == "remove") emptyList() else buildIntentFilter(doc, uri, actions, categories, dataRules)
        val insertionIndex = if (mode == "add") componentEnd else filterStarts[filterIndex]
        if (mode != "add") {
            val end = matchingElementEnd(doc.chunks, insertionIndex, pool)
            doc.chunks.subList(insertionIndex, end + 1).clear()
        }
        if (replacement.isNotEmpty()) doc.chunks.addAll(insertionIndex, replacement.map { Chunk(it.first, it.second) })
        return EditedValue(
            doc.toBytes(),
            when (mode) {
                "add" -> null
                "replace" -> "intent-filter $filterIndex replaced"
                else -> "intent-filter $filterIndex removed"
            },
            inserted = mode == "add",
        )
    }

    /** Number of direct child intent-filters on one unique existing component. */
    fun intentFilterCount(manifest: ByteArray, componentType: String, componentName: String): Int {
        require(componentType in PATCHABLE_COMPONENT_TYPES) { "Unsupported manifest component type" }
        val doc = Document(manifest)
        val pool = doc.pool
        val uri = doc.uri()
        val packageName = requireNotNull(applicationDeclaration(manifest).packageName) { "The manifest package name is missing" }
        val matches = doc.chunks.indices.filter { index ->
            val chunk = doc.chunks[index]
            if (chunk.type != START_ELEMENT || pool.text(buffer(chunk.bytes).getInt(20)) != componentType) return@filter false
            val nameIndex = findAttribute(chunk.bytes, uri, NAME_ID, doc.ids, pool, "name") ?: return@filter false
            val at = 16 + attributeStart(chunk.bytes) + nameIndex * ATTRIBUTE_BYTES
            if ((chunk.bytes[at + 15].toInt() and 255) != TYPE_STRING) return@filter false
            val rawName = pool.text(buffer(chunk.bytes).getInt(at + 16)) ?: return@filter false
            val resolved = when {
                rawName.startsWith(".") -> packageName + rawName
                '.' !in rawName -> "$packageName.$rawName"
                else -> rawName
            }
            resolved == componentName
        }
        require(matches.size == 1) { if (matches.isEmpty()) "No <$componentType> named $componentName" else "The <$componentType> named $componentName is ambiguous" }
        val start = matches.single()
        val end = matchingElementEnd(doc.chunks, start, pool)
        var depth = 0
        var count = 0
        for (index in start + 1 until end) {
            val chunk = doc.chunks[index]
            when (chunk.type) {
                START_ELEMENT -> {
                    if (depth == 0 && pool.text(buffer(chunk.bytes).getInt(20)) == "intent-filter") count++
                    depth++
                }
                END_ELEMENT -> depth--
            }
        }
        return count
    }

    private fun buildIntentFilter(
        doc: Document, uri: Int, actions: List<String>, categories: List<String>, dataRules: List<Map<String, String>>,
    ): List<Pair<Int, ByteArray>> {
        val attributeNames = linkedMapOf("name" to NAME_ID)
        dataRules.flatMap { it.keys }.distinct().forEach { name ->
            attributeNames[name] = requireNotNull(INTENT_DATA_ATTRIBUTES[name])
        }
        attributeNames.forEach { (name, id) -> doc.ensureAttributeName(id, name) }
        val attributeNamespace = doc.uri()
        val tags = listOf("intent-filter", "action", "category", "data").associateWith { doc.stringIndex(it) }
        fun attributes(values: Map<String, String>): List<IntentAttribute> = values.map { (name, value) ->
            val id = requireNotNull(attributeNames[name])
            val nameIndex = requireNotNull(doc.nameIndexOf(id, name))
            IntentAttribute(nameIndex, id, doc.stringIndex(value))
        }.sortedBy { it.resourceId }
        val chunks = mutableListOf<Pair<Int, ByteArray>>()
        chunks += START_ELEMENT to startElementChunk(tags.getValue("intent-filter"), NONE, attributeNamespace, emptyList())
        actions.forEach { action ->
            chunks += START_ELEMENT to startElementChunk(tags.getValue("action"), NONE, attributeNamespace, attributes(mapOf("name" to action)))
            chunks += END_ELEMENT to endElementChunk(tags.getValue("action"))
        }
        categories.forEach { category ->
            chunks += START_ELEMENT to startElementChunk(tags.getValue("category"), NONE, attributeNamespace, attributes(mapOf("name" to category)))
            chunks += END_ELEMENT to endElementChunk(tags.getValue("category"))
        }
        dataRules.forEach { rule ->
            chunks += START_ELEMENT to startElementChunk(tags.getValue("data"), NONE, attributeNamespace, attributes(rule))
            chunks += END_ELEMENT to endElementChunk(tags.getValue("data"))
        }
        chunks += END_ELEMENT to endElementChunk(tags.getValue("intent-filter"))
        return chunks
    }

    private fun startElementChunk(tagIndex: Int, namespace: Int, attributeNamespace: Int, attributes: List<IntentAttribute>): ByteArray {
        val size = 36 + attributes.size * ATTRIBUTE_BYTES
        val bytes = ByteArray(size)
        val b = buffer(bytes)
        b.putShort(0, START_ELEMENT.toShort()); b.putShort(2, 16); b.putInt(4, size)
        b.putInt(8, 0); b.putInt(12, NONE); b.putInt(16, namespace); b.putInt(20, tagIndex)
        b.putShort(24, 20); b.putShort(26, ATTRIBUTE_BYTES.toShort()); b.putShort(28, attributes.size.toShort())
        b.putShort(30, 0); b.putShort(32, 0); b.putShort(34, 0)
        attributes.forEachIndexed { index, attribute ->
            val at = 36 + index * ATTRIBUTE_BYTES
            b.putInt(at, attributeNamespace)
            b.putInt(at + 4, attribute.nameIndex)
            b.putInt(at + 8, attribute.valueIndex)
            b.putShort(at + 12, 8); bytes[at + 14] = 0; bytes[at + 15] = TYPE_STRING.toByte()
            b.putInt(at + 16, attribute.valueIndex)
        }
        return bytes
    }

    private fun endElementChunk(tagIndex: Int): ByteArray {
        val bytes = ByteArray(24)
        val b = buffer(bytes)
        b.putShort(0, END_ELEMENT.toShort()); b.putShort(2, 16); b.putInt(4, 24)
        b.putInt(8, 0); b.putInt(12, NONE); b.putInt(16, NONE); b.putInt(20, tagIndex)
        return bytes
    }

    private fun matchingElementEnd(chunks: List<Chunk>, start: Int, pool: Pool): Int {
        val stack = ArrayList<String>()
        for (index in start until chunks.size) {
            val chunk = chunks[index]
            when (chunk.type) {
                START_ELEMENT -> stack += requireNotNull(pool.text(buffer(chunk.bytes).getInt(20))) { "Unnamed manifest element" }
                END_ELEMENT -> {
                    val name = requireNotNull(pool.text(buffer(chunk.bytes).getInt(20))) { "Unnamed manifest end element" }
                    require(stack.isNotEmpty() && stack.removeAt(stack.lastIndex) == name) { "Malformed manifest element nesting" }
                    if (stack.isEmpty()) return index
                }
            }
        }
        throw IllegalArgumentException("Manifest element has no matching end tag")
    }

    fun isVectorDrawable(xml: ByteArray): Boolean {
        if (xml.size !in 40..MAX_BYTES) return false
        return runCatching {
            val doc = Document(xml)
            val root = doc.chunks.firstOrNull { it.type == START_ELEMENT } ?: return@runCatching false
            doc.pool.text(buffer(root.bytes).getInt(20)) == "vector"
        }.getOrDefault(false)
    }

    /** Repoint one adaptive-icon layer at a different existing or newly-added drawable resource ID. */
    fun setAdaptiveIconLayerReference(xml: ByteArray, layer: String, resourceId: Int): EditedValue {
        require(layer in setOf("background", "foreground", "monochrome")) { "Unsupported adaptive-icon layer" }
        require(resourceId != 0) { "Invalid drawable resource ID" }
        val doc = Document(xml)
        val pool = doc.pool
        val root = doc.chunks.firstOrNull { it.type == START_ELEMENT }
            ?: throw IllegalArgumentException("Adaptive icon XML has no root element")
        require(pool.text(buffer(root.bytes).getInt(20)) == "adaptive-icon") { "The selected XML is not an adaptive-icon resource" }
        val uri = doc.uri()
        val targets = doc.chunks.indices.filter { index ->
            val chunk = doc.chunks[index]
            chunk.type == START_ELEMENT && pool.text(buffer(chunk.bytes).getInt(20)) == layer
        }
        require(targets.size == 1) { if (targets.isEmpty()) "No <$layer> layer exists" else "The <$layer> layer is ambiguous" }
        val chunk = doc.chunks[targets.single()]
        val attribute = findAttribute(chunk.bytes, uri, DRAWABLE_ID, doc.ids, pool, "drawable")
            ?: throw IllegalArgumentException("The <$layer> layer has no android:drawable attribute")
        val copy = chunk.bytes.copyOf()
        val at = 16 + attributeStart(copy) + attribute * ATTRIBUTE_BYTES
        val type = copy[at + 15].toInt() and 255
        require(type == TYPE_REFERENCE || type == 0x07) { "The <$layer> drawable is not a resource reference" }
        val before = buffer(copy).getInt(at + 16)
        require(before != resourceId) { "The adaptive-icon layer already references that resource" }
        buffer(copy).putInt(at + 16, resourceId)
        copy[at + 15] = TYPE_REFERENCE.toByte()
        doc.chunks[targets.single()].bytes = copy
        return EditedValue(doc.toBytes(), "resource 0x%08x".format(before), inserted = false)
    }

    data class AdaptiveIconLayer(val element: String, val resourceId: Int)

    /** Read resource-backed drawable references from an existing compiled adaptive-icon XML document. */
    fun adaptiveIconLayers(xml: ByteArray): List<AdaptiveIconLayer> {
        require(xml.size in 40..MAX_BYTES) { "Adaptive icon XML is outside the editor size limit" }
        val doc = Document(xml)
        val pool = doc.pool
        val uri = doc.uri()
        val root = doc.chunks.firstOrNull { it.type == START_ELEMENT }
            ?: throw IllegalArgumentException("Adaptive icon XML has no root element")
        require(pool.text(buffer(root.bytes).getInt(20)) == "adaptive-icon") {
            "The selected XML is not an adaptive-icon resource"
        }
        val layers = doc.chunks.mapNotNull { chunk ->
            if (chunk.type != START_ELEMENT) return@mapNotNull null
            val element = pool.text(buffer(chunk.bytes).getInt(20)) ?: return@mapNotNull null
            if (element !in setOf("background", "foreground", "monochrome")) return@mapNotNull null
            val index = findAttribute(chunk.bytes, uri, DRAWABLE_ID, doc.ids, pool, "drawable") ?: return@mapNotNull null
            val at = 16 + attributeStart(chunk.bytes) + index * ATTRIBUTE_BYTES
            val type = chunk.bytes[at + 15].toInt() and 255
            if (type != TYPE_REFERENCE && type != 0x07) return@mapNotNull null
            val resourceId = buffer(chunk.bytes).getInt(at + 16)
            if (resourceId == 0) return@mapNotNull null
            AdaptiveIconLayer(element, resourceId)
        }
        require(layers.size <= 3) { "Adaptive icon contains too many drawable layers" }
        return layers
    }

    data class ManifestComponents(val activities: Set<String>, val providers: Set<String>)

    /** Resolve literal Activity and ContentProvider class names from the compiled manifest. */
    fun componentDeclarations(manifest: ByteArray): ManifestComponents {
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val doc = Document(manifest)
        val pool = doc.pool
        val androidUri = doc.uri()
        val packageName = requireNotNull(applicationDeclaration(manifest).packageName) { "The manifest package name is missing" }

        fun attribute(element: ByteArray, name: String): String? {
            val b = buffer(element)
            val start = 16 + attributeStart(element)
            val stride = b.getShort(26).toInt() and 0xffff
            val count = b.getShort(28).toInt() and 0xffff
            require(stride == ATTRIBUTE_BYTES && start + count * stride <= element.size) { "Unexpected manifest attribute layout" }
            for (i in 0 until count) {
                val at = start + i * stride
                if (b.getInt(at) != androidUri || pool.text(b.getInt(at + 4)) != name) continue
                if ((element[at + 15].toInt() and 255) != TYPE_STRING) return null
                return pool.text(b.getInt(at + 16))
            }
            return null
        }

        fun resolve(name: String): String {
            val qualified = when {
                name.startsWith(".") -> packageName + name
                '.' !in name -> "$packageName.$name"
                else -> name
            }
            return "L" + qualified.replace('.', '/') + ";"
        }

        val activities = linkedSetOf<String>()
        val providers = linkedSetOf<String>()
        doc.chunks.filter { it.type == START_ELEMENT }.forEach { chunk ->
            when (pool.text(buffer(chunk.bytes).getInt(20))) {
                "activity" -> attribute(chunk.bytes, "name")?.let { activities += resolve(it) }
                "activity-alias" -> attribute(chunk.bytes, "targetActivity")?.let { activities += resolve(it) }
                "provider" -> attribute(chunk.bytes, "name")?.let { providers += resolve(it) }
            }
        }
        return ManifestComponents(activities, providers)
    }

    private const val PERMISSION_ELEMENT = "uses-permission"
    private const val START_ELEMENT_BYTES = 56
    private const val END_ELEMENT_BYTES = 24

    /**
     * Declare ([present] true) or drop (false) `<uses-permission android:name="[name]"/>`. A new element goes right before
     * `<application>`; only strings that are missing are appended to the pool (nothing is renumbered). The manifest must
     * already use `android:name` (any manifest with an activity or application name does), because the attribute's pool
     * entry and resource id are reused. Declaring a permission that is already declared, or dropping one that is not,
     * is refused. Dropping removes only an empty `<uses-permission>`; its strings stay in the pool, unused.
     */
    /** True only when the compiled manifest contains the exact android:name permission declaration. */
    fun hasPermission(manifest: ByteArray, name: String): Boolean {
        require(name.length in 1..127 && name.all { it.code < 128 && (it.isLetterOrDigit() || it == '_' || it == '.') }) {
            "Unsupported permission name"
        }
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val chunks = readChunks(manifest)
        val poolChunk = chunks.firstOrNull { it.type == POOL } ?: throw IllegalArgumentException("No string pool")
        val pool = readPool(poolChunk.bytes)
        val uri = (0 until pool.strings.size).firstOrNull { pool.text(it) == ANDROID_NS }
            ?: throw IllegalArgumentException("The manifest does not declare the android namespace")
        val ids = chunks.firstOrNull { it.type == RESOURCE_MAP }?.let { readMap(it.bytes) } ?: mutableListOf()
        val nameIndex = (0 until minOf(ids.size, pool.strings.size)).firstOrNull {
            ids[it] == NAME_ID && pool.text(it) == "name"
        } ?: return false
        return chunks.any { chunk ->
            chunk.type == START_ELEMENT &&
                pool.text(buffer(chunk.bytes).getInt(20)) == PERMISSION_ELEMENT &&
                declaredName(chunk.bytes, uri, nameIndex, pool) == name
        }
    }

    fun setPermission(manifest: ByteArray, name: String, present: Boolean): ByteArray {
        require(name.length in 1..127 && name.all { it.code < 128 && (it.isLetterOrDigit() || it == '_' || it == '.') }) { "Unsupported permission name" }
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val chunks = readChunks(manifest)
        val poolChunk = chunks.firstOrNull { it.type == POOL } ?: throw IllegalArgumentException("No string pool")
        val pool = readPool(poolChunk.bytes)
        val mapChunk = chunks.firstOrNull { it.type == RESOURCE_MAP }
        val ids = mapChunk?.let { readMap(it.bytes) } ?: mutableListOf()
        val uri = (0 until pool.strings.size).firstOrNull { pool.text(it) == ANDROID_NS }
            ?: throw IllegalArgumentException("The manifest does not declare the android namespace")
        val nameIndex = (0 until minOf(ids.size, pool.strings.size)).firstOrNull { ids[it] == NAME_ID && pool.text(it) == "name" }
            ?: throw IllegalArgumentException("The manifest has no android:name attribute to reuse; refusing to add a permission")

        fun isElement(chunk: Chunk, element: String) =
            chunk.type == START_ELEMENT && pool.text(buffer(chunk.bytes).getInt(20)) == element

        val existing = chunks.indices.filter { i ->
            isElement(chunks[i], PERMISSION_ELEMENT) && declaredName(chunks[i].bytes, uri, nameIndex, pool) == name
        }
        if (!present) {
            require(existing.isNotEmpty()) { "The manifest does not declare $name" }
            for (i in existing.sortedDescending()) {
                require(i + 1 < chunks.size && chunks[i + 1].type == END_ELEMENT) {
                    "The <uses-permission> for $name is not an empty element; refusing to remove it"
                }
                chunks.removeAt(i + 1)
                chunks.removeAt(i)
            }
            return write(chunks)
        }
        require(existing.isEmpty()) { "The manifest already declares $name" }
        val application = chunks.indexOfFirst { isElement(it, "application") }
        require(application >= 0) { "No <application> element" }

        var poolChanged = false
        fun stringIndex(text: String): Int {
            (0 until pool.strings.size).firstOrNull { pool.text(it) == text }?.let { return it }
            require(pool.strings.size < MAX_STRINGS) { "String pool too large" }
            pool.strings.add(encode(text, pool.utf8))
            poolChanged = true
            return pool.strings.size - 1
        }
        val element = stringIndex(PERMISSION_ELEMENT)
        val value = stringIndex(name)
        chunks.add(application, Chunk(START_ELEMENT, permissionStart(element, uri, nameIndex, value)))
        chunks.add(application + 1, Chunk(END_ELEMENT, permissionEnd(element)))
        if (poolChanged) poolChunk.bytes = writePool(pool)
        return write(chunks)
    }

    /** The framework resource id of `android:value`. */
    const val VALUE_ID = 0x01010024
    private const val META_DATA_ELEMENT = "meta-data"

    /**
     * Declare, change or drop `<meta-data android:name="[name]" android:value="...">` inside `<application>`. With a
     * [value]: when no such element exists one is added just before `</application>`; when one exists with a string
     * `android:value` it is changed (the same value is refused); with `android:resource` or another type it is refused.
     * With a null [value] the element is removed (it must exist and be empty). Only strings that are missing are added.
     */
    fun setMetaData(manifest: ByteArray, name: String, value: String?): ByteArray {
        require(name.length in 1..127 && name.all { it.code < 128 && (it.isLetterOrDigit() || it in "_.:-") }) { "Unsupported meta-data name" }
        require(value == null || (value.length in 1..MAX_STRING_VALUE && value.all { it.code in 32..126 })) { "Unsupported meta-data value" }
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val doc = Document(manifest)
        val chunks = doc.chunks
        val pool = doc.pool
        val uri = doc.uri()
        val nameIndex = doc.nameIndexOf(NAME_ID, "name")
        val valueIndex = doc.nameIndexOf(VALUE_ID, "value")

        fun isElement(chunk: Chunk, element: String) = chunk.type == START_ELEMENT && pool.text(buffer(chunk.bytes).getInt(20)) == element
        val existing = if (nameIndex == null) emptyList() else chunks.indices.filter { i ->
            isElement(chunks[i], META_DATA_ELEMENT) && declaredName(chunks[i].bytes, uri, nameIndex, pool) == name
        }
        if (value == null) {
            require(existing.isNotEmpty()) { "The manifest has no meta-data named $name" }
            for (i in existing.sortedDescending()) {
                require(i + 1 < chunks.size && chunks[i + 1].type == END_ELEMENT) { "The <meta-data> $name is not an empty element; refusing to remove it" }
                chunks.removeAt(i + 1)
                chunks.removeAt(i)
            }
            return doc.toBytes()
        }
        if (existing.isNotEmpty()) {
            require(existing.size == 1) { "The manifest has several meta-data named $name; refusing to guess" }
            val element = chunks[existing.single()].bytes.copyOf()
            val attribute = valueIndex?.let { findAttribute(element, uri, VALUE_ID, doc.ids, pool, "value") }
            require(attribute != null) { "The meta-data $name has no android:value to change" }
            val at = 16 + attributeStart(element) + attribute * ATTRIBUTE_BYTES
            val b = buffer(element)
            require(element[at + 15].toInt() and 255 == TYPE_STRING) { "The meta-data $name does not hold a string; refusing to change it" }
            require(pool.text(b.getInt(at + 16)) != value) { "The meta-data $name already has this value" }
            val index = doc.stringIndex(value)
            b.putInt(at + 8, index); b.putInt(at + 16, index)
            chunks[existing.single()].bytes = element
            return doc.toBytes()
        }
        val applicationStart = chunks.indexOfFirst { isElement(it, "application") }
        require(applicationStart >= 0) { "No <application> element" }
        val applicationEnd = (applicationStart + 1 until chunks.size).firstOrNull { i ->
            chunks[i].type == END_ELEMENT && pool.text(buffer(chunks[i].bytes).getInt(20)) == "application"
        } ?: throw IllegalArgumentException("<application> is not closed")
        val nameAttribute = doc.ensureAttributeName(NAME_ID, "name")
        val valueAttribute = doc.ensureAttributeName(VALUE_ID, "value")
        val newUri = doc.uri()
        val element = doc.stringIndex(META_DATA_ELEMENT)
        val nameString = doc.stringIndex(name)
        val valueString = doc.stringIndex(value)
        chunks.add(applicationEnd, Chunk(START_ELEMENT, stringElementStart(element, newUri, listOf(nameAttribute to nameString, valueAttribute to valueString))))
        chunks.add(applicationEnd + 1, Chunk(END_ELEMENT, permissionEnd(element)))
        return doc.toBytes()
    }

    /** The string value of the element's `android:name`, or null. */
    private fun declaredName(element: ByteArray, uri: Int, nameIndex: Int, pool: Pool): String? {
        val b = buffer(element)
        require(element.size >= 36 && (b.getShort(2).toInt() and 0xffff) == 16) { "Unexpected element header" }
        val start = 16 + attributeStart(element)
        val size = b.getShort(26).toInt() and 0xffff
        val count = b.getShort(28).toInt() and 0xffff
        require(size == ATTRIBUTE_BYTES && start + count * size <= element.size) { "Unexpected attribute layout" }
        for (i in 0 until count) {
            val at = start + i * size
            if (b.getInt(at) != uri || b.getInt(at + 4) != nameIndex) continue
            val stringIndex = if (element[at + 15].toInt() and 255 == TYPE_STRING) b.getInt(at + 16) else b.getInt(at + 8)
            return pool.text(stringIndex)
        }
        return null
    }

    /** A `START_ELEMENT` chunk with only string attributes in the android namespace: (name index, value index) pairs. */
    private fun stringElementStart(element: Int, uri: Int, attributes: List<Pair<Int, Int>>): ByteArray {
        val out = ByteArray(36 + ATTRIBUTE_BYTES * attributes.size)
        val b = buffer(out)
        b.putShort(0, START_ELEMENT.toShort()); b.putShort(2, 16); b.putInt(4, out.size); b.putInt(8, 0); b.putInt(12, NONE)
        b.putInt(16, NONE); b.putInt(20, element)
        b.putShort(24, 20); b.putShort(26, ATTRIBUTE_BYTES.toShort()); b.putShort(28, attributes.size.toShort())
        attributes.forEachIndexed { i, (name, value) ->
            val a = 36 + i * ATTRIBUTE_BYTES
            b.putInt(a, uri); b.putInt(a + 4, name); b.putInt(a + 8, value)
            b.putShort(a + 12, 8); out[a + 14] = 0; out[a + 15] = TYPE_STRING.toByte(); b.putInt(a + 16, value)
        }
        return out
    }

    private fun permissionStart(element: Int, uri: Int, nameIndex: Int, value: Int): ByteArray =
        stringElementStart(element, uri, listOf(nameIndex to value))

    private fun permissionEnd(element: Int): ByteArray {
        val out = ByteArray(END_ELEMENT_BYTES)
        val b = buffer(out)
        b.putShort(0, END_ELEMENT.toShort()); b.putShort(2, 16); b.putInt(4, out.size); b.putInt(8, 0); b.putInt(12, NONE)
        b.putInt(16, NONE); b.putInt(20, element)
        return out
    }

    // --- reading ---

    private fun buffer(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun readChunks(data: ByteArray): MutableList<Chunk> {
        val b = buffer(data)
        require(b.getShort(0).toInt() and 0xffff == RES_XML && b.getShort(2).toInt() and 0xffff == 8) { "Not a binary XML document" }
        require(b.getInt(4) == data.size) { "Declared size does not match" }
        val chunks = mutableListOf<Chunk>()
        var position = 8
        while (position < data.size) {
            require(position + 8 <= data.size) { "Truncated chunk header" }
            val type = b.getShort(position).toInt() and 0xffff
            val size = b.getInt(position + 4)
            require(size >= 8 && size % 4 == 0 && size <= data.size - position) { "Bad chunk size" }
            chunks += Chunk(type, data.copyOfRange(position, position + size))
            position += size
        }
        require(chunks.isNotEmpty() && chunks.size <= 200_000) { "No chunks" }
        return chunks
    }

    private fun readPool(chunk: ByteArray): Pool {
        val b = buffer(chunk)
        require(chunk.size >= 28 && b.getShort(2).toInt() and 0xffff == 28) { "Unsupported string pool header" }
        val count = b.getInt(8)
        require(count in 0..MAX_STRINGS && b.getInt(12) == 0) { "Styled string pools are not supported" }
        val utf8 = b.getInt(16) and UTF8_FLAG != 0
        val start = b.getInt(20)
        require(start == 28 + 4 * count && start <= chunk.size) { "Unexpected string pool layout" }
        val strings = ArrayList<ByteArray>(count)
        repeat(count) { i ->
            val offset = start + b.getInt(28 + 4 * i)
            require(offset in start until chunk.size) { "String offset out of range" }
            strings += chunk.copyOfRange(offset, offset + rawLength(chunk, offset, utf8))
        }
        return Pool(strings, utf8, chunk.copyOfRange(0, 28))
    }

    /** Bytes of one encoded string including its length prefix and terminator. */
    private fun rawLength(chunk: ByteArray, offset: Int, utf8: Boolean): Int {
        fun u8(p: Int): Int { require(p in chunk.indices) { "String runs past the pool" }; return chunk[p].toInt() and 255 }
        val total: Int
        if (utf8) {
            var p = offset
            if (u8(p) and 0x80 != 0) p += 2 else p += 1          // character count
            var bytes = u8(p)
            if (bytes and 0x80 != 0) { bytes = ((bytes and 0x7f) shl 8) or u8(p + 1); p += 2 } else p += 1
            total = (p - offset) + bytes + 1
        } else {
            var p = offset
            var chars = u8(p) or (u8(p + 1) shl 8)
            if (chars and 0x8000 != 0) { chars = ((chars and 0x7fff) shl 16) or u8(p + 2) or (u8(p + 3) shl 8); p += 4 } else p += 2
            total = (p - offset) + chars * 2 + 2
        }
        require(total > 0 && offset + total <= chunk.size) { "String runs past the pool" }
        return total
    }

    private fun decode(raw: ByteArray, utf8: Boolean): String {
        var p = 0
        if (utf8) {
            p += if (raw[0].toInt() and 0x80 != 0) 2 else 1
            val first = raw[p].toInt() and 255
            var bytes = first
            if (first and 0x80 != 0) { bytes = ((first and 0x7f) shl 8) or (raw[p + 1].toInt() and 255); p += 2 } else p += 1
            return String(raw, p, bytes, Charsets.UTF_8)
        }
        var chars = (raw[0].toInt() and 255) or ((raw[1].toInt() and 255) shl 8)
        if (chars and 0x8000 != 0) {
            chars = ((chars and 0x7fff) shl 16) or (raw[2].toInt() and 255) or ((raw[3].toInt() and 255) shl 8); p += 4
        } else p += 2
        return String(raw, p, chars * 2, Charsets.UTF_16LE)
    }

    private fun encode(name: String, utf8: Boolean): ByteArray {
        require(name.length in 1..127 && name.all { it.code in 32..126 }) { "Unsupported string-pool value" }
        val out = ByteArrayOutputStream()
        if (utf8) {
            out.write(name.length); out.write(name.length); out.write(name.toByteArray(Charsets.US_ASCII)); out.write(0)
        } else {
            out.write(name.length); out.write(0)
            name.forEach { out.write(it.code); out.write(0) }
            out.write(0); out.write(0)
        }
        return out.toByteArray()
    }

    private fun readMap(chunk: ByteArray): MutableList<Int> {
        val b = buffer(chunk)
        require(b.getShort(2).toInt() and 0xffff == 8) { "Unsupported resource map header" }
        return MutableList((chunk.size - 8) / 4) { b.getInt(8 + 4 * it) }
    }

    // --- locating and changing attributes ---

    private fun attributeStart(element: ByteArray): Int = buffer(element).getShort(24).toInt() and 0xffff

    /** The 0-based index of the matching attribute within the element, or null. */
    private fun findAttribute(element: ByteArray, uri: Int, resourceId: Int, ids: List<Int>, pool: Pool, name: String): Int? {
        val b = buffer(element)
        require(element.size >= 36 && (b.getShort(2).toInt() and 0xffff) == 16) { "Unexpected element header" }
        val start = 16 + attributeStart(element)
        val size = b.getShort(26).toInt() and 0xffff
        val count = b.getShort(28).toInt() and 0xffff
        require(size == ATTRIBUTE_BYTES && start + count * size <= element.size) { "Unexpected attribute layout" }
        for (i in 0 until count) {
            val at = start + i * size
            val nameIndex = b.getInt(at + 4)
            if (b.getInt(at) == uri && nameIndex in ids.indices && ids[nameIndex] == resourceId && pool.text(nameIndex) == name) return i
        }
        return null
    }

    private fun insertAttribute(
        element: ByteArray, uri: Int, nameIndex: Int, resourceId: Int, type: Int, raw: Int, data: Int, ids: List<Int>,
    ): ByteArray {
        val b = buffer(element)
        val start = 16 + attributeStart(element)
        val count = b.getShort(28).toInt() and 0xffff
        require((b.getShort(26).toInt() and 0xffff) == ATTRIBUTE_BYTES && start + count * ATTRIBUTE_BYTES <= element.size) { "Unexpected attribute layout" }
        // Keep attributes ordered by resource id; attributes without one (plain names) stay after those that have one.
        var position = count
        for (i in 0 until count) {
            val existingName = b.getInt(start + i * ATTRIBUTE_BYTES + 4)
            val id = ids.getOrNull(existingName)
            if (id != null && b.getInt(start + i * ATTRIBUTE_BYTES) != NONE && id.toUInt() > resourceId.toUInt()) { position = i; break }
            if (id == null || b.getInt(start + i * ATTRIBUTE_BYTES) == NONE) { position = i; break }
        }
        val insertAt = start + position * ATTRIBUTE_BYTES
        val out = ByteArray(element.size + ATTRIBUTE_BYTES)
        System.arraycopy(element, 0, out, 0, insertAt)
        System.arraycopy(element, insertAt, out, insertAt + ATTRIBUTE_BYTES, element.size - insertAt)
        val o = buffer(out)
        o.putInt(insertAt, uri); o.putInt(insertAt + 4, nameIndex)
        o.putInt(insertAt + 8, raw)
        o.putShort(insertAt + 12, 8); out[insertAt + 14] = 0; out[insertAt + 15] = type.toByte()
        o.putInt(insertAt + 16, data)
        o.putInt(4, out.size)
        o.putShort(28, (count + 1).toShort())
        // idIndex, classIndex and styleIndex are 1-based positions among the attributes.
        for (field in intArrayOf(30, 32, 34)) {
            val index = o.getShort(field).toInt() and 0xffff
            if (index > position) o.putShort(field, (index + 1).toShort())
        }
        return out
    }

    /** Add one to every string index at or after [at] inside a node chunk. */
    private fun renumber(chunk: ByteArray, at: Int): ByteArray {
        val out = chunk.copyOf()
        val b = buffer(out)
        fun bump(position: Int) {
            val v = b.getInt(position)
            if (v != NONE && v >= at) b.putInt(position, v + 1)
        }
        bump(12) // the comment
        when (b.getShort(0).toInt() and 0xffff) {
            START_NAMESPACE, END_NAMESPACE, END_ELEMENT -> { bump(16); bump(20) }
            CDATA -> { bump(16); if (out[23].toInt() and 255 == TYPE_STRING) bump(24) }
            START_ELEMENT -> {
                bump(16); bump(20)
                val start = 16 + (b.getShort(24).toInt() and 0xffff)
                val size = b.getShort(26).toInt() and 0xffff
                val count = b.getShort(28).toInt() and 0xffff
                require(size == ATTRIBUTE_BYTES && start + count * size <= out.size) { "Unexpected attribute layout" }
                for (i in 0 until count) {
                    val a = start + i * size
                    bump(a); bump(a + 4); bump(a + 8)
                    if (out[a + 15].toInt() and 255 == TYPE_STRING) bump(a + 16)
                }
            }
        }
        return out
    }

    // --- writing ---

    private fun writePool(pool: Pool): ByteArray {
        val count = pool.strings.size
        val data = ByteArrayOutputStream()
        val offsets = IntArray(count)
        pool.strings.forEachIndexed { i, raw -> offsets[i] = data.size(); data.write(raw) }
        while (data.size() % 4 != 0) data.write(0)
        val start = 28 + 4 * count
        val out = ByteArray(start + data.size())
        System.arraycopy(pool.header, 0, out, 0, 28)
        val b = buffer(out)
        b.putInt(4, out.size); b.putInt(8, count); b.putInt(12, 0); b.putInt(20, start); b.putInt(24, 0)
        offsets.forEachIndexed { i, o -> b.putInt(28 + 4 * i, o) }
        data.toByteArray().copyInto(out, start)
        return out
    }

    private fun writeMap(ids: List<Int>): ByteArray {
        val out = ByteArray(8 + 4 * ids.size)
        val b = buffer(out)
        b.putShort(0, RESOURCE_MAP.toShort()); b.putShort(2, 8); b.putInt(4, out.size)
        ids.forEachIndexed { i, id -> b.putInt(8 + 4 * i, id) }
        return out
    }

    private fun write(chunks: List<Chunk>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0))
        chunks.forEach { out.write(it.bytes) }
        val bytes = out.toByteArray()
        val b = buffer(bytes)
        b.putShort(0, RES_XML.toShort()); b.putShort(2, 8); b.putInt(4, bytes.size)
        return bytes
    }
}
