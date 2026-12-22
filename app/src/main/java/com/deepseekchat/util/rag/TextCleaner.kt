package com.deepseekchat.util.rag

/**
 * Port of ai-service/service/cleaner.py:
 * Detects and strips recurring header/footer/watermark boilerplate across chunks
 * after normalizing numbers to '#' so dynamic page numbers match cleanly.
 */
object TextCleaner {
    private val digitsRegex = Regex("\\d+")

    fun detectBoilerplate(
        chunkTexts: List<String>,
        threshold: Double = 0.5,
        maxLen: Int = 40
    ): Set<String> {
        if (chunkTexts.size < 3) return emptySet()
        val counter = mutableMapOf<String, Int>()
        for (text in chunkTexts) {
            val seen = mutableSetOf<String>()
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.length > maxLen) continue
                if (line.startsWith("```") || line.startsWith("~~~")) continue
                seen.add(digitsRegex.replace(line, "#"))
            }
            for (pattern in seen) {
                counter[pattern] = (counter[pattern] ?: 0) + 1
            }
        }
        val n = chunkTexts.size.toDouble()
        return counter
            .filterValues { cnt -> cnt / n >= threshold }
            .keys
            .toSet()
    }

    fun stripBoilerplate(
        chunkTexts: List<String>,
        patterns: Set<String>
    ): Pair<List<String>, Int> {
        if (patterns.isEmpty()) return chunkTexts to 0
        var removedCount = 0
        val cleaned = chunkTexts.map { text ->
            val kept = mutableListOf<String>()
            for (line in text.lines()) {
                val normalized = digitsRegex.replace(line.trim(), "#")
                if (normalized in patterns) {
                    removedCount++
                } else {
                    kept.add(line)
                }
            }
            kept.joinToString("\n")
        }
        return cleaned to removedCount
    }
}
