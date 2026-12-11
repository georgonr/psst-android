import extension.setupDependencyInjection
import extension.testCommonDependencies

/*
 * PSST (LORA-CORE): psst LoRa over psstCore radios (MeshCore companion protocol over Bluetooth LE, Nordic UART):
 * Android BLE transport, the app-wide radio manager, the per-account session service (cards, channels, LoRa messages,
 * notifications), the room extension (timeline, composer, room details) and the LoRa screen. Protocol, rules and the
 * per-account store live in the pure JVM module libraries/psstcore.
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
    api(projects.libraries.psstcore)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.core)
    implementation(projects.libraries.di)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.uiStrings)
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.matrix.api)
    implementation(projects.libraries.cryptography.api)
    implementation(projects.libraries.sessionStorage.api)
    implementation(projects.libraries.deeplink.api)
    implementation(projects.features.networkmonitor.api)
    implementation(projects.services.appnavstate.api)
    implementation(projects.services.toolbox.api)
    implementation(libs.accompanist.permission)

    testCommonDependencies(libs, true)
}
