/*
 * PSST (R-2612, L2-01): JSON helpers shared by the psst L2 codecs (port of PsstJSON in psst-ios PsstRooms/EventTypes.swift).
 *
 * Output is compact JSON with keys sorted recursively, like Swift's JSONSerialization with `.sortedKeys`
 * (+ `.withoutEscapingSlashes` in PsstRooms). Where iOS used `.sortedKeys` only (PsstOrganize, checklists) Swift writes
 * "/" as "\/"; kotlinx never escapes "/" — semantically identical JSON, every reader accepts both.
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 */
package io.element.android.libraries.psstl2a

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

object PsstJson {
    private val json = Json { ignoreUnknownKeys = true }

    /** The JSON object in [json], null when it is missing, not JSON or not an object. */
    fun obj(json: String?): JsonObject? {
        json ?: return null
        return try {
            this.json.parseToJsonElement(json) as? JsonObject
        } catch (e: IllegalArgumentException) {
            // kotlinx SerializationException (malformed JSON) is an IllegalArgumentException
            null
        }
    }

    /** Compact JSON with recursively sorted keys (stable output, easy to test). */
    fun string(obj: JsonObject): String = sorted(obj).toString()

    fun sorted(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.keys.sorted().associateWith { sorted(element.getValue(it)) })
        is JsonArray -> JsonArray(element.map { sorted(it) })
        else -> element
    }

    /**
     * The `content` of a full event JSON (as found in the timeline debug info), or the object itself when it already
     * is a content (no `content` key).
     */
    fun contentOfEvent(json: String?): JsonObject? {
        val event = obj(json) ?: return null
        return event["content"] as? JsonObject ?: event
    }

    /** A JSON boolean, or a number (NSNumber semantics: non-zero = true). Strings are not booleans. */
    fun bool(value: JsonElement?): Boolean? {
        val primitive = value as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        primitive.booleanOrNull?.let { return it }
        return primitive.doubleOrNull?.let { it != 0.0 }
    }

    /** A JSON number (truncated) or boolean (1 / 0), like NSNumber.intValue. */
    fun int(value: JsonElement?): Int? = long(value)?.toInt()

    fun long(value: JsonElement?): Long? {
        val primitive = value as? JsonPrimitive ?: return null
        if (primitive.isString) return null
        primitive.booleanOrNull?.let { return if (it) 1 else 0 }
        primitive.longOrNull?.let { return it }
        return primitive.doubleOrNull?.toLong()
    }

    /** A JSON string, null otherwise. */
    fun str(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Swift `as? [String]`: all elements strings, otherwise null. */
    fun stringArray(value: JsonElement?): List<String>? {
        val array = value as? JsonArray ?: return null
        val strings = array.map { str(it) ?: return null }
        return strings
    }

    /** Swift `as? [Any]` + compactMap { as? String }: the string elements, non-strings dropped. */
    fun stringsIn(value: JsonElement?): List<String> = (value as? JsonArray)?.mapNotNull { str(it) }.orEmpty()
}

/** Code point aware helpers (Swift counts Characters; code points at least never split an emoji's surrogate pair). */
internal fun String.codePointLength(): Int = codePointCount(0, length)

internal fun String.prefixCodePoints(limit: Int): String =
    if (codePointLength() <= limit) this else substring(0, offsetByCodePoints(0, limit))

/** Swift `.whitespaces` trimming (spaces and tabs, not newlines). */
internal fun String.trimSpaces(): String = trim { it == ' ' || it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }

private val newlines = Regex("\r\n|[\n\r\u000B\u000C\u0085\u2028\u2029]")

/** Swift `split(whereSeparator: \.isNewline)` (empty pieces dropped) joined by spaces. */
internal fun String.singleLineDroppingEmpty(): String = split(newlines).filter { it.isNotEmpty() }.joinToString(" ")

/** Swift `components(separatedBy: .newlines)` (empty pieces kept) joined by spaces. */
internal fun String.singleLineKeepingEmpty(): String = split(newlines).joinToString(" ")
