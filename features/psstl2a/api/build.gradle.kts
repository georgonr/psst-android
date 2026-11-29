/*
 * PSST (R-2612): psst L2 features on Android — channels, topics as tabs, checklists, Saved messages, folders, no
 * forwarding. The API other features use (messages, home, room details, start chat): services, the composable
 * extension points and the texts. Wire formats live in libraries/psstl2a (same JSON as iOS psst lab).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.psstl2a.api"
}

dependencies {
    api(projects.libraries.psstl2a)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.uiStrings)
    api(projects.libraries.matrix.api)
    implementation(libs.coroutines.core)
    api(libs.kotlinx.collections.immutable)
}
