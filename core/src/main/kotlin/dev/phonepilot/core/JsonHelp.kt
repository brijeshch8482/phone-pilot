package dev.phonepilot.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun parseObject(line: String) = try { Json.parseToJsonElement(line) as? JsonObject } catch (_: IllegalArgumentException) { null }

internal fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.child(name: String) = this[name] as? JsonObject
internal fun JsonObject.list(name: String) = (this[name] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
internal fun JsonObject.texts(name: String) = (this[name] as? JsonArray)?.filterIsInstance<JsonPrimitive>()?.map { it.content }.orEmpty()
