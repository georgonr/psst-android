/*
 * PSST (R-2701-UX, C/H): help URLs.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PsstHelpTest {
    @Test
    fun `urls follow the UI language`() {
        assertThat(PsstHelp.indexUrl("sk")).isEqualTo("https://psst.pro/docs/sk/")
        assertThat(PsstHelp.indexUrl("en")).isEqualTo("https://psst.pro/docs/en/")
        assertThat(PsstHelp.indexUrl("de")).isEqualTo("https://psst.pro/docs/en/")
        assertThat(PsstHelp.indexUrl(null)).isEqualTo("https://psst.pro/docs/en/")
        assertThat(PsstHelp.topicUrl("sk", "walkie-talkie")).isEqualTo("https://psst.pro/docs/sk/walkie-talkie")
        assertThat(PsstHelp.topicUrl("en-GB".substringBefore('-'), "threads")).isEqualTo("https://psst.pro/docs/en/threads")
    }

    @Test
    fun `all topics of the spec are listed once`() {
        assertThat(PsstHelp.TOPICS).hasSize(20)
        assertThat(PsstHelp.TOPICS.toSet()).hasSize(20)
        assertThat(PsstHelp.TOPICS.first()).isEqualTo("first-steps")
        assertThat(PsstHelp.TOPICS.last()).isEqualTo("changelog")
        assertThat(PsstHelp.TOPICS).containsAtLeast("walkie-talkie", "threads", "screen-protection", "desktop-web")
    }
}
