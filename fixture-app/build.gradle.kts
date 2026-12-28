plugins {
    alias(libs.plugins.android.application)
}

// A minimal, dependency-free application fixture (P2.7/P6.2/P5.1): debug (always debuggable), release (ordinary),
// profileableRelease (android:profileable, not debuggable) and obfuscatedRelease (R8 on, a mapping.txt ground
// truth for ObfuscationTarget), so a future collector test can install each variant and check build-kind
// classification, or retrace a known-obfuscated class. Never depended on by :app; not signed for release here
// (no keystore in this repo), so only debug installs as is.

android {
    namespace = "com.hereliesaz.rifling.fixtureapp"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.hereliesaz.rifling.fixtureapp"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
        create("profileableRelease") {
            initWith(getByName("release"))
            isDebuggable = false
            isProfileable = true
            matchingFallbacks += listOf("release")
        }
        // R8-obfuscated, for a future retrace/deobfuscation fixture test. FixtureActivity keeps its name (the
        // manifest references it, and AGP's default rules keep manifest-declared components); ObfuscationTarget
        // does not, so its mapping.txt entry is real ground truth to compare a retrace result against.
        create("obfuscatedRelease") {
            initWith(getByName("release"))
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            matchingFallbacks += listOf("release")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}


dependencies {
    androidTestImplementation(project(":trace-producer"))
    androidTestImplementation(libs.androidx.junit.v120)
    androidTestImplementation(libs.androidx.espresso.core.v360)
}
