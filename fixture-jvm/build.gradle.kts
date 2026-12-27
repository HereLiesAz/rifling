plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Not published, not depended on by :app. A JVM-only scenario target for the collector's fixtures (P5.1): no
// Android SDK, no DEX, no R8. Its classes exist so a test can assert exact, known method/field shapes against
// something that was never obfuscated or relocated, as a baseline before fixtures that have been.

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(libs.junit)
}
