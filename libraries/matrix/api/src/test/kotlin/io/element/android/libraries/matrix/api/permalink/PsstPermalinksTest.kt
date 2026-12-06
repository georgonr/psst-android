/*
 * Copyright (c) 2026 psst.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.libraries.matrix.api.permalink

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * PSST (D111): the psst.pro link format of the shared spec (iOS, Android, web/desktop).
 */
class PsstPermalinksTest {
    @Test
    fun `user link`() {
        assertThat(PsstPermalinks.user("@alice:psst.pro")).isEqualTo("https://psst.pro/u/@alice:psst.pro")
    }

    @Test
    fun `room alias link encodes the hash`() {
        assertThat(PsstPermalinks.roomAlias("#general:psst.pro")).isEqualTo("https://psst.pro/r/%23general:psst.pro")
    }

    @Test
    fun `room id link with via`() {
        assertThat(PsstPermalinks.roomId("!AbCd:psst.pro", listOf("psst.pro"))).isEqualTo("https://psst.pro/r/!AbCd:psst.pro?via=psst.pro")
        assertThat(PsstPermalinks.roomId("!AbCd:psst.pro", listOf("psst.pro", "matrix.org")))
            .isEqualTo("https://psst.pro/r/!AbCd:psst.pro?via=psst.pro&via=matrix.org")
        assertThat(PsstPermalinks.roomId("!AbCd:psst.pro")).isEqualTo("https://psst.pro/r/!AbCd:psst.pro")
    }

    @Test
    fun `event links`() {
        assertThat(PsstPermalinks.event("!AbCd:psst.pro", "\$evtId", listOf("psst.pro")))
            .isEqualTo("https://psst.pro/r/!AbCd:psst.pro/\$evtId?via=psst.pro")
        // via only for room id links
        assertThat(PsstPermalinks.event("#general:psst.pro", "\$evtId", listOf("psst.pro")))
            .isEqualTo("https://psst.pro/r/%23general:psst.pro/\$evtId")
    }

    @Test
    fun `encoding is encodeURIComponent except for at, bang, dollar and colon`() {
        assertThat(PsstPermalinks.encode("@a/b+c=d:psst.pro")).isEqualTo("@a%2Fb%2Bc%3Dd:psst.pro")
        assertThat(PsstPermalinks.encode("#ä ö?&")).isEqualTo("%23%C3%A4%20%C3%B6%3F%26")
        assertThat(PsstPermalinks.encode("-_.!~*'()\$")).isEqualTo("-_.!~*'()\$")
        assertThat(PsstPermalinks.encode("\$abc+/def")).isEqualTo("\$abc%2B%2Fdef")
    }

    @Test
    fun `decode reverses encode`() {
        listOf("@a/b+c=d:psst.pro", "#ä ö?&:psst.pro", "\$abc+/def", "😀").forEach {
            assertThat(PsstPermalinks.decode(PsstPermalinks.encode(it))).isEqualTo(it)
        }
        // invalid escapes are kept
        assertThat(PsstPermalinks.decode("%zz%2")).isEqualTo("%zz%2")
    }

    @Test
    fun `parse round-trips every generated form`() {
        assertThat(PsstPermalinks.parse(PsstPermalinks.user("@alice:psst.pro"))).isEqualTo(PsstPermalinks.Link.User("@alice:psst.pro"))
        assertThat(PsstPermalinks.parse(PsstPermalinks.user("@it/sme:psst.pro"))).isEqualTo(PsstPermalinks.Link.User("@it/sme:psst.pro"))
        assertThat(PsstPermalinks.parse(PsstPermalinks.roomAlias("#general:psst.pro")))
            .isEqualTo(PsstPermalinks.Link.Room("#general:psst.pro"))
        assertThat(PsstPermalinks.parse(PsstPermalinks.roomId("!AbCd:psst.pro", listOf("psst.pro", "matrix.org"))))
            .isEqualTo(PsstPermalinks.Link.Room("!AbCd:psst.pro", via = listOf("psst.pro", "matrix.org")))
        assertThat(PsstPermalinks.parse(PsstPermalinks.event("!AbCd:psst.pro", "\$evtId", listOf("psst.pro"))))
            .isEqualTo(PsstPermalinks.Link.Room("!AbCd:psst.pro", eventId = "\$evtId", via = listOf("psst.pro")))
        assertThat(PsstPermalinks.parse(PsstPermalinks.event("#general:psst.pro", "\$evtId")))
            .isEqualTo(PsstPermalinks.Link.Room("#general:psst.pro", eventId = "\$evtId"))
    }

