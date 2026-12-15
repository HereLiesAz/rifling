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
    private const val TYPE_STRING = 0x03
    private const val TYPE_BOOLEAN = 0x12
    private const val NONE = -1
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_STRINGS = 100_000
    private const val ATTRIBUTE_BYTES = 20

    /** [before] is the previous value when the attribute existed and was a boolean; [inserted] is true when it was added. */
    class Edited(val bytes: ByteArray, val before: Boolean?, val inserted: Boolean)

    private class Chunk(val type: Int, var bytes: ByteArray)

    private class Pool(var strings: MutableList<ByteArray>, val utf8: Boolean, val header: ByteArray) {
        fun text(index: Int): String? = strings.getOrNull(index)?.let { decode(it, utf8) }
    }

    fun setBoolean(manifest: ByteArray, element: String, attribute: String, value: Boolean): Edited {
        val resourceId = requireNotNull(BOOLEAN_ATTRIBUTES[attribute]) { "Attribute not allowed: $attribute" }
        require(element in ELEMENTS) { "Element not allowed: $element" }
        require(manifest.size in 40..MAX_BYTES) { "Not a compiled manifest" }
        val chunks = readChunks(manifest)
        val poolChunk = chunks.firstOrNull { it.type == POOL } ?: throw IllegalArgumentException("No string pool")
        val pool = readPool(poolChunk.bytes)
        val mapChunk = chunks.firstOrNull { it.type == RESOURCE_MAP }
        val ids = mapChunk?.let { readMap(it.bytes) } ?: mutableListOf()
        val uri = (0 until pool.strings.size).firstOrNull { pool.text(it) == ANDROID_NS }
            ?: throw IllegalArgumentException("The manifest does not declare the android namespace")

        val target = chunks.indexOfFirst { chunk ->
            chunk.type == START_ELEMENT && pool.text(buffer(chunk.bytes).getInt(20)) == element
        }
        require(target >= 0) { "No <$element> element" }

        fun nameIndexOf(): Int? = (0 until minOf(ids.size, pool.strings.size)).firstOrNull {
            ids[it] == resourceId && pool.text(it) == attribute
        }

        // Existing attribute: change only its typed value.
        val existing = findAttribute(chunks[target].bytes, uri, resourceId, ids, pool, attribute)
        if (existing != null) {
            val copy = chunks[target].bytes.copyOf()
            val at = 16 + attributeStart(copy) + existing * ATTRIBUTE_BYTES
            val b = buffer(copy)
            val previous = if (copy[at + 15].toInt() and 255 == TYPE_BOOLEAN) b.getInt(at + 16) != 0 else null
            b.putInt(at + 8, NONE)               // no raw text: the typed value is authoritative
            b.putShort(at + 12, 8)               // Res_value size
            copy[at + 14] = 0                    // res0
            copy[at + 15] = TYPE_BOOLEAN.toByte()
            b.putInt(at + 16, if (value) -1 else 0)
            chunks[target].bytes = copy
            return Edited(write(chunks), previous, inserted = false)
        }

        // New attribute: make sure its name is in the pool and resource map, renumbering what follows if it is not.
        var nameIndex = nameIndexOf()
        val poolChanged = nameIndex == null
        if (nameIndex == null) {
            require(mapChunk != null) { "The manifest has no resource map; refusing to add an attribute name" }
            require(pool.strings.size < MAX_STRINGS) { "String pool too large" }
            val at = ids.size
            require(at <= pool.strings.size) { "Resource map is longer than the string pool" }
            pool.strings.add(at, encode(attribute, pool.utf8))
            ids.add(at, resourceId)
            for (chunk in chunks) {
                if (chunk.type in START_NAMESPACE..CDATA) chunk.bytes = renumber(chunk.bytes, at)
            }
            nameIndex = at
        }
        val newUri = (0 until pool.strings.size).first { pool.text(it) == ANDROID_NS }
        chunks[target].bytes = insertAttribute(chunks[target].bytes, newUri, nameIndex, resourceId, value, ids, pool)
        if (poolChanged) {
            poolChunk.bytes = writePool(pool)
            mapChunk?.bytes = writeMap(ids)
        }
        return Edited(write(chunks), null, inserted = true)
    }

    /** The framework resource id of `android:name`. */
    const val NAME_ID = 0x01010003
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

    private fun permissionStart(element: Int, uri: Int, nameIndex: Int, value: Int): ByteArray {
        val out = ByteArray(START_ELEMENT_BYTES)
        val b = buffer(out)
        b.putShort(0, START_ELEMENT.toShort()); b.putShort(2, 16); b.putInt(4, out.size); b.putInt(8, 0); b.putInt(12, NONE)
        b.putInt(16, NONE); b.putInt(20, element)
        b.putShort(24, 20); b.putShort(26, ATTRIBUTE_BYTES.toShort()); b.putShort(28, 1)
        val a = 36
        b.putInt(a, uri); b.putInt(a + 4, nameIndex); b.putInt(a + 8, value)
        b.putShort(a + 12, 8); out[a + 14] = 0; out[a + 15] = TYPE_STRING.toByte(); b.putInt(a + 16, value)
        return out
    }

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
        require(name.length in 1..127 && name.all { it.code in 33..126 }) { "Unsupported attribute name" }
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
        element: ByteArray, uri: Int, nameIndex: Int, resourceId: Int, value: Boolean, ids: List<Int>, pool: Pool,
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
        o.putInt(insertAt, uri); o.putInt(insertAt + 4, nameIndex); o.putInt(insertAt + 8, NONE)
        o.putShort(insertAt + 12, 8); out[insertAt + 14] = 0; out[insertAt + 15] = TYPE_BOOLEAN.toByte()
        o.putInt(insertAt + 16, if (value) -1 else 0)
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
