/*
 * PSST (R-2612): fakes of the psst L2 services for the tests of other features.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-library")
}

android {
    namespace = "io.element.android.features.psstl2a.test"
}

dependencies {
    api(projects.features.psstl2a.api)
    implementation(libs.coroutines.core)
}
