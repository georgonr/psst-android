/*
 * PSST (LORA-CORE): test fakes of the psst LoRa API.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.lora.test"
}

dependencies {
    api(projects.features.lora.api)
    implementation(libs.coroutines.core)
}
