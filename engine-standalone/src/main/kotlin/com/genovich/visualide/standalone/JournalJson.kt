package com.genovich.visualide.standalone

import com.genovich.visualide.run.Journal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Reads a `visual-ide.journal` v1 file (`docs/record-replay.md`) into a [Journal]. */
object JournalJson {

    class Invalid(message: String) : IllegalArgumentException(message)

    fun read(text: String): Journal {
        val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrElse { throw Invalid("not a JSON object: ${it.message}") }
        val format = root.string("format")
        if (format != Journal.FORMAT) throw Invalid("not a journal: format is ${format ?: "missing"}, expected ${Journal.FORMAT}")
        val version = root.string("version")?.toIntOrNull()
        if (version != Journal.VERSION) throw Invalid("journal version $version, this engine reads ${Journal.VERSION}")
        return Journal(
            definition = root.string("definition") ?: throw Invalid("journal has no definition"),
            input = root.value("input"),
            output = root.value("output"),
            calls = (root["calls"] as? JsonArray ?: throw Invalid("journal has no calls")).mapIndexed { i, element ->
                val call = element as? JsonObject ?: throw Invalid("call #$i is not an object")
                Journal.Call(
                    port = call.string("port") ?: throw Invalid("call #$i has no port"),
                    input = call.value("input") ?: throw Invalid("call #$i has no input"),
                    output = call.value("output"),
                    error = call.string("error"),
                )
            },
        )
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

    private fun JsonObject.value(key: String): Journal.Value? {
        val value = this[key] as? JsonObject ?: return null
        return Journal.Value(
            type = value.string("type"),
            text = value.string("text") ?: "null",
            supertypes = (value["supertypes"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty(),
            kotlin = value.string("kotlin"),
        )
    }
}
