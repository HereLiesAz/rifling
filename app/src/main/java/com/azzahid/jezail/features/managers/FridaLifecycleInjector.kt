package com.azzahid.jezail.features.managers

import com.android.tools.smali.baksmali.Baksmali
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.azzahid.jezail.core.data.models.PatchOp
import java.io.File

/** A lifecycle hook is bound to an explicit class selected by the operator. */
data class FridaLifecycleHook(
    val kind: Kind,
    val classDescriptor: String,
) {
    enum class Kind(
        val frameworkType: String,
        val methodName: String,
        val parameters: String,
        val returnType: String,
        val access: String,
    ) {
        APPLICATION_ATTACH_BASE_CONTEXT("Landroid/app/Application;", "attachBaseContext", "(Landroid/content/Context;)", "V", "protected"),
        APPLICATION_ON_CREATE("Landroid/app/Application;", "onCreate", "()", "V", "public"),
        ACTIVITY_ON_CREATE("Landroid/app/Activity;", "onCreate", "(Landroid/os/Bundle;)", "V", "protected"),
        ACTIVITY_ON_START("Landroid/app/Activity;", "onStart", "()", "V", "public"),
        ACTIVITY_ON_RESUME("Landroid/app/Activity;", "onResume", "()", "V", "public"),
        CONTENT_PROVIDER_ON_CREATE("Landroid/content/ContentProvider;", "onCreate", "()", "Z", "public");

        val prototype: String get() = parameters + returnType
    }
}

/** Resolves custom inheritance across the DEX set and edits only explicitly selected app classes. */
internal object FridaLifecycleInjector {
    internal fun normalizeOpcodeName(name: String): String = name.uppercase().replace("-", "_").replace("/", "_")

    private data class Definition(val dexName: String, val bytes: ByteArray, val type: String, val parent: String?)

    fun discover(dexEntries: List<Pair<String, ByteArray>>): List<FridaLifecycleHook> {
        val definitions = definitions(dexEntries)
        return definitions.values.flatMap { definition ->
            FridaLifecycleHook.Kind.values().mapNotNull { kind ->
                if (isSubtype(definition.type, kind.frameworkType, definitions)) FridaLifecycleHook(kind, definition.type) else null
            }
        }.distinctBy { it.kind to it.classDescriptor }.sortedWith(compareBy({ it.kind.ordinal }, { it.classDescriptor }))
    }

    fun validateAndInject(dexEntries: List<Pair<String, ByteArray>>, selected: Set<FridaLifecycleHook>): Map<String, ByteArray> {
        require(selected.isNotEmpty()) { "Select at least one lifecycle hook" }
        val definitions = definitions(dexEntries)
        val candidates = discover(dexEntries).toSet()
        selected.forEach { hook ->
            require(hook.classDescriptor.matches(Regex("L[A-Za-z0-9_$/]+;"))) { "Invalid lifecycle hook class" }
            require(definitions.containsKey(hook.classDescriptor)) { "Selected lifecycle class is not defined in the APK: ${hook.classDescriptor}" }
            require(hook in candidates && isSubtype(hook.classDescriptor, hook.kind.frameworkType, definitions)) {
                "${hook.classDescriptor} is not an eligible ${hook.kind.name} lifecycle class. Eligible classes: " +
                    candidates.filter { it.kind == hook.kind }.map { it.classDescriptor }.sorted().joinToString(", ")
            }
        }
        val output = linkedMapOf<String, ByteArray>()
        selected.groupBy { definitions.getValue(it.classDescriptor).dexName }.forEach { (dexName, hooks) ->
            val original = definitions.values.first { it.dexName == dexName }.bytes
            output[dexName] = injectDex(original, hooks)
        }
        return output
    }

    private fun definitions(entries: List<Pair<String, ByteArray>>): Map<String, Definition> {
        val result = linkedMapOf<String, Definition>()
        entries.forEach { (name, bytes) ->
            val dex = DexBackedDexFile(Opcodes.forApi(DexSmali.apiLevelFor(bytes)), bytes)
            dex.classes.forEach { klass ->
                require(result.put(klass.type, Definition(name, bytes, klass.type, klass.superclass)) == null) {
                    "Class ${klass.type} is defined in more than one DEX"
                }
            }
        }
        return result
    }

