package com.azzahid.jezail

import com.azzahid.jezail.features.managers.AxmlEditor
import java.io.ByteArrayOutputStream

/** Hand-built compiled (binary) manifests for tests. Strings 0 and 1 carry resource ids; the rest do not. */
internal object AxmlFixtures {
    private val ns = AxmlEditor.ANDROID_NS
    const val LABEL_ID = 0x01010001
    const val ALLOW_BACKUP_ID = 0x01010280

    private class Out { val s = ByteArrayOutputStream()
        fun u8(v: Int) = s.write(v)
        fun u16(v: Int) { s.write(v and 255); s.write(v shr 8 and 255) }
        fun u32(v: Int) { u16(v and 0xffff); u16(v ushr 16) }
        fun bytes(b: ByteArray) = s.write(b)
        fun size() = s.size()
        fun toByteArray(): ByteArray = s.toByteArray()
    }

    private fun utf8(text: String): ByteArray {
        val encoded = text.toByteArray(Charsets.UTF_8)
        return Out().apply { u8(text.length); u8(encoded.size); bytes(encoded); u8(0) }.toByteArray()
    }

    private fun pool(strings: List<String>, styleCount: Int = 0): ByteArray {
        val data = Out()
        val offsets = strings.map { data.size().also { _ -> data.bytes(utf8(it)) } }
        while (data.size() % 4 != 0) data.u8(0)
        val start = 28 + 4 * strings.size
        return Out().apply {
            u16(1); u16(28); u32(start + data.size()); u32(strings.size); u32(styleCount); u32(0x100); u32(start); u32(0)
            offsets.forEach { u32(it) }; bytes(data.toByteArray())
        }.toByteArray()
    }

    private fun map(ids: List<Int>) = Out().apply { u16(0x180); u16(8); u32(8 + 4 * ids.size); ids.forEach { u32(it) } }.toByteArray()

    private fun node(type: Int, body: Out.() -> Unit): ByteArray {
        val inner = Out().apply(body)
        return Out().apply { u16(type); u16(16); u32(16 + inner.size()); u32(7); u32(-1); bytes(inner.toByteArray()) }.toByteArray()
    }

    private fun attr(ns: Int, name: Int, raw: Int, type: Int, data: Int) = Out().apply {
        u32(ns); u32(name); u32(raw); u16(8); u8(0); u8(type); u32(data)
    }.toByteArray()

    private fun startElement(name: Int, vararg attrs: ByteArray, idIndex: Int = 0) = node(0x102) {
        u32(-1); u32(name); u16(20); u16(20); u16(attrs.size); u16(idIndex); u16(0); u16(0)
        attrs.forEach { bytes(it) }
    }

    private fun endElement(name: Int) = node(0x103) { u32(-1); u32(name) }

