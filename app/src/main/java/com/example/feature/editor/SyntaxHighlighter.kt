package com.example.feature.editor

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

    fun highlight(text: String, fileType: FileType, isLightTheme: Boolean = false): AnnotatedString {
        if (text.length > 80_000) return AnnotatedString(text)
        val keyColor = if (isLightTheme) Color(0xFF0369A1) else SyntaxKey
        val stringColor = if (isLightTheme) Color(0xFF15803D) else SyntaxString
        val numberColor = if (isLightTheme) Color(0xFFB45309) else SyntaxNumber
        val keywordColor = if (isLightTheme) Color(0xFF7E22CE) else SyntaxKeyword
        val commentColor = if (isLightTheme) Color(0xFF64748B) else SyntaxComment
        val molangColor = if (isLightTheme) Color(0xFF0284C7) else SyntaxMolang

        return buildAnnotatedString {
            append(text)
            when (fileType) {
                FileType.JSON, FileType.MODEL -> {
                    stringRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = stringColor), it.range.first, it.range.last + 1)
                    }
                    jsonKeyRegex.findAll(text).forEach { m ->
                        val endQuote = m.value.indexOf('"', startIndex = 1) + 1
                        if (endQuote > 1) {
                            addStyle(
                                SpanStyle(color = keyColor, fontWeight = FontWeight.Medium),
                                m.range.first,
                                m.range.first + endQuote
                            )
                        }
                    }
                    numberRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = numberColor), it.range.first, it.range.last + 1)
                    }
                    jsonLiteralRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = keywordColor), it.range.first, it.range.last + 1)
                    }
                    molangRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = molangColor), it.range.first, it.range.last + 1)
                    }
                    lineCommentRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                FileType.SCRIPT -> {
                    wordRegex.findAll(text).forEach { m ->
                        if (m.value in jsKeywords) {
                            addStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.Medium), m.range.first, m.range.last + 1)
                        }
                    }
                    numberRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = numberColor), it.range.first, it.range.last + 1)
                    }
                    stringRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = stringColor), it.range.first, it.range.last + 1)
                    }
                    lineCommentRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                FileType.MCFUNCTION -> {
                    mcCommandRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.Medium), it.range.first, it.range.last + 1)
                    }
                    mcSelectorRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = molangColor), it.range.first, it.range.last + 1)
                    }
                    numberRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = numberColor), it.range.first, it.range.last + 1)
                    }
                    hashCommentRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                FileType.LANG -> {
                    langKeyRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = keyColor), it.range.first, it.range.last + 1)
                    }
                    colorCodeRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = numberColor, fontWeight = FontWeight.Bold), it.range.first, it.range.last + 1)
                    }
                    hashCommentRegex.findAll(text).forEach {
                        addStyle(SpanStyle(color = commentColor), it.range.first, it.range.last + 1)
                    }
                }

                else -> {
                    Regex("[{}\\[\\]()]").findAll(text).forEach {
                        addStyle(SpanStyle(color = SyntaxOperator), it.range.first, it.range.last + 1)
                    }
                }
            }
        }
    }
}
