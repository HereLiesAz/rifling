plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.hereliesaz.rifling.trace"
    compileSdk = 37
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.gson)
    testImplementation(libs.junit)
}
