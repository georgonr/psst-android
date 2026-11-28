/*
 * Copyright (c) 2026 Element Creations Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.impl.permalink

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomAlias
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.core.toRoomIdOrAlias
import io.element.android.libraries.matrix.api.permalink.PermalinkData
import io.element.android.tests.testutils.robolectric.RobolectricTest
import kotlinx.collections.immutable.persistentListOf
import org.junit.Test

class DefaultPermalinkParserTest : RobolectricTest() {
    @Test
    fun `a matrix-to link to a user id with a slash is parsed as a user link`() {
        val result = createParser().parse("https://matrix.to/#/@it/sme:matrix.org")
        assertThat(result).isEqualTo(PermalinkData.UserLink(UserId("@it/sme:matrix.org")))
    }

    @Test
    fun `an escaped slash in a user id is parsed as a user link`() {
        val result = createParser().parse("https://matrix.to/#/@it%2Fsme:matrix.org")
        assertThat(result).isEqualTo(PermalinkData.UserLink(UserId("@it/sme:matrix.org")))
    }

    @Test
    fun `an element web link to a user id with a slash is parsed as a user link`() {
        val result = createParser().parse("https://app.element.io/#/user/@it/sme:matrix.org")
        assertThat(result).isEqualTo(PermalinkData.UserLink(UserId("@it/sme:matrix.org")))
    }

    @Test
    fun `a user id with a slash that is not a valid user id is not a user link`() {
        val result = createParser().parse("https://example.org/foo/@it/sme")
        assertThat(result).isInstanceOf(PermalinkData.FallbackLink::class.java)
    }

    // PSST (D111): psst.pro links

    @Test
    fun `psst links to users are parsed`() {
        val expected = PermalinkData.UserLink(UserId("@alice:psst.pro"))
        assertThat(createParser().parse("https://psst.pro/u/@alice:psst.pro")).isEqualTo(expected)
        assertThat(createParser().parse("https://www.psst.pro/u/@alice:psst.pro")).isEqualTo(expected)
        assertThat(createParser().parse("https://psst.pro/u/@it%2Fsme:psst.pro")).isEqualTo(PermalinkData.UserLink(UserId("@it/sme:psst.pro")))
    }

    @Test
    fun `psst links to rooms and events are parsed`() {
        assertThat(createParser().parse("https://psst.pro/r/%23general:psst.pro")).isEqualTo(
            PermalinkData.RoomLink(roomIdOrAlias = RoomAlias("#general:psst.pro").toRoomIdOrAlias())
        )
        assertThat(createParser().parse("https://psst.pro/r/#general:psst.pro")).isEqualTo(
            PermalinkData.RoomLink(roomIdOrAlias = RoomAlias("#general:psst.pro").toRoomIdOrAlias())
        )
        assertThat(createParser().parse("https://psst.pro/r/#general:psst.pro/\$evt")).isEqualTo(
            PermalinkData.RoomLink(roomIdOrAlias = RoomAlias("#general:psst.pro").toRoomIdOrAlias(), eventId = EventId("\$evt"))
        )
        assertThat(createParser().parse("https://psst.pro/r/!AbCd:psst.pro?via=psst.pro&via=matrix.org")).isEqualTo(
            PermalinkData.RoomLink(
                roomIdOrAlias = RoomId("!AbCd:psst.pro").toRoomIdOrAlias(),
                viaParameters = persistentListOf("psst.pro", "matrix.org"),
            )
        )
        assertThat(createParser().parse("https://psst.pro/r/!AbCd:psst.pro/\$evtId?via=psst.pro")).isEqualTo(
            PermalinkData.RoomLink(
                roomIdOrAlias = RoomId("!AbCd:psst.pro").toRoomIdOrAlias(),
                eventId = EventId("\$evtId"),
                viaParameters = persistentListOf("psst.pro"),
            )
        )
    }

    @Test
    fun `psst builder output round-trips through the parser`() {
        val builder = DefaultPermalinkBuilder()
        val parser = createParser()
        assertThat(parser.parse(builder.permalinkForUser(UserId("@alice:psst.pro")).getOrThrow()))
            .isEqualTo(PermalinkData.UserLink(UserId("@alice:psst.pro")))
        assertThat(parser.parse(builder.permalinkForRoomAlias(RoomAlias("#general:psst.pro")).getOrThrow()))
            .isEqualTo(PermalinkData.RoomLink(roomIdOrAlias = RoomAlias("#general:psst.pro").toRoomIdOrAlias()))
    }

    @Test
    fun `psst builder outputs the psst format`() {
        val builder = DefaultPermalinkBuilder()
        assertThat(builder.permalinkForUser(UserId("@alice:psst.pro")).getOrThrow()).isEqualTo("https://psst.pro/u/@alice:psst.pro")
        assertThat(builder.permalinkForRoomAlias(RoomAlias("#general:psst.pro")).getOrThrow()).isEqualTo("https://psst.pro/r/%23general:psst.pro")
    }

    @Test
    fun `invalid psst links and other psst pages are fallback links`() {
        listOf(
            "https://psst.pro/u/@notauser",
            "https://psst.pro/r/!AbCd:psst.pro/notAnEvent",
            "https://psst.pro/download/",
            "https://psst.pro/",
        ).forEach {
            assertThat(createParser().parse(it)).isInstanceOf(PermalinkData.FallbackLink::class.java)
        }
    }

    // Old matrix.to links and matrix: URIs go through the Rust SDK (parseMatrixEntityFrom), which cannot be loaded in
    // JVM unit tests (no host binary); they are covered by the tests above for user ids with a slash, by
    // DefaultMatrixToConverterTest and verified on a device.

    @Test
    fun `old element-style app psst links are still parsed`() {
        assertThat(createParser().parse("https://app.psst.pro/#/user/@it/sme:psst.pro"))
            .isEqualTo(PermalinkData.UserLink(UserId("@it/sme:psst.pro")))
    }

    private fun createParser() = DefaultPermalinkParser(
        matrixToConverter = DefaultMatrixToConverter(),
    )
}
