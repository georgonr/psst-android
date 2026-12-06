/*
 * PSST (R-2701): psst communities (Matrix spaces with an announcements channel) as a pure JVM module — the
 * eu.macet.psst.community state, m.space.child / m.space.parent, join rules, the space creation request, power-level
 * edits for community admins and the order of a community's rooms. Byte-compatible with iOS and web (shared spec
 * R-2701, JSON compact with sorted keys as PsstJSON.string); the unit tests use the spec's example JSON.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
plugins {
    id("io.element.jvm-library")
}

dependencies {
    api(projects.libraries.psstl2a)
    api(libs.serialization.json)

    testImplementation(libs.test.junit)
    testImplementation(libs.test.truth)
}
