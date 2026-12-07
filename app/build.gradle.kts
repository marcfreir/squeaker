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
}

compose.desktop {
    application {
        mainClass = "app.squeaker.ui.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Squeaker"
            packageVersion = "1.0.0"
            description = "Private peer-to-peer messenger with Nudges"
            vendor = "Squeaker"
        }
    }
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
