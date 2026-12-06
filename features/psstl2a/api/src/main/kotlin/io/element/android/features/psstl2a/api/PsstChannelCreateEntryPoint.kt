/*
 * PSST (R-2612, L2-02): "New channel" — channel room + linked discussion room.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.api

import com.bumble.appyx.core.modality.BuildContext
import com.bumble.appyx.core.node.Node
import com.bumble.appyx.core.plugin.Plugin
import io.element.android.libraries.architecture.FeatureEntryPoint
import io.element.android.libraries.architecture.NodeInputs
import io.element.android.libraries.matrix.api.core.RoomId

interface PsstChannelCreateEntryPoint : FeatureEntryPoint {
    interface Callback : Plugin {
        fun onChannelCreated(roomId: RoomId)
        fun onCancel()
    }

    /** PSST (R-2701): [communitySpaceId] creates the channel in a community (a private channel is then for its members). */
    fun createNode(parentNode: Node, buildContext: BuildContext, callback: Callback, communitySpaceId: RoomId? = null): Node

    /** PSST (R-2701): the community the channel is created in. */
    data class Inputs(val communitySpaceId: RoomId?) : NodeInputs
}
