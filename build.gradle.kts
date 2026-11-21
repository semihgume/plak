plugins {
    alias(libs.plugins.android.application) apply false
    // Declaring the Kotlin plugins here puts one Kotlin Gradle Plugin version on the build
    // classpath; AGP's built-in Kotlin support for :app uses that same version.
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}
