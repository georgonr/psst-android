/*
 * PSST (R-2701-UX QA, Q4): the SDK's VerifiedUserHasUnsignedDevice refusal is recognised in its error text.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.matrix.api.room.psst

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.matrix.api.room.psst.community.PsstUnsignedDeviceException
import org.junit.Test

class PsstUnsignedDeviceExceptionTest {
    private val me = "@me:psst.pro"

    @Test
    fun `own devices listed in the debug details`() {
        val text = "one or more verified users have unsigned devices " +
            "Encryption(SessionRecipientCollectionError(VerifiedUserHasUnsignedDevice({\"@me:psst.pro\": [\"ABCDEFGH\"]})))"
        assertThat(PsstUnsignedDeviceException.fromErrorText(text, me)?.isOwnAccount).isTrue()
    }

    @Test
    fun `another member's devices`() {
        val text = "VerifiedUserHasUnsignedDevice({\"@ana:psst.pro\": [\"XYZ\"]})"
        assertThat(PsstUnsignedDeviceException.fromErrorText(text, me)?.isOwnAccount).isFalse()
    }

    @Test
    fun `without the details own account is assumed`() {
        assertThat(PsstUnsignedDeviceException.fromErrorText("one or more verified users have unsigned devices", me)?.isOwnAccount).isTrue()
    }

    @Test
    fun `other errors are not it`() {
        assertThat(PsstUnsignedDeviceException.fromErrorText("HTTP 502 Bad Gateway", me)).isNull()
        assertThat(PsstUnsignedDeviceException.fromErrorText("VerifiedUserChangedIdentity([\"@ana:psst.pro\"])", me)).isNull()
    }
}
