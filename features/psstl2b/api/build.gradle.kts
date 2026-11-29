/*
 * PSST (R-2612): psst L2 features 3, 5, 9, 10, 11, 12 on Android — the session service other modules use (names, history
 * cutoffs, timeline transform) and the entry points (menu rows that open the psst screens).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.psstl2b.api"
}

dependencies {
    api(projects.libraries.psstl2b)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.matrix.api)
    implementation(libs.coroutines.core)
}
