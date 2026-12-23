package com.deepseekchat.util

import java.text.Normalizer

fun String.toReadableAiText(): String =
    normalizeForDisplay()
        .decodeCommonHtmlEntities()
        .replaceLatexStructures()
        .replaceLatexDelimiters()
        .replaceLatexSymbols()
        .replaceLatexScripts()

fun String.normalizeForDisplay(): String {
    if (isEmpty()) return this
    val normalized = Normalizer.normalize(this, Normalizer.Form.NFC)
    val builder = StringBuilder(normalized.length)
    var index = 0
    while (index < normalized.length) {
        val codePoint = normalized.codePointAt(index)
        val keep = when (codePoint) {
            '\n'.code, '\r'.code, '\t'.code -> true
            0xFEFF -> false
            else -> Character.getType(codePoint) != Character.CONTROL.toInt()
        }
        if (keep) builder.appendCodePoint(codePoint)
        index += Character.charCount(codePoint)
    }
    return builder.toString()
}

private fun String.decodeCommonHtmlEntities(): String {
    var text = this
    htmlEntities.forEach { (entity, replacement) ->
        text = text.replace(entity, replacement)
    }
    return numericEntityRegex.replace(text) { match ->
        val raw = match.groupValues[1]
        val value = runCatching {
            if (raw.startsWith("x", ignoreCase = true)) raw.drop(1).toInt(16) else raw.toInt()
        }.getOrNull()
        if (value != null && Character.isValidCodePoint(value)) {
            String(Character.toChars(value))
        } else {
            match.value
        }
    }
}

private fun String.replaceLatexStructures(): String {
    var text = this
    // Unwrap \left, \right (word-bounded so \rightarrow / \Rightarrow are preserved), \text{...}, etc.
    text = leftRightRegex.replace(text, "")
    text = unwrapCommandRegex.replace(text) { it.groupValues[1] }
    // Convert \sqrt{x} -> √(x) or √x
    var guard = 0
    while (text.contains("\\sqrt{") && guard++ < 12) {
        val start = text.indexOf("\\sqrt{")
        val contentEnd = findMatchingBrace(text, start + 5) ?: break
        val inner = text.substring(start + 6, contentEnd)
        val formatted = if (inner.length == 1) "√$inner" else "√($inner)"
        text = text.substring(0, start) + formatted + text.substring(contentEnd + 1)
    }
    // Convert \frac{a}{b} -> a/b or (a)/(b)
    guard = 0
    while ((text.contains("\\frac{") || text.contains("\\dfrac{")) && guard++ < 16) {
        val idxFrac = text.indexOf("\\frac{")
        val idxDfrac = text.indexOf("\\dfrac{")
        val (start, cmdLen) = when {
            idxFrac >= 0 && (idxDfrac < 0 || idxFrac < idxDfrac) -> idxFrac to 5
            idxDfrac >= 0 -> idxDfrac to 6
            else -> break
        }
        val numEnd = findMatchingBrace(text, start + cmdLen) ?: break
        val denStart = numEnd + 1
        if (denStart >= text.length || text[denStart] != '{') break
        val denEnd = findMatchingBrace(text, denStart) ?: break
        val num = text.substring(start + cmdLen + 1, numEnd).trim()
        val den = text.substring(denStart + 1, denEnd).trim()
        val numFmt = if (needsParens(num)) "($num)" else num
        val denFmt = if (needsParens(den)) "($den)" else den
        text = text.substring(0, start) + "$numFmt/$denFmt" + text.substring(denEnd + 1)
    }
    return text
}

private fun findMatchingBrace(text: String, openIndex: Int): Int? {
    if (openIndex !in text.indices || text[openIndex] != '{') return null
    var depth = 0
    for (i in openIndex until text.length) {
        when (text[i]) {
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return i
            }
        }
    }
    return null
}

private fun needsParens(expr: String): Boolean =
    expr.length > 1 && expr.any { it in "+-*/ " }

private fun String.replaceLatexScripts(): String {
    var text = bracedSuperscriptRegex.replace(this) { match ->
        val inner = match.groupValues[1]
        toUnicodeScript(inner, superscriptMap) ?: "^($inner)"
    }
    text = singleSuperscriptRegex.replace(text) { match ->
        val ch = match.groupValues[1].first()
        superscriptMap[ch]?.toString() ?: match.value
    }
    text = bracedSubscriptRegex.replace(text) { match ->
        val inner = match.groupValues[1]
        toUnicodeScript(inner, subscriptMap) ?: "_($inner)"
    }
    text = singleSubscriptRegex.replace(text) { match ->
        val ch = match.groupValues[1].first()
        subscriptMap[ch]?.toString() ?: match.value
    }
    return text
}

