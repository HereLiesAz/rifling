plugins {
    alias(libs.plugins.android.application)
}

// A minimal, dependency-free application fixture (P2.7/P6.2): debug (always debuggable), release (ordinary) and
// profileableRelease (android:profileable, not debuggable) build types, so a future collector test can install
// each variant and check that build-kind classification (DEBUGGABLE/PROFILEABLE/RELEASE) matches what was built.
// Never depended on by :app; not signed for release here (no keystore in this repo), so only debug installs as is.

android {
    namespace = "com.hereliesaz.rifling.fixtureapp"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.hereliesaz.rifling.fixtureapp"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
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
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
