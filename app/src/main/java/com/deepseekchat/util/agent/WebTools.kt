package com.deepseekchat.util.agent

import com.deepseekchat.util.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class WebSearchConfig(
    val provider: String = SettingsManager.SEARCH_PROVIDER_AUTO,
    val apiKey: String = ""
)

object WebUrlSafety {
    fun isSafePublicUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase()?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return false
        if (host.isBlank()) return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false
        if (host == "::1" || host == "0:0:0:0:0:0:0:1") return false
        if (host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80:")) return false

        val ipv4Parts = host.split('.')
        if (ipv4Parts.size == 4 && ipv4Parts.all { it.toIntOrNull() in 0..255 }) {
            val a = ipv4Parts[0].toInt()
            val b = ipv4Parts[1].toInt()
            if (a == 0 || a == 10 || a == 127) return false
            if (a == 169 && b == 254) return false
            if (a == 172 && b in 16..31) return false
            if (a == 192 && b == 168) return false
        }
        return true
    }
}

internal object HtmlTextExtractor {
    private val scriptStyleRegex = Regex("<(script|style|noscript|svg|header|footer|nav)[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE)
    private val tagRegex = Regex("<[^>]+>")
    private val whitespaceRegex = Regex("\\s+")
    private val decEntityRegex = Regex("&#(\\d+);")
    private val hexEntityRegex = Regex("&#x([0-9a-fA-F]+);", RegexOption.IGNORE_CASE)

    fun stripTags(html: String): String {
        val withoutNoise = scriptStyleRegex.replace(html, " ")
        val text = tagRegex.replace(withoutNoise, " ")
        return decodeEntities(text).replace(whitespaceRegex, " ").trim()
    }

    fun decodeEntities(input: String): String = input
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&middot;", "·")
        .replace("&nbsp;", " ")
        .replace(hexEntityRegex) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 32..65535) code.toChar().toString() else ""
        }
        .replace(decEntityRegex) { m ->
            val code = m.groupValues[1].toIntOrNull()
            if (code != null && code in 32..65535) code.toChar().toString() else ""
        }
}

