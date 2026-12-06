plugins {
    kotlin("multiplatform")
}

kotlin {
    jvm {
        testRuns["test"].executionTask.configure { useJUnitPlatform() }
    }
    // Mobile targets come in the mobile phase. All code here is in commonMain, so enabling
    // them is a matter of adding the targets (iOS needs a Mac to build):
    //   androidTarget()          // plus the Android Gradle plugin
    //   iosArm64(); iosSimulatorArm64()

    sourceSets {
        all {
            languageSettings.optIn("kotlin.ExperimentalUnsignedTypes")
        }
        commonMain.dependencies {
            // libsodium for every platform (JVM via JNA, native on iOS, libsodium.js on web)
            api("com.ionspin.kotlin:multiplatform-crypto-libsodium-bindings:0.9.6")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
    }
}
