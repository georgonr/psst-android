/*
 * PSST (R-2701, F): the walkie-talkie ("Vysielačka") on Android — the API other features use (messages screen bar, room
 * details toggle, room list / search / forward filters, app navigation): services, extension points and the texts.
 * Wire formats and floor logic live in libraries/psstptt.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.psstptt.api"
}

dependencies {
    api(projects.libraries.psstptt)
    api(projects.libraries.matrix.api)
    api(projects.libraries.architecture)
    implementation(libs.coroutines.core)
}
