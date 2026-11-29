import extension.setupDependencyInjection
import extension.testCommonDependencies

/*
 * PSST (R-2612): psst L2 features on Android — round video messages (L2-06), scheduled messages (L2-09), GIFs through the
 * psst proxy (L2-13), local encrypted search index with filters (L2-14), clear history (L2-18), custom contact names
 * (L2-19). Codecs and engines live in the pure JVM module libraries/psstl2b; this module wires them to the Matrix
 * session, the encrypted storage, WorkManager and the screens (PsstL2bActivity).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.android-compose-library")
}

android {
    namespace = "io.element.android.features.psstl2b.impl"
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

setupDependencyInjection()

dependencies {
    api(projects.features.psstl2b.api)
    implementation(projects.libraries.architecture)
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.core)
    implementation(projects.libraries.di)
    implementation(projects.libraries.designsystem)
    implementation(projects.libraries.encryptedDb)
    implementation(projects.libraries.matrix.api)
    implementation(projects.libraries.matrixui)
    implementation(projects.libraries.matrixmedia.api)
    implementation(projects.libraries.uiStrings)
    implementation(projects.libraries.workmanager.api)
    implementation(libs.androidx.workmanager.runtime)
    implementation(libs.sqlcipher)
    implementation(libs.sqlite)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.common)
    implementation(libs.serialization.json)

    testCommonDependencies(libs)
    testImplementation(projects.libraries.matrix.test)
}
