/*
 * PSST (R-2612, L2-12): see PsstNoForwardService.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.organize

import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.SingleIn
import io.element.android.features.psstl2a.api.PsstNoForwardService
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.room.psst.l2a.PsstL2aMatrixService
import io.element.android.libraries.psstl2a.PsstNoForwardContent
import io.element.android.libraries.psstl2a.PsstOrganizeEventType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

private const val REFRESH_TIMEOUT_MS = 2_000L

@SingleIn(SessionScope::class)
@ContributesBinding(SessionScope::class)
class DefaultPsstNoForwardService(
    private val matrixService: PsstL2aMatrixService,
) : PsstNoForwardService {
    override fun isEnabledFlow(roomId: RoomId): Flow<Boolean> =
        matrixService.stateContentFlow(roomId, PsstOrganizeEventType.NO_FORWARD)
            .map { PsstNoForwardContent.isEnabled(it) }
            .distinctUntilChanged()

    override fun isEnabled(roomId: RoomId): Boolean =
        PsstNoForwardContent.isEnabled(matrixService.cachedStateContent(roomId, PsstOrganizeEventType.NO_FORWARD))

    override suspend fun isEnabledNow(roomId: RoomId): Boolean =
        PsstNoForwardContent.isEnabled(
            withTimeoutOrNull(REFRESH_TIMEOUT_MS) { matrixService.refreshStateContent(roomId, PsstOrganizeEventType.NO_FORWARD) }
                ?: matrixService.cachedStateContent(roomId, PsstOrganizeEventType.NO_FORWARD)
        )

    override suspend fun setEnabled(roomId: RoomId, enabled: Boolean): Result<Unit> =
        matrixService.sendState(roomId, PsstOrganizeEventType.NO_FORWARD, PsstNoForwardContent.json(enabled))
}
