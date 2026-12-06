package com.mf.minecraftlauncher.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Thrown when downloaded metadata is not what the launcher expects. The message is meant to be shown to the user. */
class MetadataException(message: String) : Exception(message)

/** Parses [text] as one JSON object. Anything else (arrays, scalars, broken text) is a [MetadataException]. */
fun parseJsonObject(text: String): JsonObject {
    val element = try {
        JsonParser.parseString(text)
    } catch (error: Exception) {
        throw MetadataException("The data is not valid JSON (${error.message ?: error.javaClass.simpleName})")
    }
    if (!element.isJsonObject) throw MetadataException("The data is not a JSON object")
    return element.asJsonObject
}

internal fun JsonObject.string(name: String): String? {
    val element = get(name) ?: return null
    return if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString else null
}

internal fun JsonObject.obj(name: String): JsonObject? {
    val element = get(name) ?: return null
    return if (element.isJsonObject) element.asJsonObject else null
}

internal fun JsonObject.array(name: String): JsonArray? {
    val element = get(name) ?: return null
    return if (element.isJsonArray) element.asJsonArray else null
}

internal fun JsonObject.long(name: String): Long? {
    val element = get(name) ?: return null
    return if (element.isJsonPrimitive && element.asJsonPrimitive.isNumber) element.asLong else null
}

internal fun JsonObject.bool(name: String): Boolean? {
    val element = get(name) ?: return null
    return if (element.isJsonPrimitive && element.asJsonPrimitive.isBoolean) element.asBoolean else null
}
