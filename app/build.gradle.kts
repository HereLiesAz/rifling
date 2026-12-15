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
    tasks.named("mergeDebugAssets") {
        dependsOn(extractWebAssets, extractRefrida)
    }

    tasks.named("mergeReleaseAssets") {
        dependsOn(extractWebAssets, extractRefrida)
    }

    // Every lint task reads the source sets, which include the generated assets directory.
    tasks.matching { it.name.contains("lint", ignoreCase = true) }.configureEach {
        dependsOn(extractWebAssets, extractRefrida)
    }
}
