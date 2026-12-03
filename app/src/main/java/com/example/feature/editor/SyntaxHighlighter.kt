package com.example.feature.editor

import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.example.core.model.FileType
import com.example.ui.theme.SyntaxComment
import com.example.ui.theme.SyntaxKey
import com.example.ui.theme.SyntaxKeyword
import com.example.ui.theme.SyntaxMolang
import com.example.ui.theme.SyntaxNumber
import com.example.ui.theme.SyntaxOperator
import com.example.ui.theme.SyntaxString

object SyntaxHighlighter {

    private val jsKeywords = setOf(
        "import", "from", "export", "const", "let", "var", "function", "return",
        "if", "else", "for", "of", "in", "while", "switch", "case", "break",
        "continue", "try", "catch", "finally", "throw", "new", "class", "extends",
        "async", "await", "true", "false", "null", "undefined", "typeof"
    )

    private val rainbowColorsDark = listOf(
        Color(0xFFFBBF24),
        Color(0xFF38BDF8),
        Color(0xFFC084FC),
        Color(0xFF2EE59D)
    )
    private val rainbowColorsLight = listOf(
        Color(0xFFB45309),
        Color(0xFF0369A1),
        Color(0xFF7E22CE),
        Color(0xFF15803D)
    )

    private val jsonKeyRegex = Regex("\"((?:\\\\.|[^\"\\\\])*)\"\\s*:")
    private val stringRegex = Regex("\"((?:\\\\.|[^\"\\\\])*)\"|'((?:\\\\.|[^'\\\\])*)'|`((?:\\\\.|[^`\\\\])*)`")
    private val numberRegex = Regex("\\b-?\\d+(?:\\.\\d+)?\\b")
    private val jsonLiteralRegex = Regex("\\b(true|false|null)\\b")
    private val molangRegex = Regex("\\b(?:query|q|math|variable|v|temp|t|context|c)\\.[a-zA-Z0-9_]+")
    private val wordRegex = Regex("\\b[a-zA-Z_\$][a-zA-Z0-9_\$]*\\b")
    private val lineCommentRegex = Regex("//.*")
    private val hashCommentRegex = Regex("#.*")
    private val mcCommandRegex = Regex("^\\s*/?[a-z_]+", RegexOption.MULTILINE)
    private val mcSelectorRegex = Regex("@[aespr](?:\\[[^\\]]*\\])?")
    private val langKeyRegex = Regex("^[^=#\\n]+(?==)", RegexOption.MULTILINE)
    private val colorCodeRegex = Regex("§[0-9a-gk-or]")

    private val lineCache = LruCache<String, AnnotatedString>(1200)

    fun clearCache() = lineCache.evictAll()

    fun highlightLineCached(
        lineText: String,
        fileType: FileType,
        isLightTheme: Boolean = false,
        rainbowBrackets: Boolean = true,
        showWhitespaceMarkers: Boolean = false
    ): AnnotatedString {
        if (lineText.isEmpty()) return AnnotatedString("")
        val capped = if (lineText.length > 2400) lineText.take(2400) else lineText
        val display = if (showWhitespaceMarkers) {
            capped.replace(' ', '·').replace('\t', '→')
        } else capped

        val cacheKey = "${fileType.ordinal}|$isLightTheme|$rainbowBrackets|$showWhitespaceMarkers|${capped.hashCode()}|${capped.length}"
        lineCache.get(cacheKey)?.let { if (it.text == display) return it }

        val styled = highlightInternal(
            text = display,
            syntaxSource = capped,
            fileType = fileType,
            isLightTheme = isLightTheme,
            rainbowBrackets = rainbowBrackets
        )
        lineCache.put(cacheKey, styled)
        return styled
    }

    fun highlight(
        text: String,
        fileType: FileType,
        isLightTheme: Boolean = false,
        rainbowBrackets: Boolean = true
    ): AnnotatedString {
        if (text.length > 80_000) return AnnotatedString(text)
        return highlightInternal(text, text, fileType, isLightTheme, rainbowBrackets)
    }

    private fun highlightInternal(
        text: String,
        syntaxSource: String,
        fileType: FileType,
        isLightTheme: Boolean,
        rainbowBrackets: Boolean
    ): AnnotatedString {
        val keyColor = if (isLightTheme) Color(0xFF0369A1) else SyntaxKey
        val stringColor = if (isLightTheme) Color(0xFF15803D) else SyntaxString
        val numberColor = if (isLightTheme) Color(0xFFB45309) else SyntaxNumber
        val keywordColor = if (isLightTheme) Color(0xFF7E22CE) else SyntaxKeyword
        val commentColor = if (isLightTheme) Color(0xFF64748B) else SyntaxComment
        val molangColor = if (isLightTheme) Color(0xFF0284C7) else SyntaxMolang
        val rainbowPalette = if (isLightTheme) rainbowColorsLight else rainbowColorsDark

        return buildAnnotatedString {
            append(text)
            when (fileType) {
                FileType.JSON, FileType.MODEL -> {
                    stringRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = stringColor), it.range.first, it.range.last + 1)
                    }
                    jsonKeyRegex.findAll(syntaxSource).forEach { m ->
                        val endQuote = m.value.indexOf('"', startIndex = 1) + 1
                        if (endQuote > 1) {
                            addStyle(
                                SpanStyle(color = keyColor, fontWeight = FontWeight.Medium),
                                m.range.first,
                                m.range.first + endQuote
                            )
                        }
                    }
                    numberRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = numberColor), it.range.first, it.range.last + 1)
                    }
                    jsonLiteralRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = keywordColor), it.range.first, it.range.last + 1)
                    }
                    molangRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = molangColor), it.range.first, it.range.last + 1)
                    }
                    lineCommentRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                FileType.SCRIPT -> {
                    wordRegex.findAll(syntaxSource).forEach { m ->
                        if (m.value in jsKeywords) {
                            addStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.Medium), m.range.first, m.range.last + 1)
                        }
                    }
                    numberRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = numberColor), it.range.first, it.range.last + 1)
                    }
                    stringRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = stringColor), it.range.first, it.range.last + 1)
                    }
                    lineCommentRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                FileType.MCFUNCTION -> {
                    mcCommandRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.Medium), it.range.first, it.range.last + 1)
                    }
                    mcSelectorRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = molangColor), it.range.first, it.range.last + 1)
                    }
                    numberRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = numberColor), it.range.first, it.range.last + 1)
                    }
                    hashCommentRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                FileType.LANG -> {
                    langKeyRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = keyColor), it.range.first, it.range.last + 1)
                    }
                    colorCodeRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = numberColor, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                    }
                    hashCommentRegex.findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                else -> {
                    Regex("[{}\\[\\]()]").findAll(syntaxSource).forEach {
                        addStyle(SpanStyle(color = SyntaxOperator), it.range.first, it.range.last + 1)
                    }
                }
            }

            if (rainbowBrackets) {
                var depth = 0
                for (i in text.indices) {
                    when (text[i]) {
                        '{', '[', '(' -> {
                            val col = rainbowPalette[depth % rainbowPalette.size]
                            addStyle(SpanStyle(color = col, fontWeight = FontWeight.Bold), i, i + 1)
                            depth++
                        }
                        '}', ']', ')' -> {
                            depth = (depth - 1).coerceAtLeast(0)
                            val col = rainbowPalette[depth % rainbowPalette.size]
                            addStyle(SpanStyle(color = col, fontWeight = FontWeight.Bold), i, i + 1)
                        }
                    }
                }
            }
        }
    }
}
