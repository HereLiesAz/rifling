import de.undercouch.gradle.tasks.download.Download
import de.undercouch.gradle.tasks.download.Verify
import java.util.Properties

// Third-party web assets are pinned to an exact release and verified against a SHA-256 computed from that release's asset
// (2026-12-14, not cross-checked against an independent source). To update: change the tag and digest together.
val jezailUiVersion = "v1.0.5"
val jezailUiSha256 = "edc898d7ddc1c25addc37cfac3f62934d45ded8811c1581b839af72c40a6f6f7"
val jezailUiDownloadUrl =
    "https://github.com/zahidaz/jezail_ui/releases/download/$jezailUiVersion/web-assets.zip"
val refridaVersion = "v1.0.0"
val refridaSha256 = "004df281891db9d4f22f8ff1c2b93faa58cb41fece79fc5954609a695d2262c0"
val refrida_download_url =
    "https://github.com/zahidaz/refrida/releases/download/$refridaVersion/refrida.zip"

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    id("de.undercouch.download") version "5.7.0"

    // Firebase plugins will be applied conditionally below
}

val googleServicesFile = File(project.projectDir, "google-services.json")
if (googleServicesFile.exists()) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
} else {
    logger.warn("ERROR: google-services.json not found. Skipping Firebase plugins.")
}

// The central version contract allocates counters and writes this file before a release build.
val releaseVersion = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}
val canonicalVersionName = listOf("versionMajor", "versionMinor", "versionPatch", "versionBuild")
    .joinToString(".") { key -> requireNotNull(releaseVersion.getProperty(key)) }

android {
    namespace = "com.azzahid.jezail"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "com.hereliesaz.rifling"
        minSdk = 24
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
        targetSdk = 36
        versionCode = providers.gradleProperty("versionCodeOverride")
            .orElse(providers.gradleProperty("versionCode"))
            .orElse(requireNotNull(releaseVersion.getProperty("versionCode")))
            .get().toInt()
        versionName = providers.gradleProperty("versionNameOverride")
            .orElse(providers.gradleProperty("versionName"))
            .orElse(canonicalVersionName).get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"
            )
        }
        create("profileableRelease") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            isDebuggable = false
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    lint {
        disable.add("QueryAllPackagesPermission")
    }

    packaging {
        resources {
            excludes += arrayOf(
                "META-INF/ASL-2.0.txt",
                "draftv4/schema",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE.md",
                "META-INF/LICENSE",
                "META-INF/NOTICE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE.txt",
                "META-INF/LGPL-3.0.txt",
                "META-INF/LGPL-2.1.txt",
                "META-INF/LGPL-2.1",
                "META-INF/LGPL-3.0",
                "draftv3/schema"
            )
        }
    }

    sourceSets {
        getByName("main") {
            assets.srcDirs("src/main/assets", "${layout.buildDirectory.get()}/generated/assets")
        }
        getByName("test") {
            resources {
                srcDir("../fixture-app")
                include("expected.json", "expected-mapping.txt")
            }
        }
    }
}

dependencies {
    implementation("com.github.HereLiesAz.convey:convey:0.8.16")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx.v290)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.kotlinx.coroutines.core)

    implementation(libs.libsu.core)
    implementation(libs.service)
    implementation(libs.libsu.nio)
    implementation(libs.xz)

    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.websockets)
    implementation(libs.gson)
    implementation(libs.apksig)
    // Smali assembler/disassembler for the patch workspace (smaliClass operation); Google-hosted, Apache-2.0.
    implementation(libs.smali)
    implementation(libs.smali.baksmali)
    // Merges split APKs (and .apks/.xapk/.apkm bundles) into one APK for the patch workspace; Maven Central, Apache-2.0, no java.nio.file.
    implementation(libs.arsclib)
    // Azphalt reference verifier uses a provider instance, not a global registration.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")

    implementation("io.github.smiley4:ktor-openapi:5.2.0") {
        exclude(group = "javax.validation", module = "validation-api")
    }
    implementation(libs.ktor.swagger.ui)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(project(":trace-producer"))
    androidTestImplementation(libs.androidx.junit.v120)
    androidTestImplementation(libs.androidx.espresso.core.v360)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

val downloadWebAssets = tasks.register<Download>("downloadWebAssets") {
    group = "assets"
    description = "Downloads the pinned web assets release from GitHub"
    src(jezailUiDownloadUrl)
    dest(layout.buildDirectory.file("downloads/web-assets.zip"))
    onlyIfModified(true)
    useETag(true)
}

val verifyWebAssets = tasks.register<Verify>("verifyWebAssets") {
    group = "assets"
    description = "Fails the build unless the downloaded web assets match the pinned SHA-256"
    dependsOn(downloadWebAssets)
    src(downloadWebAssets.get().dest)
    algorithm("SHA-256")
    checksum(jezailUiSha256)
}

