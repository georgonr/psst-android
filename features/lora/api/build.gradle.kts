/*
 * PSST (D99): psst LoRa (Meshtastic) — entry point and the services other features use (room details, timeline).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-library")
}

android {
    namespace = "io.element.android.features.lora.api"
}

dependencies {
    implementation(projects.libraries.architecture)
    implementation(libs.coroutines.core)
}
