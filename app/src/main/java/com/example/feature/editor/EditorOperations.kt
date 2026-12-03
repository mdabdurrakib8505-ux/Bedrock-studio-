package com.example.feature.editor

import com.example.core.model.AddonProject
import com.example.core.model.FileType
import com.example.core.model.ValidationIssue
import com.example.core.model.ValidationSeverity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

data class OutlineItem(val line: Int, val label: String, val kind: String, val depth: Int)
data class TodoItem(val filePath: String, val line: Int, val tag: String, val text: String)
data class QuickDocInfo(val symbol: String, val signature: String, val summary: String)

object EditorOperations {

    private val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val compactJson = Json { prettyPrint = false; ignoreUnknownKeys = true }

    // --- Line Operations ---

    fun moveLineUp(text: String, lineIndex: Int): Pair<String, Int> {
        val lines = text.split('\n').toMutableList()
        if (lineIndex <= 0 || lineIndex !in lines.indices) return text to lineIndex
        val tmp = lines[lineIndex - 1]
        lines[lineIndex - 1] = lines[lineIndex]
        lines[lineIndex] = tmp
        return lines.joinToString("\n") to (lineIndex - 1)
    }

    fun moveLineDown(text: String, lineIndex: Int): Pair<String, Int> {
        val lines = text.split('\n').toMutableList()
        if (lineIndex < 0 || lineIndex >= lines.lastIndex) return text to lineIndex
        val tmp = lines[lineIndex + 1]
        lines[lineIndex + 1] = lines[lineIndex]
        lines[lineIndex] = tmp
        return lines.joinToString("\n") to (lineIndex + 1)
    }

    fun duplicateLine(text: String, lineIndex: Int): String {
        val lines = text.split('\n').toMutableList()
        if (lineIndex !in lines.indices) return text
        lines.add(lineIndex + 1, lines[lineIndex])
        return lines.joinToString("\n")
    }

    fun deleteLine(text: String, lineIndex: Int): String {
        val lines = text.split('\n').toMutableList()
        if (lines.size <= 1) return ""
        if (lineIndex !in lines.indices) return text
        lines.removeAt(lineIndex)
        return lines.joinToString("\n")
    }

    fun joinLines(text: String, startLine: Int, endLine: Int = startLine + 1): String {
        val lines = text.split('\n').toMutableList()
        val s = startLine.coerceIn(0, lines.lastIndex)
        val e = endLine.coerceIn(s, lines.lastIndex)
        if (s == e) return text
        val merged = (s..e).joinToString(" ") { lines[it].trim() }
        for (i in e downTo s) lines.removeAt(i)
        lines.add(s, merged)
        return lines.joinToString("\n")
    }

    fun toggleCommentLine(text: String, startLine: Int, endLine: Int, fileType: FileType): String {
        val lines = text.split('\n').toMutableList()
        val prefix = if (fileType == FileType.MCFUNCTION || fileType == FileType.LANG) "#" else "//"
        val s = startLine.coerceIn(0, lines.lastIndex)
        val e = endLine.coerceIn(s, lines.lastIndex)
        val allCommented = (s..e).all { lines[it].trimStart().startsWith(prefix) || lines[it].isBlank() }
        for (i in s..e) {
            val l = lines[i]
            if (l.isBlank()) continue
            lines[i] = if (allCommented) {
                l.replaceFirst(Regex("^(\\s*)${Regex.escape(prefix)}\\s?"), "$1")
            } else {
                val indent = l.takeWhile { it == ' ' || it == '\t' }
                "$indent$prefix ${l.trimStart()}"
            }
        }
        return lines.joinToString("\n")
    }

    fun sortLines(text: String, startLine: Int, endLine: Int, ascending: Boolean = true): String {
        val lines = text.split('\n').toMutableList()
        val s = startLine.coerceIn(0, lines.lastIndex)
        val e = endLine.coerceIn(s, lines.lastIndex)
        val slice = lines.subList(s, e + 1).toList()
        val sorted = if (ascending) slice.sorted() else slice.sortedDescending()
        sorted.forEachIndexed { idx, v -> lines[s + idx] = v }
        return lines.joinToString("\n")
    }

    fun trimTrailingWhitespace(text: String): String =
        text.split('\n').joinToString("\n") { it.trimEnd() }

