package app.plak.innertube

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/*
 * Null-tolerant accessors for walking InnerTube responses. Every lookup returns null (or an
 * empty list) when the key is missing or holds a value of another type, so one odd field never
 * throws; the page parsers decide which absences make a response unrecognisable.
 */

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

/** The elements of this array that are objects; an absent array is empty. */
internal fun JsonArray?.objs(): List<JsonObject> = this?.mapNotNull { it as? JsonObject }.orEmpty()

/** The `runs` of a text object such as `title` or `subtitle`; empty for `text: {}` or no object. */
internal fun JsonObject?.runList(): List<JsonObject> = this?.arr("runs").objs()

internal fun List<JsonObject>.joinText(): String = joinToString("") { it.str("text").orEmpty() }

/** All runs of a text object as one trimmed string, or null when that is empty. */
internal fun JsonObject?.text(): String? = runList().joinText().trim().takeIf { it.isNotEmpty() }

internal fun String?.nonBlank(): String? = this?.takeIf { it.isNotBlank() }

/** `navigationEndpoint.browseEndpoint` of a run, row or card. */
internal fun JsonObject.browseEndpoint(): JsonObject? = obj("navigationEndpoint")?.obj("browseEndpoint")