    /**
     * `<manifest package="example.app" xmlns:android=...><application android:label="App" android:allowBackup="false"/>`.
     * Strings 0-1 carry resource ids (label, allowBackup); the rest do not.
     */
    fun manifest(styleCount: Int = 0, withMap: Boolean = true, applicationName: String = "application"): ByteArray {
        val strings = listOf("label", "allowBackup", "android", ns, "manifest", applicationName, "package", "example.app", "App")
        val body = Out()
        body.bytes(pool(strings, styleCount))
        if (withMap) body.bytes(map(listOf(LABEL_ID, ALLOW_BACKUP_ID)))
        body.bytes(node(0x100) { u32(2); u32(3) })
        body.bytes(startElement(4, attr(-1, 6, 7, 3, 7)))
        body.bytes(startElement(5, attr(3, 0, 8, 3, 8), attr(3, 1, -1, 0x12, 0)))
        body.bytes(endElement(5)); body.bytes(endElement(4))
        body.bytes(node(0x101) { u32(2); u32(3) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    /**
     * Like [manifest], plus string 2 `name` (carrying android:name's resource id) and one `<uses-permission android:name=...>`
     * per entry of [permissions] before `<application>`. Strings 0-2 carry resource ids; string 10 is `uses-permission`.
     */
    fun manifestWithPermissions(permissions: List<String>): ByteArray {
        val strings = listOf("label", "allowBackup", "name", "android", ns, "manifest", "application", "package", "example.app", "App", "uses-permission") + permissions
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(map(listOf(LABEL_ID, ALLOW_BACKUP_ID, AxmlEditor.NAME_ID)))
        body.bytes(node(0x100) { u32(3); u32(4) })
        body.bytes(startElement(5, attr(-1, 7, 8, 3, 8)))
        permissions.forEachIndexed { i, _ ->
            body.bytes(startElement(10, attr(4, 2, 11 + i, 3, 11 + i)))
            body.bytes(endElement(10))
        }
        body.bytes(startElement(6, attr(4, 0, 9, 3, 9), attr(4, 1, -1, 0x12, 0)))
        body.bytes(endElement(6)); body.bytes(endElement(5))
        body.bytes(node(0x101) { u32(3); u32(4) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    /** A compiled manifest with a manifest package and a declared custom Application class. */
    fun manifestWithApplicationClass(className: String): ByteArray {
        val strings = listOf("label", "allowBackup", "name", "android", ns, "manifest", "application", "package", "example.app", "App", className)
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(map(listOf(LABEL_ID, ALLOW_BACKUP_ID, AxmlEditor.NAME_ID)))
        body.bytes(node(0x100) { u32(3); u32(4) })
        body.bytes(startElement(5, attr(-1, 7, 8, 3, 8)))
        body.bytes(startElement(6, attr(4, 0, 9, 3, 9), attr(4, 2, 10, 3, 10)))
        body.bytes(endElement(6)); body.bytes(endElement(5))
        body.bytes(node(0x101) { u32(3); u32(4) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    /** A compiled manifest with a custom Application, Activity declarations and ContentProvider declarations. */
    fun manifestWithComponents(
        applicationClass: String, activities: List<String>, providers: List<String>,
        services: List<String> = emptyList(), receivers: List<String> = emptyList(), activityAliases: List<String> = emptyList(),
    ): ByteArray {
        val activityStart = 13
        val providerStart = activityStart + activities.size
        val aliasTag = providerStart + providers.size
        val serviceTag = aliasTag + 1
        val receiverTag = serviceTag + 1
        val serviceStart = receiverTag + 1
        val receiverStart = serviceStart + services.size
        val aliasStart = receiverStart + receivers.size
        val strings = listOf(
            "label", "allowBackup", "name", "android", ns, "manifest", "application", "package",
            "example.app", "App", applicationClass, "activity", "provider",
        ) + activities + providers + listOf("activity-alias", "service", "receiver") + services + receivers + activityAliases
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(map(listOf(LABEL_ID, ALLOW_BACKUP_ID, AxmlEditor.NAME_ID)))
        body.bytes(node(0x100) { u32(3); u32(4) })
        body.bytes(startElement(5, attr(-1, 7, 8, 3, 8)))
        body.bytes(startElement(6, attr(4, 0, 9, 3, 9), attr(4, 2, 10, 3, 10)))
        activities.forEachIndexed { i, _ ->
            body.bytes(startElement(11, attr(4, 2, activityStart + i, 3, activityStart + i)))
            body.bytes(endElement(11))
        }
        providers.forEachIndexed { i, _ ->
            body.bytes(startElement(12, attr(4, 2, providerStart + i, 3, providerStart + i)))
            body.bytes(endElement(12))
        }
        services.forEachIndexed { i, _ ->
            body.bytes(startElement(serviceTag, attr(4, 2, serviceStart + i, 3, serviceStart + i)))
            body.bytes(endElement(serviceTag))
        }
        activityAliases.forEachIndexed { i, _ ->
            body.bytes(startElement(aliasTag, attr(4, 2, aliasStart + i, 3, aliasStart + i)))
            body.bytes(endElement(aliasTag))
        }
        receivers.forEachIndexed { i, _ ->
            body.bytes(startElement(receiverTag, attr(4, 2, receiverStart + i, 3, receiverStart + i)))
            body.bytes(endElement(receiverTag))
        }
        body.bytes(endElement(6)); body.bytes(endElement(5))
        body.bytes(node(0x101) { u32(3); u32(4) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    /** Binary manifest with one existing activity intent-filter and action/category/data children. */
    fun manifestWithIntentFilter(): ByteArray {
        val strings = listOf(
            "label", "allowBackup", "name", "scheme", "host", "android", ns,
            "manifest", "application", "package", "example.app", "App", "example.app.App",
            "activity", "example.app.HomeActivity", "intent-filter", "action", "category", "data",
            "android.intent.action.MAIN", "android.intent.category.LAUNCHER", "https", "example.com",
        )
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(map(listOf(LABEL_ID, ALLOW_BACKUP_ID, AxmlEditor.NAME_ID, 0x01010027, 0x01010028)))
        body.bytes(node(0x100) { u32(5); u32(6) })
        body.bytes(startElement(7, attr(-1, 9, 10, 3, 10)))
        body.bytes(startElement(8, attr(6, 0, 11, 3, 11), attr(6, 1, -1, 0x12, 0)))
        body.bytes(startElement(13, attr(6, 2, 14, 3, 14)))
        body.bytes(startElement(15))
        body.bytes(startElement(16, attr(6, 2, 19, 3, 19))); body.bytes(endElement(16))
        body.bytes(startElement(17, attr(6, 2, 20, 3, 20))); body.bytes(endElement(17))
        body.bytes(startElement(18, attr(6, 3, 21, 3, 21), attr(6, 4, 22, 3, 22))); body.bytes(endElement(18))
        body.bytes(endElement(15)); body.bytes(endElement(13))
        body.bytes(endElement(8)); body.bytes(endElement(7))
        body.bytes(node(0x101) { u32(5); u32(6) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    /** Minimal compiled vector drawable resource. */
    fun vectorDrawable(): ByteArray {
        val strings = listOf("vector")
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(startElement(0))
        body.bytes(endElement(0))
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    /** Binary adaptive-icon XML with resource-backed background and foreground layers. */
    fun adaptiveIconWithLayers(backgroundResourceId: Int, foregroundResourceId: Int): ByteArray {
        val strings = listOf("drawable", "android", ns, "adaptive-icon", "background", "foreground")
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(map(listOf(0x01010119)))
        body.bytes(node(0x100) { u32(1); u32(2) })
        body.bytes(startElement(3))
        body.bytes(startElement(4, attr(2, 0, -1, 0x01, backgroundResourceId)))
        body.bytes(endElement(4))
        body.bytes(startElement(5, attr(2, 0, -1, 0x01, foregroundResourceId)))
        body.bytes(endElement(5))
        body.bytes(endElement(3))
        body.bytes(node(0x101) { u32(1); u32(2) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    const val VERSION_CODE_ID = 0x0101021b
    const val MIN_SDK_ID = 0x0101020c

    /**
     * `<manifest package="example.app" android:versionCode=7><uses-sdk android:minSdkVersion=24/><application android:label="App"/>`.
     * Strings 0-2 carry resource ids (label, versionCode, minSdkVersion); string 10 is `uses-sdk`. [withSdk] false drops `<uses-sdk>`.
     */
    fun manifestWithSdk(withSdk: Boolean = true): ByteArray {
        val strings = listOf("label", "versionCode", "minSdkVersion", "android", ns, "manifest", "application", "package", "example.app", "App", "uses-sdk")
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(map(listOf(LABEL_ID, VERSION_CODE_ID, MIN_SDK_ID)))
        body.bytes(node(0x100) { u32(3); u32(4) })
        body.bytes(startElement(5, attr(4, 1, -1, 0x10, 7), attr(-1, 7, 8, 3, 8)))
        if (withSdk) {
            body.bytes(startElement(10, attr(4, 2, -1, 0x10, 24)))
            body.bytes(endElement(10))
        }
        body.bytes(startElement(6, attr(4, 0, 9, 3, 9)))
        body.bytes(endElement(6)); body.bytes(endElement(5))
        body.bytes(node(0x101) { u32(3); u32(4) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }

    const val VALUE_ID = 0x01010024

    /**
     * `<manifest package=...><application android:label="App">` with one `<meta-data android:name=.. android:value=..>`
     * child per entry. Strings 0-2 carry resource ids (label, name, value); string 10 is `meta-data`, then names and values.
     */
    fun manifestWithMetaData(entries: List<Pair<String, String>>): ByteArray {
        val strings = listOf("label", "name", "value", "android", ns, "manifest", "application", "package", "example.app", "App", "meta-data") +
            entries.flatMap { listOf(it.first, it.second) }
        val body = Out()
        body.bytes(pool(strings))
        body.bytes(map(listOf(LABEL_ID, AxmlEditor.NAME_ID, VALUE_ID)))
        body.bytes(node(0x100) { u32(3); u32(4) })
        body.bytes(startElement(5, attr(-1, 7, 8, 3, 8)))
        body.bytes(startElement(6, attr(4, 0, 9, 3, 9)))
        entries.forEachIndexed { i, _ ->
            val n = 11 + 2 * i
            body.bytes(startElement(10, attr(4, 1, n, 3, n), attr(4, 2, n + 1, 3, n + 1)))
            body.bytes(endElement(10))
        }
        body.bytes(endElement(6)); body.bytes(endElement(5))
        body.bytes(node(0x101) { u32(3); u32(4) })
        val all = body.toByteArray()
        return Out().apply { u16(3); u16(8); u32(8 + all.size); bytes(all) }.toByteArray()
    }
}
