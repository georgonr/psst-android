/*
 * PSST (R-2612): the session's homeserver URL and access token for the few client-server API calls the psst L2 features
 * make directly (as the iOS packages do): room account data `eu.macet.psst.history_cleared`, /messages envelopes and
 * redactions for "clear history", MSC4140 delayed events, and the psst GIF proxy (app.psst.pro/gif, checked with whoami).
 * The token is only ever sent to the session's own homeserver and to the psst proxy.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.api.room.psst

import io.element.android.libraries.matrix.api.MatrixClient

data class PsstCredentials(val homeserverUrl: String, val accessToken: String, val userId: String)

interface PsstCredentialsProvider {
    /** null when the session is gone (logged out) or the client is not a Rust client (tests). */
    fun credentials(client: MatrixClient): PsstCredentials?
}
