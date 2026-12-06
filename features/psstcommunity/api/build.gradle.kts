/*
 * PSST (R-2701): psst communities on Android (Matrix spaces with an announcements channel) — the API other features use
 * (home, space screens, room creation, app navigation): services, the space-screen extension points and the texts.
 * Wire formats live in libraries/psstcommunity.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.psstcommunity.api"
}

dependencies {
    api(projects.libraries.psstcommunity)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.designsystem)
    api(projects.libraries.matrix.api)
    implementation(libs.coroutines.core)
}
