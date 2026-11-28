/*
 * PSST (D99): the LoRa section. Pushed on the LoggedInFlowNode back stack (top level, like the room directory), so a
 * change in the room list / home hierarchy never dismisses it; inside LoRa every screen is a node on this flow's own
 * back stack (no dialogs or sheets that a list update could tear down — iOS L1c).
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
import com.bumble.appyx.navmodel.backstack.operation.replace
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedInject
import io.element.android.annotations.ContributesNode
import io.element.android.features.lora.impl.ui.LoRaConversationView
import io.element.android.features.lora.impl.ui.LoRaLinkCardView
import io.element.android.features.lora.impl.ui.LoRaMyCardView
import io.element.android.features.lora.impl.ui.LoRaNodesView
import io.element.android.features.lora.impl.ui.LoRaPeersView
import io.element.android.features.lora.impl.ui.LoRaPresenter
import io.element.android.features.lora.impl.ui.LoRaRootView
import io.element.android.features.lora.impl.ui.LoRaScanView
import io.element.android.features.lora.impl.ui.LoRaSecurityView
import io.element.android.libraries.architecture.BackstackView
import io.element.android.libraries.architecture.BaseFlowNode
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.psstmesh.Conversation
import kotlinx.parcelize.Parcelize

@ContributesNode(SessionScope::class)
@AssistedInject
class LoRaFlowNode(
    @Assisted buildContext: BuildContext,
    @Assisted plugins: List<Plugin>,
    private val presenter: LoRaPresenter,
    private val manager: LoRaManager,
    matrixClient: MatrixClient,
) : BaseFlowNode<LoRaFlowNode.NavTarget>(
    backstack = BackStack(
        initialElement = NavTarget.Root,
        savedStateMap = buildContext.savedStateMap,
    ),
    buildContext = buildContext,
    plugins = plugins,
) {
    init {
        // the card this phone hands out names the psst account that opened LoRa
        manager.matrixUserId = matrixClient.sessionId.value
    }

    sealed interface NavTarget : Parcelable {
        @Parcelize
        data object Root : NavTarget

        @Parcelize
        data object Scan : NavTarget

        @Parcelize
        data object Nodes : NavTarget

        @Parcelize
        data object MyCard : NavTarget

        @Parcelize
        data object LinkCard : NavTarget

        @Parcelize
        data object Peers : NavTarget

        @Parcelize
        data object Security : NavTarget

        @Parcelize
        data class ChannelConversation(val index: Int) : NavTarget

        @Parcelize
        data class DirectConversation(val node: Long) : NavTarget
    }

    private fun open(c: Conversation) = backstack.push(
        when (c) {
            is Conversation.Channel -> NavTarget.ChannelConversation(c.index)
            is Conversation.Direct -> NavTarget.DirectConversation(c.node)
        }
    )

    override fun resolve(navTarget: NavTarget, buildContext: BuildContext): Node = node(buildContext) { modifier ->
        val state = presenter.present()
        when (navTarget) {
            NavTarget.Root -> LoRaRootView(
                state = state,
                onBackClick = ::navigateUp,
                onScanClick = { backstack.push(NavTarget.Scan) },
                onConversationClick = ::open,
                onNodesClick = { backstack.push(NavTarget.Nodes) },
                onMyCardClick = { backstack.push(NavTarget.MyCard) },
                onLinkCardClick = { backstack.push(NavTarget.LinkCard) },
                onPeersClick = { backstack.push(NavTarget.Peers) },
                onSecurityClick = { backstack.push(NavTarget.Security) },
                modifier = modifier,
            )
            NavTarget.Scan -> LoRaScanView(
                state = state,
                onBackClick = { backstack.pop() },
                onRadioSelected = { radio ->
                    manager.connect(radio)
                    backstack.pop()
                },
                modifier = modifier,
            )
            NavTarget.Nodes -> LoRaNodesView(
                state = state,
                onBackClick = { backstack.pop() },
                onNodeClick = { backstack.replace(NavTarget.DirectConversation(it)) },
                modifier = modifier,
            )
            NavTarget.MyCard -> LoRaMyCardView(state = state, onBackClick = { backstack.pop() }, modifier = modifier)
            NavTarget.LinkCard -> LoRaLinkCardView(state = state, onBackClick = { backstack.pop() }, modifier = modifier)
            NavTarget.Peers -> LoRaPeersView(state = state, onBackClick = { backstack.pop() }, modifier = modifier)
            NavTarget.Security -> LoRaSecurityView(onBackClick = { backstack.pop() }, modifier = modifier)
            is NavTarget.ChannelConversation -> LoRaConversationView(
                state = state,
                conversation = Conversation.Channel(navTarget.index),
                onBackClick = { backstack.pop() },
                modifier = modifier,
            )
            is NavTarget.DirectConversation -> LoRaConversationView(
                state = state,
                conversation = Conversation.Direct(navTarget.node),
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
