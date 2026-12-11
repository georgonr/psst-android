/*
 * PSST (D99, LORA-CORE): the LoRa section. Pushed on the LoggedInFlowNode back stack (top level, like the room
 * directory), so a change in the room list / home hierarchy never dismisses it; inside LoRa every screen is a node on
 * this flow's own back stack.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl

import android.os.Parcelable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.node.node
import com.bumble.appyx.core.plugin.Plugin
import com.bumble.appyx.navmodel.backstack.BackStack
import com.bumble.appyx.navmodel.backstack.operation.pop
import com.bumble.appyx.navmodel.backstack.operation.push
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.features.lora.impl.ui.LoRaConversationView
import io.element.android.features.lora.impl.ui.LoRaEvent
import io.element.android.features.lora.impl.ui.LoRaPresenter
import io.element.android.features.lora.impl.ui.LoRaRootView
import io.element.android.features.lora.impl.ui.LoRaScanView
import io.element.android.libraries.architecture.BackstackView
import io.element.android.libraries.architecture.BaseFlowNode
import io.element.android.libraries.di.SessionScope
import kotlinx.parcelize.Parcelize

@ContributesNode(SessionScope::class)
@AssistedInject
class LoRaFlowNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val presenter: LoRaPresenter,
) : BaseFlowNode<LoRaFlowNode.NavTarget>(
    backstack = BackStack(
        initialElement = NavTarget.Root,
        savedStateMap = buildContext.savedStateMap,
    ),
    buildContext = buildContext,
    plugins = plugins,
) {
    sealed interface NavTarget : Parcelable {
        @Parcelize
        data object Root : NavTarget

        @Parcelize
        data object Scan : NavTarget

        @Parcelize
        data class Conversation(val key: String) : NavTarget
    }

    override fun resolve(navTarget: NavTarget, buildContext: BuildContext): Node = node(buildContext) { modifier ->
        val state = presenter.present()
        when (navTarget) {
            NavTarget.Root -> LoRaRootView(
                state = state,
                onBackClick = ::navigateUp,
                onFindClick = { backstack.push(NavTarget.Scan) },
                onConversationClick = { backstack.push(NavTarget.Conversation(it)) },
                modifier = modifier,
            )
            NavTarget.Scan -> LoRaScanView(
                state = state,
                onBackClick = { backstack.pop() },
                onRadioSelected = { radio ->
                    state.eventSink(LoRaEvent.Connect(radio))
                    backstack.pop()
                },
                modifier = modifier,
            )
            is NavTarget.Conversation -> LoRaConversationView(
                state = state,
                conversationKey = navTarget.key,
                onBackClick = { backstack.pop() },
                modifier = modifier,
            )
        }
    }

    @Composable
    override fun View(modifier: Modifier) {
        BackstackView()
    }
}
