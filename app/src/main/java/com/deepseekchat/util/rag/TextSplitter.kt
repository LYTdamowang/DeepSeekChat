package com.deepseekchat.util.rag

/**
 * Port of ai-service/service/text_splitter.py:
 * - splitByHeading: splits Markdown/structured docs by '##' headings.
 * - splitText: fixed-size sliding window chunking with character overlap.
 */
object TextSplitter {

    data class HeadingBlock(
        val title: String,
        val content: String
    )

    fun splitText(
        text: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_OVERLAP
    ): List<String> {
        require(chunkSize > 0) { "chunkSize 必须大于 0" }
        require(overlap in 0 until chunkSize) { "overlap 必须小于 chunkSize" }
        if (text.isEmpty()) return emptyList()

        val step = chunkSize - overlap
        val chunks = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val end = minOf(start + chunkSize, text.length)
            chunks.add(text.substring(start, end))
            if (end >= text.length) break
            start += step
        }
        return chunks
    }

    fun splitByHeading(text: String): List<HeadingBlock> {
        if (text.isBlank()) return emptyList()
        val blocks = mutableListOf<HeadingBlock>()
        var currentTitle = "（开头）"
        val currentBody = StringBuilder()

        for (line in text.lines()) {
            if (line.startsWith("##")) {
                if (currentBody.isNotEmpty() || blocks.isNotEmpty()) {
                    blocks.add(HeadingBlock(currentTitle, currentBody.toString()))
                }
                currentTitle = line.trimStart('#', ' ').ifBlank { "（小节）" }
                currentBody.clear()
            } else {
                currentBody.append(line).append('\n')
            }
        }
        if (currentBody.isNotEmpty() || blocks.isEmpty()) {
            blocks.add(HeadingBlock(currentTitle, currentBody.toString()))
        }
        return blocks
    }

    fun splitStructuredText(
        text: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_OVERLAP
    ): List<String> {
        val headingBlocks = splitByHeading(text)
        if (headingBlocks.isEmpty()) return emptyList()
        val results = mutableListOf<String>()
        for (block in headingBlocks) {
            val combined = "${block.title}\n${block.content}".trim()
            if (combined.length <= chunkSize * 2) {
                results.add(combined)
            } else {
                splitText(combined, chunkSize, overlap).forEach { sub ->
                    results.add(sub)
                }
            }
        }
        return results
    }

    const val DEFAULT_CHUNK_SIZE = 500
    const val DEFAULT_OVERLAP = 100
}
