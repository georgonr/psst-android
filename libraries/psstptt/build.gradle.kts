/*
 * PSST (R-2701, F): the walkie-talkie ("Vysielačka") as a pure JVM module — the eu.macet.psst.ptt state of the parent
 * room, the PTT room's createRoom body, the floor events, the push rule and wake bodies, the Element Call URL
 * parameters of the audio-only muted session, and the floor-control logic. Byte-compatible with iOS and web (shared
 * spec R-2701 F, JSON compact with sorted keys as PsstJson.string); the unit tests use the spec's example JSON.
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
