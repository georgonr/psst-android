/*
 * PSST (R-2612, L2-09): the Android side of scheduled messages — MSC4140 over HTTP (unencrypted rooms only), the
 * encrypted local list (encrypted rooms: the text exists only here until it is sent), the "message is waiting"
 * notification (never with the text) and the WorkManager wake-up that sends due messages in the background.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.schedule

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.binding
import io.element.android.features.psstl2b.api.R
import io.element.android.features.psstl2b.impl.EncryptedTextFile
import io.element.android.features.psstl2b.impl.http.PsstHttp
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.MatrixClientProvider
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.room.psst.PsstCredentials
import io.element.android.libraries.matrix.api.room.psst.PsstCredentialsProvider
import io.element.android.libraries.psstl2b.schedule.DelayedEventInfo
import io.element.android.libraries.psstl2b.schedule.DelayedEventsApi
import io.element.android.libraries.psstl2b.schedule.DelayedEventsClient
import io.element.android.libraries.psstl2b.schedule.DelayedEventsResult
import io.element.android.libraries.psstl2b.schedule.MatrixErrorBody
import io.element.android.libraries.psstl2b.schedule.ScheduleNotifier
import io.element.android.libraries.psstl2b.schedule.ScheduledMessage
import io.element.android.libraries.psstl2b.schedule.ScheduledMessageStore
import io.element.android.libraries.psstl2b.schedule.ScheduledMessagesEngine
import io.element.android.libraries.workmanager.api.di.MetroWorkerFactory
import io.element.android.libraries.workmanager.api.di.WorkerKey
import kotlinx.coroutines.delay
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.TimeUnit

class HttpDelayedEventsClient(private val credentials: () -> PsstCredentials?) : DelayedEventsClient {
    private suspend fun call(method: String, path: String, query: String? = null, body: String? = null): Pair<Int, String?>? {
        val session = credentials() ?: return null
        return runCatching {
            val response = PsstHttp.request(PsstHttp.homeserverUrl(session, path, query), session.accessToken, method, body)
            response.status to response.body
        }.getOrNull()
    }

    override suspend fun isSupported(): Boolean {
        val (status, body) = call("GET", "/_matrix/client/versions") ?: return false
        return status == 200 && DelayedEventsApi.supportsDelayedEvents(body)
    }

    override suspend fun send(roomId: String, body: String, delayMs: Long): DelayedEventsResult<String> {
        val path = DelayedEventsApi.sendPath(roomId, "psst-sched-" + UUID.randomUUID())
        val (status, response) = call("PUT", path, "${DelayedEventsApi.DELAY_QUERY_PARAMETER}=$delayMs", DelayedEventsApi.textContent(body))
            ?: return DelayedEventsResult.Failure
        if (status !in 200..299) return DelayedEventsResult.ServerError(MatrixErrorBody.parse(status, response))
        return DelayedEventsApi.parseDelayId(response)?.let { DelayedEventsResult.Success(it) } ?: DelayedEventsResult.Failure
    }

    override suspend fun list(): DelayedEventsResult<List<DelayedEventInfo>> {
        val all = mutableListOf<DelayedEventInfo>()
        var from: String? = null
        repeat(20) {
            val query = from?.let { "from=" + DelayedEventsApi.queryValue(it) }
            val (status, body) = call("GET", DelayedEventsApi.LIST_PATH, query) ?: return DelayedEventsResult.Failure
            if (status !in 200..299) return DelayedEventsResult.ServerError(MatrixErrorBody.parse(status, body))
            val (events, next) = DelayedEventsApi.parseList(body) ?: return DelayedEventsResult.Failure
            all += events
            if (next == null || next == from) return DelayedEventsResult.Success(all)
            from = next
        }
        return DelayedEventsResult.Success(all)
    }

    override suspend fun update(delayId: String, action: String): DelayedEventsResult<Unit> {
        val (status, body) = call("POST", DelayedEventsApi.updatePath(delayId), body = DelayedEventsApi.updateBody(action))
            ?: return DelayedEventsResult.Failure
        return if (status in 200..299) DelayedEventsResult.Success(Unit) else DelayedEventsResult.ServerError(MatrixErrorBody.parse(status, body))
    }
}

/** One encrypted JSON file for all accounts of this phone (the engine filters by account). */
class EncryptedScheduleStore(context: Context) : ScheduledMessageStore {
    private val file = EncryptedTextFile(context, "scheduled-messages.json")

    override fun load(): List<ScheduledMessage>? = try {
        ScheduledMessage.decodeList(file.read())
    } catch (e: Exception) {
        Timber.e(e, "PSST: scheduled messages unreadable")
        null
    }

