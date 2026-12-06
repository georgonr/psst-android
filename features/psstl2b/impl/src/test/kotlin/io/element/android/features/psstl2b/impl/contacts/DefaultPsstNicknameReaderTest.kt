/*
 * PSST (R-2701): the notifications read the same local copy of the custom names as the session (26.12 file name).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.contacts

import com.google.common.truth.Truth.assertThat
import io.element.android.features.psstl2b.impl.EncryptedTextFile
import org.junit.Test

class DefaultPsstNicknameReaderTest {
    @Test
    fun `the file name is the session's local copy and never contains the Matrix ID`() {
        val name = DefaultPsstNicknameReader.nicknameFileName("@alice:psst.pro")
        assertThat(name).isEqualTo("nicknames-${EncryptedTextFile.accountStem("@alice:psst.pro")}.json")
        assertThat(name).matches("nicknames-[0-9a-f]{16}\\.json")
        assertThat(DefaultPsstNicknameReader.nicknameFileName("@bob:psst.pro")).isNotEqualTo(name)
    }
}