    @Test
    fun `parse accepts the fragment form`() {
        assertThat(PsstPermalinks.parse("https://psst.pro/r/#general:psst.pro")).isEqualTo(PsstPermalinks.Link.Room("#general:psst.pro"))
        assertThat(PsstPermalinks.parse("https://psst.pro/r/#general:psst.pro/\$evt"))
            .isEqualTo(PsstPermalinks.Link.Room("#general:psst.pro", eventId = "\$evt"))
        assertThat(PsstPermalinks.parse("https://psst.pro/r/#general:psst.pro?via=psst.pro"))
            .isEqualTo(PsstPermalinks.Link.Room("#general:psst.pro", via = listOf("psst.pro")))
    }

    @Test
    fun `parse accepts www, http, upper case host and a trailing slash`() {
        assertThat(PsstPermalinks.parse("https://www.psst.pro/u/@alice:psst.pro")).isEqualTo(PsstPermalinks.Link.User("@alice:psst.pro"))
        assertThat(PsstPermalinks.parse("http://PSST.pro/u/@alice:psst.pro/")).isEqualTo(PsstPermalinks.Link.User("@alice:psst.pro"))
        assertThat(PsstPermalinks.parse("https://www.psst.pro/r/%23general:psst.pro")).isEqualTo(PsstPermalinks.Link.Room("#general:psst.pro"))
        assertThat(PsstPermalinks.parse("https://psst.pro/u/%40alice%3Apsst.pro")).isEqualTo(PsstPermalinks.Link.User("@alice:psst.pro"))
    }

    @Test
    fun `parse rejects other hosts, paths and identifiers`() {
        listOf(
            "https://app.psst.pro/#/user/@alice:psst.pro",
            "https://psst.pro.evil.com/u/@alice:psst.pro",
            "https://evil.com/u/@alice:psst.pro",
            "https://psst.pro/",
            "https://psst.pro/download/",
            "https://psst.pro/u/",
            "https://psst.pro/u/alice:psst.pro",
            "https://psst.pro/r/",
            "https://psst.pro/r/general:psst.pro",
            "https://psst.pro/r/!AbCd:psst.pro/notAnEvent",
            "https://psst.pro/r/!AbCd:psst.pro/\$evt/extra",
            "matrix:u/alice:psst.pro",
            "psst.pro/u/@alice:psst.pro",
        ).forEach {
            assertThat(PsstPermalinks.parse(it)).isNull()
        }
    }

    // PSST (R-2701)
    @Test
    fun `community links`() {
        assertThat(PsstPermalinks.community("!Space:psst.pro")).isEqualTo("https://psst.pro/c/!Space:psst.pro?via=psst.pro")
        assertThat(PsstPermalinks.community("#klub:psst.pro")).isEqualTo("https://psst.pro/c/%23klub:psst.pro?via=psst.pro")
        assertThat(PsstPermalinks.parse("https://psst.pro/c/!Space:psst.pro?via=psst.pro"))
            .isEqualTo(PsstPermalinks.Link.Room("!Space:psst.pro", via = listOf("psst.pro")))
        assertThat(PsstPermalinks.parse("https://www.psst.pro/c/%23klub:psst.pro")).isEqualTo(PsstPermalinks.Link.Room("#klub:psst.pro"))
        assertThat(PsstPermalinks.parse("https://psst.pro/c/#klub:psst.pro")).isEqualTo(PsstPermalinks.Link.Room("#klub:psst.pro"))
        assertThat(PsstPermalinks.parse("https://psst.pro/c/")).isNull()
        assertThat(PsstPermalinks.parse("https://psst.pro/c/klub")).isNull()
        assertThat(PsstPermalinks.parse("https://psst.pro/c/!Space:psst.pro/\$evt")).isNull()
    }
}
