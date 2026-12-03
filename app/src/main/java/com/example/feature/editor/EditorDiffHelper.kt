package com.example.feature.editor

import com.example.core.model.DiffLine
import com.example.core.model.DiffType
import com.example.data.history.DiffEngine

data class DiffHunk(
    val id: Int,
    val header: String,
    val lines: List<DiffLine>,
    val oldStartIdx: Int,
    val oldEndIdx: Int, // exclusive
    val replacementLines: List<String>
)

data class PendingEditorDiff(
    val filePath: String,
    val title: String,
    val oldContent: String,
    val newContent: String,
    val hunks: List<DiffHunk>,
    val selectedHunkIds: Set<Int>
)

object EditorDiffHelper {

    fun extractCodeBlockOrRaw(aiReply: String): String {
        val fenced = Regex("```(?:[a-zA-Z0-9_+-]+)?\\s*\\n([\\s\\S]*?)```").find(aiReply)
        return (fenced?.groupValues?.getOrNull(1) ?: aiReply).trim()
    }

    fun buildPendingDiff(
        filePath: String,
        title: String,
        oldContent: String,
        newContent: String
    ): PendingEditorDiff {
        val diffLines = DiffEngine.computeLineDiff(oldContent, newContent)
        val hunks = groupIntoHunks(diffLines)
        return PendingEditorDiff(
            filePath = filePath,
            title = title,
            oldContent = oldContent,
            newContent = newContent,
            hunks = hunks,
            selectedHunkIds = hunks.map { it.id }.toSet()
        )
    }

    private fun groupIntoHunks(diffLines: List<DiffLine>): List<DiffHunk> {
        val hunks = mutableListOf<DiffHunk>()
        var i = 0
        var hunkId = 1
        while (i < diffLines.size) {
            if (diffLines[i].type == DiffType.UNCHANGED) {
                i++
                continue
            }
            val ctxStart = (i - 2).coerceAtLeast(0)
            var j = i
            while (j < diffLines.size) {
                if (diffLines[j].type != DiffType.UNCHANGED) {
                    j++
                } else {
                    // Merge adjacent changes separated by <= 2 unchanged lines
                    val hasNearbyChange = (j + 1 until (j + 3).coerceAtMost(diffLines.size))
                        .any { diffLines[it].type != DiffType.UNCHANGED }
                    if (hasNearbyChange) j++ else break
                }
            }
            val ctxEnd = (j + 2).coerceAtMost(diffLines.size)
            val slice = diffLines.subList(ctxStart, ctxEnd)

            // Calculate 0-based line range in old document for this exact change core (i until j)
            val firstOld = diffLines.subList(0, i).count { it.type != DiffType.ADDED }
            val removedInCore = diffLines.subList(i, j).count { it.type != DiffType.ADDED }
            val newInCore = diffLines.subList(i, j)
                .filter { it.type != DiffType.REMOVED }
                .map { it.text }

            val startDisplay = firstOld + 1
            hunks += DiffHunk(
                id = hunkId,
                header = "@@ Hunk #$hunkId (line $startDisplay, -${diffLines.subList(i, j).count { it.type == DiffType.REMOVED }}/+${diffLines.subList(i, j).count { it.type == DiffType.ADDED }}) @@",
                lines = slice,
                oldStartIdx = firstOld,
                oldEndIdx = firstOld + removedInCore,
                replacementLines = newInCore
            )
            hunkId++
            i = ctxEnd
        }
        return hunks
    }

    fun applySelectedHunks(pending: PendingEditorDiff): String {
        if (pending.selectedHunkIds.isEmpty()) return pending.oldContent
        if (pending.selectedHunkIds.size == pending.hunks.size) return pending.newContent

        val result = pending.oldContent.split('\n').toMutableList()
        val chosen = pending.hunks
            .filter { it.id in pending.selectedHunkIds }
            .sortedByDescending { it.oldStartIdx }

        for (h in chosen) {
            val s = h.oldStartIdx.coerceIn(0, result.size)
            val e = h.oldEndIdx.coerceIn(s, result.size)
            for (k in e - 1 downTo s) {
                result.removeAt(k)
            }
            result.addAll(s, h.replacementLines)
        }
        return result.joinToString("\n")
    }
}
