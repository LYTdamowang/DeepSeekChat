package com.deepseekchat.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import java.util.Locale

/**
 * Lightweight zero-dependency syntax highlighter for common languages in Compose.
 */
object CodeSyntaxHighlighter {

    private data class Palette(
        val keyword: Color,
        val string: Color,
        val comment: Color,
        val number: Color,
        val typeOrAnnotation: Color
    )

    private val lightPalette = Palette(
        keyword = Color(0xFF7B3FA0),
        string = Color(0xFF2E7D32),
        comment = Color(0xFF78909C),
        number = Color(0xFF1565C0),
        typeOrAnnotation = Color(0xFFB45309)
    )

    private val darkPalette = Palette(
        keyword = Color(0xFFC792EA),
        string = Color(0xFF98C379),
        comment = Color(0xFF6B7280),
        number = Color(0xFF61AFEF),
        typeOrAnnotation = Color(0xFFE5C07B)
    )

    private val cLikeKeywords = setOf(
        "fun", "val", "var", "class", "object", "interface", "data", "sealed", "enum",
        "override", "private", "public", "protected", "internal", "suspend", "inline",
        "return", "if", "else", "when", "for", "while", "do", "break", "continue",
        "try", "catch", "finally", "throw", "import", "package", "null", "true", "false",
        "this", "super", "is", "in", "as", "by", "companion", "init", "constructor",
        "void", "int", "long", "double", "float", "boolean", "char", "byte", "short",
        "static", "final", "const", "let", "function", "async", "await", "export",
        "default", "new", "switch", "case", "struct", "impl", "fn", "mut", "pub",
        "use", "mod", "match", "func", "defer", "go", "chan", "range", "type", "extends",
        "implements", "throws", "this", "typeof", "undefined", "println", "print"
    )

    private val pythonKeywords = setOf(
        "def", "class", "return", "if", "elif", "else", "for", "while", "break", "continue",
        "try", "except", "finally", "raise", "import", "from", "as", "with", "pass", "lambda",
        "yield", "async", "await", "and", "or", "not", "in", "is", "None", "True", "False",
        "self", "global", "nonlocal", "assert", "del", "print"
    )

    private val sqlKeywords = setOf(
        "select", "from", "where", "join", "left", "right", "inner", "outer", "on", "as",
        "group", "by", "order", "having", "limit", "offset", "insert", "into", "values",
        "update", "set", "delete", "create", "table", "virtual", "index", "unique", "primary",
        "key", "foreign", "references", "drop", "alter", "add", "column", "and", "or", "not",
        "null", "is", "in", "like", "between", "match", "distinct", "count", "sum", "avg",
        "max", "min", "begin", "end", "trigger", "before", "after", "with", "recursive", "union"
    )

    private val bashKeywords = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "do", "done", "case", "esac",
        "function", "return", "exit", "export", "local", "echo", "cd", "ls", "rm", "cp",
        "mv", "mkdir", "grep", "sed", "awk", "curl", "git", "adb", "python", "pip", "npm"
    )

    fun highlight(code: String, language: String?, isDark: Boolean): AnnotatedString {
        val lang = language?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (code.isEmpty() || lang in setOf("", "text", "txt", "plain", "plaintext", "markdown", "md")) {
            return AnnotatedString(code)
        }
        val palette = if (isDark) darkPalette else lightPalette
        val isPython = lang in setOf("py", "python")
        val isSql = lang == "sql"
        val isBash = lang in setOf("sh", "bash", "zsh", "shell", "powershell", "ps1")
        val isJson = lang in setOf("json", "jsonc")
        val isXml = lang in setOf("xml", "html", "svg")
        val keywords = when {
            isPython -> pythonKeywords
            isSql -> sqlKeywords
            isBash -> bashKeywords
            else -> cLikeKeywords
        }

        return buildAnnotatedString {
            append(code)
            var i = 0
            val n = code.length
            while (i < n) {
                val ch = code[i]
                when {
                    // Block comments /* ... */
                    !isPython && !isBash && ch == '/' && i + 1 < n && code[i + 1] == '*' -> {
                        val end = code.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), i, end)
                        i = end
                    }
                    // XML comments <!-- ... -->
                    isXml && ch == '<' && code.startsWith("<!--", i) -> {
                        val end = code.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), i, end)
                        i = end
                    }
                    // Line comments //
                    !isPython && !isBash && !isSql && ch == '/' && i + 1 < n && code[i + 1] == '/' -> {
                        val end = code.indexOf('\n', i + 2).let { if (it < 0) n else it }
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), i, end)
                        i = end
                    }
                    // SQL line comments --
                    isSql && ch == '-' && i + 1 < n && code[i + 1] == '-' -> {
                        val end = code.indexOf('\n', i + 2).let { if (it < 0) n else it }
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), i, end)
                        i = end
                    }
                    // Hash comments (#)
                    (isPython || isBash) && ch == '#' -> {
                        val end = code.indexOf('\n', i + 1).let { if (it < 0) n else it }
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), i, end)
                        i = end
                    }
                    // Strings "..." or '...'
                    ch == '"' || ch == '\'' -> {
                        val end = scanStringEnd(code, i, ch)
                        addStyle(SpanStyle(color = palette.string), i, end)
                        i = end
                    }
                    // Annotations @Name
                    !isSql && !isJson && !isXml && ch == '@' && i + 1 < n && code[i + 1].isLetter() -> {
                        var end = i + 1
                        while (end < n && (code[end].isLetterOrDigit() || code[end] == '_')) end++
                        addStyle(SpanStyle(color = palette.typeOrAnnotation), i, end)
                        i = end
                    }
                    // XML tags <Tag or </Tag
                    isXml && ch == '<' && i + 1 < n && (code[i + 1].isLetter() || code[i + 1] == '/') -> {
                        var end = i + 1
                        if (end < n && code[end] == '/') end++
                        while (end < n && (code[end].isLetterOrDigit() || code[end] == ':' || code[end] == '-' || code[end] == '_')) end++
                        addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium), i, end)
                        i = end
                    }
                    // Numbers
                    ch.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit()) -> {
                        var end = i + 1
                        while (end < n && (code[end].isLetterOrDigit() || code[end] == '.' || code[end] == '_')) end++
                        addStyle(SpanStyle(color = palette.number), i, end)
                        i = end
                    }
                    // Identifiers & keywords
                    !isXml && (ch.isLetter() || ch == '_') -> {
                        var end = i + 1
                        while (end < n && (code[end].isLetterOrDigit() || code[end] == '_')) end++
                        val word = code.substring(i, end)
                        val cmpWord = if (isSql) word.lowercase(Locale.ROOT) else word
                        when {
                            isJson && (word == "true" || word == "false" || word == "null") -> {
                                addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium), i, end)
                            }
                            !isJson && cmpWord in keywords -> {
                                addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium), i, end)
                            }
                            !isJson && !isSql && !isBash && word.length > 1 && word[0].isUpperCase() && word.any { it.isLowerCase() } -> {
                                addStyle(SpanStyle(color = palette.typeOrAnnotation), i, end)
                            }
                        }
                        i = end
                    }
                    else -> i++
                }
            }
        }
    }

    private fun scanStringEnd(code: String, start: Int, quote: Char): Int {
        var i = start + 1
        val n = code.length
        while (i < n) {
            val c = code[i]
            if (c == '\\' && i + 1 < n) {
                i += 2
                continue
            }
            if (c == quote) return i + 1
            if (c == '\n') return i
            i++
        }
        return n
    }
}
