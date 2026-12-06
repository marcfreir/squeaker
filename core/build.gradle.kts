plugins {
    kotlin("jvm")
}

// The messenger engine. Its P2P crypto comes from the JDK (X25519, Ed25519, AES-GCM, HMAC, PBKDF2);
// public identities and hub traffic go through the :protocol module (libsodium).
// Moving this module to Kotlin Multiplatform is the next step (see docs/ROADMAP.md).
// Requires JDK 17+.
dependencies {
    implementation(project(":protocol"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}
