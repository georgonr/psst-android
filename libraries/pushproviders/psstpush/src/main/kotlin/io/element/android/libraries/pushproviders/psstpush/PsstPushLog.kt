/*
 * PSST (A-PUSH): every received push, stream connect / disconnect and walkie-talkie wake is logged with the tag
 * "PsstPush" straight to logcat (`adb logcat -s PsstPush`), also in release builds. Never message content or
 * secrets: topics are shortened to their first characters.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.pushproviders.psstpush

import android.util.Log
import timber.log.Timber

object PsstPushLog {
    const val TAG = "PsstPush"

    fun i(message: String) {
        Log.i(TAG, message)
        Timber.tag(TAG).i(message)
    }

    fun w(message: String, throwable: Throwable? = null) {
        val text = if (throwable != null) "$message: ${throwable::class.simpleName} ${throwable.message.orEmpty()}" else message
        Log.w(TAG, text)
        Timber.tag(TAG).w(text)
    }

    fun shortTopic(topic: String) = topic.take(6) + "…"
}
