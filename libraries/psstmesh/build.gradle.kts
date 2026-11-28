/*
 * PSST (D99): psst LoRa — Meshtastic Client API + psst end-to-end encryption of LoRa messages, as a pure JVM module
 * (no Android dependencies). Port of the iOS PsstMesh package; both sides check the same test vectors
 * (src/test/resources/psst-lora-vectors-v1.json).
 *
 *   src/main/proto   official Meshtastic protobufs v2.8.3, unmodified (GPL-3.0, see src/main/proto/LICENSE)
 *                    → Java lite classes (org.meshtastic.proto) generated at build time by protoc
 *   src/main/kotlin  stream framing, Client API state machine, delivery states, BLE session logic, psst E2E crypto
 *   src/serialTool   opt-in real-device test over a serial port (./gradlew :libraries:psstmesh:serialDeviceTest),
 *                    never part of the app or of the normal test run
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.jvm-library")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.protobuf)
}

protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                named("java") {
                    option("lite")
                }
            }
        }
    }
}

val serialTool: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

configurations[serialTool.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[serialTool.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())

dependencies {
    api(libs.protobuf.javalite)
    implementation(libs.bouncycastle.prov)
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)

    testImplementation(libs.test.junit)
    testImplementation(libs.test.truth)
    testImplementation(libs.coroutines.test)

    "serialToolImplementation"(libs.coroutines.core)
    "serialToolImplementation"(libs.serialization.json)
}

// Real-device test with a Meshtastic radio on a serial port (macOS / Linux), same communication layer as the app.
// Opt-in only: ./gradlew :libraries:psstmesh:serialDeviceTest -Pport=/dev/cu.usbserial-0001 -Pto='!ea251718' \
//   -Preport=/path/report.md -Pframes=/path/frames.json [-PmeshState=/path/state-dir]
tasks.register<JavaExec>("serialDeviceTest") {
    group = "verification"
    description = "psst LoRa: real-device test over a serial port (opt-in, needs a Meshtastic radio)"
    classpath = serialTool.runtimeClasspath
    mainClass.set("io.element.android.libraries.psstmesh.serial.SerialDeviceTestKt")
    val props = listOf("port", "to", "report", "frames", "meshState", "skipPlain")
    args = props.mapNotNull { name -> project.findProperty(name)?.let { "--$name=$it" } }
    standardInput = System.`in`
}

// Decode on-air frames another client logged (e.g. `psst-mesh test --log-frames` on iOS/macOS):
//   ./gradlew :libraries:psstmesh:decodeFrames -Pframes=/path/ios-sent-frames.json
tasks.register<JavaExec>("decodeFrames") {
    group = "verification"
    description = "psst LoRa: decode a frames file logged by another client with the shared test identities"
    classpath = serialTool.runtimeClasspath
    mainClass.set("io.element.android.libraries.psstmesh.serial.DecodeFramesKt")
    args = listOf("frames", "vectors").mapNotNull { name -> project.findProperty(name)?.let { "--$name=$it" } }
}