val extractWebAssets = tasks.register<Copy>("extractWebAssets") {
    group = "assets"
    description = "Extracts web assets to build directory"
    dependsOn(verifyWebAssets)
    from(zipTree(downloadWebAssets.get().dest))
    into(layout.buildDirectory.dir("generated/assets/web"))
}

// The pinned web interface is third-party. Once it is verified and extracted, give it Rifling's name, text, link and icons.
// Each replacement must find either the original or the branded text, so a newer pinned release that moves a string fails the
// build instead of quietly losing the branding.
val brandWebAssets = tasks.register("brandWebAssets") {
    group = "assets"
    description = "Applies Rifling branding to the extracted web interface"
    dependsOn(extractWebAssets)
    val webDir = layout.buildDirectory.dir("generated/assets/web")
    val brandingDir = layout.projectDirectory.dir("src/webBranding")
    inputs.dir(brandingDir)
    outputs.upToDateWhen { false }
    doLast {
        val root = webDir.get().asFile
        fun rewrite(name: String, vararg pairs: Pair<String, String>) {
            val file = File(root, name)
            var text = file.readText(Charsets.UTF_8)
            for ((old, branded) in pairs) {
                text = when {
                    text.contains(old) -> text.replace(old, branded)
                    text.contains(branded) -> text
                    else -> throw GradleException("Web interface branding: '$old' not found in $name; the pinned release changed.")
                }
            }
            file.writeText(text, Charsets.UTF_8)
        }
        rewrite(
            "index.html",
            "content=\"jezail_ui\"" to "content=\"Rifling\"",
            "<title>jezail_ui</title>" to "<title>Rifling</title>",
            "content=\"A new Flutter project.\"" to "content=\"Rifling: record, patch and inspect an Android app on a rooted device.\"",
        )
        rewrite(
            "manifest.json",
            "\"name\": \"jezail_ui\"" to "\"name\": \"Rifling\"",
            "\"short_name\": \"jezail_ui\"" to "\"short_name\": \"Rifling\"",
            "\"A new Flutter project.\"" to "\"Rifling: record, patch and inspect an Android app on a rooted device.\"",
            "#0175C2\",\n    \"theme_color\": \"#0175C2\"" to "#0B0B0C\",\n    \"theme_color\": \"#0B0B0C\"",
        )
        rewrite("version.json", "\"app_name\":\"jezail_ui\"" to "\"app_name\":\"Rifling\"", "\"package_name\":\"jezail_ui\"" to "\"package_name\":\"com.hereliesaz.rifling\"")
        rewrite(
            "main.dart.js",
            "\"JEZAIL\"" to "\"RIFLING\"",
            "An Android penetration testing toolkit that transforms your rooted device into a comprehensive security testing platform. Provides complete device control, system monitoring, application management, and dynamic analysis capabilities through REST API and web interface." to
                "An Android toolkit that turns a rooted device into a place to record, patch and inspect an app: device control, system monitoring, application management, call capture and patching, through a REST API and this web interface.",
            "https://github.com/zahidaz/jezail\"" to "https://github.com/hereliesaz/rifling\"",
        )
        val branding = brandingDir.asFile
        File(branding, "favicon.png").copyTo(File(root, "favicon.png"), overwrite = true)
        File(branding, "icons").listFiles { f -> f.extension == "png" }!!.forEach { it.copyTo(File(root, "icons/${it.name}"), overwrite = true) }
    }
}

val downloadRefrida = tasks.register<Download>("downloadRefrida") {
    group = "assets"
    description = "Downloads the pinned Refrida release from GitHub"
    src(refrida_download_url)
    dest(layout.buildDirectory.file("downloads/refrida.zip"))
    onlyIfModified(true)
    useETag(true)
}

val verifyRefrida = tasks.register<Verify>("verifyRefrida") {
    group = "assets"
    description = "Fails the build unless the downloaded Refrida assets match the pinned SHA-256"
    dependsOn(downloadRefrida)
    src(downloadRefrida.get().dest)
    algorithm("SHA-256")
    checksum(refridaSha256)
}

val extractRefrida = tasks.register<Copy>("extractRefrida") {
    group = "assets"
    description = "Extracts Refrida assets to build directory"
    dependsOn(verifyRefrida)
    from(zipTree(downloadRefrida.get().dest))
    into(layout.buildDirectory.dir("generated/assets/refrida"))
}

afterEvaluate {
    // Every app variant merges the generated branding and verified Refrida assets, including
    // profileableRelease and future build types. Wire the producer dependency to every merge task.
    tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
        dependsOn(brandWebAssets, extractRefrida)
    }

    // Every lint task reads the source sets, which include the generated assets directory.
    tasks.matching { it.name.contains("lint", ignoreCase = true) }.configureEach {
        dependsOn(brandWebAssets, extractRefrida)
    }
}
