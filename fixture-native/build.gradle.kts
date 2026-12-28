plugins {
    alias(libs.plugins.android.library)
}

// A tiny, dependency-free native fixture (P5.1): no FetchContent, no external libraries, so its build is as cheap
// and self-contained as an Android library module's native build can be. Not depended on by :app.

android {
    namespace = "com.hereliesaz.rifling.fixturenative"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    defaultConfig {
        minSdk = 24
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
