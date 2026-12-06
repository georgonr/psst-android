/*
 * PSST (R-2701): my custom names of people (L2-19, PsstL2bService.nickname) in mentions — the pills in the timeline and
 * the composer (RoomMemberProfilesCache) and the mention picker. Only what this device shows changes: a mention is
 * sent with the user ID, never with the custom name.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.messages.impl.timeline.psst

import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.room.RoomMember

object PsstMentionNicknames {
    /** The member shown with [nickname] (a custom name is never ambiguous: no "(@user:server)" suffix). */
    fun withNickname(member: RoomMember, nickname: String): RoomMember = member.copy(displayName = nickname, isNameAmbiguous = false)

    /** Members with my custom names applied; the others keep their display names. */
    fun apply(members: List<RoomMember>, nickname: (UserId) -> String?): List<RoomMember> =
        members.map { member -> nickname(member.userId)?.takeIf { it.isNotBlank() }?.let { withNickname(member, it) } ?: member }
}
