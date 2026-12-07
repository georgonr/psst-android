/*
 * PSST (R-2701-UX QA): the walkie-talkie contact picker finds a person by exact account name (no user directory).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstptt.impl.walkie

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PsstWalkieExactUserIdTest {
    private val me = "@qa-a:psst.pro"

    @Test
    fun `bare and at-prefixed account names map to my server`() {
        assertThat(psstWalkieExactUserId("jana", me)?.value).isEqualTo("@jana:psst.pro")
        assertThat(psstWalkieExactUserId("@Jana ", me)?.value).isEqualTo("@jana:psst.pro")
        assertThat(psstWalkieExactUserId("qa-2701ux-c", me)?.value).isEqualTo("@qa-2701ux-c:psst.pro")
    }

    @Test
    fun `a full user id is kept`() {
        assertThat(psstWalkieExactUserId("@qa-2701ux-c:psst.pro", me)?.value).isEqualTo("@qa-2701ux-c:psst.pro")
        assertThat(psstWalkieExactUserId("@bob:example.org", me)?.value).isEqualTo("@bob:example.org")
    }

    @Test
    fun `names with spaces, myself and empty queries are not looked up`() {
        assertThat(psstWalkieExactUserId("Ana Nováková", me)).isNull()
        assertThat(psstWalkieExactUserId("qa-a", me)).isNull()
        assertThat(psstWalkieExactUserId("@", me)).isNull()
        assertThat(psstWalkieExactUserId("", me)).isNull()
        assertThat(psstWalkieExactUserId("jana:psst.pro", me)).isNull()
    }
}
