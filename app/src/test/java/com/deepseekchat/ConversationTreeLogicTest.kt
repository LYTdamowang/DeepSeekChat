package com.deepseekchat.ui.tree

import com.deepseekchat.util.TokenCounter
import com.deepseekchat.util.toReadableAiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTreeLogicTest {

    @Test
    fun buildsMultiBranchTreeWithActiveHighlightAndSiblings() {
        val rows = listOf(
            TreeNodeInput("u1", null, "user", "question 1", 10L),
            TreeNodeInput("a1", "u1", "assistant", "answer 1", 20L, branchIndex = 0),
            TreeNodeInput("a2", "u1", "assistant", "answer 2", 30L, branchIndex = 1),
            TreeNodeInput("u2", "a2", "user", "follow up", 40L)
        )
        val graph = ConversationTreeBuilder.build(rows, activeNodeIds = setOf("u1", "a2", "u2"))

        assertEquals(4, graph.nodes.size)
        assertEquals(2, graph.branchCount)
        assertEquals(2, graph.maxDepth)
        assertEquals(1, graph.maxLane)

        val byId = graph.nodes.associateBy { it.id }
        assertTrue(byId["u1"]!!.isActive)
        assertTrue(byId["a2"]!!.isActive)
        assertTrue(byId["u2"]!!.isActive)
        assertFalse(byId["a1"]!!.isActive)

        assertEquals(0, byId["u1"]!!.lane)
        assertEquals(0, byId["a2"]!!.lane)
        assertEquals(0, byId["u2"]!!.lane)
        assertEquals(1, byId["a1"]!!.lane)

        assertEquals(listOf("a2", "a1"), byId["a2"]!!.siblingIds)
        assertTrue(graph.edges.any { it.fromId == "u1" && it.toId == "a2" && it.isActive })
        assertTrue(graph.edges.any { it.fromId == "u1" && it.toId == "a1" && !it.isActive })
    }

    @Test
    fun hiddenNodesAreCollapsedIntoVisibleAncestors() {
        val rows = listOf(
            TreeNodeInput("doc1", null, "user", "[文件] spec.pdf", 10L, isHidden = true),
            TreeNodeInput("u1", "doc1", "user", "summarize this", 20L),
            TreeNodeInput("a1", "u1", "assistant", "summary", 30L)
        )
        val graph = ConversationTreeBuilder.build(rows, activeNodeIds = setOf("doc1", "u1", "a1"))

        assertEquals(2, graph.nodes.size)
        val u1 = graph.nodes.first { it.id == "u1" }
        assertNull(u1.parentId)
        assertEquals(0, u1.depth)
        assertEquals(1, graph.nodes.first { it.id == "a1" }.depth)
    }

    @Test
    fun formatterAndTokenCounterWorkOnJvm() {
        val formatted = "x \\leq y \\rightarrow z".toReadableAiText()
        assertTrue(formatted.contains("≤"))
        assertTrue(formatted.contains("→"))

        val counter = TokenCounter()
        assertTrue(counter.estimateTokens("你好世界hello") > 0)
        assertEquals("1K", counter.formatTokenCount(1_200))
    }
}
