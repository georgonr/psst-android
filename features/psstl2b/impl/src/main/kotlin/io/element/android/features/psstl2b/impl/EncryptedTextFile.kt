/*
 * PSST (R-2612): small text files encrypted at rest (AES-256-GCM streaming AEAD, key in the Android Keystore — the
 * libraries/encrypted-db EncryptedFile), in the app's private no-backup directory: the local copy of the custom names
 * (L2-19) and the scheduled messages, whose text in encrypted rooms exists only here (L2-09).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl

import android.content.Context
import io.element.encrypteddb.crypto.EncryptedFile
import timber.log.Timber
import java.io.File
import java.security.MessageDigest

class EncryptedTextFile(private val context: Context, name: String) {
    val file: File = File(File(context.noBackupFilesDir, "psst-l2"), name)

    /** null = no file yet; throws when the file exists but can't be decrypted (the caller must then not overwrite it). */
    @Synchronized
    fun read(): String? {
        if (!file.exists()) return null
        return EncryptedFile(context, file).openFileInput().use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Synchronized
    fun write(text: String): Boolean = runCatching {
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()
        EncryptedFile(context, file).openFileOutput().use { it.write(text.toByteArray(Charsets.UTF_8)) }
        true
    }.onFailure { Timber.e(it, "PSST: encrypted file not written") }.getOrDefault(false)

    @Synchronized
    fun delete() {
        file.delete()
    }

    companion object {
        /** A stable, non-identifying file stem for an account (the Matrix ID itself never appears in file names). */
        fun accountStem(userId: String): String =
            MessageDigest.getInstance("SHA-256").digest(userId.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}
