package com.azzahid.jezail

import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.azzahid.jezail.core.data.models.PatchBundle
import com.azzahid.jezail.core.data.models.PatchBundleReader
import com.azzahid.jezail.core.data.models.PatchOp
import com.azzahid.jezail.core.data.models.PatchSet
import com.azzahid.jezail.features.managers.ApkPatcher
import com.azzahid.jezail.features.managers.AxmlEditor
import com.azzahid.jezail.features.managers.DexSmali
import com.azzahid.jezail.features.managers.FridaGadgetPatcher
import com.azzahid.jezail.features.managers.FridaGadgetRequest
import com.azzahid.jezail.features.managers.FridaLifecycleHook
import com.azzahid.jezail.features.managers.FridaLifecycleInjector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The `smaliClass` operation: DEX disassembled, classes replaced or added as Smali, reassembled, and checked. */
class SmaliPatchTest {
    private lateinit var dir: File

    @Before fun setup() { dir = Files.createTempDirectory("smali-patch").toFile() }
    @After fun teardown() { dir.deleteRecursively() }

    private fun smaliClass(name: String, vararg methods: Pair<String, Int>, fields: List<String> = emptyList()): String = buildString {
        appendLine(".class public L$name;")
        appendLine(".super Ljava/lang/Object;")
        fields.forEach { appendLine(".field public static final $it:I = 0x1") }
        methods.forEach { (m, value) ->
            appendLine(".method public static $m()I")
            appendLine("    .registers 1")
            appendLine("    const/16 v0, $value")
            appendLine("    return v0")
            appendLine(".end method")
        }
    }

    /** Assemble Smali sources into DEX bytes with the same library the engine uses. */
    private fun dex(vararg sources: String, api: Int = 24): ByteArray {
        val work = File(dir, "asm-${System.nanoTime()}").also { it.mkdirs() }
        sources.forEachIndexed { i, text -> File(work, "c$i.smali").writeText(text) }
        val options = SmaliOptions().apply { apiLevel = api; outputDexFile = File(work, "out.dex").path; jobs = 1 }
        check(Smali.assemble(options, work.path)) { "fixture did not assemble" }
        return File(work, "out.dex").readBytes()
    }

    private fun classes(bytes: ByteArray): Map<String, List<String>> =
        DexBackedDexFile(Opcodes.forApi(DexSmali.apiLevelFor(bytes)), bytes).classes.associate { c -> c.type to c.methods.map { it.name }.sorted() }

