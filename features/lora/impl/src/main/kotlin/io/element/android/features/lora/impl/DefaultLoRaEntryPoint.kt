/*
 * PSST (D99, LORA-CORE): see LoRaEntryPoint.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.lora.impl

import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import io.element.android.features.lora.api.LoRaEntryPoint
import io.element.android.libraries.architecture.createNode

@ContributesBinding(AppScope::class)
class DefaultLoRaEntryPoint : LoRaEntryPoint {
    override fun createNode(parentNode: Node, buildContext: BuildContext): Node =
        parentNode.createNode<LoRaFlowNode>(buildContext)
}
