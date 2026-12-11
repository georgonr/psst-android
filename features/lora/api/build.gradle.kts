/*
 * PSST (LORA-CORE): psst LoRa over psstCore (MeshCore companion radios over Bluetooth LE) — the API other features use:
 * the LoRa screen entry point, the session service (started with the session, migration notice) and the room
 * extension (LoRa messages in the timeline, card / channel lines, composer banner, room details section).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.lora.api"
}

dependencies {
    implementation(projects.libraries.architecture)
    implementation(libs.coroutines.core)
}
