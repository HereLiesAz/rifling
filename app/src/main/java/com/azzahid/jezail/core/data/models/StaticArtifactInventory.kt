package com.azzahid.jezail.core.data.models

import com.azzahid.jezail.features.managers.AxmlEditor

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Names present in a supplied artifact, not recovered source or observed calls. */
data class StaticSymbol(
    val container: String,
    val name: String,
    val kind: String,
    val virtualAddress: Long? = null,
    val byteSize: Long? = null
) {
    /** Match only a recorded ELF range; a zero-sized symbol supports exact-start lookup only. */
    fun containsAddress(address: Long): Boolean {
        val start = virtualAddress ?: return false
        val size = byteSize ?: return false
        if (kind != "ELF_DEFINED_FUNCTION" || start < 0 || size < 0 || address < start) return false
        return if (size == 0L) address == start else address - start < size
    }
}
/**
 * Shared libraries a native library asks the dynamic linker for (`DT_NEEDED`) and the symbol names it leaves undefined
 * in its dynamic symbol table ([imports], at most 256, sorted): names only. Which library would satisfy an import is not
 * resolved, and an undefined name is not evidence the function is called. [imports] is null when none were read.
 */
data class NativeLibraryNeeds(
    val container: String,
    val needed: List<String>,
    val imports: List<String>? = null,
    /** Defined global or weak symbol names in the dynamic symbol table (at most 256, sorted); null when none were read. */
    val exports: List<String>? = null,
)

/** A class definition read from a DEX file: names, hierarchy and member counts, not code. */
data class DexClassInfo(
    val dexFile: String,
    val name: String,
    val superclass: String?,
    val accessFlags: Long,
    val staticFields: Int,
    val instanceFields: Int,
    val directMethods: Int,
    val virtualMethods: Int,
)

/** Result of resolving the manifest-declared Application class through packaged DEX definitions. */
data class ApplicationClassAnalysis(
    val status: String,
    val packageName: String?,
    val declaredName: String?,
    val resolvedName: String?,
    val classFound: Boolean,
    val superclassChain: List<String>,
)

/** Exact method instruction bytes at their original DEX offsets; headers, debug info and handlers are separate items. */
data class DexMethodCodeBytes(
    val methodIndex: Long,
    val codeItemOffset: Long,
    val instructionsOffset: Long,
    val instructionsBytes: ByteArray,
    val sha256: String,
)

/** Exact class_def_item, encoded class_data_item and non-empty method instruction arrays from one DEX. */
data class DexClassBytes(
    val dexFile: String,
    val name: String,
    val classDefOffset: Long,
    val classDefBytes: ByteArray,
    val classDataOffset: Long?,
    val classDataBytes: ByteArray,
    val methodCodeBytes: List<DexMethodCodeBytes>,
    val sha256: String,
)

/**
 * A method reference with its prototype, read from the DEX method, proto and type tables: the declaring class, the
 * method name, the return type and the parameter types, as readable Java names (`int`, `java.lang.String`, `byte[]`).
 * A reference, not a definition: the method may be declared in another DEX or in the platform.
 */
data class DexMethodRef(
    val dexFile: String,
    val owner: String,
    val name: String,
    val returnType: String,
    val parameters: List<String>,
)

/**
 * One static call reference found in DEX bytecode: [caller] contains an `invoke-*` instruction naming [callee], [count]
 * times. Names are `package.Class.method`. The callee is the method the instruction names, not the one a virtual call
 * would reach at run time, and calls made by reflection, lambdas or native code do not appear.
 */
data class DexCallEdge(val dexFile: String, val caller: String, val callee: String, val count: Int)

data class StaticArtifactInventory(
    val sha256: String,
    val dexFiles: List<String>,
    val nativeLibraries: List<String>,
    val symbols: List<StaticSymbol>,
    val skippedEntries: List<String>,
    val truncated: Boolean,
    val buildFingerprint: BuildFingerprint? = null,
    /** Libraries the APK declares through metadata files; null for inventories read before this existed. */
    val dependencies: List<DeclaredDependency>? = null,
    /** Class definitions found in the DEX files (bounded); null for inventories read before this existed. */
    val dexClasses: List<DexClassInfo>? = null,
    /** `DT_NEEDED` entries per native library; null for inventories read before this existed. */
    val nativeNeeds: List<NativeLibraryNeeds>? = null,
    /** Method references with prototypes (bounded); null for inventories read before this existed. */
    val dexMethods: List<DexMethodRef>? = null,
    /** Static call references from DEX bytecode (bounded); null for inventories read before this existed. */
    val dexCalls: List<DexCallEdge>? = null,
    /** Exact class_def_item and class_data_item bytes, with source offsets and per-class digest. */
    val dexClassBytes: List<DexClassBytes>? = null,
    /** ABI directory names derived from packaged native library paths; null for older inventories. */
    val abis: List<String>? = null,
    /** Manifest declaration and DEX hierarchy resolution; null for older inventories. */
    val applicationClass: ApplicationClassAnalysis? = null,
) {
    /**
     * Return all retained candidates in the exact ABI/library entry, without nearest-symbol
     * guessing. The supplied address must already be an ELF virtual address, not a live PC.
     */
    fun resolveNative(container: String, address: Long): List<StaticSymbol> {
        if (address < 0 || container !in nativeLibraries) return emptyList()
        return symbols.filter { it.container == container && it.containsAddress(address) }
            .sortedWith(compareBy<StaticSymbol> { it.virtualAddress }.thenBy { it.name }.thenBy { it.byteSize })
    }
}

/** Bounded static metadata reader; no execution or instruction decoding. */
internal object StaticArtifactReader {
    const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
    private const val MAX_ENTRY_BYTES = 32 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
    private const val MAX_ENTRIES = 256
    private const val MAX_SYMBOLS = 4096
    private const val MAX_DEX_CLASS_BYTE_ROWS = 512
    private const val MAX_DEX_CLASS_BYTES_TOTAL = 16 * 1024 * 1024
    private const val MAX_DEX_CLASS_BYTES_ENTRY = 192 * 1024
    private const val MAX_DEX_CLASS_METHOD_CODE_ROWS = 4096
    private const val MAX_TABLE_ROWS = 1_000_000
    private val dexPath = Regex("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")
    private val libPath = Regex("lib/[A-Za-z0-9_-]+/[A-Za-z0-9_.+-]+\\.so")
    private val identifier = Regex("[A-Za-z0-9_.$<>]+")
    private val libraryName = Regex("[A-Za-z0-9_.+-]+")