    private fun isSubtype(type: String, target: String, definitions: Map<String, Definition>): Boolean {
        val visited = hashSetOf<String>()
        var current: String? = type
        while (current != null && current != target) {
            require(visited.add(current)) { "Cyclic class hierarchy at $current" }
            current = definitions[current]?.parent
            if (current == null) return false
        }
        return current == target
    }

    private fun injectDex(dex: ByteArray, hooks: List<FridaLifecycleHook>): ByteArray {
        val api = DexSmali.apiLevelFor(dex)
        val file = DexBackedDexFile(Opcodes.forApi(api), dex)
        val work = File.createTempFile("rifling-lifecycle-", "").also { it.delete(); it.mkdirs() }
        try {
            val source = File(work, "src").also { it.mkdirs() }
            require(Baksmali.disassembleDexFile(file, source, 1, BaksmaliOptions().apply { apiLevel = api })) {
                "The lifecycle DEX could not be disassembled"
            }
            val operations = hooks.groupBy { it.classDescriptor }.map { (className, classHooks) ->
                val candidates = source.walkTopDown().filter { it.isFile && it.name.endsWith(".smali") && declared(it) == className }.toList()
                require(candidates.size == 1) { "Lifecycle class is missing or ambiguous: $className" }
                val target = candidates.single()
                val lines = target.readLines(Charsets.UTF_8).toMutableList()
                val parent = lines.singleOrNull { it.trim().startsWith(".super ") }?.trim()?.removePrefix(".super ")?.trim()
                    ?: throw IllegalArgumentException("$className has no unique superclass declaration")
                classHooks.forEach { hook -> injectMethod(lines, className, parent, hook.kind) }
                PatchOp.SmaliClassPatch("classes.dex", ApkPatcher.sha256(dex), className, true, lines.joinToString("\n", postfix = "\n"))
            }
            val patched = DexSmali.apply(dex, operations).bytes
            val output = DexBackedDexFile(Opcodes.forApi(api), patched)
            hooks.forEach { hook ->
                val parameterDescriptor = hook.kind.parameters.removePrefix("(").removeSuffix(")")
                val method = output.classes.single { it.type == hook.classDescriptor }.methods
                    .single { it.name == hook.kind.methodName && it.parameterTypes.joinToString("") { type -> type.toString() } == parameterDescriptor }
                val opcodes = method.implementation?.instructions?.map { normalizeOpcodeName(it.opcode.name) }.orEmpty()
                val hasGadgetString = "CONST_STRING" in opcodes || "CONST_STRING_JUMBO" in opcodes
                val hasStaticLoad = "INVOKE_STATIC" in opcodes || "INVOKE_STATIC_RANGE" in opcodes
                require(hasGadgetString && hasStaticLoad) {
                    "The assembled ${hook.kind.name} hook is missing its Gadget load sequence: $opcodes"
                }
                val superIndex = opcodes.indexOfFirst { it == "INVOKE_SUPER" || it == "INVOKE_SUPER_RANGE" }
                if (hook.kind.returnType == "Z" && superIndex >= 0) require(opcodes.getOrNull(superIndex + 1) == "MOVE_RESULT") {
                    "The assembled ${hook.kind.name} hook does not capture the superclass boolean immediately"
                }
            }
            return patched
        } finally { work.deleteRecursively() }
    }

