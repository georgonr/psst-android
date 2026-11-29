/*
 * PSST (R-2612, L2-02…L2-12): psst L2 wire formats as a pure JVM module (no Android dependencies) — channels and
 * their discussion rooms, topics, checklists, folders, Saved messages and no-forwarding. A 1:1 port of the iOS psst lab
 * codecs (psst-ios lab/telegram: Components/PsstRooms, PsstContent/Checklist, PsstOrganize); the unit tests use the
 * same example JSON as the Swift tests, so both platforms read and write the same events.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.jvm-library")
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(libs.serialization.json)

    testImplementation(libs.test.junit)
    testImplementation(libs.test.truth)
}
