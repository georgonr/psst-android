/*
 * PSST (R-2612): the session services of the psst L2 features, reachable from PsstL2bActivity (outside the session
 * graph). The session on screen is the one whose home screen last ran PsstL2bService.runWhileVisible.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.element.android.libraries.matrix.api.core.SessionId
import java.util.concurrent.ConcurrentHashMap

@SingleIn(AppScope::class)
@Inject
class PsstL2bRegistry {
    private val sessions = ConcurrentHashMap<SessionId, DefaultPsstL2bService>()

    @Volatile
    private var current: SessionId? = null

    fun register(service: DefaultPsstL2bService) {
        sessions[service.client.sessionId] = service
        if (current == null) current = service.client.sessionId
    }

    fun markCurrent(service: DefaultPsstL2bService) {
        sessions[service.client.sessionId] = service
        current = service.client.sessionId
    }

    /** PSST (R-2701): the service of [sessionId] if it runs (the notifications read its custom names). */
    fun session(sessionId: SessionId): DefaultPsstL2bService? = sessions[sessionId]

    fun current(): DefaultPsstL2bService? = current?.let(sessions::get) ?: sessions.values.firstOrNull()
}