    private fun injectMethod(lines: MutableList<String>, className: String, parent: String, kind: FridaLifecycleHook.Kind) {
        val signature = " ${kind.methodName}${kind.prototype}"
        val starts = lines.indices.filter { lines[it].trim().startsWith(".method ") && lines[it].trim().contains(signature) }
        require(starts.size <= 1) { "Lifecycle method is ambiguous: $className$signature" }
        if (starts.isEmpty()) {
            val args = when (kind) {
                FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT, FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE -> "p0, p1"
                else -> "p0"
            }
            val isBoolean = kind.returnType == "Z"
            val body = if (isBoolean) listOf(
                "    move-result v0",
                "    const-string v1, \"gadget\"",
                "    invoke-static {v1}, Ljava/lang/System;->loadLibrary(Ljava/lang/String;)V",
                "    return v0",
            ) else listOf(
                "    const-string v0, \"gadget\"",
                "    invoke-static {v0}, Ljava/lang/System;->loadLibrary(Ljava/lang/String;)V",
                "    return-void",
            )
            lines += listOf(
                "",
                ".method ${kind.access} ${kind.methodName}${kind.prototype}",
                "    .locals ${if (isBoolean) 2 else 1}",
                "    invoke-super {$args}, $parent->${kind.methodName}${kind.prototype}",
            ) + body + listOf(".end method")
            return
        }
        val start = starts.single()
        val end = (start + 1 until lines.size).firstOrNull { lines[it].trim() == ".end method" }
            ?: throw IllegalArgumentException("Lifecycle method has no end marker: $className$signature")
        val method = lines.subList(start, end + 1)
        val declaration = lines[start].trim()
        require(!Regex("\\b(static|abstract|native|private)\\b").containsMatchIn(declaration) &&
            Regex("\\b(protected|public)\\b").containsMatchIn(declaration)) {
            "Lifecycle method is not an overridable protected/public instance method: $className$signature"
        }
        require(method.none { it.trim().startsWith(".catch ") || it.trim().startsWith(".catchall") }) {
            "Lifecycle method has exception handlers; refusing to alter their coverage: $className$signature"
        }
        require(method.none { it.contains("Ljava/lang/System;->loadLibrary") && it.contains("\"gadget\"") }) {
            "Gadget is already loaded by $className$signature"
        }
        val registerLine = (start + 1 until end).firstOrNull {
            lines[it].trim().startsWith(".locals ") || lines[it].trim().startsWith(".registers ")
        } ?: throw IllegalArgumentException("Lifecycle method has no register declaration: $className$signature")
        val declarationLine = lines[registerLine].trim()
        val count = declarationLine.substringAfter(' ').toIntOrNull() ?: throw IllegalArgumentException("Invalid lifecycle register declaration")
        val parameterWords = when (kind) {
            FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT, FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE -> 2
            else -> 1
        }
        val usesLocals = declarationLine.startsWith(".locals ")
        val local = if (usesLocals) count else count - parameterWords
        require(local >= 0 && count < 65535) { "Lifecycle method register count is unsupported" }
        lines[registerLine] = if (usesLocals) ".locals ${count + 1}" else ".registers ${count + 1}"
        val superCalls = (start + 1 until end).filter {
            lines[it].contains("invoke-super") && lines[it].contains("->${kind.methodName}${kind.prototype}")
        }
        require(superCalls.size <= 1) { "Lifecycle method has multiple superclass calls; refusing ambiguous control flow: $className$signature" }
        val superCall = superCalls.singleOrNull()
        if (superCall != null) {
            val before = (start + 1 until superCall).map { lines[it].trim() }
                .filter { it.isNotEmpty() && !it.startsWith(".") && !it.startsWith("#") }
            require(before.isEmpty()) { "Lifecycle superclass call is not first; refusing ambiguous control flow: $className$signature" }
        }
        var insertion = if (superCall != null) superCall + 1 else registerLine + 1
        if (superCall != null && kind.returnType != "V") {
            val nextExecutable = (superCall + 1 until end).firstOrNull { index ->
                val value = lines[index].trim()
                value.isNotEmpty() && !value.startsWith(".") && !value.startsWith("#")
            }
            if (nextExecutable != null && lines[nextExecutable].trim().startsWith("move-result")) insertion = nextExecutable + 1
        }
        lines.addAll(insertion, listOf(
            "    const-string v$local, \"gadget\"",
            "    invoke-static {v$local}, Ljava/lang/System;->loadLibrary(Ljava/lang/String;)V",
        ))
    }

    private fun declared(file: File): String? = file.useLines(Charsets.UTF_8) { lines ->
        lines.map { it.trim() }.firstOrNull { it.startsWith(".class ") }?.split(Regex("\\s+"))?.lastOrNull()
    }
}
