package com.deepseekchat

import com.deepseekchat.data.local.entity.AgentStepEntity
import com.deepseekchat.data.remote.DeepSeekApi
import com.deepseekchat.util.agent.AgentAction
import com.deepseekchat.util.agent.AgentCheckItem
import com.deepseekchat.util.agent.AgentProtocolParser
import com.deepseekchat.util.agent.AgentStepTreeHelper
import com.deepseekchat.util.agent.MathAndTimeEvaluator
import com.deepseekchat.util.agent.WebSearchTool
import com.deepseekchat.util.agent.WebUrlSafety
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentWorkflowLogicTest {

    @Test
    fun mathAndTimeEvaluatorHandlesPrecedencePercentFunctionsAndErrors() {
        assertEquals("14", MathAndTimeEvaluator.evaluateExpression("2 + 3 * 4").getOrThrow())
        assertEquals("20", MathAndTimeEvaluator.evaluateExpression("(2 + 3) * 4").getOrThrow())
        assertEquals("115", MathAndTimeEvaluator.evaluateExpression("100 * (1 + 15%)").getOrThrow())
        assertEquals("5", MathAndTimeEvaluator.evaluateExpression("sqrt(9) + abs(-2)").getOrThrow())
        assertEquals("8", MathAndTimeEvaluator.evaluateExpression("2 ^ 3").getOrThrow())
        assertEquals("1", MathAndTimeEvaluator.evaluateExpression("10 % 3").getOrThrow())
        assertTrue(MathAndTimeEvaluator.evaluateExpression("10 / 0").isFailure)

        val diff = MathAndTimeEvaluator.evaluateTimeOp("days_between", "2026-01-01", "2026-01-11").getOrThrow()
        assertTrue(diff.contains("10"))
        val added = MathAndTimeEvaluator.evaluateTimeOp("add_days", "2026-01-01", "5").getOrThrow()
        assertTrue(added.contains("2026-01-06"))
    }

    @Test
    fun protocolParserHandlesToolAnalysisFinalAndPlainTextFallback() {
        val tool = AgentProtocolParser.parse(
            """```json
            {"action":"tool","thought":"先查一下","tool":"web_search","args":{"query":"DeepSeek V4.1"}}
            ```"""
        )
        assertTrue(tool is AgentAction.CallTool)
        tool as AgentAction.CallTool
        assertEquals("web_search", tool.toolName)
        assertTrue(tool.argsJson.contains("DeepSeek V4.1"))

        val analysis = AgentProtocolParser.parse(
            """{"action":"analysis","title":"核心指标","content":"超时 4500ms"}"""
        )
        assertTrue(analysis is AgentAction.Analysis)
        assertEquals("核心指标", (analysis as AgentAction.Analysis).title)

        val finalAction = AgentProtocolParser.parse(
            """{"action":"final","content":"最终结论如下"}"""
        )
        assertTrue(finalAction is AgentAction.FinalAnswer)
        assertEquals("最终结论如下", (finalAction as AgentAction.FinalAnswer).content)

        val fallback = AgentProtocolParser.parse("这是普通文本回复，没有 JSON")
        assertTrue(fallback is AgentAction.FinalAnswer)
        assertEquals("这是普通文本回复，没有 JSON", (fallback as AgentAction.FinalAnswer).content)
    }

    @Test
    fun stepTreeHelperIsolatesAncestorsSwitchesBranchesAndFiltersItems() {
        val s1 = step(id = "s1", parent = null, idx = 1, model = "deepseek-flash", active = true)
        val s2a = step(id = "s2a", parent = "s1", idx = 2, model = "deepseek-flash", active = false, branch = 0)
        val s3a = step(id = "s3a", parent = "s2a", idx = 3, model = "deepseek-flash", active = false, type = "final", output = "A 回答")
        val s2b = step(id = "s2b", parent = "s1", idx = 2, model = "deepseek-v4-pro", active = true, branch = 1)
        val s3b = step(id = "s3b", parent = "s2b", idx = 3, model = "deepseek-v4-pro", active = true, type = "final", output = "B 回答")
        val all = listOf(s1, s2a, s3a, s2b, s3b)

        val active = AgentStepTreeHelper.getActiveChain(all)
        assertEquals(listOf("s1", "s2b", "s3b"), active.map { it.id })

        val ancestors = AgentStepTreeHelper.getAncestorsBefore(all, "s2b")
        assertEquals(listOf("s1"), ancestors.map { it.id })

        val siblings = AgentStepTreeHelper.getSiblings(all, "s2b")
        assertEquals(listOf("s2a", "s2b"), siblings.map { it.id })

        val chainA = AgentStepTreeHelper.getBranchChainThrough(all, "s2a")
        assertEquals(listOf("s1", "s2a", "s3a"), chainA.map { it.id })

        val summary = AgentStepTreeHelper.summarize(all)
        assertEquals(3, summary.activeStepCount)
        assertEquals(2, summary.branchVersionCount)

        val items = listOf(
            AgentCheckItem(id = "1", label = "保留文档", detail = "有效内容 A", enabled = true),
            AgentCheckItem(id = "2", label = "旧版文档", detail = "废弃内容 B", enabled = false)
        )
        val filteredText = AgentStepTreeHelper.buildEffectiveCheckpointText(s1, items)
        assertTrue(filteredText.contains("有效内容 A"))
        assertFalse(filteredText.contains("废弃内容 B"))

        val sig1 = AgentStepTreeHelper.normalizeToolSignature("Web_Search", """{ "query" : "abc" }""")
        val sig2 = AgentStepTreeHelper.normalizeToolSignature("web_search", """{"query":"abc"}""")
        assertEquals(sig1, sig2)
    }

    @Test
    fun smartComparePairPicksCurrentAndAdjacentPreviousSibling() {
        val list = listOf("v1", "v2", "v3")
        assertEquals("v3" to "v2", AgentStepTreeHelper.pickSmartComparePair(list, "v3") { it })
        assertEquals("v2" to "v1", AgentStepTreeHelper.pickSmartComparePair(list, "v2") { it })
        assertEquals("v1" to "v2", AgentStepTreeHelper.pickSmartComparePair(list, "v1") { it })
        assertEquals(null, AgentStepTreeHelper.pickSmartComparePair(listOf("only"), "only") { it })
    }

    @Test
    fun webUrlSafetyBlocksLocalAndPrivateHosts() {
        assertTrue(WebUrlSafety.isSafePublicUrl("https://example.com/docs"))
        assertTrue(WebUrlSafety.isSafePublicUrl("http://cn.bing.com/search?q=test"))
        assertFalse(WebUrlSafety.isSafePublicUrl("http://localhost:8080/admin"))
        assertFalse(WebUrlSafety.isSafePublicUrl("http://127.0.0.1:11434/v1"))
        assertFalse(WebUrlSafety.isSafePublicUrl("http://192.168.1.1/"))
        assertFalse(WebUrlSafety.isSafePublicUrl("http://10.0.0.5/internal"))
        assertFalse(WebUrlSafety.isSafePublicUrl("http://172.16.0.1/"))
        assertFalse(WebUrlSafety.isSafePublicUrl("file:///etc/passwd"))
        assertFalse(WebUrlSafety.isSafePublicUrl("javascript:alert(1)"))
    }

    @Test
    fun parseBingHtmlHandlesMobileAndDesktopLayoutsAndEntities() {
        val html = """
            <ul>
              <li class="b_algo" data-id="1">
                <link rel="stylesheet" href="/rp/test.css" type="text/css"/>
                <a href="https://www.deepseek.com/?a=1&amp;b=2" target="_blank">
                  <h2>DeepSeek &#183; Into the Unknown</h2>
                </a>
                <div class="b_caption"><p>DeepSeek 官方模型与 API 文档。</p></div>
              </li>
              <li class="b_algo" data-id="2">
                <h2><a href="https://book.kotlincn.net/text/getting-started.html">入门 &#183; Kotlin 官方文档</a></h2>
                <p>Kotlin 协程与异步编程指南。</p>
              </li>
            </ul>
        """.trimIndent()
        val hits = WebSearchTool.parseBingHtml(html)
        assertEquals(2, hits.size)
        assertEquals("https://www.deepseek.com/?a=1&b=2", hits[0].url)
        assertEquals("DeepSeek · Into the Unknown", hits[0].title)
        assertTrue(hits[0].snippet.contains("官方文档") || hits[0].snippet.contains("API 文档"))
        assertEquals("https://book.kotlincn.net/text/getting-started.html", hits[1].url)
        assertEquals("入门 · Kotlin 官方文档", hits[1].title)
    }

    @Test
    fun parseBingRssUnwrapsCdataAndDecodesEntities() {
        val xml = """
            <rss version="2.0"><channel>
              <item>
                <title><![CDATA[小米官网 &#183; 首页]]></title>
                <link>https://www.mi.com/index.html?a=1&amp;b=2</link>
                <description>&lt;b&gt;Xiaomi&lt;/b&gt; 人车家全生态 &amp;amp; 手机。</description>
              </item>
              <item>
                <title></title>
                <link>https://invalid.example.com</link>
                <description>empty title should skip</description>
              </item>
            </channel></rss>
        """.trimIndent()
        val hits = WebSearchTool.parseBingRss(xml)
        assertEquals(1, hits.size)
        assertEquals("小米官网 · 首页", hits[0].title)
        assertEquals("https://www.mi.com/index.html?a=1&b=2", hits[0].url)
        assertTrue(hits[0].snippet.contains("Xiaomi"))
        assertTrue(hits[0].snippet.contains("手机"))
    }

    @Test
    fun parseSearchApiJsonResponsesAndDdgInstant() {
        val tavilyHits = WebSearchTool.parseTavilyJson(
            """{"results":[
              {"title":"Tavily Result","url":"https://tavily.com/docs","content":"Fast AI search"},
              {"title":"","url":"https://skip.me","content":"skip"}
            ]}"""
        )
        assertEquals(1, tavilyHits.size)
        assertEquals("Tavily Result", tavilyHits[0].title)
        assertEquals("https://tavily.com/docs", tavilyHits[0].url)

        val bochaHits = WebSearchTool.parseBochaJson(
            """{"data":{"webPages":{"value":[
              {"name":"博查搜索","url":"https://bocha.cn/news","summary":"国内直连摘要"},
              {"name":"备选摘要","url":"https://bocha.cn/news2","snippet":"使用 snippet 兜底"}
            ]}}}"""
        )
        assertEquals(2, bochaHits.size)
        assertEquals("国内直连摘要", bochaHits[0].snippet)
        assertEquals("使用 snippet 兜底", bochaHits[1].snippet)

        val serperHits = WebSearchTool.parseSerperJson(
            """{"organic":[
              {"title":"Google via Serper","link":"https://example.org/serper","snippet":"Organic snippet"}
            ]}"""
        )
        assertEquals(1, serperHits.size)
        assertEquals("https://example.org/serper", serperHits[0].url)

        val ddgInstantHits = WebSearchTool.parseDuckDuckGoInstantJson(
            """{
              "Heading":"DeepSeek",
              "AbstractURL":"https://en.wikipedia.org/wiki/DeepSeek",
              "AbstractText":"DeepSeek is an AI company.",
              "RelatedTopics":[
                {"Topics":[
                  {"FirstURL":"https://www.deepseek.com/","Text":"DeepSeek - Official site"}
                ]}
              ]
            }"""
        )
        assertEquals(2, ddgInstantHits.size)
        assertEquals("DeepSeek", ddgInstantHits[0].title)
        assertEquals("https://www.deepseek.com/", ddgInstantHits[1].url)
    }

    @Test
    fun parseDuckDuckGoHtmlDecodesUddgRedirect() {
        val html = """
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fwww.deepseek.com%2Fdocs">DeepSeek Docs</a>
            <a class="result__snippet">Official API documentation</a>
        """.trimIndent()
        val hits = WebSearchTool.parseDuckDuckGoHtml(html)
        assertEquals(1, hits.size)
        assertEquals("https://www.deepseek.com/docs", hits[0].url)
    }

    @Test
    fun relevanceFilterRejectsDecoyHitsAndAcceptsValidHits() {
        val decoy = listOf(
            WebSearchTool.Hit("QuickLook 空格键预览", "https://quicklook-fm.net/", "Windows 快速预览工具")
        )
        assertFalse(WebSearchTool.areHitsRelevantToQuery("比亚迪 汉 价格", decoy))

        val validCar = listOf(
            WebSearchTool.Hit("比亚迪汉DM-i 价格参数", "https://car.example.com/han", "新款指导价")
        )
        assertTrue(WebSearchTool.areHitsRelevantToQuery("比亚迪 汉 价格", validCar))

        val validBrand = listOf(
            WebSearchTool.Hit("DeepSeek | Into the Unknown", "https://www.deepseek.com/", "AI models")
        )
        assertTrue(WebSearchTool.areHitsRelevantToQuery("DeepSeek", validBrand))
    }

    @Test
    fun parseModelsListJsonHandlesRelayVariantsAndPagination() {
        val openaiPage = DeepSeekApi.parseModelsListJson(
            """{"data":[{"id":"claude-sonnet-4"},{"id":"gpt-4o"},{"id":""},{"bad":1}]}"""
        )
        assertEquals(listOf("claude-sonnet-4", "gpt-4o"), openaiPage.models)
        assertFalse(openaiPage.hasMore)

        val relayModelsObj = DeepSeekApi.parseModelsListJson(
            """{"models":[{"name":"qwen-max"},{"model":"deepseek-r1"},{"id":"gpt-4.1"}]}"""
        )
        assertEquals(listOf("qwen-max", "deepseek-r1", "gpt-4.1"), relayModelsObj.models)

        val topLevelArray = DeepSeekApi.parseModelsListJson("""["m1","m2",""]""")
        assertEquals(listOf("m1", "m2"), topLevelArray.models)

        val paged = DeepSeekApi.parseModelsListJson(
            """{"data":[{"id":"a"}],"has_more":true,"last_id":"a"}"""
        )
        assertEquals(listOf("a"), paged.models)
        assertTrue(paged.hasMore)
        assertEquals("a", paged.nextCursor)
        assertEquals("after_id", paged.cursorParam)
    }

    private fun step(
        id: String,
        parent: String?,
        idx: Int,
        model: String,
        active: Boolean,
        branch: Int = 0,
        type: String = "tool",
        output: String = "out-$id"
    ) = AgentStepEntity(
        id = id,
        messageId = "msg-1",
        conversationId = "conv-1",
        parentStepId = parent,
        branchIndex = branch,
        stepIndex = idx,
        stepType = type,
        title = "title-$id",
        toolName = if (type == "tool") "web_search" else null,
        model = model,
        outputText = output,
        isActive = active,
        createdAt = idx.toLong() * 100L + branch
    )
}
