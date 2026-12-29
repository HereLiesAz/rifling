package com.azzahid.jezail

import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.azzahid.jezail.features.managers.FridaLifecycleHook
import com.azzahid.jezail.features.managers.FridaLifecycleInjector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FridaLifecycleInjectorTest {
    @Test fun injectsMultipleSelectedHooksIntoOneActivityClass() {
        val dex = assemble(mapOf("com/example/MainActivity.smali" to activitySmali()))
        val hooks = setOf(
            FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_CREATE, "Lcom/example/MainActivity;"),
            FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_RESUME, "Lcom/example/MainActivity;"),
        )
        val patched = FridaLifecycleInjector.validateAndInject(listOf("classes.dex" to dex), hooks).getValue("classes.dex")
        val activity = DexBackedDexFile(Opcodes.forApi(28), patched).classes.single { it.type == "Lcom/example/MainActivity;" }
        hooks.forEach { hook ->
            val method = activity.methods.single { it.name == hook.kind.methodName }
            val opcodes = method.implementation!!.instructions.map { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) }
            assertTrue("missing Gadget load in ${hook.kind}; decoded opcodes=$opcodes", opcodes.any { it == "CONST_STRING" || it == "CONST_STRING_JUMBO" })
            assertTrue("missing static load in ${hook.kind}; decoded opcodes=$opcodes", opcodes.any { it == "INVOKE_STATIC" || it == "INVOKE_STATIC_RANGE" })
            assertTrue("missing superclass call in ${hook.kind}; decoded opcodes=$opcodes", opcodes.any { it == "INVOKE_SUPER" || it == "INVOKE_SUPER_RANGE" })
        }
    }

    @Test fun preservesContentProviderSuperclassBooleanBeforeGadgetLoad() {
        val dex = assemble(mapOf("com/example/ProbeProvider.smali" to providerSmali()))
        val hook = FridaLifecycleHook(
            FridaLifecycleHook.Kind.CONTENT_PROVIDER_ON_CREATE, "Lcom/example/ProbeProvider;"
        )
        val patched = FridaLifecycleInjector.validateAndInject(listOf("classes.dex" to dex), setOf(hook)).getValue("classes.dex")
        val method = DexBackedDexFile(Opcodes.forApi(28), patched).classes
            .single { it.type == hook.classDescriptor }.methods.single { it.name == "onCreate" }
        val opcodes = method.implementation!!.instructions.map { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) }
        val superCall = opcodes.indexOfFirst { it == "INVOKE_SUPER" || it == "INVOKE_SUPER_RANGE" }
        val moveResult = opcodes.indexOf("MOVE_RESULT")
        val gadgetString = opcodes.indexOfFirst { it == "CONST_STRING" || it == "CONST_STRING_JUMBO" }
        val gadgetLoad = opcodes.indexOfFirst { it == "INVOKE_STATIC" || it == "INVOKE_STATIC_RANGE" }
        assertTrue("missing ContentProvider superclass call; decoded opcodes=$opcodes", superCall >= 0)
        assertEquals("superclass result must be consumed immediately; decoded opcodes=$opcodes", superCall + 1, moveResult)
        assertTrue("Gadget string must follow the superclass result; decoded opcodes=$opcodes", gadgetString > moveResult)
        assertTrue("Gadget load must follow its string; decoded opcodes=$opcodes", gadgetLoad > gadgetString)
        assertTrue("boolean hook must return its captured value; decoded opcodes=$opcodes", opcodes.last() == "RETURN")
    }

    @Test fun discoversAndInjectsInheritedClassesAcrossDexFiles() {
        val base = assemble(mapOf("com/example/BaseActivity.smali" to """
            .class public Lcom/example/BaseActivity;
            .super Landroid/app/Activity;
        """.trimIndent()))
        val feature = assemble(mapOf("com/example/FeatureActivity.smali" to """
            .class public Lcom/example/FeatureActivity;
            .super Lcom/example/BaseActivity;
        """.trimIndent()))
        val dexes = listOf("classes.dex" to base, "classes2.dex" to feature)
        val candidate = FridaLifecycleHook(FridaLifecycleHook.Kind.ACTIVITY_ON_START, "Lcom/example/FeatureActivity;")
        assertTrue(candidate in FridaLifecycleInjector.discover(dexes))
        val output = FridaLifecycleInjector.validateAndInject(dexes, setOf(candidate))
        assertEquals(setOf("classes2.dex"), output.keys)
        val method = DexBackedDexFile(Opcodes.forApi(28), output.getValue("classes2.dex"))
            .classes.single { it.type == candidate.classDescriptor }.methods.single { it.name == "onStart" }
        assertTrue("inherited hook is missing static Gadget load; decoded opcodes=${method.implementation!!.instructions.map { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) }}", method.implementation!!.instructions.any { FridaLifecycleInjector.normalizeOpcodeName(it.opcode.name) == "INVOKE_STATIC" })
    }

    private fun assemble(classes: Map<String, String>): ByteArray {
        val root = Files.createTempDirectory("rifling-frida-lifecycle-test").toFile()
        try {
            val source = File(root, "src").also { it.mkdirs() }
            classes.forEach { (path, text) ->
                File(source, path).also { it.parentFile?.mkdirs() }.writeText(text)
            }
            val output = File(root, "classes.dex")
            val options = SmaliOptions().apply {
                apiLevel = 28
                outputDexFile = output.absolutePath
                jobs = 1
            }
            assertTrue("fixture Smali must assemble", Smali.assemble(options, source.absolutePath))
            return output.readBytes()
        } finally {
            root.deleteRecursively()
        }
    }

    private fun activitySmali() = """
        .class public Lcom/example/MainActivity;
        .super Landroid/app/Activity;

        .method protected onCreate(Landroid/os/Bundle;)V
            .locals 0
            invoke-super {p0, p1}, Landroid/app/Activity;->onCreate(Landroid/os/Bundle;)V
            return-void
        .end method

        .method public onResume()V
            .locals 0
            invoke-super {p0}, Landroid/app/Activity;->onResume()V
            return-void
        .end method
    """.trimIndent()

    private fun providerSmali() = """
        .class public Lcom/example/ProbeProvider;
        .super Landroid/content/ContentProvider;

        .method public onCreate()Z
            .locals 1
            invoke-super {p0}, Landroid/content/ContentProvider;->onCreate()Z
            move-result v0
            return v0
        .end method
    """.trimIndent()
}
