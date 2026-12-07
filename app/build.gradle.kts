import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":protocol"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")

    // Custom Nudge sounds: Java plays WAV/AIFF/AU itself; these add MP3, OGG Vorbis and FLAC
    // as Java Sound plug-ins (LGPL-2.1, compatible with Squeaker's AGPL).
    runtimeOnly("com.googlecode.soundlibs:mp3spi:1.9.5.4")
    runtimeOnly("com.googlecode.soundlibs:vorbisspi:1.0.3.3")
    runtimeOnly("org.jflac:jflac-codec:1.5.2")
}

compose.desktop {
    application {
        mainClass = "app.squeaker.ui.MainKt"
        nativeDistributions {
            // Installers can only be built on their own OS (a .dmg needs a Mac, an .msi needs Windows).
            // .github/workflows/release.yml builds all three on GitHub.
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Squeaker"
            // Set by the release workflow from the git tag (v1.2.3 -> 1.2.3). macOS and Windows installers
            // need a plain MAJOR.MINOR.PATCH with MAJOR >= 1, so "-beta.1" suffixes stay in the tag only.
            packageVersion = (findProperty("appVersion") as String?) ?: "1.0.0"
            description = "Private peer-to-peer messenger and social network, with Nudges"
            vendor = "Squeaker"
            copyright = "© 2026 Marc Freir"
            // JNA (used by libsodium) needs jdk.unsupported in the trimmed Java runtime that ships with the app.
            modules("jdk.unsupported")

            linux {
                packageName = "squeaker"
                iconFile.set(project.file("icons/squeaker.png"))
                menuGroup = "Network;InstantMessaging"
                appCategory = "net"
                shortcut = true
            }
            windows {
                iconFile.set(project.file("icons/squeaker.ico"))
                menuGroup = "Squeaker"
                // Keep this id forever: it lets new versions upgrade old installs.
                upgradeUuid = "a715da00-1ae9-493f-96f9-c69b8b0bc03f"
                perUserInstall = true
                dirChooser = true
                shortcut = true
            }
            macOS {
                iconFile.set(project.file("icons/squeaker.icns"))
                bundleID = "app.squeaker.desktop"
                dockName = "Squeaker"
            }
        }
    }
}

// ./gradlew :app:packageTarGz  -> app/build/release/Squeaker-linux.tar.gz (runs on any 64-bit Linux, no install)
tasks.register<Tar>("packageTarGz") {
    group = "squeaker"
    description = "Packs the Linux app folder into a .tar.gz testers can unpack and run"
    dependsOn("createDistributable")
    from(layout.buildDirectory.dir("compose/binaries/main/app"))
    archiveFileName.set("Squeaker-linux.tar.gz")
    destinationDirectory.set(layout.buildDirectory.dir("release"))
    compression = Compression.GZIP
}

// ./gradlew :app:screenshots  -> renders every screen (demo data) to app/build/screenshots/*.png
tasks.register<JavaExec>("screenshots") {
    group = "squeaker"
    description = "Renders every screen with demo data to PNG files"
    mainClass.set("app.squeaker.ui.screenshots.ScreenshotsKt")
    classpath = sourceSets["main"].runtimeClasspath
    args(layout.buildDirectory.dir("screenshots").get().asFile.absolutePath)
}

// ./gradlew :app:runDemo  -> opens the app filled with demo contacts (no network, no database)
tasks.register<JavaExec>("runDemo") {
    group = "squeaker"
    description = "Runs the UI with demo data"
    mainClass.set("app.squeaker.ui.MainKt")
    classpath = sourceSets["main"].runtimeClasspath
    args("--demo")
}
