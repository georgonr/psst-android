import extension.setupDependencyInjection
import extension.testCommonDependencies

/*
 * PSST (R-2701, F): the walkie-talkie on Android — implementation: the admin toggle, the bar in groups and channels, the
 * hidden PTT rooms, the MatrixRTC session through the app's call stack (Element Call widget, audio only, muted until the
 * button is held, no UI), floor control with tones, the microphone foreground service with its notification, the wake
 * call after a take.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.psstptt.impl"
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

setupDependencyInjection()

dependencies {
    api(projects.features.psstptt.api)
    implementation(projects.features.call.api)
    implementation(projects.features.psstl2b.api)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.core)
    implementation(projects.libraries.di)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.uiStrings)
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.deeplink.api)
    implementation(projects.libraries.matrix.api)
    implementation(projects.libraries.network)
    implementation(projects.libraries.preferences.api)
    implementation(projects.services.appnavstate.api)
    implementation(libs.androidx.webkit)
    implementation(libs.serialization.json)

    testCommonDependencies(libs)
    testImplementation(projects.libraries.matrix.test)
}