    // --- Multi-Cursor / Column Block Helpers ---

    fun applyPrefixSuffixBlock(
        text: String,
        startLine: Int,
        endLine: Int,
        prefix: String,
        suffix: String
    ): String {
        val lines = text.split('\n').toMutableList()
        val s = startLine.coerceIn(0, lines.lastIndex)
        val e = endLine.coerceIn(s, lines.lastIndex)
        for (i in s..e) {
            lines[i] = prefix + lines[i] + suffix
        }
        return lines.joinToString("\n")
    }

    fun replaceInLineRange(
        text: String,
        startLine: Int,
        endLine: Int,
        find: String,
        replaceWith: String
    ): String {
        if (find.isEmpty()) return text
        val lines = text.split('\n').toMutableList()
        val s = startLine.coerceIn(0, lines.lastIndex)
        val e = endLine.coerceIn(s, lines.lastIndex)
        for (i in s..e) {
            lines[i] = lines[i].replace(find, replaceWith)
        }
        return lines.joinToString("\n")
    }

    // --- Smart Paste ---

    fun smartPaste(existingIndent: String, pasted: String, fileType: FileType): String {
        val normalized = pasted.replace("\r\n", "\n")
        val lines = normalized.lines()
        if (lines.size <= 1) return normalized
        return lines.mapIndexed { idx, line ->
            if (idx == 0) line else existingIndent + line.trimStart()
        }.joinToString("\n")
    }

    // --- Outline, Breadcrumb & Sticky Scope ---

