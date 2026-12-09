pluginManagement {
    repositories {
        // zrcadlo Maven Central od Googlu – Maven Central runnerům GitHubu opakovaně vrací 429 (Too Many Requests)
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        google()
        mavenCentral()
    }
    // verze na jednom místě; pluginy se načtou až v modulu, který je použije (bez Android SDK jde sestavit `rrcore`)
    plugins {
        id("com.android.application") version "8.7.3"
        id("org.jetbrains.kotlin.android") version "2.1.0"
        id("org.jetbrains.kotlin.jvm") version "2.1.0"
    }
}

@Suppress("UnstableApiUsage")
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // zrcadlo Maven Central od Googlu – Maven Central runnerům GitHubu opakovaně vrací 429 (Too Many Requests)
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        google()
        mavenCentral()
        // karoo-ext je jen na GitHub Packages – potřeba účet GitHub a token s read:packages
        // (gradle.properties v ~/.gradle: gpr.user / gpr.key, nebo proměnné GPR_USER / GPR_KEY)
        maven {
            url = uri("https://maven.pkg.github.com/hammerheadnav/karoo-ext")
            credentials {
                username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GPR_USER") ?: ""
                password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GPR_KEY") ?: ""
            }
            content { includeGroup("io.hammerhead") }
        }
    }
}

rootProject.name = "velometry-rr"
include(":rrcore")
// Aplikaci (APK) jde sestavit jen s Android SDK; `-PcoreOnly` dovolí otestovat logiku bez něj (./gradlew -PcoreOnly :rrcore:test)
if (!providers.gradleProperty("coreOnly").isPresent) include(":app")