    override fun save(messages: List<ScheduledMessage>): Boolean = file.write(ScheduledMessage.encodeList(messages))
}

/**
 * Plans a WorkManager run at the due time + grace; the worker sends due messages (or, if it can't, shows the "message
 * waiting" notification without the text).
 */
class WorkManagerScheduleNotifier(private val context: Context, private val sessionId: SessionId) : ScheduleNotifier {
    override fun schedule(id: String, atMs: Long) {
        // Wake up at the due time (the grace is for the notification, the send itself should happen on time).
        val delay = maxOf(0, atMs - ScheduledMessagesEngine.NOTIFICATION_GRACE_MS - System.currentTimeMillis())
        val request = OneTimeWorkRequestBuilder<ScheduleWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(ScheduleWorker.SESSION_ID to sessionId.value, ScheduleWorker.MESSAGE_ID to id))
            .addTag(ScheduleWorker.TAG)
            .build()
        runCatching { WorkManager.getInstance(context).enqueueUniqueWork("psst-schedule-$id", ExistingWorkPolicy.REPLACE, request) }
            .onFailure { Timber.e(it, "PSST: schedule wake-up not planned") }
    }

    override fun cancel(id: String) {
        runCatching { WorkManager.getInstance(context).cancelUniqueWork("psst-schedule-$id") }
        ScheduleNotifications.cancel(context, id)
    }
}

object ScheduleNotifications {
    private const val CHANNEL = "psst_scheduled_messages"

    fun show(context: Context, id: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.psst_l2_schedule_notification_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pending = launch?.let { PendingIntent.getActivity(context, id.hashCode(), it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(context.getString(R.string.psst_l2_schedule_notification_title))
            .setContentText(context.getString(R.string.psst_l2_schedule_notification_body)) // never the message text
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id.hashCode(), notification) }
    }

    fun cancel(context: Context, id: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(id.hashCode()) }
    }
}

/** Builds the engine of a session (used by the session service and by the background worker). */
object ScheduleEngines {
    fun create(context: Context, client: MatrixClient, credentialsProvider: PsstCredentialsProvider): ScheduledMessagesEngine =
        ScheduledMessagesEngine(
            accountId = client.sessionId.value,
            store = EncryptedScheduleStore(context),
            delayedEvents = HttpDelayedEventsClient { credentialsProvider.credentials(client) },
            notifier = WorkManagerScheduleNotifier(context, client.sessionId),
        ) { roomId, body ->
            // The normal send path: end-to-end encrypted like every message in an encrypted room.
            val room = client.getJoinedRoom(RoomId(roomId)) ?: return@ScheduledMessagesEngine false
            try {
                room.liveTimeline.sendMessage(body = body, htmlBody = null, intentionalMentions = emptyList()).isSuccess
            } finally {
                room.destroy()
            }
        }
}

@AssistedInject
class ScheduleWorker(
    @Assisted params: WorkerParameters,
    @ApplicationContext private val context: Context,
    private val matrixClientProvider: MatrixClientProvider,
    private val credentialsProvider: PsstCredentialsProvider,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val sessionId = inputData.getString(SESSION_ID)?.let(::SessionId) ?: return Result.failure()
        val messageId = inputData.getString(MESSAGE_ID)
        val client = matrixClientProvider.getOrRestore(sessionId).getOrNull()
        if (client == null) {
            messageId?.let { ScheduleNotifications.show(context, it) }
            return Result.success()
        }
        val engine = ScheduleEngines.create(context, client, credentialsProvider)
        val sentBefore = engine.messages.value.sumOf { it.sentCount }
        engine.tick(forceServerSync = true)
        // The message is in the SDK's send queue: give it time to leave before the process may be stopped.
        if (engine.messages.value.sumOf { it.sentCount } != sentBefore || engine.messages.value.none { it.id == messageId }) delay(8_000)
        // Still due (send failed, offline): tell the user, without the text.
        val stillDue = engine.messages.value.firstOrNull { it.id == messageId }
            ?.nextTimeMs(engine.zone())?.let { it <= System.currentTimeMillis() } == true
        if (stillDue && messageId != null) ScheduleNotifications.show(context, messageId) else messageId?.let { ScheduleNotifications.cancel(context, it) }
        return Result.success()
    }

    @ContributesIntoMap(AppScope::class, binding = binding<MetroWorkerFactory.WorkerInstanceFactory<*>>())
    @WorkerKey(ScheduleWorker::class)
    @AssistedFactory
    interface Factory : MetroWorkerFactory.WorkerInstanceFactory<ScheduleWorker>

    companion object {
        const val SESSION_ID = "session_id"
        const val MESSAGE_ID = "message_id"
        const val TAG = "psst-scheduled-messages"
    }
}