    /** Copy the chosen document into private scratch storage with a hard limit. */
    fun copyBounded(input: InputStream, target: File) {
        target.outputStream().use { output ->
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= MAX_ARCHIVE_BYTES)
                output.write(buffer, 0, n)
            }
        }
    }

    /** Inspect only conventional code entries, never unpack archive paths to disk. */
    fun read(apk: File, maxClassByteBytes: Int = MAX_DEX_CLASS_BYTES_TOTAL): StaticArtifactInventory {
        require(apk.length() in 1..MAX_ARCHIVE_BYTES)
        require(maxClassByteBytes in 0..MAX_DEX_CLASS_BYTES_TOTAL)
        val hash = apk.inputStream().use { digestStream(it, MAX_ARCHIVE_BYTES).second }
        val dex = mutableListOf<String>()
        val libraries = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val symbols = linkedSetOf<StaticSymbol>()
        var truncated = false
        var total = 0L
        val dexClassList = mutableListOf<DexClassInfo>()
        val dexClassByteList = mutableListOf<DexClassBytes>()
        var dexClassBytesTotal = 0
        var dexClassInventoryTruncated = false
        val needsList = mutableListOf<NativeLibraryNeeds>()
        val dexMethodList = mutableListOf<DexMethodRef>()
        val dexCallList = mutableListOf<DexCallEdge>()
        var dexSymbolCount = 0
        var elfSymbolCount = 0
        var applicationDeclaration: AxmlEditor.ApplicationDeclaration? = null
        var manifestStatus = "MANIFEST_MISSING"
        ZipFile(apk).use { zip ->
            val manifest = zip.getEntry("AndroidManifest.xml")
            if (manifest != null) {
                try {
                    require(manifest.size in 1..(8L * 1024 * 1024))
                    val bytes = zip.getInputStream(manifest).use { input ->
                        val out = ByteArray(manifest.size.toInt())
                        var cursor = 0
                        while (cursor < out.size) { val n = input.read(out, cursor, out.size - cursor); require(n > 0); cursor += n }
                        require(input.read() == -1)
                        out
                    }
                    applicationDeclaration = AxmlEditor.applicationDeclaration(bytes)
                    manifestStatus = "READ"
                } catch (_: Exception) { manifestStatus = "MANIFEST_UNREADABLE" }
            }
            val all = zip.entries()
            var entryCount = 0
            val seen = mutableSetOf<String>()
            while (all.hasMoreElements()) {
                val entry = all.nextElement()
                require(++entryCount <= 100_000)
                val name = entry.name
                val isDex = dexPath.matches(name)
                if (!isDex && !libPath.matches(name)) continue
                require(name.length <= 256 && seen.add(name))
                if (dex.size + libraries.size >= MAX_ENTRIES) {
                    truncated = true
                    break
                }
                if (isDex) dex.add(name) else libraries.add(name)
                val remaining = MAX_SYMBOLS / 2 - if (isDex) dexSymbolCount else elfSymbolCount
                if (remaining <= 0 || entry.size !in 1..MAX_ENTRY_BYTES.toLong() ||
                    total + entry.size > MAX_TOTAL_BYTES) {
                    skipped.add(name)
                    truncated = true
                    continue
                }
                val content = zip.getInputStream(entry).use { input ->
                    val data = ByteArray(entry.size.toInt())
                    var cursor = 0
                    while (cursor < data.size) {
                        val n = input.read(data, cursor, data.size - cursor)
                        require(n > 0)
                        cursor += n
                    }
                    require(input.read() == -1)
                    data
                }
                total += content.size
                if (!isDex) {
                    val needed = runCatching { elfNeeded(content) }.getOrNull().orEmpty()
                    val imports = runCatching { elfImports(content) }.getOrNull().orEmpty()
                    val exports = runCatching { elfExports(content) }.getOrNull().orEmpty()
                    if (needed.isNotEmpty() || imports.isNotEmpty() || exports.isNotEmpty()) {
                        needsList += NativeLibraryNeeds(name, needed, imports.takeIf { it.isNotEmpty() }, exports.takeIf { it.isNotEmpty() })
                    }
                }
                try {
                    val available = minOf(remaining, 1024)
                    val result = if (isDex) {
                        val (names, cut) = dexNames(content, available)
                        names.map { StaticSymbol(name, it, "DEX_METHOD_REFERENCE") } to cut
                    } else elfSymbols(content, name, available)
                    if (isDex) {
                        runCatching { dexCallEdges(content, name, MAX_DEX_CALLS - dexCallList.size) }.getOrNull()?.let { (found, cut) ->
                            dexCallList.addAll(found)
                            if (cut) truncated = true
                        }
                        runCatching { dexMethodRefs(content, name, MAX_DEX_METHODS - dexMethodList.size) }.getOrNull()?.let { (found, cut) ->
                            dexMethodList.addAll(found)
                            if (cut) truncated = true
                        }
                        try {
                            val (found, cut) = dexClasses(content, name, MAX_DEX_CLASSES - dexClassList.size)
                            dexClassList.addAll(found)
                            if (cut) {
                                truncated = true
                                dexClassInventoryTruncated = true
                                skipped.add("$name (class inventory truncated)")
                            }
                        } catch (_: IllegalArgumentException) {
                            truncated = true
                            dexClassInventoryTruncated = true
                            skipped.add("$name (class inventory)")
                        }
                        try {
                            val (found, cut) = dexClassBytes(content, name, MAX_DEX_CLASS_BYTE_ROWS - dexClassByteList.size,
                                maxClassByteBytes - dexClassBytesTotal, MAX_DEX_CLASS_BYTES_ENTRY)
                            dexClassByteList.addAll(found)
                            dexClassBytesTotal += found.sumOf { it.classDefBytes.size + it.classDataBytes.size + it.methodCodeBytes.sumOf { method -> method.instructionsBytes.size } }
                            if (cut) {
                                truncated = true
                                skipped.add("$name (class byte extraction truncated)")
                            }
                        } catch (_: IllegalArgumentException) {
                            skipped.add("$name (class byte extraction)")
                            truncated = true
                        }
                    }
                    symbols.addAll(result.first)
                    if (isDex) dexSymbolCount += result.first.size else elfSymbolCount += result.first.size
                    if (result.second) truncated = true
                } catch (_: IllegalArgumentException) {
                    skipped.add(name)
                    truncated = true
                }
            }
        }
        require(dex.isNotEmpty() || libraries.isNotEmpty())
        val applicationClass = resolveApplicationClass(applicationDeclaration, manifestStatus, dexClassList, dexClassInventoryTruncated)
        return StaticArtifactInventory(hash, dex, libraries, symbols.toList(), skipped, truncated,
            fingerprint(apk, hash), DependencyScanner.scan(apk), dexClassList.toList(), needsList.toList(), dexMethodList.toList(), dexCallList.toList(),
            dexClassByteList.toList(), libraries.map { it.removePrefix("lib/").substringBefore('/') }.distinct().sorted(), applicationClass)
    }

    private fun resolveApplicationClass(
        declaration: AxmlEditor.ApplicationDeclaration?, manifestStatus: String, classes: List<DexClassInfo>, inventoryTruncated: Boolean
    ): ApplicationClassAnalysis {
        if (declaration == null) return ApplicationClassAnalysis(manifestStatus, null, null, null, false, emptyList())
        val packageName = declaration.packageName
        val declared = declaration.className
        if (declared == null) return ApplicationClassAnalysis(
            if (declaration.classNamePresent) "APPLICATION_NAME_UNRESOLVED" else "DEFAULT_APPLICATION",
            packageName, null, null, false, emptyList()
        )
        val resolved = when {
            declared.startsWith(".") -> packageName?.plus(declared)
            '.' !in declared -> packageName?.plus(".")?.plus(declared)
            else -> declared
        }
        if (resolved == null) return ApplicationClassAnalysis("PACKAGE_UNRESOLVED", packageName, declared, null, false, emptyList())
        val grouped = classes.groupBy { it.name }
        if (grouped[resolved].orEmpty().size > 1) return ApplicationClassAnalysis("DUPLICATE_CLASS_DEFINITION", packageName, declared, resolved, false, emptyList())
        if (grouped[resolved].isNullOrEmpty()) return ApplicationClassAnalysis(
            if (inventoryTruncated) "CLASS_NOT_FOUND_IN_INCOMPLETE_INVENTORY" else "CLASS_NOT_FOUND",
            packageName, declared, resolved, false, emptyList()
        )
        val chain = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        var current: String? = resolved
        repeat(64) {
            val name = current ?: return ApplicationClassAnalysis("SUPERCLASS_UNRESOLVED", packageName, declared, resolved, true, chain)
            if (!visited.add(name)) return ApplicationClassAnalysis("HIERARCHY_CYCLE", packageName, declared, resolved, true, chain)
            chain += name
            if (name == "android.app.Application") return ApplicationClassAnalysis("CUSTOM_APPLICATION_SUBCLASS", packageName, declared, resolved, true, chain)
            val definitions = grouped[name].orEmpty()
            if (definitions.size > 1) return ApplicationClassAnalysis("DUPLICATE_CLASS_DEFINITION", packageName, declared, resolved, true, chain)
            current = definitions.singleOrNull()?.superclass
            if (current == null) return ApplicationClassAnalysis(
                if (inventoryTruncated) "DEX_CLASS_INVENTORY_INCOMPLETE" else "SUPERCLASS_UNRESOLVED",
                packageName, declared, resolved, true, chain
            )
            if (current == "android.app.Application") {
                chain += current!!
                return ApplicationClassAnalysis("CUSTOM_APPLICATION_SUBCLASS", packageName, declared, resolved, true, chain)
            }
            if (current !in grouped) return ApplicationClassAnalysis(
                if (inventoryTruncated) "DEX_CLASS_INVENTORY_INCOMPLETE" else "SUPERCLASS_UNRESOLVED",
                packageName, declared, resolved, true, chain + current!!
            )
        }
        return ApplicationClassAnalysis("HIERARCHY_TOO_DEEP", packageName, declared, resolved, true, chain)
    }

    /**
     * Compare only manifest and conventional code entries. Bound expanded reads separately
     * from symbol extraction; an unavailable hash is never interpreted as a matching entry.
     */
    fun fingerprint(apk: File): BuildFingerprint {
        require(apk.length() in 1..MAX_ARCHIVE_BYTES)
        return fingerprint(apk, apk.inputStream().use { digestStream(it, MAX_ARCHIVE_BYTES).second })
    }

    private fun fingerprint(apk: File, hash: String): BuildFingerprint {
        val rows = mutableListOf<BuildEntryFingerprint>()
        val seen = mutableSetOf<String>()
        var total = 0L
        var complete = true
        ZipFile(apk).use { zip ->
            val all = zip.entries()
            var count = 0
            while (all.hasMoreElements()) {
                val entry = all.nextElement()
                require(++count <= 100_000)
                val name = entry.name
                if (name != "AndroidManifest.xml" && !dexPath.matches(name) && !libPath.matches(name)) continue
                require(name.length <= 256 && seen.add(name))
                if (rows.size >= MAX_ENTRIES + 1) {
                    complete = false
                    break
                }
                if (entry.size !in 0..MAX_ENTRY_BYTES.toLong() || entry.size > MAX_TOTAL_BYTES - total) {
                    rows.add(BuildEntryFingerprint(name, null))
                    continue
                }
                val (bytes, sha) = zip.getInputStream(entry).use { digestStream(it, entry.size) }
                require(bytes == entry.size) { "Archive entry length mismatch" }
                total += bytes
                rows.add(BuildEntryFingerprint(name, sha))
            }
        }
        return BuildFingerprint(hash, rows.sortedBy { it.path }, complete)
    }

    /** Stream only up to the declared bound; never unpack entries or retain their contents. */
    private fun digestStream(input: InputStream, limit: Long): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var count = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(n > 0 && n.toLong() <= limit - count) { "Fingerprint input exceeds bound" }
            count += n
            digest.update(buffer, 0, n)
        }
        return count to digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Checked little-endian scalar and table access. */
    private class Binary(val data: ByteArray) {
        private val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        fun check(p: Long, n: Long) { require(p >= 0 && n >= 0 && p <= data.size.toLong() - n) }
        fun u8(p: Long): Int { check(p, 1); return data[p.toInt()].toInt() and 255 }
        fun u16(p: Long): Int { check(p, 2); return bytes.getShort(p.toInt()).toInt() and 65535 }
        fun u32(p: Long): Long { check(p, 4); return bytes.getInt(p.toInt()).toLong() and 0xffffffffL }
        fun u64(p: Long): Long { check(p, 8); return bytes.getLong(p.toInt()).also { require(it >= 0) } }
        fun table(p: Long, count: Long, stride: Long) {
            require(count in 0..MAX_TABLE_ROWS.toLong() && stride in 1..256)
            check(p, count * stride)
        }
        fun ascii(p: Long, end: Long): String? {
            require(p in 0 until end && end <= data.size)
            var cursor = p
            while (cursor < end && cursor - p <= 160) {
                val c = u8(cursor)
                if (c == 0) return String(data, p.toInt(), (cursor - p).toInt(), Charsets.US_ASCII)
                if (c !in 33..126) return null
                cursor++
            }
            return null
        }
    }

    /** DEX 035–040 method references; overloads share names. No method bodies are read. */
    internal fun dexNames(data: ByteArray, limit: Int): Pair<List<String>, Boolean> {
        val b = Binary(data)
        require(data.size >= 112 && String(data, 0, 4, Charsets.US_ASCII) == "dex\n" && data[7] == 0.toByte())
        require(String(data, 4, 3, Charsets.US_ASCII) in setOf("035", "037", "038", "039", "040"))
        require(b.u32(32) == data.size.toLong() && b.u32(36) == 112L && b.u32(40) == 0x12345678L)
        val sc = b.u32(56); val strings = b.u32(60)
        val tc = b.u32(64); val types = b.u32(68)
        val mc = b.u32(88); val methods = b.u32(92)
        b.table(strings, sc, 4); b.table(types, tc, 4); b.table(methods, mc, 8)
        val names = linkedSetOf<String>()
        fun string(index: Long): String? {
            require(index in 0 until sc)
            var p = b.u32(strings + index * 4)
            var done = false
            repeat(5) {
                if (!done) {
                    val n = b.u8(p++)
                    if (n and 128 == 0) done = true
                }
            }
            require(done)
            return b.ascii(p, data.size.toLong())
        }
        for (i in 0 until mc) {
            val p = methods + i * 8
            val owner = b.u16(p).toLong()
            require(owner in 0 until tc)
            val descriptor = string(b.u32(types + owner * 4)) ?: continue
            val method = string(b.u32(p + 4)) ?: continue
            if (!descriptor.startsWith("L") || !descriptor.endsWith(";")) continue
            val name = descriptor.substring(1, descriptor.length - 1).replace('/', '.') + "." + method
            if (name.length > 160 || !identifier.matches(name)) continue
            if (name !in names && names.size >= limit) return names.toList() to true
            names.add(name)
        }
        return names.toList() to false
    }

    internal const val MAX_DEX_CLASSES = 2048
    internal const val MAX_ELF_IMPORTS = 256
    internal const val MAX_DEX_METHODS = 2048
    internal const val MAX_DEX_CALLS = 4096
    private const val MAX_CODE_UNITS = 200_000L

    /**
     * DEX class definitions: class and superclass names, access flags and the field and method counts from the class
     * data header. Method bodies, signatures and annotations are not read. Names that are not plain identifiers are skipped.
     */
    private val primitives = mapOf(
        'V' to "void", 'Z' to "boolean", 'B' to "byte", 'S' to "short", 'C' to "char",
        'I' to "int", 'J' to "long", 'F' to "float", 'D' to "double"
    )

    /** A DEX type descriptor as a readable Java type, or null when it is malformed or not a plain identifier. */
    internal fun readableType(descriptor: String): String? {
        val dims = descriptor.takeWhile { it == '[' }.length
        if (dims > 4) return null
        val base = descriptor.substring(dims)
        val name = when {
            base.length == 1 -> primitives[base[0]]?.takeUnless { it == "void" && dims > 0 }
            base.startsWith("L") && base.endsWith(";") && base.length > 2 ->
                base.substring(1, base.length - 1).replace('/', '.').takeIf { it.length <= 160 && identifier.matches(it) }
            else -> null
        } ?: return null
        return name + "[]".repeat(dims)
    }

    /**
     * Method references with return and parameter types from `method_ids`, `proto_ids` and parameter type lists.
     * At most [limit] references, each with at most 16 parameters; references with unreadable names or types are skipped.
     */
    internal fun dexMethodRefs(data: ByteArray, dexName: String, limit: Int): Pair<List<DexMethodRef>, Boolean> {
        val b = Binary(data)
        require(data.size >= 112 && String(data, 0, 4, Charsets.US_ASCII) == "dex\n" && data[7] == 0.toByte())
        require(String(data, 4, 3, Charsets.US_ASCII) in setOf("035", "037", "038", "039", "040"))
        require(b.u32(32) == data.size.toLong() && b.u32(36) == 112L && b.u32(40) == 0x12345678L)
        val sc = b.u32(56); val strings = b.u32(60)
        val tc = b.u32(64); val types = b.u32(68)
        val pc = b.u32(72); val protos = b.u32(76)
        val mc = b.u32(88); val methods = b.u32(92)
        b.table(strings, sc, 4); b.table(types, tc, 4); b.table(protos, pc, 12); b.table(methods, mc, 8)
        fun string(index: Long): String? {
            require(index in 0 until sc)
            var p = b.u32(strings + index * 4)
            var done = false
            repeat(5) {
                if (!done) {
                    val n = b.u8(p++)
                    if (n and 128 == 0) done = true
                }
            }
            require(done)
            return b.ascii(p, data.size.toLong())
        }
        fun type(index: Long): String? {
            require(index in 0 until tc)
            return string(b.u32(types + index * 4))?.let { readableType(it) }
        }
        val out = ArrayList<DexMethodRef>()
        for (i in 0 until mc) {
            val p = methods + i * 8
            val owner = type(b.u16(p).toLong()) ?: continue
            val protoIndex = b.u16(p + 2).toLong()
            require(protoIndex in 0 until pc)
            val name = string(b.u32(p + 4)) ?: continue
            if (name.length > 120 || !Regex("[A-Za-z0-9_$<>]+").matches(name)) continue
            val proto = protos + protoIndex * 12
            val returnType = type(b.u32(proto + 4)) ?: continue
            val listOffset = b.u32(proto + 8)
            val parameters = ArrayList<String>()
            if (listOffset != 0L) {
                val count = b.u32(listOffset)
                if (count > 16) continue
                b.check(listOffset, 4 + count * 2)
                var readable = true
                for (k in 0 until count) {
                    val t = type(b.u16(listOffset + 4 + k * 2).toLong())
                    if (t == null) { readable = false; break }
                    parameters += t
                }
                if (!readable) continue
            }
            if (out.size >= limit) return out to true
            out += DexMethodRef(dexName, owner, name, returnType, parameters)
        }
        return out to false
    }

    /**
     * Width in 16-bit code units of the Dalvik instruction whose first unit is [unit]; null for an opcode this reader
     * does not know (it then stops scanning that method rather than guess). Payload pseudo-instructions are handled by
     * the caller. Opcode widths follow the published Dalvik bytecode formats.
     */
    internal fun dexInstructionWidth(opcode: Int): Int? = when (opcode) {
        in 0x00..0x01, 0x04, 0x07, in 0x0a..0x11, 0x12, 0x1d, 0x1e, 0x21, 0x27, 0x28, in 0x7b..0x8f, in 0xb0..0xcf -> 1
        0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23, 0x29,
        in 0x2d..0x3d, in 0x44..0x6d, in 0x90..0xaf, in 0xd0..0xe2, 0xfe, 0xff -> 2
        0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c, in 0x6e..0x72, in 0x74..0x78, 0xfc, 0xfd -> 3
        0xfa, 0xfb -> 4
        0x18 -> 5
        else -> null
    }

    /**
     * Static call references: every `invoke-*` instruction of every method that has code, aggregated per
     * (caller, callee). The instruction stream is walked with exact widths; an unknown opcode or a stream running past
     * its declared size ends that method's scan. At most [limit] distinct edges.
     */
    internal fun dexCallEdges(data: ByteArray, dexName: String, limit: Int): Pair<List<DexCallEdge>, Boolean> {
        val b = Binary(data)
        require(data.size >= 112 && String(data, 0, 4, Charsets.US_ASCII) == "dex\n" && data[7] == 0.toByte())
        require(String(data, 4, 3, Charsets.US_ASCII) in setOf("035", "037", "038", "039", "040"))
        require(b.u32(32) == data.size.toLong() && b.u32(36) == 112L && b.u32(40) == 0x12345678L)
        val sc = b.u32(56); val strings = b.u32(60)
        val tc = b.u32(64); val types = b.u32(68)
        val mc = b.u32(88); val methods = b.u32(92)
        val cc = b.u32(96); val classes = b.u32(100)
        b.table(strings, sc, 4); b.table(types, tc, 4); b.table(methods, mc, 8); b.table(classes, cc, 32)
        fun string(index: Long): String? {
            require(index in 0 until sc)
            var p = b.u32(strings + index * 4)
            var done = false
            repeat(5) {
                if (!done) {
                    val n = b.u8(p++)
                    if (n and 128 == 0) done = true
                }
            }
            require(done)
            return b.ascii(p, data.size.toLong())
        }
        val methodNames = HashMap<Long, String?>()
        fun methodName(index: Long): String? = methodNames.getOrPut(index) {
            require(index in 0 until mc)
            val p = methods + index * 8
            val owner = b.u16(p).toLong()
            require(owner in 0 until tc)
            val descriptor = string(b.u32(types + owner * 4))
            val method = string(b.u32(p + 4))
            if (descriptor == null || method == null || !descriptor.startsWith("L") || !descriptor.endsWith(";")) null
            else (descriptor.substring(1, descriptor.length - 1).replace('/', '.') + "." + method)
                .takeIf { it.length <= 160 && identifier.matches(it) }
        }
        fun uleb(start: Long): Pair<Long, Long> {
            var value = 0L
            var p = start
            for (shift in 0 until 5) {
                val n = b.u8(p++)
                value = value or ((n and 127).toLong() shl (7 * shift))
                if (n and 128 == 0) return value to p
            }
            throw IllegalArgumentException("ULEB128 too long")
        }
        val counts = LinkedHashMap<Pair<String, String>, Int>()
        var truncated = false
        fun record(caller: String, callee: String): Boolean {
            val key = caller to callee
            if (key !in counts && counts.size >= limit) { truncated = true; return false }
            counts[key] = (counts[key] ?: 0) + 1
            return true
        }
        for (c in 0 until cc) {
            val classDataOffset = b.u32(classes + c * 32 + 24)
            if (classDataOffset == 0L) continue
            var cursor = classDataOffset
            val sizes = LongArray(4) { val (v, next) = uleb(cursor); cursor = next; v }
            require(sizes.all { it in 0..65535 })
            repeat((sizes[0] + sizes[1]).toInt()) { cursor = uleb(uleb(cursor).second).second } // fields: index diff, flags
            for (group in 2..3) {
                var methodIndex = 0L
                repeat(sizes[group].toInt()) {
                    val (diff, afterIndex) = uleb(cursor)
                    val (_, afterFlags) = uleb(afterIndex)
                    val (codeOffset, afterCode) = uleb(afterFlags)
                    cursor = afterCode
                    methodIndex += diff
                    if (codeOffset == 0L) return@repeat
                    val caller = methodName(methodIndex) ?: return@repeat
                    // code_item: registers, ins, outs, tries (u16 each), debug_info_off (u32), insns_size (u32), insns.
                    val total = b.u32(codeOffset + 12).coerceAtMost(MAX_CODE_UNITS)
                    val unitsAt = codeOffset + 16
                    b.check(unitsAt, total * 2)
                    var unit = 0L
                    while (unit < total && !truncated) {
                        val first = b.u16(unitsAt + unit * 2)
                        val opcode = first and 0xff
                        if (opcode == 0x00 && first != 0) { // payload pseudo-instruction
                            val width = when (first) {
                                0x0100 -> 4 + b.u16(unitsAt + (unit + 1) * 2).toLong() * 2
                                0x0200 -> 2 + b.u16(unitsAt + (unit + 1) * 2).toLong() * 4
                                0x0300 -> 4 + (b.u16(unitsAt + (unit + 1) * 2).toLong() * b.u32(unitsAt + (unit + 2) * 2) + 1) / 2
                                else -> 0L
                            }
                            if (width <= 0L) break
                            unit += width
                            continue
                        }
                        val width = dexInstructionWidth(opcode) ?: break
                        if (unit + width > total) break
                        val isInvoke = opcode in 0x6e..0x72 || opcode in 0x74..0x78 || opcode == 0xfa || opcode == 0xfb
                        if (isInvoke) {
                            val callee = methodName(b.u16(unitsAt + (unit + 1) * 2).toLong())
                            if (callee != null && !record(caller, callee)) break
                        }
                        unit += width
                    }
                }
            }
        }
        return counts.map { (k, n) -> DexCallEdge(dexName, k.first, k.second, n) } to truncated
    }

    /** Where one method's instructions live in a DEX file: the `code_item` offset and the instruction count in 16-bit units. */
    internal data class DexCodeLocation(val codeOffset: Long, val unitCount: Long) {
        val firstUnitOffset: Long get() = codeOffset + 16
    }

    /** Units in a switch or array payload pseudo-instruction starting with [first] at unit [at]; 0 when it is none of them. */
    private fun payloadUnits(b: Binary, unitsAt: Long, at: Long, first: Int): Long = when (first) {
        0x0100 -> 4 + b.u16(unitsAt + (at + 1) * 2).toLong() * 2
        0x0200 -> 2 + b.u16(unitsAt + (at + 1) * 2).toLong() * 4
        0x0300 -> 4 + (b.u16(unitsAt + (at + 1) * 2).toLong() * b.u32(unitsAt + (at + 2) * 2) + 1) / 2
        else -> 0L
    }

    /**
     * Every method named exactly [qualifiedName] (`package.Class.method`) that has code, across all overloads. A caller
     * that needs one method must refuse more than one result: overloads share a name.
     */
    internal fun dexMethodCode(data: ByteArray, qualifiedName: String): List<DexCodeLocation> {
        val b = Binary(data)
        require(data.size >= 112 && String(data, 0, 4, Charsets.US_ASCII) == "dex\n" && data[7] == 0.toByte())
        require(String(data, 4, 3, Charsets.US_ASCII) in setOf("035", "037", "038", "039", "040"))
        require(b.u32(32) == data.size.toLong() && b.u32(36) == 112L && b.u32(40) == 0x12345678L)
        val sc = b.u32(56); val strings = b.u32(60)
        val tc = b.u32(64); val types = b.u32(68)
        val mc = b.u32(88); val methods = b.u32(92)
        val cc = b.u32(96); val classes = b.u32(100)
        b.table(strings, sc, 4); b.table(types, tc, 4); b.table(methods, mc, 8); b.table(classes, cc, 32)
        fun string(index: Long): String? {
            require(index in 0 until sc)
            var p = b.u32(strings + index * 4)
            var done = false
            repeat(5) {
                if (!done) {
                    val n = b.u8(p++)
                    if (n and 128 == 0) done = true
                }
            }
            require(done)
            return b.ascii(p, data.size.toLong())
        }
        fun methodName(index: Long): String? {
            require(index in 0 until mc)
            val p = methods + index * 8
            val owner = b.u16(p).toLong()
            require(owner in 0 until tc)
            val descriptor = string(b.u32(types + owner * 4))
            val method = string(b.u32(p + 4))
            if (descriptor == null || method == null || !descriptor.startsWith("L") || !descriptor.endsWith(";")) return null
            return descriptor.substring(1, descriptor.length - 1).replace('/', '.') + "." + method
        }
        fun uleb(start: Long): Pair<Long, Long> {
            var value = 0L
            var p = start
            for (shift in 0 until 5) {
                val n = b.u8(p++)
                value = value or ((n and 127).toLong() shl (7 * shift))
                if (n and 128 == 0) return value to p
            }
            throw IllegalArgumentException("ULEB128 too long")
        }
        val found = ArrayList<DexCodeLocation>()
        for (c in 0 until cc) {
            val classDataOffset = b.u32(classes + c * 32 + 24)
            if (classDataOffset == 0L) continue
            var cursor = classDataOffset
            val sizes = LongArray(4) { val (v, next) = uleb(cursor); cursor = next; v }
            require(sizes.all { it in 0..65535 })
            repeat((sizes[0] + sizes[1]).toInt()) { cursor = uleb(uleb(cursor).second).second }
            for (group in 2..3) {
                var methodIndex = 0L
                repeat(sizes[group].toInt()) {
                    val (diff, afterIndex) = uleb(cursor)
                    val (_, afterFlags) = uleb(afterIndex)
                    val (codeOffset, afterCode) = uleb(afterFlags)
                    cursor = afterCode
                    methodIndex += diff
                    if (codeOffset != 0L && methodName(methodIndex) == qualifiedName) {
                        val units = b.u32(codeOffset + 12)
                        require(units in 0..MAX_CODE_UNITS)
                        b.check(codeOffset + 16, units * 2)
                        found += DexCodeLocation(codeOffset, units)
                    }
                }
            }
        }
        return found
    }

    /**
     * The unit offsets at which an instruction begins within [location], plus the end offset, or null when the stream
     * cannot be walked exactly (an opcode this reader does not know, or an instruction running past the end). A
     * replacement is only safe when it starts and ends on one of these.
     */
    internal fun dexInstructionStarts(data: ByteArray, location: DexCodeLocation): Set<Long>? {
        val b = Binary(data)
        val starts = LinkedHashSet<Long>()
        var unit = 0L
        while (unit < location.unitCount) {
            starts += unit
            val first = b.u16(location.firstUnitOffset + unit * 2)
            val width: Long = if (first and 0xff == 0x00 && first != 0) {
                payloadUnits(b, location.firstUnitOffset, unit, first).takeIf { it > 0 } ?: return null
            } else {
                (dexInstructionWidth(first and 0xff) ?: return null).toLong()
            }
            if (unit + width > location.unitCount) return null
            unit += width
        }
        starts += location.unitCount
        return starts
    }

    internal fun dexClasses(data: ByteArray, dexName: String, limit: Int): Pair<List<DexClassInfo>, Boolean> {
        val b = Binary(data)
        require(data.size >= 112 && String(data, 0, 4, Charsets.US_ASCII) == "dex\n" && data[7] == 0.toByte())
        require(String(data, 4, 3, Charsets.US_ASCII) in setOf("035", "037", "038", "039", "040"))
        require(b.u32(32) == data.size.toLong() && b.u32(36) == 112L && b.u32(40) == 0x12345678L)
        val sc = b.u32(56); val strings = b.u32(60)
        val tc = b.u32(64); val types = b.u32(68)
        val cc = b.u32(96); val classes = b.u32(100)
        b.table(strings, sc, 4); b.table(types, tc, 4); b.table(classes, cc, 32)
        fun string(index: Long): String? {
            require(index in 0 until sc)
            var p = b.u32(strings + index * 4)
            var done = false
            repeat(5) {
                if (!done) {
                    val n = b.u8(p++)
                    if (n and 128 == 0) done = true
                }
            }
            require(done)
            return b.ascii(p, data.size.toLong())
        }
        fun typeName(index: Long): String? {
            require(index in 0 until tc)
            val descriptor = string(b.u32(types + index * 4)) ?: return null
            if (!descriptor.startsWith("L") || !descriptor.endsWith(";")) return null
            return descriptor.substring(1, descriptor.length - 1).replace('/', '.').takeIf { it.length <= 160 && identifier.matches(it) }
        }
        fun uleb(start: Long): Pair<Int, Long> {
            var value = 0L
            var p = start
            for (shift in 0 until 5) {
                val n = b.u8(p++)
                value = value or ((n and 127).toLong() shl (7 * shift))
                if (n and 128 == 0) return value.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() to p
            }
            throw IllegalArgumentException("ULEB128 too long")
        }
        val out = ArrayList<DexClassInfo>()
        for (i in 0 until cc) {
            val p = classes + i * 32
            val name = typeName(b.u32(p)) ?: continue
            val superIndex = b.u32(p + 8)
            val superclass = if (superIndex == 0xffffffffL) null else typeName(superIndex)
            val dataOffset = b.u32(p + 24)
            var counts = intArrayOf(0, 0, 0, 0)
            if (dataOffset != 0L) {
                var cursor = dataOffset
                counts = IntArray(4) { val (v, next) = uleb(cursor); cursor = next; v }
            }
            if (out.size >= limit) return out to true
            out += DexClassInfo(dexName, name, superclass, b.u32(p + 4), counts[0], counts[1], counts[2], counts[3])
        }
        return out to false
    }

    /** Extract exact class_def_item and encoded class_data_item source ranges. */
    internal fun dexClassBytes(
        data: ByteArray, dexName: String, limit: Int, totalBytesLimit: Int, entryBytesLimit: Int
    ): Pair<List<DexClassBytes>, Boolean> {
        val b = Binary(data)
        require(data.size >= 112 && String(data, 0, 4, Charsets.US_ASCII) == "dex\n" && data[7] == 0.toByte())
        require(String(data, 4, 3, Charsets.US_ASCII) in setOf("035", "037", "038", "039", "040"))
        require(b.u32(32) == data.size.toLong() && b.u32(36) == 112L && b.u32(40) == 0x12345678L)
        val stringCount = b.u32(56); val stringIds = b.u32(60)
        val typeCount = b.u32(64); val typeIds = b.u32(68)
        val classCount = b.u32(96); val classDefs = b.u32(100)
        b.table(stringIds, stringCount, 4); b.table(typeIds, typeCount, 4); b.table(classDefs, classCount, 32)
        fun string(index: Long): String {
            require(index in 0 until stringCount)
            var p = b.u32(stringIds + index * 4)
            var done = false
            repeat(5) { if (!done) { val n = b.u8(p++); if (n and 128 == 0) done = true } }
            require(done)
            return requireNotNull(b.ascii(p, data.size.toLong()))
        }
        fun className(typeIndex: Long): String? {
            require(typeIndex in 0 until typeCount)
            val descriptor = string(b.u32(typeIds + typeIndex * 4))
            if (!descriptor.startsWith("L") || !descriptor.endsWith(";")) return null
            return descriptor.substring(1, descriptor.length - 1).replace('/', '.')
                .takeIf { it.length <= 160 && identifier.matches(it) }
        }
        fun uleb(cursor: Long): Pair<Long, Long> {
            var value = 0L; var p = cursor
            for (shift in 0..4) {
                val n = b.u8(p++)
                value = value or ((n and 0x7f).toLong() shl (shift * 7))
                if (n and 0x80 == 0) return value to p
            }
            throw IllegalArgumentException("ULEB128 too long")
        }
        val out = mutableListOf<DexClassBytes>()
        var used = 0
        for (i in 0 until classCount) {
            val def = classDefs + i * 32
            val name = className(b.u32(def)) ?: continue
            if (out.size >= limit) return out to true
            val dataOffset = b.u32(def + 24)
            var dataEnd = dataOffset
            val code = mutableListOf<DexMethodCodeBytes>()
            val codeRefs = mutableListOf<Pair<Long, Long>>()
            if (dataOffset != 0L) {
                val counts = IntArray(4)
                var cursor = dataOffset
                for (k in 0..3) {
                    val parsed = uleb(cursor)
                    require(parsed.first <= Int.MAX_VALUE)
                    counts[k] = parsed.first.toInt()
                    cursor = parsed.second
                }
                require(counts.sumOf { it.toLong() } <= MAX_TABLE_ROWS.toLong()) { "Class data item exceeds the row limit" }
                repeat(counts[0] + counts[1]) {
                    cursor = uleb(cursor).second
                    cursor = uleb(cursor).second
                }
                fun methods(count: Int) {
                    var methodIndex = 0L
                    repeat(count) {
                        val indexDelta = uleb(cursor)
                        methodIndex += indexDelta.first
                        cursor = indexDelta.second
                        require(methodIndex <= 65535L)
                        cursor = uleb(cursor).second // access_flags
                        val codeRef = uleb(cursor)
                        cursor = codeRef.second
                        val codeOffset = codeRef.first
                        if (codeOffset != 0L) {
                            require(codeRefs.size < MAX_DEX_CLASS_METHOD_CODE_ROWS) { "Class has too many method code items" }
                            codeRefs += methodIndex to codeOffset
                        }
                    }
                }
                methods(counts[2])
                methods(counts[3])
                dataEnd = cursor
                require(dataEnd >= dataOffset && dataEnd <= data.size.toLong())
            }
            val dataLength = (dataEnd - dataOffset).toInt()
            var required = 32 + dataLength
            if (required > entryBytesLimit || required > totalBytesLimit - used) return out to true
            val defBytes = data.copyOfRange(def.toInt(), (def + 32).toInt())
            val classData = if (dataLength == 0) byteArrayOf() else data.copyOfRange(dataOffset.toInt(), dataEnd.toInt())
            for ((methodIndex, codeOffset) in codeRefs) {
                require(codeOffset % 4L == 0L)
                b.check(codeOffset, 16)
                val instructionCount = b.u32(codeOffset + 12)
                require(instructionCount <= MAX_TABLE_ROWS.toLong())
                val instructionOffset = codeOffset + 16
                val instructionBytes = instructionCount * 2
                if (instructionBytes > entryBytesLimit - required || instructionBytes > totalBytesLimit - used - required) return out to true
                b.check(instructionOffset, instructionBytes)
                val bytes = data.copyOfRange(instructionOffset.toInt(), (instructionOffset + instructionBytes).toInt())
                val methodDigest = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                code += DexMethodCodeBytes(methodIndex, codeOffset, instructionOffset, bytes, methodDigest)
                required += instructionBytes.toInt()
            }
            val digest = MessageDigest.getInstance("SHA-256").apply {
                update(defBytes); update(classData); code.forEach { update(it.instructionsBytes) }
            }.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            out += DexClassBytes(dexName, name, def, defBytes, dataOffset.takeIf { it != 0L }, classData, code, digest)
            used += required
        }
        return out to false
    }

    /**
     * The `DT_NEEDED` names of an ELF shared object, read from its dynamic section and string table. Plain library
     * file names only (at most 64); anything else is skipped. An ELF without a dynamic section yields an empty list.
     */
    internal fun elfNeeded(data: ByteArray): List<String> {
        val b = Binary(data)
        require(data.size >= 52 && b.u8(0) == 127 && String(data, 1, 3, Charsets.US_ASCII) == "ELF")
        val wide = when (b.u8(4)) { 1 -> false; 2 -> true; else -> throw IllegalArgumentException("ELF class") }
        require(b.u8(5) == 1 && b.u8(6) == 1)
        val sectionOffset = if (wide) b.u64(40) else b.u32(32)
        val entrySize = (if (wide) b.u16(58) else b.u16(46)).toLong()
        val count = (if (wide) b.u16(60) else b.u16(48)).toLong()
        if (sectionOffset == 0L || count == 0L) return emptyList()
        require(entrySize >= if (wide) 64 else 40)
        b.table(sectionOffset, count, entrySize)
        fun field(section: Long, narrow: Long, offset32: Long, offset64: Long): Long =
            if (wide) b.u64(section + offset64) else b.u32(section + offset32)
        val names = linkedSetOf<String>()
        for (i in 0 until count) {
            val section = sectionOffset + i * entrySize
            if (b.u32(section + 4) != 6L) continue // SHT_DYNAMIC
            val offset = field(section, 0, 16, 24)
            val size = field(section, 0, 20, 32)
            val link = b.u32(section + if (wide) 40L else 24L)
            require(link in 0 until count)
            val strings = sectionOffset + link * entrySize
            val stringOffset = field(strings, 0, 16, 24)
            val stringSize = field(strings, 0, 20, 32)
            val stride = if (wide) 16L else 8L
            require(size % stride == 0L && size / stride <= 4096)
            b.check(offset, size)
            b.check(stringOffset, stringSize)
            for (k in 0 until size / stride) {
                val entry = offset + k * stride
                val tag = if (wide) b.u64(entry) else b.u32(entry)
                if (tag == 0L) break
                if (tag != 1L) continue // DT_NEEDED
                val value = if (wide) b.u64(entry + 8) else b.u32(entry + 4)
                if (value >= stringSize) continue
                val name = b.ascii(stringOffset + value, stringOffset + stringSize) ?: continue
                if (name.length <= 160 && libraryName.matches(name) && names.size < 64) names.add(name)
            }
        }
        return names.toList()
    }

    /**
     * Undefined global or weak symbols in `.dynsym` (what the library expects another object to provide), as plain
     * names, sorted and distinct, at most [MAX_ELF_IMPORTS]. An ELF without a dynamic symbol table yields an empty list.
     */
    internal fun elfImports(data: ByteArray): List<String> = dynamicSymbolNames(data, defined = false)

    /**
     * Defined global or weak function and data symbols in `.dynsym`: what the library offers other objects, as plain
     * names, sorted and distinct, at most [MAX_ELF_IMPORTS]. Section-less and special-index symbols are not listed.
     */
    internal fun elfExports(data: ByteArray): List<String> = dynamicSymbolNames(data, defined = true)

    private fun dynamicSymbolNames(data: ByteArray, defined: Boolean): List<String> {
        val b = Binary(data)
        require(data.size >= 52 && b.u8(0) == 127 && String(data, 1, 3, Charsets.US_ASCII) == "ELF")
        val wide = when (b.u8(4)) { 1 -> false; 2 -> true; else -> throw IllegalArgumentException("ELF class") }
        require(b.u8(5) == 1 && b.u8(6) == 1)
        val sectionOffset = if (wide) b.u64(40) else b.u32(32)
        val entrySize = (if (wide) b.u16(58) else b.u16(46)).toLong()
        val count = (if (wide) b.u16(60) else b.u16(48)).toLong()
        if (sectionOffset == 0L || count == 0L) return emptyList()
        require(entrySize >= if (wide) 64 else 40)
        b.table(sectionOffset, count, entrySize)
        fun field(section: Long, offset32: Long, offset64: Long): Long =
            if (wide) b.u64(section + offset64) else b.u32(section + offset32)
        val names = java.util.TreeSet<String>()
        val symbolSize = if (wide) 24L else 16L
        var rows = 0L
        for (i in 0 until count) {
            val section = sectionOffset + i * entrySize
            if (b.u32(section + 4) != 11L) continue // SHT_DYNSYM
            val offset = field(section, 16, 24)
            val size = field(section, 20, 32)
            val link = b.u32(section + if (wide) 40L else 24L)
            require(link in 0 until count && size % symbolSize == 0L)
            rows += size / symbolSize
            require(rows <= MAX_TABLE_ROWS)
            val strings = sectionOffset + link * entrySize
            require(b.u32(strings + 4) == 3L) // SHT_STRTAB
            val stringOffset = field(strings, 16, 24)
            val stringSize = field(strings, 20, 32)
            b.table(offset, size / symbolSize, symbolSize)
            b.check(stringOffset, stringSize)
            for (j in 1 until size / symbolSize) { // symbol 0 is the reserved null symbol
                val item = offset + j * symbolSize
                val info = b.u8(item + if (wide) 4L else 12L)
                val shndx = b.u16(item + if (wide) 6L else 14L)
                val binding = info shr 4
                val type = info and 15
                val matchesSide = if (defined) shndx in 1 until 0xff00 && type in 1..2 else shndx == 0 && type in 0..2
                if (!matchesSide || binding !in 1..2) continue
                val nameOffset = b.u32(item)
                if (nameOffset == 0L || nameOffset >= stringSize) continue
                val name = b.ascii(stringOffset + nameOffset, stringOffset + stringSize) ?: continue
                if (name.length <= 160 && identifier.matches(name)) {
                    names.add(name)
                    if (names.size > MAX_ELF_IMPORTS) names.pollLast()
                }
            }
        }
        return names.toList()
    }

    /** ELF32/64 function names and, for linked executable sections, bounded address ranges. */
    internal fun elfSymbols(data: ByteArray, container: String, limit: Int): Pair<List<StaticSymbol>, Boolean> {
        val b = Binary(data)
        require(data.size >= 52 && b.u8(0) == 127 && String(data, 1, 3, Charsets.US_ASCII) == "ELF")
        val wide = when (b.u8(4)) { 1 -> false; 2 -> true; else -> throw IllegalArgumentException("ELF class") }
        require(b.u8(5) == 1 && b.u8(6) == 1)
        val linked = b.u16(16) in listOf(2, 3)
        val machine = b.u16(18)
        val shoff = if (wide) b.u64(40) else b.u32(32)
        val stride = b.u16(if (wide) 58 else 46).toLong()
        val count = b.u16(if (wide) 60 else 48).toLong()
        if (shoff == 0L && count == 0L) return emptyList<StaticSymbol>() to false
        require(count in 1..4096 && stride == (if (wide) 64L else 40L))
        b.table(shoff, count, stride)
        fun offset(p: Long) = if (wide) b.u64(p + 24) else b.u32(p + 16)
        fun size(p: Long) = if (wide) b.u64(p + 32) else b.u32(p + 20)
        val names = linkedSetOf<StaticSymbol>()
        var totalRows = 0L
        for (i in 0 until count) {
            val p = shoff + i * stride
            val type = b.u32(p + 4)
            if (type != 2L && type != 11L) continue
            val start = offset(p); val length = size(p)
            val entry = if (wide) b.u64(p + 56) else b.u32(p + 36)
            require(entry == (if (wide) 24L else 16L) && length % entry == 0L)
            b.table(start, length / entry, entry)
            totalRows += length / entry
            require(totalRows <= MAX_TABLE_ROWS)
            val link = b.u32(p + (if (wide) 40 else 24))
            require(link in 0 until count)
            val strings = shoff + link * stride
            require(b.u32(strings + 4) == 3L)
            val stringStart = offset(strings); val stringSize = size(strings)
            b.check(stringStart, stringSize)
            for (j in 0 until length / entry) {
                val item = start + j * entry
                val info = b.u8(item + (if (wide) 4 else 12))
                val section = b.u16(item + (if (wide) 6 else 14))
                if (info and 15 != 2 || section == 0 || section.toLong() >= count) continue
                val nameOffset = b.u32(item)
                if (nameOffset == 0L) continue
                require(nameOffset < stringSize)
                val name = b.ascii(stringStart + nameOffset, stringStart + stringSize) ?: continue
                if (!identifier.matches(name)) continue
                // ARM32 Thumb function values carry a mode bit, not part of the address.
                val rawAddress = if (wide) b.u64(item + 8) else b.u32(item + 4)
                val address = if (machine == 40) rawAddress and -2L else rawAddress
                val extent = if (wide) b.u64(item + 16) else b.u32(item + 8)
                val target = shoff + section.toLong() * stride
                val flags = if (wide) b.u64(target + 8) else b.u32(target + 8)
                val sectionStart = if (wide) b.u64(target + 16) else b.u32(target + 12)
                val sectionSize = size(target)
                val withinSection = address >= sectionStart &&
                    address - sectionStart < sectionSize &&
                    extent <= sectionSize - (address - sectionStart)
                val hasRange = linked && flags and 4L != 0L && withinSection
                val symbol = StaticSymbol(container, name, "ELF_DEFINED_FUNCTION",
                    if (hasRange) address else null, if (hasRange) extent else null)
                if (symbol !in names && names.size >= limit) return names.toList() to true
                names.add(symbol)
            }
        }
        return names.toList() to false
    }
}
