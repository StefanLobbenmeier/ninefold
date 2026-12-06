package de.ninefold

import java.io.File
import kotlinx.serialization.json.*

fun main(args: Array<String>) {
    val directory = File(args[0])
    val manifest = File(args[1])
    val paths = Json.parseToJsonElement(manifest.readText()).jsonArray
    val results = buildJsonObject {
        for (item in paths) {
            val path = item.jsonPrimitive.content
            val result = try {
                val puzzle = parseSudokuPadPayload(directory.resolve(path).readText())
                buildJsonObject {
                    put("rules", buildJsonArray { puzzle.catalogRules().forEach { add(it.name) } })
                }
            } catch (error: Exception) {
                buildJsonObject { put("error", error.message.orEmpty().take(200)) }
            }
            put(path, result)
        }
    }
    manifest.writeText(results.toString())
}
