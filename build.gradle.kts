plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

buildscript {
    dependencies {
        // Keep the built-in Kotlin of the Android plugin aligned with the Compose compiler.
        classpath(libs.kotlin.gradle.plugin)
    }
}
