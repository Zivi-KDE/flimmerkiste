// Das Android Gradle Plugin bringt Kotlin selbst mit. Der Eintrag hier hebt nur dessen Version an,
// damit sie zum Compose- und Serialisierungs-Plugin passt. org.jetbrains.kotlin.android wird nicht angewendet.
buildscript {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