private fun toUnicodeScript(value: String, map: Map<Char, Char>): String? {
    if (value.isEmpty()) return ""
    val sb = StringBuilder(value.length)
    for (ch in value) {
        val mapped = map[ch] ?: return null
        sb.append(mapped)
    }
    return sb.toString()
}

private fun String.replaceLatexDelimiters(): String =
    replace("\\(", "")
        .replace("\\)", "")
        .replace("\\[", "")
        .replace("\\]", "")
        .replace("\\,", " ")
        .replace("\\;", " ")
        .replace("\\:", " ")
        .replace("\\!", "")

private fun String.replaceLatexSymbols(): String {
    var text = this
    latexSymbols.forEach { (command, replacement) ->
        text = Regex("${Regex.escape(command)}(?![A-Za-z])").replace(text, replacement)
    }
    return text
}

private val htmlEntities = mapOf(
    "&lt;" to "<",
    "&gt;" to ">",
    "&amp;" to "&",
    "&quot;" to "\"",
    "&#39;" to "'",
    "&apos;" to "'",
    "&nbsp;" to " "
)

private val numericEntityRegex = Regex("&#(x[0-9A-Fa-f]+|\\d+);")
private val leftRightRegex = Regex("\\\\(?:left|right)(?![A-Za-z])")
private val unwrapCommandRegex = Regex("\\\\(?:text|mathrm|mathbf|mathit|operatorname|textbf)\\{([^{}]*)\\}")
private val bracedSuperscriptRegex = Regex("\\^\\{([^{}]+)\\}")
private val singleSuperscriptRegex = Regex("\\^([0-9n+\\-()])(?![A-Za-z0-9])")
private val bracedSubscriptRegex = Regex("_\\{([^{}]+)\\}")
private val singleSubscriptRegex = Regex("(?<=[A-Za-z0-9)\\]])_([0-9ijkmnxy])(?![A-Za-z0-9_])")

private val superscriptMap = mapOf(
    '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
    '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
    '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
    'n' to 'ⁿ', 'i' to 'ⁱ'
)

private val subscriptMap = mapOf(
    '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
    '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
    '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
    'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'm' to 'ₘ', 'n' to 'ₙ',
    'x' to 'ₓ', 'y' to 'ᵧ'
)

private val latexSymbols = listOf(
    "\\mathbb{R}" to "ℝ",
    "\\mathbb{N}" to "ℕ",
    "\\mathbb{Z}" to "ℤ",
    "\\mathbb{Q}" to "ℚ",
    "\\mathbb{C}" to "ℂ",
    "\\rightarrow" to "→",
    "\\Rightarrow" to "⇒",
    "\\leftarrow" to "←",
    "\\Leftarrow" to "⇐",
    "\\leftrightarrow" to "↔",
    "\\Leftrightarrow" to "⇔",
    "\\times" to "×",
    "\\div" to "÷",
    "\\cdot" to "·",
    "\\pm" to "±",
    "\\mp" to "∓",
    "\\leq" to "≤",
    "\\le" to "≤",
    "\\geq" to "≥",
    "\\ge" to "≥",
    "\\neq" to "≠",
    "\\ne" to "≠",
    "\\approx" to "≈",
    "\\equiv" to "≡",
    "\\infty" to "∞",
    "\\sum" to "∑",
    "\\prod" to "∏",
    "\\int" to "∫",
    "\\sqrt" to "√",
    "\\partial" to "∂",
    "\\nabla" to "∇",
    "\\forall" to "∀",
    "\\exists" to "∃",
    "\\in" to "∈",
    "\\notin" to "∉",
    "\\subset" to "⊂",
    "\\subseteq" to "⊆",
    "\\cup" to "∪",
    "\\cap" to "∩",
    "\\alpha" to "α",
    "\\beta" to "β",
    "\\gamma" to "γ",
    "\\delta" to "δ",
    "\\epsilon" to "ε",
    "\\theta" to "θ",
    "\\lambda" to "λ",
    "\\mu" to "μ",
    "\\pi" to "π",
    "\\rho" to "ρ",
    "\\sigma" to "σ",
    "\\tau" to "τ",
    "\\phi" to "φ",
    "\\omega" to "ω",
    "\\Delta" to "Δ",
    "\\Theta" to "Θ",
    "\\Lambda" to "Λ",
    "\\Pi" to "Π",
    "\\Sigma" to "Σ",
    "\\Phi" to "Φ",
    "\\Omega" to "Ω"
).sortedByDescending { it.first.length }
