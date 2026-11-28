/*
 * PSST (D99): "Link with LoRa" in the details of a DM.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.roomdetails.impl.psst.lora

import androidx.compose.runtime.Composable
import com.google.common.truth.Truth.assertThat
import io.element.android.features.lora.api.PsstLoRaLinkStatus
import io.element.android.features.lora.test.FakePsstLoRaService
import io.element.android.features.roomdetails.impl.aJoinedRoom
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.libraries.matrix.test.room.psst.FakePsstRoomSettingsService
import io.element.android.tests.testutils.test
import kotlinx.coroutines.test.runTest
import org.junit.Test

private val BORIS = UserId("@boris:psst.pro")

class PsstLoRaLinkPresenterTest {
    private fun presenter(
        lora: FakePsstLoRaService,
        service: FakePsstRoomSettingsService = FakePsstRoomSettingsService(),
        dm: UserId? = BORIS,
        encrypted: Boolean = true,
    ): Presenter<PsstLoRaLinkState?> {
        val p = PsstLoRaLinkPresenter(aJoinedRoom(), FakeMatrixClient(), service, lora)
        return object : Presenter<PsstLoRaLinkState?> {
            @Composable
            override fun present(): PsstLoRaLinkState? = p.present(dm, encrypted)
        }
    }

    @Test
    fun `not a DM - no LoRa row`() = runTest {
        presenter(FakePsstLoRaService(), dm = null).test {
            assertThat(awaitItem()).isNull()
        }
    }

    @Test
    fun `card is sent as a raw m_room_message and marked as sent`() = runTest {
        val content = """{"msgtype":"m.text","body":"psstlab1:AAA","eu.macet.psst.lab.lora_card":"psstlab1:AAA"}"""
        val lora = FakePsstLoRaService(status = PsstLoRaLinkStatus("!ea251718", "AB12 CD34 EF56 7890", null), cardContent = content)
        val service = FakePsstRoomSettingsService()
        presenter(lora, service).test {
            val initial = awaitItem()!!
            assertThat(initial.status.linkedNode).isEqualTo("!ea251718")
            initial.eventSink(PsstLoRaLinkEvent.SendCard)
            var state = awaitItem()!!
            while (state.result == null) state = awaitItem()!!
            assertThat(state.result).isEqualTo(PsstLoRaLinkResult.Sent)
            assertThat(service.sentRawMessages.single().second).isEqualTo(content)
            assertThat(lora.cardsSent).containsExactly(BORIS.value)
            state.eventSink(PsstLoRaLinkEvent.DismissResult)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `no radio yet - nothing is sent`() = runTest {
        val service = FakePsstRoomSettingsService()
        presenter(FakePsstLoRaService(cardContent = null), service).test {
            awaitItem()!!.eventSink(PsstLoRaLinkEvent.SendCard)
            var state = awaitItem()!!
            while (state.result == null) state = awaitItem()!!
            assertThat(state.result).isEqualTo(PsstLoRaLinkResult.NoRadio)
            assertThat(service.sentRawMessages).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `unencrypted chat - the card is not sent`() = runTest {
        val service = FakePsstRoomSettingsService()
        presenter(FakePsstLoRaService(cardContent = "{}"), service, encrypted = false).test {
            awaitItem()!!.eventSink(PsstLoRaLinkEvent.SendCard)
            var state = awaitItem()!!
            while (state.result == null) state = awaitItem()!!
            assertThat(state.result).isEqualTo(PsstLoRaLinkResult.NotEncrypted)
            assertThat(service.sentRawMessages).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `send failure is reported`() = runTest {
        val service = FakePsstRoomSettingsService(sendRawMessageResult = { _, _ -> Result.failure(Exception("offline")) })
        val lora = FakePsstLoRaService(cardContent = "{}")
        presenter(lora, service).test {
            awaitItem()!!.eventSink(PsstLoRaLinkEvent.SendCard)
            var state = awaitItem()!!
            while (state.result == null) state = awaitItem()!!
            assertThat(state.result).isEqualTo(PsstLoRaLinkResult.Failed)
            assertThat(lora.cardsSent).isEmpty()
            cancelAndIgnoreRemainingEvents()
        }
    }
}
