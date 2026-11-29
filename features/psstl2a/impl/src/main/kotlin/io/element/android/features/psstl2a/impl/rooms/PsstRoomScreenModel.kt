/*
 * PSST (R-2612, L2-02 … L2-05): what the messages screen of one room knows about channels, discussion rooms and topic
 * tabs (port of iOS PsstRoomsScreenSession, PsstChannelFeed and PsstTopicsViewModel). The SDK side is behind
 * [PsstRoomBackend] (tested with a fake).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2a.impl.rooms

import io.element.android.libraries.matrix.api.core.EventId
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.permalink.PsstPermalinks
import io.element.android.libraries.psstl2a.PsstChannelAnchor
import io.element.android.libraries.psstl2a.PsstChannelDiscussionState
import io.element.android.libraries.psstl2a.PsstChannelEvents
import io.element.android.libraries.psstl2a.PsstChannelMerge
import io.element.android.libraries.psstl2a.PsstChannelPostSummary
import io.element.android.libraries.psstl2a.PsstChannelState
import io.element.android.libraries.psstl2a.PsstJson
import io.element.android.libraries.psstl2a.PsstReactionCount
import io.element.android.libraries.psstl2a.PsstRoomsEventType
import io.element.android.libraries.psstl2a.PsstRoomsText
import io.element.android.libraries.psstl2a.PsstTopic
import io.element.android.libraries.psstl2a.PsstTopicCodec
import io.element.android.libraries.psstl2a.PsstTopicMerge
import io.element.android.libraries.psstl2a.PsstTopicObservation
import io.element.android.libraries.psstl2a.PsstTopicsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A message of a timeline, reduced to what channels and topics need. */
data class PsstTimelineMessage(
    val eventId: String,
    val senderId: String,
    val timestamp: Long,
    val body: String,
    val originalJson: () -> String?,
    val latestEditJson: () -> String?,
    val replyCount: Int,
    val latestReplyAt: Long?,
    val reactions: List<PsstReactionCount>,
)

interface PsstRoomBackend {
    val roomId: RoomId
    val ownUserId: String
    fun stateFlow(roomId: RoomId, eventType: String): Flow<String?>
    suspend fun sendMessage(roomId: RoomId, contentJson: String): Result<EventId>
    suspend fun sendState(roomId: RoomId, eventType: String, contentJson: String): Result<Unit>

    /** Joins the room if needed; true when the user is a member now. */
    suspend fun ensureJoined(roomId: RoomId, via: List<String>): Boolean

    /** The messages of a room's live timeline (loads some history). */
    fun messages(roomId: RoomId): Flow<List<PsstTimelineMessage>>
}