    private fun apk(dexBytes: ByteArray): File {
        val file = File(dir, "app.apk")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml")); zip.write(AxmlFixtures.manifest()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(dexBytes); zip.closeEntry()
        }
        return file
    }

    private fun op(
        className: String, text: String, sha: String, replace: Boolean = true,
    ) = PatchOp.SmaliClassPatch("classes.dex", sha, className, replace, text)

    @Test fun `a method grows when the class is replaced by a larger one and the rest of the dex is untouched`() {
        val original = dex(smaliClass("p/A", "f" to 1), smaliClass("p/B", "h" to 7, "i" to 8))
        val input = apk(original)
        val inputBefore = ApkPatcher.sha256(input)
        val out = File(dir, "out.apk")
        val sha = PatchFixtures.sha(original)
        val set = PatchSet("grow", "adds a method to p.A", listOf(op("Lp/A;", smaliClass("p/A", "f" to 1, "g" to 2), sha)))
        val provenance = ApkPatcher.apply(input, set, emptyMap(), out, signing = null)

        val patched = PatchFixtures.readEntry(out, "classes.dex")!!
        assertEquals(mapOf("Lp/A;" to listOf("f", "g"), "Lp/B;" to listOf("h", "i")), classes(patched))
        val record = provenance.applied.single()
        assertEquals("dex-smali", record.type)
        assertEquals(sha, record.beforeSha256)
        assertEquals(PatchFixtures.sha(patched), record.afterSha256)
        assertTrue(record.detail!!.contains("replaced Lp/A;"))
        assertEquals(inputBefore, ApkPatcher.sha256(input))
    }

    @Test fun `a method shrinks and a field is added through the same operation`() {
        val original = dex(smaliClass("p/A", "f" to 1, "g" to 2))
        val patched = DexSmali.apply(original, listOf(op("Lp/A;", smaliClass("p/A", "f" to 1, fields = listOf("K")), PatchFixtures.sha(original)))).bytes
        assertEquals(mapOf("Lp/A;" to listOf("f")), classes(patched))
        val file = DexBackedDexFile(Opcodes.forApi(24), patched)
        assertEquals(listOf("K"), file.classes.single().fields.map { it.name })
    }

    @Test fun `a new class is added and every original class keeps its members`() {
        val original = dex(smaliClass("p/A", "f" to 1))
        val result = DexSmali.apply(original, listOf(op("Lp/N;", smaliClass("p/N", "n" to 9), PatchFixtures.sha(original), replace = false)))
        assertEquals(mapOf("Lp/A;" to listOf("f"), "Lp/N;" to listOf("n")), classes(result.bytes))
        assertEquals(listOf("Lp/N;"), result.added)
        assertTrue(result.replaced.isEmpty())
    }

    @Test fun `several classes of one dex change together`() {
        val original = dex(smaliClass("p/A", "f" to 1), smaliClass("p/B", "h" to 7))
        val sha = PatchFixtures.sha(original)
        val result = DexSmali.apply(
            original,
            listOf(op("Lp/A;", smaliClass("p/A", "f" to 1, "g" to 2), sha), op("Lp/B;", smaliClass("p/B", "h" to 70), sha), op("Lp/C;", smaliClass("p/C", "c" to 3), sha, replace = false))
        )
        assertEquals(mapOf("Lp/A;" to listOf("f", "g"), "Lp/B;" to listOf("h"), "Lp/C;" to listOf("c")), classes(result.bytes))
    }

    @Test fun `Gadget injection adds attachBaseContext without changing the Application superclass`() {
        val app = """
            .class public Lp/App;
            .super Landroid/app/Application;
        """.trimIndent()
        val original = dex(app)
        val result = DexSmali.injectApplicationAttachBaseContext(original, "Lp/App;")
        val methods = DexBackedDexFile(Opcodes.forApi(24), result.bytes).classes.single().methods
        assertTrue(methods.any { it.name == "attachBaseContext" && it.parameterTypes.size == 1 })
        assertEquals(listOf("Lp/App;"), result.replaced)
    }

    @Test fun `Gadget injection preserves an existing attachBaseContext method`() {
        val app = """
            .class public Lp/App;
            .super Landroid/app/Application;
            .method protected attachBaseContext(Landroid/content/Context;)V
                .locals 1
                invoke-super {p0, p1}, Landroid/app/Application;->attachBaseContext(Landroid/content/Context;)V
                return-void
            .end method
        """.trimIndent()
        val original = dex(app)
        val result = DexSmali.injectApplicationAttachBaseContext(original, "Lp/App;")
        val file = DexBackedDexFile(Opcodes.forApi(24), result.bytes)
        val method = file.classes.single().methods.single { it.name == "attachBaseContext" }
        assertEquals(2, method.implementation!!.registerCount - method.parameterTypes.size - 1)
    }

    @Test fun `Gadget injection expands register-count methods without overwriting parameter registers`() {
        val app = """
            .class public Lp/App;
            .super Landroid/app/Application;
            .method protected attachBaseContext(Landroid/content/Context;)V
                .registers 3
                invoke-super {p0, p1}, Landroid/app/Application;->attachBaseContext(Landroid/content/Context;)V
                return-void
            .end method
        """.trimIndent()
        val original = dex(app)
        val result = DexSmali.injectApplicationAttachBaseContext(original, "Lp/App;")
        val method = DexBackedDexFile(Opcodes.forApi(24), result.bytes).classes.single().methods.single { it.name == "attachBaseContext" }
        assertEquals(4, method.implementation!!.registerCount)
    }

    @Test fun `Gadget injection refuses a superclass call behind a branch`() {
        val app = """
            .class public Lp/App;
            .super Landroid/app/Application;
            .method protected attachBaseContext(Landroid/content/Context;)V
                .locals 0
                if-eqz p1, :skip
                invoke-super {p0, p1}, Landroid/app/Application;->attachBaseContext(Landroid/content/Context;)V
                :skip
                return-void
            .end method
        """.trimIndent()
        val original = dex(app)
        assertThrows(IllegalArgumentException::class.java) {
            DexSmali.injectApplicationAttachBaseContext(original, "Lp/App;")
        }
    }

    @Test fun `Gadget injection refuses a static attachBaseContext declaration`() {
        val app = """
            .class public Lp/App;
            .super Landroid/app/Application;
            .method public static attachBaseContext(Landroid/content/Context;)V
                .registers 1
                return-void
            .end method
        """.trimIndent()
        val original = dex(app)
        assertThrows(IllegalArgumentException::class.java) {
            DexSmali.injectApplicationAttachBaseContext(original, "Lp/App;")
        }
    }

    @Test fun `Gadget injection refuses an Application with an indirect superclass`() {
        val app = """
            .class public Lp/App;
            .super Lp/BaseApp;
        """.trimIndent()
        val original = dex(app)
        assertThrows(IllegalArgumentException::class.java) {
            DexSmali.injectApplicationAttachBaseContext(original, "Lp/App;")
        }
    }

    @Test fun `Gadget preparation injects the selected Application and stages selected ABI libraries`() {
        val app = """
            .class public Lexample/app/CustomApp;
            .super Landroid/app/Application;
        """.trimIndent()
        val originalDex = dex(app)
        val input = File(dir, "gadget-target.apk")
        ZipOutputStream(input.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(AxmlFixtures.manifestWithApplicationClass("example.app.CustomApp"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(originalDex)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("lib/arm64-v8a/libtarget.so"))
            zip.write(ByteArray(128) { 7 })
            zip.closeEntry()
        }
        val manifest = AxmlFixtures.manifestWithApplicationClass("example.app.CustomApp")
        val base = PatchBundle(
            PatchSet("base", "base patch", listOf(
                PatchOp.AddEntry("assets/base.txt", "c0"),
                PatchOp.SetManifestPermission(ApkPatcher.sha256(manifest), "android.permission.INTERNET", true),
            )),
            mapOf("c0" to byteArrayOf(1)),
        )
        val gadget = File(dir, "libgadget.so").also { it.writeBytes(ByteArray(4096) { 9 }) }
        val prepared = FridaGadgetPatcher.prepare(
            input, base,
            FridaGadgetRequest("example.app.CustomApp", setOf("arm64-v8a"), File(dir, "cache")),
        ) { gadget }
        val manifestBytes = AxmlFixtures.manifestWithApplicationClass("example.app.CustomApp")
        val rawManifestRewrite = PatchBundle(
            PatchSet("manifest", "raw manifest rewrite", listOf(
                PatchOp.ReplaceEntry("AndroidManifest.xml", ApkPatcher.sha256(manifestBytes), "c0")
            )),
            mapOf("c0" to manifestBytes),
        )
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetPatcher.prepare(
                input, rawManifestRewrite,
                FridaGadgetRequest("example.app.CustomApp", setOf("arm64-v8a"), File(dir, "cache")),
            ) { error("Asset acquisition must not start when the manifest is being replaced") }
        }
        assertTrue(prepared.patchSet.ops.any { it is PatchOp.ReplaceEntry && it.path == "classes.dex" })
        assertTrue(prepared.patchSet.ops.any { it is PatchOp.AddEntry && it.path == "lib/arm64-v8a/libgadget.so" })
        assertTrue(prepared.patchSet.ops.any { it is PatchOp.AddEntry && it.path == "lib/arm64-v8a/libgadget.config.so" })
        val output = File(dir, "gadget-output.apk")
        ApkPatcher.apply(input, prepared.patchSet, prepared.contents, output, signing = null)
        ZipFile(output).use { zip ->
            assertEquals(ZipEntry.STORED, zip.getEntry("lib/arm64-v8a/libgadget.so").method)
            assertEquals(ZipEntry.STORED, zip.getEntry("lib/arm64-v8a/libgadget.config.so").method)
            assertTrue(zip.getEntry("lib/arm64-v8a/libgadget.config.so").size > 0)
            val patchedManifest = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
            assertTrue(AxmlEditor.hasPermission(patchedManifest, "android.permission.INTERNET"))
            val patchedDex = zip.getInputStream(zip.getEntry("classes.dex")).readBytes()
            val methods = DexBackedDexFile(Opcodes.forApi(24), patchedDex).classes.single().methods
            assertTrue(methods.any { it.name == "attachBaseContext" })
        }
    }

    @Test fun `Gadget preparation refuses a mismatched selected Application class`() {
        val input = File(dir, "wrong-app.apk")
        ZipOutputStream(input.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(AxmlFixtures.manifestWithApplicationClass("example.app.CustomApp"))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write(dex(".class public Lexample/app/CustomApp;\n.super Landroid/app/Application;"))
            zip.closeEntry()
        }
        val manifest = AxmlFixtures.manifestWithApplicationClass("example.app.CustomApp")
        val base = PatchBundle(
            PatchSet("base", "base", listOf(
                PatchOp.AddEntry("assets/base", "c0"),
                PatchOp.SetManifestPermission(ApkPatcher.sha256(manifest), "android.permission.INTERNET", true),
            )),
            mapOf("c0" to byteArrayOf(1)),
        )
        assertThrows(IllegalArgumentException::class.java) {
            FridaGadgetPatcher.prepare(
                input, base,
                FridaGadgetRequest("example.app.OtherApp", setOf("arm64-v8a"), File(dir, "cache")),
            ) { error("Asset acquisition must not start for a mismatched hook") }
        }
    }

    @Test fun `the dex version of the input is kept`() {
        val original = dex(smaliClass("p/A", "f" to 1), api = 26)
        assertEquals("038", String(original, 4, 3))
        val result = DexSmali.apply(original, listOf(op("Lp/A;", smaliClass("p/A", "f" to 1, "g" to 2), PatchFixtures.sha(original))))
        assertEquals("038", String(result.bytes, 4, 3))
    }

    @Test fun `replacing a class that is absent and adding one that exists are refused`() {
        val original = dex(smaliClass("p/A", "f" to 1))
        val sha = PatchFixtures.sha(original)
        assertThrows(IllegalArgumentException::class.java) { DexSmali.apply(original, listOf(op("Lp/Z;", smaliClass("p/Z", "z" to 1), sha))) }
        assertThrows(IllegalArgumentException::class.java) { DexSmali.apply(original, listOf(op("Lp/A;", smaliClass("p/A", "f" to 1), sha, replace = false))) }
    }

    @Test fun `Smali that does not assemble is refused with the assembler's complaint`() {
        val original = dex(smaliClass("p/A", "f" to 1))
        val broken = ".class public Lp/A;\n.super Ljava/lang/Object;\n.method public static f()I\n    .registers 1\n    not-an-opcode v0\n.end method\n"
        val e = assertThrows(IllegalArgumentException::class.java) { DexSmali.apply(original, listOf(op("Lp/A;", broken, PatchFixtures.sha(original)))) }
        assertTrue(e.message!!.startsWith("Smali did not assemble"))
    }

    @Test fun `a dex that is not the expected one aborts without output`() {
        val original = dex(smaliClass("p/A", "f" to 1))
        val input = apk(original)
        val out = File(dir, "out.apk")
        val set = PatchSet("grow", "d", listOf(op("Lp/A;", smaliClass("p/A", "f" to 1, "g" to 2), "0".repeat(64))))
        assertThrows(IllegalArgumentException::class.java) { ApkPatcher.apply(input, set, emptyMap(), out, signing = null) }
        assertFalse(out.exists())
    }

    @Test fun `a file that is not a dex is refused`() {
        assertThrows(IllegalArgumentException::class.java) { DexSmali.apply(ByteArray(200), listOf(op("Lp/A;", smaliClass("p/A", "f" to 1), "0".repeat(64)))) }
    }

    @Test fun `the dex version maps to an api level`() {
        fun header(version: String) = ByteArray(112).also { "dex\n$version\u0000".toByteArray().copyInto(it) }
        assertEquals(21, DexSmali.apiLevelFor(header("035")))
        assertEquals(24, DexSmali.apiLevelFor(header("037")))
        assertEquals(26, DexSmali.apiLevelFor(header("038")))
        assertEquals(28, DexSmali.apiLevelFor(header("039")))
        assertThrows(IllegalArgumentException::class.java) { DexSmali.apiLevelFor(header("abc")) }
    }

    @Test fun `validation requires matching declarations and one original per dex`() {
        val sha = "a".repeat(64)
        fun set(vararg ops: PatchOp) = PatchSet("p", "d", ops.toList())
        val a = smaliClass("p/A", "f" to 1)
        set(op("Lp/A;", a, sha)).validate()
        assertThrows(IllegalArgumentException::class.java) { set(op("Lp/B;", a, sha)).validate() }            // declares another class
        assertThrows(IllegalArgumentException::class.java) { set(op("p.A", a, sha)).validate() }              // not a descriptor
        assertThrows(IllegalArgumentException::class.java) { set(op("Lp/A;", "", sha)).validate() }           // empty source
        assertThrows(IllegalArgumentException::class.java) { set(op("Lp/A;", a, "short")).validate() }
        assertThrows(IllegalArgumentException::class.java) { set(op("Lp/A;", a, sha), op("Lp/A;", a, sha)).validate() }  // same class twice
        assertThrows(IllegalArgumentException::class.java) { set(op("Lp/A;", a, sha), op("Lp/B;", smaliClass("p/B", "g" to 1), "b".repeat(64))).validate() }
        assertThrows(IllegalArgumentException::class.java) {
            set(op("Lp/A;", a, sha), PatchOp.DexMethodPatch("classes.dex", "p.A.f", 0, "0000", "1111")).validate()
        }
        assertThrows(IllegalArgumentException::class.java) { set(PatchOp.SmaliClassPatch("assets/a.txt", sha, "Lp/A;", true, a)).validate() }
        set(op("Lp/A;", a, sha), op("Lp/B;", smaliClass("p/B", "g" to 1), sha, replace = false)).validate()
    }

    @Test fun `the declared class is the last token of the first class directive`() {
        assertEquals("Lp/A;", PatchSet.declaredClass("# comment\n.class public final synthetic Lp/A;\n.super Ljava/lang/Object;\n"))
        assertEquals(null, PatchSet.declaredClass(".super Ljava/lang/Object;\n"))
    }

    @Test fun `the patch document can carry the operation and refuses malformed ones`() {
        val sha = "c".repeat(64)
        fun doc(op: String) = """{"format":"rifling-patch-set-1","id":"s","description":"d","ops":[$op]}""".toByteArray()
        val text = ".class public Lp/A;\\n.super Ljava/lang/Object;\\n"
        val good = """{"type":"smaliClass","path":"classes.dex","expectedSha256":"$sha","mode":"replace","class":"Lp/A;","smali":"$text"}"""
        val read = PatchBundleReader.read(doc(good)).patchSet.ops.single() as PatchOp.SmaliClassPatch
        assertEquals(listOf("classes.dex", "Lp/A;", true), listOf(read.path, read.className, read.replace))
        assertTrue(read.smali.startsWith(".class public Lp/A;\n"))
        assertFalse((PatchBundleReader.read(doc(good.replace("\"replace\"", "\"add\""))).patchSet.ops.single() as PatchOp.SmaliClassPatch).replace)
        for (bad in listOf(
            good.replace("\"mode\":\"replace\"", "\"mode\":\"merge\""),
            good.replace("\"mode\":\"replace\",", ""),
            good.replace("\"class\":\"Lp/A;\"", "\"class\":\"Lp/B;\""),
            good.replace("classes.dex", "assets/a.txt"),
            good.dropLast(1) + ""","extra":1}""",
        )) {
            assertThrows(bad, IllegalArgumentException::class.java) { PatchBundleReader.read(doc(bad)) }
        }
    }

    @Test fun `DEX opcode names normalize separators for compact and range variants`() {
        assertEquals("CONST_STRING", FridaLifecycleInjector.normalizeOpcodeName("const-string"))
        assertEquals("CONST_STRING_JUMBO", FridaLifecycleInjector.normalizeOpcodeName("const-string/jumbo"))
        assertEquals("INVOKE_STATIC_RANGE", FridaLifecycleInjector.normalizeOpcodeName("invoke-static/range"))
        assertEquals("INVOKE_SUPER", FridaLifecycleInjector.normalizeOpcodeName("invoke-super"))
    }

    @Test fun `lifecycle discovery covers all six hooks and indirect Application inheritance`() {
        val original = dex(
            """
                .class public Lp/App;
                .super Lp/BaseApp;
            """.trimIndent(),
            """
                .class public Lp/BaseApp;
                .super Landroid/app/Application;
            """.trimIndent(),
            """
                .class public Lp/MainActivity;
                .super Landroid/app/Activity;
            """.trimIndent(),
            """
                .class public Lp/AppProvider;
                .super Landroid/content/ContentProvider;
            """.trimIndent(),
        )
        val discovered = FridaLifecycleInjector.discover(listOf("classes.dex" to original))
        assertEquals(8, discovered.size)
        assertTrue(discovered.any { it.kind == FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT && it.classDescriptor == "Lp/App;" })
        assertTrue(discovered.any { it.kind == FridaLifecycleHook.Kind.APPLICATION_ON_CREATE && it.classDescriptor == "Lp/App;" })
        assertTrue(discovered.any { it.kind == FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE && it.classDescriptor == "Lp/MainActivity;" })
        assertTrue(discovered.any { it.kind == FridaLifecycleHook.Kind.ACTIVITY_ON_START && it.classDescriptor == "Lp/MainActivity;" })
        assertTrue(discovered.any { it.kind == FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME && it.classDescriptor == "Lp/MainActivity;" })
        assertTrue(discovered.any { it.kind == FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE && it.classDescriptor == "Lp/AppProvider;" })
    }

    @Test fun `lifecycle injection resolves Application parents across dex files`() {
        val baseDex = dex(
            """
                .class public Lp/BaseApp;
                .super Landroid/app/Application;
            """.trimIndent(),
        )
        val appDex = dex(
            """
                .class public Lp/App;
                .super Lp/BaseApp;
            """.trimIndent(),
        )
        val injected = FridaLifecycleInjector.validateAndInject(
            listOf("classes.dex" to baseDex, "classes2.dex" to appDex),
            setOf(FridaLifecycleHook(FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT, "Lp/App;")),
        )
        assertEquals(setOf("classes2.dex"), injected.keys)
        val result = DexBackedDexFile(Opcodes.forApi(24), injected.getValue("classes2.dex"))
        val app = result.classes.single { it.type == "Lp/App;" }
        assertTrue(app.methods.any { it.name == "attachBaseContext" && it.parameterTypes.size == 1 })
        assertEquals("Lp/BaseApp;", app.superclass)
    }

    @Test fun `all selected lifecycle methods are added without changing class hierarchy`() {
        val original = dex(
            """
                .class public Lp/App;
                .super Lp/BaseApp;
            """.trimIndent(),
            """
                .class public Lp/BaseApp;
                .super Landroid/app/Application;
            """.trimIndent(),
            """
                .class public Lp/MainActivity;
                .super Landroid/app/Activity;
            """.trimIndent(),
            """
                .class public Lp/AppProvider;
                .super Landroid/content/ContentProvider;
            """.trimIndent(),
        )
        val hooks = setOf(
            FridaLifecycleHook(FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT, "Lp/App;"),
            FridaLifecycleHook(FridaLifecycleHook.Kind.APPLICATION_ON_CREATE, "Lp/App;"),
            FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE, "Lp/MainActivity;"),
            FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_START, "Lp/MainActivity;"),
            FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME, "Lp/MainActivity;"),
            FridaLifecycleHook(FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE, "Lp/AppProvider;"),
        )
        val patched = FridaLifecycleInjector.validateAndInject(listOf("classes.dex" to original), hooks).getValue("classes.dex")
        val classes = DexBackedDexFile(Opcodes.forApi(24), patched).classes.associateBy { it.type }
        assertEquals("Lp/BaseApp;", classes.getValue("Lp/App;").superclass)
        assertEquals("Landroid/app/Activity;", classes.getValue("Lp/MainActivity;").superclass)
        assertEquals("Landroid/content/ContentProvider;", classes.getValue("Lp/AppProvider;").superclass)
        hooks.forEach { hook ->
            assertTrue(classes.getValue(hook.classDescriptor).methods.any { it.name == hook.kind.methodName })
        }
        val providerInstructions = classes.getValue("Lp/AppProvider;").methods.single { it.name == "onCreate" }
            .implementation!!.instructions.map { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) }
        assertTrue("Provider opcodes: $providerInstructions", providerInstructions.indexOfFirst { it == "INVOKE_SUPER" || it == "INVOKE_SUPER_RANGE" } < providerInstructions.indexOf("MOVE_RESULT"))
        assertTrue("Provider opcodes: $providerInstructions", providerInstructions.indexOf("MOVE_RESULT") < providerInstructions.indexOf("CONST_STRING"))
        assertEquals("RETURN", providerInstructions.last())
    }

    @Test fun `lifecycle injection refuses a class outside the requested framework hierarchy`() {
        val original = dex(".class public Lp/Unrelated;\n.super Ljava/lang/Object;")
        assertThrows(IllegalArgumentException::class.java) {
            FridaLifecycleInjector.validateAndInject(
                listOf("classes.dex" to original),
                setOf(FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME, "Lp/Unrelated;")),
            )
        }
    }

    @Test fun `lifecycle injection preserves an existing Activity override and superclass call`() {
        val original = dex(
            """
                .class public Lp/MainActivity;
                .super Landroid/app/Activity;
                .method public onResume()V
                    .locals 0
                    invoke-super {p0}, Landroid/app/Activity;->onResume()V
                    return-void
                .end method
            """.trimIndent(),
        )
        val patched = FridaLifecycleInjector.validateAndInject(
            listOf("classes.dex" to original),
            setOf(FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME, "Lp/MainActivity;")),
        ).getValue("classes.dex")
        val method = DexBackedDexFile(Opcodes.forApi(24), patched).classes.single().methods.single { it.name == "onResume" }
        assertEquals(2, method.implementation!!.registerCount)
    }

    @Test fun `compiled manifest component declarations resolve class names`() {
        val manifest = AxmlFixtures.manifestWithComponents(
            "example.app.CustomApp",
            listOf(".HomeActivity", "example.app.SettingsActivity"),
            listOf(".StartupProvider"),
        )
        val components = AxmlEditor.componentDeclarations(manifest)
        assertEquals(setOf("Lexample/app/HomeActivity;", "Lexample/app/SettingsActivity;"), components.activities)
        assertEquals(setOf("Lexample/app/StartupProvider;"), components.providers)
    }

    @Test fun `lifecycle discovery rejects duplicate class definitions across dex files`() {
        val first = dex(".class public Lp/App;\n.super Landroid/app/Application;")
        val second = dex(".class public Lp/App;\n.super Landroid/app/Application;")
        assertThrows(IllegalArgumentException::class.java) {
            FridaLifecycleInjector.discover(listOf("classes.dex" to first, "classes2.dex" to second))
        }
    }

    @Test fun `lifecycle selection refuses incomplete and cyclic custom hierarchies`() {
        val incomplete = dex(".class public Lp/App;\n.super Lp/MissingBase;")
        assertThrows(IllegalArgumentException::class.java) {
            FridaLifecycleInjector.validateAndInject(
                listOf("classes.dex" to incomplete),
                setOf(FridaLifecycleHook(FridaLifecycleHook.Kind.APPLICATION_ON_CREATE, "Lp/App;")),
            )
        }
        val cyclic = dex(
            ".class public Lp/A;\n.super Lp/B;",
            ".class public Lp/B;\n.super Lp/A;",
        )
        assertThrows(IllegalArgumentException::class.java) {
            FridaLifecycleInjector.discover(listOf("classes.dex" to cyclic))
        }
    }

    @Test fun `Gadget candidate discovery is limited to manifest components and the declared Application`() {
        val target = File(dir, "candidate-target.apk")
        val dexBytes = dex(
            ".class public Lexample/app/CustomApp;\n.super Landroid/app/Application;",
            ".class public Lexample/app/HomeActivity;\n.super Landroid/app/Activity;",
            ".class public Lexample/app/StartupProvider;\n.super Landroid/content/ContentProvider;",
            ".class public Lexample/app/UndeclaredActivity;\n.super Landroid/app/Activity;",
        )
        ZipOutputStream(target.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write(AxmlFixtures.manifestWithComponents(
                "example.app.CustomApp", listOf(".HomeActivity"), listOf(".StartupProvider"),
            ))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(dexBytes); zip.closeEntry()
        }
        val discovered = FridaGadgetPatcher.discoverCandidates(target)
        assertEquals("example.app.CustomApp", discovered.applicationClass)
        assertTrue(discovered.hooks.any {
            it.kind == FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT && it.classDescriptor == "Lexample/app/CustomApp;"
        })
        assertTrue(discovered.hooks.any {
            it.kind == FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME && it.classDescriptor == "Lexample/app/HomeActivity;"
        })
        assertTrue(discovered.hooks.any {
            it.kind == FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE && it.classDescriptor == "Lexample/app/StartupProvider;"
        })
        assertFalse(discovered.hooks.any { it.classDescriptor == "Lexample/app/UndeclaredActivity;" })
    }


    @Test fun `existing ContentProvider override preserves the superclass boolean register`() {
        val original = dex(
            """
                .class public Lp/BaseProvider;
                .super Landroid/content/ContentProvider;
                .method public onCreate()Z
                    .locals 1
                    const/4 v0, 0x0
                    return v0
                .end method
            """.trimIndent(),
            """
                .class public Lp/AppProvider;
                .super Lp/BaseProvider;
                .method public onCreate()Z
                    .locals 1
                    invoke-super {p0}, Lp/BaseProvider;->onCreate()Z
                    move-result v0
                    return v0
                .end method
            """.trimIndent(),
        )
        val patched = FridaLifecycleInjector.validateAndInject(
            listOf("classes.dex" to original),
            setOf(FridaLifecycleHook(FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE, "Lp/AppProvider;")),
        ).getValue("classes.dex")
        val method = DexBackedDexFile(Opcodes.forApi(24), patched).classes
            .single { it.type == "Lp/AppProvider;" }.methods.single { it.name == "onCreate" }
        val instructions = method.implementation!!.instructions.toList()
        val superIndex = instructions.indexOfFirst { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) == "INVOKE_SUPER" || FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) == "INVOKE_SUPER_RANGE" }
        assertTrue("Provider opcodes: ${instructions.map { it.opcode.name }}", superIndex >= 0)
        assertEquals("MOVE_RESULT", FridaLifecycleInjector.normalizeOpcodeName(instructions[superIndex + 1].opcode.name))
        val resultRegister = (instructions[superIndex + 1] as OneRegisterInstruction).registerA
        val returnInstruction = instructions.last { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) == "RETURN" } as OneRegisterInstruction
        assertEquals(resultRegister, returnInstruction.registerA)
        assertTrue(instructions.indexOfFirst { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) == "CONST_STRING" } > superIndex + 1)
    }

    @Test fun `multiple selected Application hooks produce one method each`() {
        val original = dex(".class public Lp/App;\n.super Landroid/app/Application;")
        val hooks = setOf(
            FridaLifecycleHook(FridaLifecycleHook.Kind.APPLICATION_ATTACH_BASE_CONTEXT, "Lp/App;"),
            FridaLifecycleHook(FridaLifecycleHook.Kind.APPLICATION_ON_CREATE, "Lp/App;"),
        )
        val patched = FridaLifecycleInjector.validateAndInject(listOf("classes.dex" to original), hooks).getValue("classes.dex")
        val methods = DexBackedDexFile(Opcodes.forApi(24), patched).classes.single().methods
        assertEquals(1, methods.count { it.name == "attachBaseContext" })
        assertEquals(1, methods.count { it.name == "onCreate" })
    }
}