class WebSearchTool(
    private val client: OkHttpClient = defaultWebClient(),
    private val fastFallbackClient: OkHttpClient = shortTimeoutWebClient(),
    private val configProvider: () -> WebSearchConfig = { WebSearchConfig() }
) : AgentTool {
    override val name: String = "web_search"
    override val displayName: String = "联网搜索"
    override val description: String = "搜索公开网页资讯、技术文档、价格、最新动态等，返回前 5 条标题、链接与摘要。"
    override val argsHint: String = """{"query":"搜索关键词"}"""

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun execute(argsJson: String, context: AgentToolContext): AgentToolResult =
        withContext(Dispatchers.IO) {
            val query = parseArgString(argsJson, "query", json)
            if (query.isBlank()) {
                return@withContext AgentToolResult(
                    summaryTitle = "联网搜索失败",
                    outputText = "缺少必填参数 query",
                    isError = true
                )
            }

            val config = runCatching { configProvider() }.getOrDefault(WebSearchConfig())
            var apiErrorReason: String? = null

            // Tier 1: Official JSON Search APIs (Tavily / Bocha / Serper)
            if (config.provider != SettingsManager.SEARCH_PROVIDER_AUTO && config.apiKey.isNotBlank()) {
                val (providerLabel, apiResult) = when (config.provider) {
                    SettingsManager.SEARCH_PROVIDER_TAVILY ->
                        "Tavily" to runCatching { fetchTavily(query, config.apiKey) }
                    SettingsManager.SEARCH_PROVIDER_BOCHA ->
                        "博查 Bocha" to runCatching { fetchBocha(query, config.apiKey) }
                    SettingsManager.SEARCH_PROVIDER_SERPER ->
                        "Serper" to runCatching { fetchSerper(query, config.apiKey) }
                    else -> null to null
                }
                if (providerLabel != null && apiResult != null) {
                    val hits = apiResult.getOrNull()
                    if (!hits.isNullOrEmpty()) {
                        return@withContext buildSearchResult(query, providerLabel, hits)
                    }
                    apiErrorReason = "$providerLabel：${apiResult.exceptionOrNull()?.message ?: "未返回结果"}"
                }
            }

            // Tier 2: Hardened zero-config multi-source fallback
            val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
            val errors = mutableListOf<String>()
            if (apiErrorReason != null) errors.add(apiErrorReason)

            // 2.1 Bing Mobile HTML (with decoy relevance filter)
            val bingHtmlRes = runCatching {
                val html = fetchText(client, "https://cn.bing.com/search?q=$encoded&count=8", MOBILE_USER_AGENT)
                parseBingHtml(html)
            }
            val bingHtmlHits = bingHtmlRes.getOrNull().orEmpty()
            if (bingHtmlHits.isNotEmpty() && areHitsRelevantToQuery(query, bingHtmlHits)) {
                return@withContext buildSearchResult(query, "Bing", bingHtmlHits)
            }
            errors.add(
                when {
                    bingHtmlRes.isFailure -> "Bing 网页：${bingHtmlRes.exceptionOrNull()?.message}"
                    bingHtmlHits.isNotEmpty() -> "Bing 网页：返回内容与关键词不相关"
                    else -> "Bing 网页：未解析到结果"
                }
            )

            // 2.2 Bing RSS (with decoy relevance filter)
            val bingRssRes = runCatching {
                val xml = fetchText(client, "https://cn.bing.com/search?q=$encoded&format=rss", MOBILE_USER_AGENT)
                parseBingRss(xml)
            }
            val bingRssHits = bingRssRes.getOrNull().orEmpty()
            if (bingRssHits.isNotEmpty() && areHitsRelevantToQuery(query, bingRssHits)) {
                return@withContext buildSearchResult(query, "Bing RSS", bingRssHits)
            }
            errors.add(
                when {
                    bingRssRes.isFailure -> "Bing RSS：${bingRssRes.exceptionOrNull()?.message}"
                    bingRssHits.isNotEmpty() -> "Bing RSS：返回内容与关键词不相关"
                    else -> "Bing RSS：无结果"
                }
            )

            // 2.3 DuckDuckGo HTML (fast timeout so blocked networks fail fast)
            val ddgHtmlRes = runCatching {
                val html = fetchText(fastFallbackClient, "https://html.duckduckgo.com/html/?q=$encoded", MOBILE_USER_AGENT)
                parseDuckDuckGoHtml(html)
            }
            val ddgHtmlHits = ddgHtmlRes.getOrNull().orEmpty()
            if (ddgHtmlHits.isNotEmpty()) {
                return@withContext buildSearchResult(query, "DuckDuckGo", ddgHtmlHits)
            }
            ddgHtmlRes.exceptionOrNull()?.message?.let { errors.add("DDG：$it") }

            // 2.4 DuckDuckGo Instant Answer API (fast timeout)
            val ddgInstantRes = runCatching {
                val body = fetchText(
                    fastFallbackClient,
                    "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1",
                    MOBILE_USER_AGENT
                )
                parseDuckDuckGoInstantJson(body)
            }
            val ddgInstantHits = ddgInstantRes.getOrNull().orEmpty()
            if (ddgInstantHits.isNotEmpty()) {
                return@withContext buildSearchResult(query, "DuckDuckGo Instant", ddgInstantHits)
            }
            ddgInstantRes.exceptionOrNull()?.message?.let { errors.add("DDG Instant：$it") }

            val reason = errors.take(3).joinToString("；").ifBlank { "未解析到相关结果" }
            AgentToolResult(
                summaryTitle = "联网搜索未取得结果",
                outputText = "搜索「$query」暂不可用（$reason）。请避免猜测最新数据；可在「设置 → 联网搜索增强」配置免费 Tavily（月1000次）或博查 API Key 获得更稳定的联网搜索。",
                isError = true
            )
        }

    internal data class Hit(val title: String, val url: String, val snippet: String)

    private fun fetchTavily(query: String, apiKey: String): List<Hit> {
        val payload = buildJsonObject {
            put("api_key", apiKey)
            put("query", query)
            put("max_results", 5)
            put("search_depth", "basic")
            put("include_answer", false)
        }.toString()
        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .post(payload.toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
            .build()
        return parseTavilyJson(executeRequest(client, req))
    }

    private fun fetchBocha(query: String, apiKey: String): List<Hit> {
        val payload = buildJsonObject {
            put("query", query)
            put("summary", true)
            put("count", 5)
        }.toString()
        val req = Request.Builder()
            .url("https://api.bocha.cn/v1/web-search")
            .post(payload.toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .build()
        return parseBochaJson(executeRequest(client, req))
    }

    private fun fetchSerper(query: String, apiKey: String): List<Hit> {
        val payload = buildJsonObject {
            put("q", query)
            put("num", 5)
            put("hl", "zh-cn")
        }.toString()
        val req = Request.Builder()
            .url("https://google.serper.dev/search")
            .post(payload.toRequestBody(jsonMediaType))
            .header("X-API-KEY", apiKey)
            .header("Content-Type", "application/json")
            .build()
        return parseSerperJson(executeRequest(client, req))
    }

    private fun fetchText(targetClient: OkHttpClient, url: String, userAgent: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
            .build()
        return executeRequest(targetClient, req)
    }

    private fun executeRequest(targetClient: OkHttpClient, req: Request): String {
        targetClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val bytes = resp.body?.byteStream()?.use { stream -> readLimitedBytes(stream, 512 * 1024) }
                ?: error("空响应")
            return String(bytes, StandardCharsets.UTF_8)
        }
    }

    private fun buildSearchResult(query: String, source: String, hits: List<Hit>): AgentToolResult {
        val items = hits.mapIndexed { idx, hit ->
            AgentCheckItem(
                id = "web_${idx}_${hit.url.hashCode()}",
                label = hit.title,
                detail = buildString {
                    if (hit.snippet.isNotBlank()) append(hit.snippet).append("\n")
                    append("链接：").append(hit.url)
                },
                enabled = true,
                meta = source
            )
        }
        val text = hits.mapIndexed { idx, hit ->
            "[#${idx + 1}] ${hit.title}\n${hit.snippet}\nURL: ${hit.url}"
        }.joinToString("\n\n")
        return AgentToolResult(
            summaryTitle = "联网搜索：$query（${hits.size} 条 · $source）",
            outputText = text,
            items = items
        )
    }

    internal companion object {
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"

        private val parserJson = Json { ignoreUnknownKeys = true; isLenient = true }

        private val bingBlockRegex = Regex("""<li[^>]*class="[^"]*b_algo[^"]*"[^>]*>([\s\S]*?)</li>""", RegexOption.IGNORE_CASE)
        private val bingMobileLinkRegex = Regex("""<a[^>]*href="(https?://[^"]+)"[^>]*>[\s\S]*?<h2[^>]*>([\s\S]*?)</h2>[\s\S]*?</a>""", RegexOption.IGNORE_CASE)
        private val bingDesktopLinkRegex = Regex("""<h2[^>]*>[\s\S]*?<a[^>]*href="(https?://[^"]+)"[^>]*>([\s\S]*?)</a>[\s\S]*?</h2>""", RegexOption.IGNORE_CASE)
        private val bingH2Regex = Regex("""<h2[^>]*>([\s\S]*?)</h2>""", RegexOption.IGNORE_CASE)
        private val bingAnyLinkRegex = Regex("""<a[^>]*href="(https?://[^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        private val bingParagraphRegex = Regex("""<p[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
        private val bingCaptionRegex = Regex("""<div[^>]*class="[^"]*b_caption[^"]*"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)

        private val rssItemRegex = Regex("""<item>([\s\S]*?)</item>""", RegexOption.IGNORE_CASE)
        private val rssTitleRegex = Regex("""<title>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
        private val rssLinkRegex = Regex("""<link>([\s\S]*?)</link>""", RegexOption.IGNORE_CASE)
        private val rssDescRegex = Regex("""<description>([\s\S]*?)</description>""", RegexOption.IGNORE_CASE)
        private val cdataRegex = Regex("""^\s*<!\[CDATA\[([\s\S]*?)\]\]>\s*$""")

        private val ddgLinkRegex = Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        private val ddgSnippetRegex = Regex("""<a[^>]*class="result__snippet"[^>]*>([\s\S]*?)</a>|<div[^>]*class="result__snippet"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
        private val ddgUddgRegex = Regex("""[?&]uddg=([^&]+)""")

        private val asciiTokenRegex = Regex("""[a-z0-9]{2,}""")
        private val cjkRunRegex = Regex("""[\u4e00-\u9fa5]{2,}""")
        private val asciiStopWords = setOf(
            "the", "for", "and", "how", "what", "with", "date", "new", "latest",
            "from", "this", "that", "are", "was", "were", "about", "into", "when"
        )
        private val cjkStopWords = setOf(
            "最新", "参数", "价格", "什么", "怎么", "多少", "时间", "发布", "官网", "下载"
        )

        internal fun parseTavilyJson(body: String): List<Hit> {
            val root = runCatching { parserJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
            val results = root["results"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return emptyList()
            val seen = mutableSetOf<String>()
            val hits = mutableListOf<Hit>()
            for (elem in results) {
                val obj = elem as? JsonObject ?: continue
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val snippet = obj["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(220)
                if (title.isBlank() || !url.startsWith("http") || !seen.add(url)) continue
                hits.add(Hit(title, url, snippet))
                if (hits.size >= 5) break
            }
            return hits
        }

        internal fun parseBochaJson(body: String): List<Hit> {
            val root = runCatching { parserJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
            val dataObj = root["data"] as? JsonObject ?: return emptyList()
            val webPages = dataObj["webPages"] as? JsonObject ?: return emptyList()
            val values = webPages["value"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return emptyList()
            val seen = mutableSetOf<String>()
            val hits = mutableListOf<Hit>()
            for (elem in values) {
                val obj = elem as? JsonObject ?: continue
                val title = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val summary = obj["summary"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: obj["snippet"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (title.isBlank() || !url.startsWith("http") || !seen.add(url)) continue
                hits.add(Hit(title, url, summary.take(220)))
                if (hits.size >= 5) break
            }
            return hits
        }

        internal fun parseSerperJson(body: String): List<Hit> {
            val root = runCatching { parserJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
            val organic = root["organic"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return emptyList()
            val seen = mutableSetOf<String>()
            val hits = mutableListOf<Hit>()
            for (elem in organic) {
                val obj = elem as? JsonObject ?: continue
                val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val url = obj["link"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val snippet = obj["snippet"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().take(220)
                if (title.isBlank() || !url.startsWith("http") || !seen.add(url)) continue
                hits.add(Hit(title, url, snippet))
                if (hits.size >= 5) break
            }
            return hits
        }

        internal fun parseBingHtml(html: String): List<Hit> {
            val lower = html.lowercase()
            if ("captcha" in lower || "verify you are human" in lower || "人机验证" in html) {
                error("搜索源触发验证，已自动跳过")
            }
            val seen = mutableSetOf<String>()
            val hits = mutableListOf<Hit>()
            for (match in bingBlockRegex.findAll(html)) {
                val block = match.groupValues[1]
                val extracted = extractBingLinkAndTitle(block) ?: continue
                val (rawHref, rawTitle) = extracted
                val href = HtmlTextExtractor.decodeEntities(rawHref).trim()
                val title = HtmlTextExtractor.stripTags(rawTitle)
                if (title.isBlank() || !href.startsWith("http") || !seen.add(href)) continue

                val snippet = bingParagraphRegex.findAll(block)
                    .map { HtmlTextExtractor.stripTags(it.groupValues[1]) }
                    .filter { it.isNotBlank() }
                    .maxByOrNull { it.length }
                    ?: bingCaptionRegex.find(block)?.groupValues?.getOrNull(1)
                        ?.let { HtmlTextExtractor.stripTags(it) }
                    .orEmpty()

                hits.add(Hit(title, href, snippet.take(220)))
                if (hits.size >= 5) break
            }
            return hits
        }

        private fun extractBingLinkAndTitle(block: String): Pair<String, String>? {
            bingMobileLinkRegex.find(block)?.let { m ->
                return m.groupValues[1] to m.groupValues[2]
            }
            bingDesktopLinkRegex.find(block)?.let { m ->
                return m.groupValues[1] to m.groupValues[2]
            }
            val h2 = bingH2Regex.find(block)?.groupValues?.getOrNull(1)
            val link = bingAnyLinkRegex.find(block)?.groupValues?.getOrNull(1)
            if (!h2.isNullOrBlank() && !link.isNullOrBlank()) {
                return link to h2
            }
            return null
        }

        internal fun parseBingRss(xml: String): List<Hit> {
            val seen = mutableSetOf<String>()
            val hits = mutableListOf<Hit>()
            for (match in rssItemRegex.findAll(xml)) {
                val itemBlock = match.groupValues[1]
                val titleRaw = rssTitleRegex.find(itemBlock)?.groupValues?.getOrNull(1).orEmpty()
                val linkRaw = rssLinkRegex.find(itemBlock)?.groupValues?.getOrNull(1).orEmpty()
                val descRaw = rssDescRegex.find(itemBlock)?.groupValues?.getOrNull(1).orEmpty()

                val title = cleanXmlText(titleRaw)
                val url = HtmlTextExtractor.decodeEntities(unwrapCdata(linkRaw)).trim()
                val snippet = cleanXmlText(descRaw).take(220)
                if (title.isBlank() || !url.startsWith("http") || !seen.add(url)) continue
                hits.add(Hit(title, url, snippet))
                if (hits.size >= 5) break
            }
            return hits
        }

        internal fun parseDuckDuckGoHtml(html: String): List<Hit> {
            val lower = html.lowercase()
            if ("captcha" in lower || "anomaly" in lower || "verify you are human" in lower) {
                error("搜索源触发验证，已自动跳过")
            }
            val links = ddgLinkRegex.findAll(html).toList()
            val snippets = ddgSnippetRegex.findAll(html).toList()
            val seen = mutableSetOf<String>()
            val hits = mutableListOf<Hit>()
            for (i in links.indices) {
                val rawHref = HtmlTextExtractor.decodeEntities(links[i].groupValues[1]).trim()
                val cleanHref = resolveDuckDuckGoHref(rawHref)
                val title = HtmlTextExtractor.stripTags(links[i].groupValues[2])
                if (title.isBlank() || !cleanHref.startsWith("http") || !seen.add(cleanHref)) continue
                val snippetMatch = snippets.getOrNull(i)
                val snippetRaw = snippetMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                    ?: snippetMatch?.groupValues?.getOrNull(2).orEmpty()
                val snippet = HtmlTextExtractor.stripTags(snippetRaw).take(220)
                hits.add(Hit(title, cleanHref, snippet))
                if (hits.size >= 5) break
            }
            return hits
        }

        private fun resolveDuckDuckGoHref(rawHref: String): String {
            val normalized = if (rawHref.startsWith("//")) "https:$rawHref" else rawHref
            if (normalized.contains("/l/?") || normalized.contains("duckduckgo.com/l/")) {
                val uddg = ddgUddgRegex.find(normalized)?.groupValues?.getOrNull(1)
                if (!uddg.isNullOrBlank()) {
                    val decoded = runCatching {
                        URLDecoder.decode(uddg, StandardCharsets.UTF_8.name())
                    }.getOrNull()
                    if (!decoded.isNullOrBlank() && decoded.startsWith("http")) {
                        return decoded
                    }
                }
            }
            return normalized
        }

        internal fun parseDuckDuckGoInstantJson(body: String): List<Hit> {
            val root = runCatching { parserJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
            val seen = mutableSetOf<String>()
            val hits = mutableListOf<Hit>()

            val heading = root["Heading"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val abstractUrl = root["AbstractURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val abstractText = root["AbstractText"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (heading.isNotBlank() && abstractUrl.startsWith("http") && seen.add(abstractUrl)) {
                hits.add(Hit(heading, abstractUrl, abstractText.take(220)))
            }

            fun collectTopics(array: JsonArray?) {
                if (array == null || hits.size >= 5) return
                for (elem in array) {
                    if (hits.size >= 5) break
                    val obj = elem as? JsonObject ?: continue
                    val nested = obj["Topics"] as? JsonArray
                    if (nested != null) {
                        collectTopics(nested)
                        continue
                    }
                    val url = obj["FirstURL"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val text = obj["Text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (!url.startsWith("http") || text.isBlank() || !seen.add(url)) continue
                    val title = text.substringBefore(" - ").trim().take(60).ifBlank { text.take(60) }
                    hits.add(Hit(title, url, text.take(220)))
                }
            }

            collectTopics(root["RelatedTopics"] as? JsonArray)
            return hits
        }

        internal fun areHitsRelevantToQuery(query: String, hits: List<Hit>): Boolean {
            if (hits.isEmpty()) return false
            val tokens = extractQueryTokens(query)
            if (tokens.isEmpty()) return true
            val corpus = hits.joinToString("\n") { "${it.title} ${it.snippet} ${it.url}" }.lowercase()
            return tokens.any { token -> corpus.contains(token) }
        }

        private fun extractQueryTokens(query: String): Set<String> {
            val lower = query.lowercase()
            val tokens = mutableSetOf<String>()
            for (m in asciiTokenRegex.findAll(lower)) {
                val tok = m.value
                if (tok !in asciiStopWords) {
                    tokens.add(tok)
                }
            }
            for (m in cjkRunRegex.findAll(lower)) {
                val run = m.value
                if (run.length == 2) {
                    if (run !in cjkStopWords) tokens.add(run)
                } else {
                    for (i in 0..run.length - 2) {
                        val bigram = run.substring(i, i + 2)
                        if (bigram !in cjkStopWords) tokens.add(bigram)
                    }
                }
            }
            return tokens
        }

        private fun unwrapCdata(raw: String): String {
            val m = cdataRegex.find(raw)
            return if (m != null) m.groupValues[1] else raw
        }

        private fun cleanXmlText(raw: String): String {
            val unwrapped = unwrapCdata(raw)
            return HtmlTextExtractor.stripTags(HtmlTextExtractor.decodeEntities(unwrapped))
        }
    }
}

class FetchWebpageTool(
    private val client: OkHttpClient = defaultWebClient()
) : AgentTool {
    override val name: String = "fetch_webpage"
    override val displayName: String = "抓取网页正文"
    override val description: String = "抓取公开 HTTP/HTTPS 网页的正文文本并去噪截断（禁止内网/本地地址）。"
    override val argsHint: String = """{"url":"https://example.com/..."}"""

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val titleRegex = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)

    override suspend fun execute(argsJson: String, context: AgentToolContext): AgentToolResult =
        withContext(Dispatchers.IO) {
            val rawUrl = parseArgString(argsJson, "url", json)
            if (!WebUrlSafety.isSafePublicUrl(rawUrl)) {
                return@withContext AgentToolResult(
                    summaryTitle = "网页抓取已拦截",
                    outputText = "仅允许抓取公开 HTTP/HTTPS 网页，已拒绝访问：$rawUrl",
                    isError = true
                )
            }
            val result = runCatching {
                val req = Request.Builder()
                    .url(rawUrl)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val bytes = resp.body?.byteStream()?.use { stream -> readLimitedBytes(stream, 512 * 1024) }
                        ?: error("响应为空")
                    val html = String(bytes, StandardCharsets.UTF_8)
                    val title = titleRegex.find(html)?.groupValues?.getOrNull(1)
                        ?.let { HtmlTextExtractor.stripTags(it) }
                        ?.takeIf { it.isNotBlank() }
                        ?: rawUrl
                    val bodyText = HtmlTextExtractor.stripTags(html).take(4_500)
                    if (bodyText.isBlank()) error("未提取到有效正文")
                    title to bodyText
                }
            }
            result.fold(
                onSuccess = { (title, body) ->
                    AgentToolResult(
                        summaryTitle = "已读取网页：${title.take(28)}",
                        outputText = "标题：$title\n来源：$rawUrl\n\n$body"
                    )
                },
                onFailure = { err ->
                    AgentToolResult(
                        summaryTitle = "网页抓取失败",
                        outputText = "无法抓取 $rawUrl：${err.message}",
                        isError = true
                    )
                }
            )
        }
}

internal fun defaultWebClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .followRedirects(true)
    .build()

internal fun shortTimeoutWebClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(4, TimeUnit.SECONDS)
    .readTimeout(5, TimeUnit.SECONDS)
    .followRedirects(true)
    .build()

internal fun readLimitedBytes(input: java.io.InputStream, maxBytes: Int): ByteArray {
    val buffer = ByteArray(8192)
    val out = java.io.ByteArrayOutputStream()
    var total = 0
    while (total < maxBytes) {
        val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
        if (read <= 0) break
        out.write(buffer, 0, read)
        total += read
    }
    return out.toByteArray()
}

internal fun parseArgString(argsJson: String, key: String, json: Json): String {
    val obj = runCatching { json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
        ?: return ""
    return obj[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
}
