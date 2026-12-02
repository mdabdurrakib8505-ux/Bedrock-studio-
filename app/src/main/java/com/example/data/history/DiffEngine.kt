package com.example.data.history

import com.example.core.model.DiffLine
import com.example.core.model.DiffType
import kotlin.math.max

object DiffEngine {

    fun computeLineDiff(oldText: String, newText: String): List<DiffLine> {
        val oldLines = if (oldText.isEmpty()) emptyList() else oldText.lines()
        val newLines = if (newText.isEmpty()) emptyList() else newText.lines()

        val n = oldLines.size
        val m = newLines.size
        if (n + m > 4000) {
            // Fast fallback for very large files
            val result = mutableListOf<DiffLine>()
            val limit = max(n, m)
            for (i in 0 until limit) {
                val o = oldLines.getOrNull(i)
                val nw = newLines.getOrNull(i)
                when {
                    o == nw && o != null -> result += DiffLine(i + 1, i + 1, DiffType.UNCHANGED, o)
                    else -> {
                        if (o != null) result += DiffLine(i + 1, null, DiffType.REMOVED, o)
                        if (nw != null) result += DiffLine(null, i + 1, DiffType.ADDED, nw)
                    }
                }
            }
            return result
        }

        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (oldLines[i] == newLines[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val result = mutableListOf<DiffLine>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (oldLines[i] == newLines[j]) {
                result += DiffLine(i + 1, j + 1, DiffType.UNCHANGED, oldLines[i])
                i++
                j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                result += DiffLine(i + 1, null, DiffType.REMOVED, oldLines[i])
                i++
            } else {
                result += DiffLine(null, j + 1, DiffType.ADDED, newLines[j])
                j++
            }
        }
        while (i < n) {
            result += DiffLine(i + 1, null, DiffType.REMOVED, oldLines[i])
            i++
        }
        while (j < m) {
            result += DiffLine(null, j + 1, DiffType.ADDED, newLines[j])
            j++
        }
        return result
    }
}
