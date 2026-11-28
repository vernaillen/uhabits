pluginManagement {
    repositories {
        gradlePluginPortal()
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
    }
}

plugins {
    // Downloads the JDK 17 toolchain when none is installed. Gradle itself still
    // needs JDK 17 to 23 to run, e.g. the one bundled with Android Studio.
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.9.0"
}

include(":uhabits-android", ":uhabits-core")
dependencyResolutionManagement {
    @Suppress("UnstableApiUsage")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        maven(url = "https://plugins.gradle.org/m2/")
        maven(url = "https://oss.sonatype.org/content/repositories/snapshots/")
        maven(url = "https://jitpack.io")
    }
}

include(":uhabits-android", ":uhabits-core")