    fun extractOutline(text: String, fileType: FileType): List<OutlineItem> {
        val items = mutableListOf<OutlineItem>()
        val lines = text.lines()
        when (fileType) {
            FileType.JSON, FileType.MODEL -> {
                val keyRx = Regex("^(\\s*)\"([^\"]+)\"\\s*:\\s*[{\\[]")
                lines.forEachIndexed { idx, line ->
                    val m = keyRx.find(line) ?: return@forEachIndexed
                    val depth = (m.groupValues[1].length / 2).coerceAtMost(6)
                    items += OutlineItem(idx + 1, m.groupValues[2], "JSON Object", depth)
                }
            }
            FileType.SCRIPT -> {
                val fnRx = Regex("^\\s*(?:export\\s+)?(?:async\\s+)?(?:function\\s+([a-zA-Z0-9_\$]+)|class\\s+([a-zA-Z0-9_\$]+)|const\\s+([a-zA-Z0-9_\$]+)\\s*=\\s*(?:async\\s*)?\\()")
                lines.forEachIndexed { idx, line ->
                    val m = fnRx.find(line) ?: return@forEachIndexed
                    val name = m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] }
                    if (name.isNotBlank()) items += OutlineItem(idx + 1, name, "Symbol", 0)
                }
            }
            else -> {
                lines.forEachIndexed { idx, line ->
                    val t = line.trim()
                    if (t.startsWith("# ") || t.startsWith("// ")) {
                        items += OutlineItem(idx + 1, t.drop(2).trim(), "Section", 0)
                    }
                }
            }
        }
        return items.take(200)
    }

    fun computeBreadcrumb(text: String, cursorLine: Int, fileType: FileType): String {
        val outline = extractOutline(text, fileType)
        if (outline.isEmpty()) return "Line $cursorLine"
        val stack = mutableListOf<OutlineItem>()
        for (item in outline) {
            if (item.line > cursorLine) break
            while (stack.isNotEmpty() && stack.last().depth >= item.depth) {
                stack.removeAt(stack.lastIndex)
            }
            stack.add(item)
        }
        return if (stack.isEmpty()) "root" else stack.joinToString(" › ") { it.label }
    }

    fun computeStickyScopeHeader(text: String, firstVisibleLine: Int, fileType: FileType): String? {
        val bc = computeBreadcrumb(text, firstVisibleLine.coerceAtLeast(1), fileType)
        return if (bc == "root" || bc.startsWith("Line ")) null else bc
    }

    // --- TODO / FIXME Scanner ---

    fun scanTodosInProject(project: AddonProject): List<TodoItem> {
        val root = File(project.rootPath)
        if (!root.exists()) return emptyList()
        val rx = Regex("\\b(TODO|FIXME|HACK|NOTE)\\b[:\\s]*(.*)", RegexOption.IGNORE_CASE)
        val out = mutableListOf<TodoItem>()
        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.length() < 2_000_000L && isScannableText(it.name) }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace('\\', '/')
                file.bufferedReader().useLines { lines ->
                    lines.forEachIndexed { idx, line ->
                        val m = rx.find(line)
                        if (m != null) {
                            out += TodoItem(rel, idx + 1, m.groupValues[1].uppercase(), m.groupValues[2].trim())
                        }
                    }
                }
            }
        return out.take(200)
    }

    // --- Local Refactor & Project Audit ---

    fun renameIdentifierInFile(text: String, oldName: String, newName: String): String {
        if (oldName.isBlank() || newName.isBlank() || oldName == newName) return text
        val rx = Regex("\\b${Regex.escape(oldName)}\\b")
        return rx.replace(text, newName)
    }

    fun detectProjectHygieneIssues(project: AddonProject): List<ValidationIssue> {
        val root = File(project.rootPath)
        if (!root.exists()) return emptyList()
        val issues = mutableListOf<ValidationIssue>()
        val seenIds = mutableMapOf<String, String>()
        val referencedTextures = mutableSetOf<String>()

        root.walkTopDown()
            .onEnter { it.name != ".git" && it.name != ".studio" && it.name != "snapshots" }
            .filter { it.isFile && it.extension.equals("json", true) && it.length() < 2_000_000L }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace('\\', '/')
                val raw = file.readText()
                Regex("\"identifier\"\\s*:\\s*\"([a-zA-Z0-9_.:-]+)\"").findAll(raw).forEach { m ->
                    val id = m.groupValues[1]
                    if (rel.contains("_bp/") && rel.contains("/entities/")) {
                        val prev = seenIds.put("entity:$id", rel)
                        if (prev != null && prev != rel) {
                            issues += ValidationIssue(
                                id = "dup_${rel}_$id",
                                severity = ValidationSeverity.ERROR,
                                filePath = rel,
                                line = 1,
                                message = "Duplicate entity identifier '$id' (also in $prev)",
                                ruleCode = "DUPLICATE_IDENTIFIER"
                            )
                        }
                    }
                }
                Regex("\"textures\\/[^\"]+\"").findAll(raw).forEach { m ->
                    referencedTextures += m.value.trim('"')
                }
            }

        val rpDir = File(root, project.rpDirName)
        val texDir = File(rpDir, "textures")
        if (texDir.exists()) {
            texDir.walkTopDown().filter { it.isFile && it.extension.equals("png", true) }.forEach { png ->
                val rpRelNoExt = png.relativeTo(rpDir).path.replace('\\', '/').substringBeforeLast('.')
                if (rpRelNoExt !in referencedTextures && !rpRelNoExt.endsWith("pack_icon")) {
                    issues += ValidationIssue(
                        id = "unused_tex_$rpRelNoExt",
                        severity = ValidationSeverity.INFO,
                        filePath = "${project.rpDirName}/$rpRelNoExt.png",
                        line = 1,
                        message = "Potentially unused texture '$rpRelNoExt.png'",
                        ruleCode = "UNUSED_ASSET"
                    )
                }
            }
        }

        val langFile = File(rpDir, "texts/en_US.lang")
        if (rpDir.exists() && !langFile.exists()) {
            issues += ValidationIssue(
                id = "missing_en_us_lang",
                severity = ValidationSeverity.WARNING,
                filePath = "${project.rpDirName}/texts/en_US.lang",
                line = 1,
                message = "Missing en_US.lang translation file in Resource Pack",
                ruleCode = "MISSING_TRANSLATION"
            )
        }
        return issues
    }

    // --- JSON Tools (JSONPath, Sort Keys, Minify, Convert Format Version) ---

    fun evaluateJsonPath(rawJson: String, query: String): Result<String> = runCatching {
        val root = Json.parseToJsonElement(rawJson)
        val clean = query.trim().removePrefix("$").trimStart('.')
        if (clean.isEmpty()) return@runCatching prettyJson.encodeToString(JsonElement.serializer(), root)

        val tokens = mutableListOf<String>()
        val tokenRx = Regex("([^.\\[\\]]+)|\\[(\\d+|\\*)\\]")
        tokenRx.findAll(clean).forEach { m ->
            val seg = m.groupValues[1].ifBlank { m.groupValues[2] }
            if (seg.isNotBlank()) tokens += seg
        }

        var current: List<JsonElement> = listOf(root)
        for (tok in tokens) {
            val next = mutableListOf<JsonElement>()
            for (node in current) {
                when {
                    tok == "*" && node is JsonObject -> next.addAll(node.values)
                    tok == "*" && node is JsonArray -> next.addAll(node)
                    tok.toIntOrNull() != null && node is JsonArray -> {
                        node.getOrNull(tok.toInt())?.let(next::add)
                    }
                    node is JsonObject -> node[tok]?.let(next::add)
                }
            }
            current = next
        }
        when {
            current.isEmpty() -> "(No match for '$query')"
            current.size == 1 -> prettyJson.encodeToString(JsonElement.serializer(), current.first())
            else -> prettyJson.encodeToString(JsonArray.serializer(), JsonArray(current))
        }
    }

    fun sortJsonKeys(rawJson: String): Result<String> = runCatching {
        fun sortEl(el: JsonElement): JsonElement = when (el) {
            is JsonObject -> JsonObject(el.entries.sortedBy { it.key }.associate { it.key to sortEl(it.value) })
            is JsonArray -> JsonArray(el.map { sortEl(it) })
            else -> el
        }
        val parsed = Json.parseToJsonElement(rawJson)
        prettyJson.encodeToString(JsonElement.serializer(), sortEl(parsed)) + "\n"
    }

    fun minifyJson(rawJson: String): Result<String> = runCatching {
        val parsed = Json.parseToJsonElement(rawJson)
        compactJson.encodeToString(JsonElement.serializer(), parsed)
    }

    // --- Tab-stop Snippet Expansion ---

    fun expandSnippetTabStops(snippetBody: String): Pair<String, IntRange?> {
        var firstRange: IntRange? = null
        val sb = StringBuilder()
        var i = 0
        val tabStopRx = Regex("\\$\\{(\\d+):([^}]*)\\}|\\$(\\d+)")
        var lastEnd = 0
        tabStopRx.findAll(snippetBody).forEach { m ->
            sb.append(snippetBody.substring(lastEnd, m.range.first))
            val placeholder = m.groupValues[2].ifEmpty { "" }
            val start = sb.length
            sb.append(placeholder)
            val end = sb.length
            if (firstRange == null) firstRange = start..end
            lastEnd = m.range.last + 1
        }
        sb.append(snippetBody.substring(lastEnd))
        return sb.toString() to firstRange
    }

    // --- Quick Docs & Parameter Hints ---

    fun lookupQuickDoc(word: String): QuickDocInfo? {
        if (word.isBlank()) return null
        val clean = word.trim().removePrefix("\"").removeSuffix("\"")
        BedrockDocsCatalog.docs.firstOrNull {
            it.title.contains(clean, true) || it.snippet.contains(clean, true)
        }?.let { doc ->
            return QuickDocInfo(doc.title, doc.category, doc.summary)
        }
        return when {
            clean.contains("spawnEntity", true) -> QuickDocInfo(
                "dimension.spawnEntity",
                "spawnEntity(identifier: string, location: Vector3): Entity",
                "Spawns a Bedrock entity at the specified world coordinates."
            )
            clean.contains("runInterval", true) -> QuickDocInfo(
                "system.runInterval",
                "runInterval(callback: () => void, tickInterval?: number): number",
                "Schedules a repeating callback every N game ticks (20 ticks = 1 second)."
            )
            clean.contains("afterEvents", true) -> QuickDocInfo(
                "world.afterEvents",
                "world.afterEvents.<event>.subscribe((event) => void)",
                "Subscribes to read-only post-event hooks such as itemUse, entityDie, or playerSpawn."
            )
            clean.contains("minecraft:physics", true) -> QuickDocInfo(
                "minecraft:physics",
                "{ \"has_gravity\": true, \"has_collision\": true }",
                "Controls entity gravity simulation and world block collision."
            )
            else -> null
        }
    }

    private fun isScannableText(name: String): Boolean {
        val l = name.lowercase()
        return l.endsWith(".json") || l.endsWith(".js") || l.endsWith(".ts") ||
            l.endsWith(".mcfunction") || l.endsWith(".lang") || l.endsWith(".md")
    }
}
