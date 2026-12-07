/*
 * PSST (R-2701-UX QA): psst's own HTTP calls (createRoom with initial state, raw state reads) use the session's access
 * token directly. MAS tokens expire every few minutes and only the SDK's own requests refresh them, so a call made
 * just after expiry failed with 401 M_UNKNOWN_TOKEN ("Vysielačku sa nepodarilo vytvoriť"). On a 401 the SDK is made
 * to refresh (an authenticated SDK request), then the call is retried once with the new token.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.impl.room.psst

import io.element.android.libraries.core.extensions.runCatchingExceptions
import kotlinx.coroutines.delay
import org.matrix.rustcomponents.sdk.Client

/** A psst HTTP call got 401: the access token is no longer active. */
internal class PsstUnauthorizedException(message: String) : IllegalStateException(message)

internal suspend fun <T> Client.psstWithFreshToken(call: () -> T): T = psstRetryOnUnauthorized(
    call = call,
    currentToken = { session().accessToken },
    refresh = { runCatchingExceptions { getProfile(userId()) } },
)

/** Testable core: [call]; on [PsstUnauthorizedException] [refresh], wait (≤ [maxWaitMs]) for a new token, call again. */
internal suspend fun <T> psstRetryOnUnauthorized(
    call: () -> T,
    currentToken: () -> String,
    refresh: suspend () -> Unit,
    maxWaitMs: Long = 10_000,
    stepMs: Long = 250,
): T {
    try {
        return call()
    } catch (e: PsstUnauthorizedException) {
        val old = currentToken()
        refresh()
        var waited = 0L
        while (currentToken() == old && waited < maxWaitMs) {
            delay(stepMs)
            waited += stepMs
        }
        return call()
    }
}
