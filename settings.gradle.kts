pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "squeaker"

// protocol: the Squeak protocol, Kotlin Multiplatform (shared by every app and the hub)
// core:     the messenger engine (P2P, SqueakDB, files, communities), JVM for now
// app:      the Compose Desktop app
include(":protocol", ":core", ":app")
