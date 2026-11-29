/*
 * PSST (R-2612, L2-14): the on-device index of decrypted messages — a SQLCipher database (AES-256, random key kept
 * encrypted with the Android Keystore, as the app's other databases), in the app's private storage, excluded from
 * backups (no-backup directory), never uploaded. Matching rules = libraries/psstl2b SearchQueryBuilder / TextNormalizer
 * (diacritics-insensitive word prefixes, every word required).
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.features.psstl2b.impl.search

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import io.element.android.features.psstl2b.impl.EncryptedTextFile
import io.element.android.libraries.androidutils.crypto.ClientSecret
import io.element.android.libraries.psstl2b.search.IndexedMessage
import io.element.android.libraries.psstl2b.search.IndexedMessageKind
import io.element.android.libraries.psstl2b.search.MessageSearchStore
import io.element.android.libraries.psstl2b.search.SearchFilter
import io.element.android.libraries.psstl2b.search.SearchHit
import io.element.android.libraries.psstl2b.search.SearchQueryBuilder
import io.element.android.libraries.psstl2b.search.TextNormalizer
import io.element.encrypteddb.passphrase.RandomDatabaseSecretProvider
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import timber.log.Timber
import java.io.File

class SqlCipherMessageSearchStore private constructor(private val db: SupportSQLiteDatabase) : MessageSearchStore {
    companion object {
        private const val VERSION = 1

        init {
            System.loadLibrary("sqlcipher")
        }

        /** The index of an account, or null when it can't be opened (the app then simply doesn't index). */
        fun open(context: Context, userId: String): SqlCipherMessageSearchStore? = runCatching {
            val directory = File(context.noBackupFilesDir, "psst-l2").apply { mkdirs() }
            val name = "search-${EncryptedTextFile.accountStem(userId)}"
            val keyFile = File(directory, "$name.key")
            val key = when (val secret = RandomDatabaseSecretProvider(context, keyFile).getSecret()) {
                is ClientSecret.RawKey -> secret.formattedAsString().toByteArray()
                is ClientSecret.Passphrase -> secret.formattedAsString().hexToByteArray()
            }
            val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(File(directory, "$name.db").absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(VERSION) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """CREATE TABLE IF NOT EXISTS messages (
                                event_id TEXT PRIMARY KEY NOT NULL, room_id TEXT NOT NULL, room_name TEXT NOT NULL,
                                sender_id TEXT NOT NULL, sender_name TEXT NOT NULL, ts INTEGER NOT NULL, kind TEXT NOT NULL,
                                body TEXT NOT NULL, has_link INTEGER NOT NULL, norm TEXT NOT NULL)"""
                        )
                        db.execSQL("CREATE INDEX IF NOT EXISTS messages_room ON messages(room_id, ts)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS messages_ts ON messages(ts)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS messages_sender ON messages(sender_id)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
            SqlCipherMessageSearchStore(SupportOpenHelperFactory(key).create(configuration).writableDatabase)
        }.onFailure { Timber.e(it, "PSST: search index not opened") }.getOrNull()
    }

    @Synchronized
    override fun upsert(messages: List<IndexedMessage>) {
        if (messages.isEmpty()) return
        db.beginTransaction()
        try {
            for (m in messages) {
                val values = ContentValues().apply {
                    put("event_id", m.eventId)
                    put("room_id", m.roomId)
                    put("room_name", m.roomName)
                    put("sender_id", m.senderId)
                    put("sender_name", m.senderName)
                    put("ts", m.timestampMs)
                    put("kind", m.kind.raw)
                    put("body", m.body)
                    put("has_link", if (m.hasLink) 1 else 0)
                    put("norm", TextNormalizer.indexColumn(m.body))
                }
                db.insert("messages", CONFLICT_REPLACE, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    override fun remove(eventIds: List<String>) {
        for (id in eventIds) db.delete("messages", "event_id = ?", arrayOf(id))
    }

    @Synchronized
    override fun removeRoom(roomId: String) {
        db.delete("messages", "room_id = ?", arrayOf(roomId))
    }

    @Synchronized
    override fun removeRoom(roomId: String, upToMs: Long) {
        db.delete("messages", "room_id = ? AND ts <= ?", arrayOf<Any>(roomId, upToMs))
    }

    @Synchronized
    override fun wipe() {
        db.execSQL("DELETE FROM messages")
        runCatching { db.execSQL("VACUUM") }
    }

    @Synchronized
    override fun search(query: String, filter: SearchFilter, limit: Int, offset: Int): List<SearchHit> {
        val sql = SearchQueryBuilder.build(query, filter, limit, offset) ?: return emptyList()
        val hits = mutableListOf<SearchHit>()
        db.query(sql.sql, sql.args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val message = IndexedMessage(
                    eventId = c.getString(0), roomId = c.getString(1), roomName = c.getString(2), senderId = c.getString(3),
                    senderName = c.getString(4), timestampMs = c.getLong(5), kind = IndexedMessageKind.of(c.getString(6)), body = c.getString(7),
                )
                hits += SearchHit(message, TextNormalizer.snippet(message.body, query))
            }
        }
        return hits
    }

    @Synchronized
    override fun rooms(): List<Pair<String, String>> = pairs("SELECT room_id, room_name FROM messages GROUP BY room_id ORDER BY MAX(ts) DESC", emptyArray())

    @Synchronized
    override fun senders(roomId: String?): List<Pair<String, String>> = if (roomId != null) {
        pairs("SELECT sender_id, sender_name FROM messages WHERE room_id = ? GROUP BY sender_id ORDER BY sender_name COLLATE NOCASE", arrayOf(roomId))
    } else {
        pairs("SELECT sender_id, sender_name FROM messages GROUP BY sender_id ORDER BY sender_name COLLATE NOCASE", emptyArray())
    }

    @Synchronized
    override fun count(): Int = db.query("SELECT COUNT(*) FROM messages").use { if (it.moveToFirst()) it.getInt(0) else 0 }

    @Synchronized
    override fun contains(eventId: String): Boolean = db.query("SELECT 1 FROM messages WHERE event_id = ?", arrayOf(eventId)).use { it.moveToFirst() }

    private fun pairs(sql: String, args: Array<Any>): List<Pair<String, String>> = db.query(sql, args).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
    }
}
