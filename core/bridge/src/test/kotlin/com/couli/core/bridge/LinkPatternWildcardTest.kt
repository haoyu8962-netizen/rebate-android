package com.couli.core.bridge

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

// 统一规则写法的解释：path_patterns 是通配符，不是正则（specs/link-patterns.yaml 文件头）。两个星号匹配任意字符（含斜杠与换行），
// 一个星号匹配不含斜杠的任意字符，其余按字面、区分大小写，整条路径匹配。用例全在 specs/link-pattern-vectors.json，三端同一份。
class LinkPatternWildcardTest {
    private val vectors = LinkPatternVectors.patterns
    private val realTable = LinkPatternVectors.table(LinkPatternVectors.REAL_TABLE)

    /** 包内表替身：只有一个当前表里没有的平台域名，用来分辨这次判定用的是哪一层。 */
    private val bundled = tableOf(rule(LinkCategory.UNION_HOST, BUNDLED_HOST))
    private val policy = ExternalNavPolicy(bundled)

    private fun tableOf(vararg rules: JsonObject): JsonObject =
        JsonObject(mapOf("version" to JsonPrimitive("t"), "rules" to JsonArray(rules.toList())))

    private fun rule(
        category: String,
        host: String,
        vararg patterns: JsonElement,
    ): JsonObject =
        JsonObject(
            mapOf(
                "platform" to JsonPrimitive("taobao"),
                "category" to JsonPrimitive(category),
                "hosts" to JsonArray(listOf(JsonPrimitive(host))),
                "path_patterns" to JsonArray(patterns.toList()),
            ),
        )

    private fun action(
        url: String,
        patterns: JsonObject?,
    ): String = policy.decide(url, isMainFrame = true, isNewWindow = false, linkPatterns = patterns).actionRaw

    @Test
    fun vectorFileIsTheSharedOne() {
        assertEquals("三端逐字节相同", "a1910f927325b8b6", LinkPatternVectors.sha16(LinkPatternVectors.PATTERNS_FILE))
        assertEquals("pattern_cases", 99, vectors.rows("pattern_cases").size)
        assertEquals("invalid_patterns", 41, vectors.getValue("invalid_patterns").jsonArray.size)
        assertEquals("valid_patterns", 26, vectors.getValue("valid_patterns").jsonArray.size)
        assertEquals("url_cases", 43, vectors.rows("url_cases").size)
    }

    @Test
    fun pathPatternsAreWildcardsMatchedAgainstTheWholePath() {
        for (category in listOf(LinkCategory.PRODUCT, LinkCategory.PROMO)) {
            val wrong =
                vectors.rows("pattern_cases").filter { case ->
                    val table = LinkPatterns.parse(tableOf(rule(category, HOST, case.getValue("pattern"))))
                    val hit = table?.matches(NormalizedUrl(HOST, null, case.text("path")))?.isNotEmpty()
                    hit != case.flag("match")
                }
            assertEquals("$category：与预期不一致的用例", emptyList<String>(), wrong.map { it.text("name") })
        }
    }

    /** 任何一条模式不合格，整张表都算坏表；union_host 的模式不参与匹配，但写了也要合格。 */
    @Test
    fun anyInvalidPatternMakesTheWholeTableBad() {
        for (category in listOf(LinkCategory.PRODUCT, LinkCategory.PROMO, LinkCategory.UNION_HOST)) {
            val accepted =
                vectors.getValue("invalid_patterns").jsonArray.filter { pattern ->
                    val good = rule(LinkCategory.UNION_HOST, "good.example.test")
                    LinkPatterns.isValid(tableOf(good, rule(category, HOST, JsonPrimitive("/ok"), pattern)))
                }
            assertEquals("$category：应当不合格的模式", emptyList<JsonElement>(), accepted)
        }
    }

    @Test
    fun validPatternsKeepTheTable() {
        for (category in listOf(LinkCategory.PRODUCT, LinkCategory.PROMO, LinkCategory.UNION_HOST)) {
            val rejected =
                vectors.getValue("valid_patterns").jsonArray.filterNot { pattern ->
                    LinkPatterns.isValid(tableOf(rule(category, HOST, pattern)))
                }
            assertEquals("$category：应当合格的模式", emptyList<JsonElement>(), rejected)
        }
    }

    @Test
    fun aTableWithAnInvalidPatternFallsBackToTheBundledTable() {
        val bad = tableOf(rule(LinkCategory.UNION_HOST, HOST), rule(LinkCategory.PRODUCT, HOST, JsonPrimitive("^/item$")))
        assertNull(LinkPatterns.parse(bad))
        assertEquals("按包内表判定", ExternalNavAction.BLOCK, action("https://$BUNDLED_HOST/", bad))
        assertEquals("不与坏表逐条合并", ExternalNavAction.LOAD, action("https://$HOST/item", bad))
    }

    /** 真实规则表整表可用：判定取当前层，不回落到包内表。 */
    @Test
    fun theRealTableIsAcceptedAndUsedAsTheCurrentLayer() {
        assertNotNull(LinkPatterns.parse(realTable))
        assertEquals("规则条数", realTable.rows("rules").size, policy.ruleCount(realTable))
        assertEquals("当前层里没有的域名照常加载", ExternalNavAction.LOAD, action("https://$BUNDLED_HOST/", realTable))
        assertEquals("没有当前层时才用包内表", ExternalNavAction.BLOCK, action("https://$BUNDLED_HOST/", null))
    }

    @Test
    fun urlCasesHitTheExpectedCategories() {
        for (case in vectors.rows("url_cases")) {
            val name = case.text("name")
            val url = case.text("url")
            val patterns = LinkPatternVectors.table(case.text("table"))
            val expected = case.texts("categories").toSet()
            val normalized = checkNotNull(NormalizedUrl.parse(url)) { "$name：地址解析不了" }
            val actual = LinkPatterns.parse(patterns)?.matches(normalized)?.map { it.category }
            assertEquals("$name：类别", expected, actual?.toSet())
            assertEquals("$name：去向", case.text("action"), action(url, patterns))
            assertEquals("$name：系统浏览器出口", expected.isEmpty(), policy.canOpenInBrowser(url, patterns))
        }
    }

    /** product、promo 的 path_patterns 为空数组时仍是整域命中。 */
    @Test
    fun emptyPathPatternsStillMeanTheWholeHost() {
        for (category in listOf(LinkCategory.PRODUCT, LinkCategory.PROMO)) {
            val table = checkNotNull(LinkPatterns.parse(tableOf(rule(category, HOST))))
            val hits = table.matches(NormalizedUrl(HOST, null, "/any/path"))
            assertEquals(listOf(category), hits.map { it.category })
        }
    }

    private companion object {
        const val HOST = "item.example.test"
        const val BUNDLED_HOST = "bundled-only.example.test"
    }
}
