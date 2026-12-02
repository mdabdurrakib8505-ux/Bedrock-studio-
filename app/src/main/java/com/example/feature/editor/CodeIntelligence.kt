package com.example.feature.editor

import com.example.core.model.AddonProject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class FoldRegion(val startLine: Int, val endLine: Int, val label: String)
data class SearchMatch(val filePath: String, val line: Int, val preview: String, val range: IntRange)

@Singleton
class CodeIntelligence @Inject constructor() {

    private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }

    fun formatJson(raw: String): Result<String> = runCatching {
        val el = Json.parseToJsonElement(raw)
        prettyJson.encodeToString(JsonElement.serializer(), el) + "\n"
    }

    fun formatJavaScript(raw: String): String {
        val sb = StringBuilder()
        var indent = 0
        raw.lines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                sb.append('\n')
                return@forEach
            }
            if (trimmed.startsWith("}") || trimmed.startsWith("]") || trimmed.startsWith(")")) {
                indent = (indent - 1).coerceAtLeast(0)
            }
            sb.append("  ".repeat(indent)).append(trimmed).append('\n')
            val openBraces = trimmed.count { it == '{' } - trimmed.count { it == '}' }
            if (openBraces > 0) indent += openBraces
        }
        return sb.toString()
    }

    fun findFoldRegions(text: String): List<FoldRegion> {
        val regions = mutableListOf<FoldRegion>()
        val stack = ArrayDeque<Pair<Int, String>>()
        text.lines().forEachIndexed { idx, line ->
            val lineNum = idx + 1
            if (line.contains('{')) {
                val label = line.trim().take(36)
                stack.addLast(lineNum to label)
            }
            if (line.contains('}') && stack.isNotEmpty()) {
                val (start, label) = stack.removeLast()
                if (lineNum > start + 1) {
                    regions += FoldRegion(start, lineNum, label)
                }
            }
        }
        return regions.sortedBy { it.startLine }
    }

    fun findMatchingBracket(text: String, cursor: Int): Pair<Int, Int>? {
        if (text.isEmpty()) return null
        val idx = (cursor - 1).coerceIn(0, text.lastIndex)
        val ch = text[idx]
        val pairs = mapOf('{' to '}', '[' to ']', '(' to ')', '}' to '{', ']' to '[', ')' to '(')
        val match = pairs[ch] ?: return null
        val forward = ch == '{' || ch == '[' || ch == '('
        var depth = 0
        var i = idx
        while (i in text.indices) {
            when (text[i]) {
                ch -> depth++
                match -> {
                    depth--
                    if (depth == 0) return idx to i
                }
            }
            i += if (forward) 1 else -1
        }
        return null
    }

    fun collectProjectIdentifiers(project: AddonProject): List<String> {
        val root = File(project.rootPath)
        if (!root.exists()) return emptyList()
        val ids = linkedSetOf<String>()
        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.extension.equals("json", true) }
            .forEach { file ->
                runCatching {
                    val text = file.readText()
                    Regex("\"(?:identifier|typeId)\"\\s*:\\s*\"([a-zA-Z0-9_.:-]+)\"").findAll(text).forEach {
                        ids += it.groupValues[1]
                    }
                    val obj = Json.parseToJsonElement(text).jsonObject
                    obj["minecraft:entity"]?.jsonObject?.get("description")?.jsonObject?.get("identifier")?.jsonPrimitive?.content?.let(ids::add)
                }
            }
        return ids.toList()
    }

    fun suggestionsForPrefix(prefix: String, project: AddonProject?): List<String> {
        if (prefix.length < 2) return emptyList()
        val projectIds = project?.let { collectProjectIdentifiers(it) } ?: emptyList()
        return (projectIds + BedrockDocsCatalog.autocompleteKeywords)
            .distinct()
            .filter { it.contains(prefix, ignoreCase = true) }
            .take(10)
    }

    fun searchInProject(
        project: AddonProject,
        query: String,
        useRegex: Boolean = false
    ): List<SearchMatch> {
        if (query.isBlank()) return emptyList()
        val root = File(project.rootPath)
        val regex = if (useRegex) runCatching { Regex(query) }.getOrNull() ?: return emptyList() else null
        val matches = mutableListOf<SearchMatch>()

        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && isTextFile(it.name) }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace('\\', '/')
                file.readLines().forEachIndexed { idx, line ->
                    val found = if (regex != null) {
                        regex.find(line)?.range
                    } else {
                        val pos = line.indexOf(query, ignoreCase = true)
                        if (pos >= 0) pos until (pos + query.length) else null
                    }
                    if (found != null) {
                        matches += SearchMatch(rel, idx + 1, line.trim().take(120), found)
                    }
                }
            }
        return matches.take(200)
    }

    fun replaceAcrossProject(
        project: AddonProject,
        query: String,
        replacement: String,
        useRegex: Boolean = false
    ): Int {
        if (query.isEmpty()) return 0
        val root = File(project.rootPath)
        val regex = if (useRegex) runCatching { Regex(query) }.getOrNull() ?: return 0 else null
        var filesChanged = 0

        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && isTextFile(it.name) }
            .forEach { file ->
                val content = file.readText()
                val updated = if (regex != null) {
                    content.replace(regex, replacement)
                } else {
                    content.replace(query, replacement)
                }
                if (updated != content) {
                    file.writeText(updated)
                    filesChanged++
                }
            }
        return filesChanged
    }

    fun findDefinitionFile(project: AddonProject, symbol: String): SearchMatch? {
        if (symbol.isBlank()) return null
        val root = File(project.rootPath)
        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.extension.equals("json", true) }
            .forEach { file ->
                file.readLines().forEachIndexed { idx, line ->
                    if (line.contains("\"identifier\"") && line.contains(symbol)) {
                        return SearchMatch(file.relativeTo(root).path.replace('\\', '/'), idx + 1, line.trim(), 0..0)
                    }
                }
            }
        return searchInProject(project, symbol).firstOrNull()
    }

    private fun isTextFile(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".json") || lower.endsWith(".js") || lower.endsWith(".ts") ||
            lower.endsWith(".lang") || lower.endsWith(".mcfunction") || lower.endsWith(".md") ||
            lower.endsWith(".txt") || lower.endsWith(".yml")
    }
}
