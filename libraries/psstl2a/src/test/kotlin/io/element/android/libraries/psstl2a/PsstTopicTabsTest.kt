/*
 * PSST (R-2701): the "Všetky / All" tab of the topic bar.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PsstTopicTabsTest {
    private val open = PsstTopic(rootEventID = "\$a", title = "A", senderID = "@u:x", createdAt = 1, lastActivity = 10)
    private val newer = PsstTopic(rootEventID = "\$b", title = "B", senderID = "@u:x", createdAt = 2, lastActivity = 20)
    private val closed = PsstTopic(rootEventID = "\$c", title = "C", senderID = "@u:x", createdAt = 3, closedByAdmin = true)

    @Test
    fun `all comes first, then topics in tab order, then the closed toggle and new`() {
        assertThat(PsstTopicTabs.tabs(listOf(open, closed, newer), showClosed = false)).containsExactly(
            PsstTopicTab.All,
            PsstTopicTab.Topic(newer),
            PsstTopicTab.Topic(open),
            PsstTopicTab.ClosedToggle(1, false),
            PsstTopicTab.New,
        ).inOrder()
    }

    @Test
    fun `closed topics are listed when shown`() {
        assertThat(PsstTopicTabs.tabs(listOf(open, closed), showClosed = true)).containsExactly(
            PsstTopicTab.All,
            PsstTopicTab.Topic(open),
            PsstTopicTab.Topic(closed),
            PsstTopicTab.ClosedToggle(1, true),
            PsstTopicTab.New,
        ).inOrder()
    }

    @Test
    fun `without topics there is still the all tab and new`() {
        assertThat(PsstTopicTabs.tabs(emptyList(), showClosed = false)).containsExactly(PsstTopicTab.All, PsstTopicTab.New).inOrder()
    }

    @Test
    fun `all is selected on the group timeline`() {
        assertThat(PsstTopicTabs.isSelected(PsstTopicTab.All, null)).isTrue()
        assertThat(PsstTopicTabs.isSelected(PsstTopicTab.All, "\$a")).isFalse()
        assertThat(PsstTopicTabs.isSelected(PsstTopicTab.Topic(open), null)).isFalse()
        assertThat(PsstTopicTabs.isSelected(PsstTopicTab.Topic(open), "\$a")).isTrue()
        assertThat(PsstTopicTabs.isSelected(PsstTopicTab.New, null)).isFalse()
    }
}