sealed interface PsstRoomKind {
    data object Plain : PsstRoomKind
    data class Channel(val state: PsstChannelState) : PsstRoomKind
    data class Discussion(val state: PsstChannelDiscussionState) : PsstRoomKind
    data class Group(val topics: PsstTopicsState) : PsstRoomKind
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class PsstRoomScreenModel(
    private val scope: CoroutineScope,
    private val backend: PsstRoomBackend,
    private val topicsStore: PsstTopicsStore,
    /** "💬 Comments on a post in %1$s: “%2$s”\n%3$s" localized. */
    private val anchorBody: (channelName: String, excerpt: String, link: String) -> String,
    private val debounceMs: Long = 200,
) {
    private val roomId get() = backend.roomId

    private val _kind = MutableStateFlow<PsstRoomKind>(PsstRoomKind.Plain)
    val kind: StateFlow<PsstRoomKind> = _kind.asStateFlow()

    private val _topics = MutableStateFlow(topicsStore.topics(roomId.value))
    val topics: StateFlow<List<PsstTopic>> = _topics.asStateFlow()

    private val _summaries = MutableStateFlow<Map<String, PsstChannelPostSummary>>(emptyMap())
    val summaries: StateFlow<Map<String, PsstChannelPostSummary>> = _summaries.asStateFlow()

    private var topicsJob: Job? = null
    private var discussionJob: Job? = null
    private var discussionRoomId: String? = null
    private var lastObserved: List<PsstTopicObservation> = emptyList()

    fun start() {
        scope.launch {
            combine(
                backend.stateFlow(roomId, PsstRoomsEventType.CHANNEL),
                backend.stateFlow(roomId, PsstRoomsEventType.CHANNEL_DISCUSSION),
                backend.stateFlow(roomId, PsstRoomsEventType.TOPICS),
            ) { channel, discussion, topics ->
                PsstChannelState.fromJson(channel)?.let { PsstRoomKind.Channel(it) }
                    ?: PsstChannelDiscussionState.fromJson(discussion)?.let { PsstRoomKind.Discussion(it) }
                    ?: PsstRoomKind.Group(PsstTopicsState.fromJson(topics))
            }.distinctUntilChanged().collect(::apply)
        }
    }

    private fun apply(kind: PsstRoomKind) {
        _kind.value = kind
        if (kind is PsstRoomKind.Group && kind.topics.enabled) {
            if (topicsJob == null) topicsJob = scope.launch { observeTopics() }
            recomputeTopics()
        } else {
            topicsJob?.cancel()
            topicsJob = null
        }
        val discussion = (kind as? PsstRoomKind.Channel)?.state?.discussionRoomID
        if (discussion != discussionRoomId) {
            discussionJob?.cancel()
            discussionRoomId = discussion
            discussionJob = discussion?.let { id ->
                val via = (kind as PsstRoomKind.Channel).state.via
                scope.launch { observeDiscussion(RoomId(id), via) }
            }
        }
    }

    // region Topics

    val topicsState: PsstTopicsState get() = (kind.value as? PsstRoomKind.Group)?.topics ?: PsstTopicsState(enabled = false)

    private suspend fun observeTopics() {
        backend.messages(roomId).debounce(debounceMs).collect { messages ->
            lastObserved = messages.mapNotNull { message ->
                if (!message.body.startsWith(PsstTopicCodec.OPEN_PREFIX) && !message.body.startsWith(PsstTopicCodec.CLOSED_PREFIX)) {
                    return@mapNotNull null
                }
                PsstTopicObservation.parse(
                    rootEventID = message.eventId,
                    senderID = message.senderId,
                    timestamp = message.timestamp,
                    originalEventJSON = message.originalJson(),
                    latestEditEventJSON = message.latestEditJson(),
                    replyCount = message.replyCount,
                    latestReplyAt = message.latestReplyAt,
                )
            }
            recomputeTopics()
        }
    }

    private fun recomputeTopics() {
        val merged = PsstTopicMerge.merge(topicsStore.topics(roomId.value), lastObserved, topicsState)
        topicsStore.store(roomId.value, merged)
        _topics.value = merged
    }

    fun canRename(topic: PsstTopic) = topic.senderID == backend.ownUserId

    fun canToggleClosed(topic: PsstTopic, canManage: Boolean): Boolean =
        if (topic.closedByAdmin) canManage else canRename(topic) || canManage

    suspend fun createTopic(title: String): Result<EventId> {
        val normalized = PsstTopicCodec.normalizedTitle(title)
        if (normalized.isEmpty()) return Result.failure(IllegalArgumentException("empty title"))
        return backend.sendMessage(roomId, PsstJson.string(PsstTopicCodec.rootContent(normalized))).onSuccess { eventId ->
            val topic = PsstTopic(rootEventID = eventId.value, title = normalized, senderID = backend.ownUserId, createdAt = System.currentTimeMillis())
            topicsStore.store(roomId.value, topicsStore.topics(roomId.value) + topic)
            recomputeTopics()
        }
    }

    suspend fun renameTopic(topic: PsstTopic, title: String): Result<Unit> {
        val normalized = PsstTopicCodec.normalizedTitle(title)
        if (normalized.isEmpty()) return Result.failure(IllegalArgumentException("empty title"))
        return backend.sendMessage(roomId, PsstJson.string(PsstTopicCodec.editContent(topic.rootEventID, normalized, topic.closedByAuthor))).map { }
    }

    /** The author closes by editing the root; an admin by listing the root in the topics state. */
    suspend fun setClosed(topic: PsstTopic, closed: Boolean, canManage: Boolean): Result<Unit> = when {
        topic.senderID == backend.ownUserId && !topic.closedByAdmin ->
            backend.sendMessage(roomId, PsstJson.string(PsstTopicCodec.editContent(topic.rootEventID, topic.title, closed))).map { }
        canManage -> {
            val newState = topicsState.settingClosed(closed, topic.rootEventID)
            backend.sendState(roomId, PsstRoomsEventType.TOPICS, newState.json)
        }
        else -> Result.failure(IllegalStateException("not allowed"))
    }

    suspend fun setTopicsEnabled(enabled: Boolean): Result<Unit> =
        backend.sendState(roomId, PsstRoomsEventType.TOPICS, topicsState.copy(enabled = enabled).json)

    // endregion

    // region Channel

    private suspend fun observeDiscussion(discussion: RoomId, via: List<String>) {
        if (!backend.ensureJoined(discussion, via)) return
        backend.messages(discussion).debounce(debounceMs).collect { messages ->
            val anchors = messages.mapNotNull { message ->
                if (!message.body.startsWith("💬")) return@mapNotNull null
                PsstChannelAnchor.parse(
                    eventID = message.eventId,
                    eventJSON = message.originalJson(),
                    timestamp = message.timestamp,
                    replyCount = message.replyCount,
                    reactions = message.reactions,
                )
            }
            val merged = PsstChannelMerge.summaries(anchors, roomId.value)
            // Keep anchors created here that the timeline has not delivered yet.
            _summaries.value = _summaries.value.filterValues { it.anchorEventID != null } + merged
        }
    }

    fun summary(postEventId: String): PsstChannelPostSummary = _summaries.value[postEventId] ?: PsstChannelPostSummary.empty

    /**
     * The anchor of a channel post in the discussion room — sent (by the first commenter) when there is none yet.
     * Returns the discussion room and the anchor to open as a thread.
     */
    suspend fun anchorFor(postEventId: String, postBody: String, channelName: String): Pair<RoomId, EventId>? {
        val channel = (kind.value as? PsstRoomKind.Channel)?.state ?: return null
        val discussion = channel.discussionRoomID?.let(::RoomId) ?: return null
        _summaries.value[postEventId]?.anchorEventID?.let { return discussion to EventId(it) }
        if (!backend.ensureJoined(discussion, channel.via)) return null
        _summaries.value[postEventId]?.anchorEventID?.let { return discussion to EventId(it) }
        val via = channel.via.ifEmpty { listOfNotNull(PsstRoomsText.serverName(backend.ownUserId)) }
        val link = PsstPermalinks.event(roomId.value, postEventId, via)
        val body = anchorBody(channelName, PsstRoomsText.excerpt(postBody), link)
        val content: JsonObject = PsstChannelEvents.anchorContent(postEventId, roomId.value, body)
        val eventId = backend.sendMessage(discussion, PsstJson.string(content)).getOrNull() ?: return null
        _summaries.value += postEventId to summary(postEventId).copy(anchorEventID = eventId.value)
        return discussion to eventId
    }

    // endregion
}

/** Adds the thread relation to a message content sent inside a thread (checklists in topics). */
fun JsonObject.inThread(rootEventId: String?): JsonObject {
    if (rootEventId == null) return this
    return JsonObject(
        this + ("m.relates_to" to buildJsonObject {
            put("rel_type", "m.thread")
            put("event_id", rootEventId)
            put("is_falling_back", true)
            put("m.in_reply_to", buildJsonObject { put("event_id", rootEventId) })
        })
    )
}
