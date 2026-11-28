import extension.setupDependencyInjection
import extension.testCommonDependencies

/*
 * PSST (D99): psst LoRa (Meshtastic) — BLE transport (official Meshtastic Client API over Bluetooth LE), key storage
 * (Android Keystore), Compose screens. The protocol, crypto and state live in the pure JVM module libraries/psstmesh.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
    id("kotlin-parcelize")
}

android {
    namespace = "io.element.android.features.lora.impl"
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

setupDependencyInjection()

dependencies {
    api(projects.features.lora.api)
    api(projects.libraries.psstmesh)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.core)
    implementation(projects.libraries.di)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.uiStrings)
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.matrix.api)
    implementation(projects.libraries.cryptography.api)
    implementation(projects.libraries.qrcode)
    implementation(projects.services.toolbox.api)
    implementation(libs.accompanist.permission)

    testCommonDependencies(libs, true)
    testImplementation(projects.libraries.cryptography.test)
}
