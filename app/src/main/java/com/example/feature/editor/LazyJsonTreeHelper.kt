package com.example.feature.editor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class JsonTreeRow(
    val path: String,
    val keyLabel: String,
    val depth: Int,
    val isContainer: Boolean,
    val childCount: Int,
    val valuePreview: String,
    val rawScalar: String?
)

object LazyJsonTreeHelper {

    fun parseRoot(rawJson: String): Result<JsonElement> = runCatching {
        Json.parseToJsonElement(rawJson)
    }

    /**
     * Flattens only expanded container nodes so even huge JSON trees render smoothly inside LazyColumn.
     */
    fun flattenVisible(
        element: JsonElement,
        expandedPaths: Set<String>,
        searchQuery: String = "",
        maxRows: Int = 600
    ): List<JsonTreeRow> {
        val out = ArrayList<JsonTreeRow>(128)
        val q = searchQuery.trim()

        fun walk(el: JsonElement, path: String, keyLabel: String, depth: Int) {
            if (out.size >= maxRows) return
            when (el) {
                is JsonObject -> {
                    val row = JsonTreeRow(
                        path = path,
                        keyLabel = keyLabel,
                        depth = depth,
                        isContainer = true,
                        childCount = el.size,
                        valuePreview = "{${el.size} keys}",
                        rawScalar = null
                    )
                    if (q.isBlank() || keyLabel.contains(q, true) || path.contains(q, true)) {
                        out += row
                    }
                    if (path in expandedPaths || q.isNotBlank()) {
                        el.entries.forEach { (k, v) ->
                            walk(v, "$path.$k", k, depth + 1)
                        }
                    }
                }
                is JsonArray -> {
                    val row = JsonTreeRow(
                        path = path,
                        keyLabel = keyLabel,
                        depth = depth,
                        isContainer = true,
                        childCount = el.size,
                        valuePreview = "[${el.size} items]",
                        rawScalar = null
                    )
                    if (q.isBlank() || keyLabel.contains(q, true) || path.contains(q, true)) {
                        out += row
                    }
                    if (path in expandedPaths || q.isNotBlank()) {
                        el.forEachIndexed { idx, v ->
                            walk(v, "$path[$idx]", "[$idx]", depth + 1)
                        }
                    }
                }
                is JsonPrimitive -> {
                    val scalar = if (el.isString) "\"${el.content}\"" else el.content
                    if (q.isBlank() || keyLabel.contains(q, true) || scalar.contains(q, true)) {
                        out += JsonTreeRow(
                            path = path,
                            keyLabel = keyLabel,
                            depth = depth,
                            isContainer = false,
                            childCount = 0,
                            valuePreview = scalar.take(80),
                            rawScalar = el.content
                        )
                    }
                }
                JsonNull -> {
                    if (q.isBlank() || keyLabel.contains(q, true)) {
                        out += JsonTreeRow(path, keyLabel, depth, false, 0, "null", "null")
                    }
                }
            }
        }

        walk(element, "$", "root", 0)
        return out
    }
}
