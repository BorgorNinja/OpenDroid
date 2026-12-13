// Top-level build file. Versions are pinned in gradle/libs.versions.toml
// (Gradle 8.10.2 / AGP 8.7.3 / Kotlin 2.0.21 / compileSdk 35 — the newest set
// fully supported by the Android SDK installed on this machine).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
