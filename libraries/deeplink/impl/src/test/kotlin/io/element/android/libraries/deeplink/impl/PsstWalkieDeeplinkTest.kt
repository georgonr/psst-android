/*
 * PSST (A-PUSH): the walkie-talkie call notification's deep link.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.deeplink.impl

import android.content.Intent
import androidx.core.net.toUri
import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.deeplink.api.DeeplinkData
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.test.A_SESSION_ID
import io.element.android.tests.testutils.robolectric.RobolectricTest
import org.junit.Test

class PsstWalkieDeeplinkTest : RobolectricTest() {
    private fun intent(uri: String) = Intent(Intent.ACTION_VIEW).apply { data = uri.toUri() }

    @Test
    fun `walkie deep link round trip`() {
        val roomId = RoomId("!walkie:psst.pro")
        listOf(false, true).forEach { connect ->
            val uri = DefaultDeepLinkCreator().createPsstWalkie(A_SESSION_ID, roomId, connect)
            assertThat(DefaultDeeplinkParser().getFromIntent(intent(uri)))
                .isEqualTo(DeeplinkData.PsstWalkie(A_SESSION_ID, roomId, connect))
        }
    }

    @Test
    fun `a walkie deep link without a room is ignored`() {
        assertThat(DefaultDeeplinkParser().getFromIntent(intent("elementx://open/@alice:server.org/psst-walkie"))).isNull()
    }
}
