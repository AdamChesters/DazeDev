buildscript {
    repositories {
        google()
    }
    dependencies {
        // Pins a newer R8 than the one AGP bundles (9.5.29 in AGP 9.5.3), to keep up with Kotlin metadata changes.
        classpath("com.android.tools:r8:9.5.34")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0" apply false
}
