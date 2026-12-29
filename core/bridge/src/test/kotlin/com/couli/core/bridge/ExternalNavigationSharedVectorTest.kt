package com.couli.core.bridge

import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三端共用的第三方页导航向量（specs/external-navigation.vectors.json，原样拷自 rebate-platform）里，[ExternalNavPolicy] 的两个判定函数
 * 能表达的用例。notice 与 parse_url 不在返回值里，不比。
 *
 * 不跑的用例都在 [INEXPRESSIBLE] 与 [NORMALISATION_CASES] 里具名列出并逐条复核，条数固定，不静默跳过。
 */
class ExternalNavigationSharedVectorTest {
    private val vectors = LinkPatternVectors.navigation
    private val tables = vectors.child("rule_tables")
    private val policy = ExternalNavPolicy(tables.child(BUNDLED))
    private val cases = vectors.rows("navigation_cases")

    /** 用例声明了哪几层就给第一层；只剩包内快照时传 null，由被测策略自行回落。 */
    private fun current(case: JsonObject): JsonObject? {
        val layer = case.texts("tables").first()
        return if (layer == BUNDLED) null else tables.child(layer)
    }

    private fun decide(case: JsonObject): String {
        val frame = case.text("frame")
        assertTrue("不认识的框架 $frame", frame in FRAMES)
        return policy.decide(case.text("url"), frame != "subframe", frame == "new_window", current(case)).actionRaw
    }

    private fun expected(case: JsonObject): String = ACTIONS.getValue(case.child("expected").text("action"))

    /** 按备注的开头找用例，必须恰好一条。 */
    private fun named(note: String): JsonObject {
        val found = cases.filter { it.text("note").startsWith(note) }
        assertEquals("备注以「$note」开头的用例", 1, found.size)
        return found.single()
    }

    /** 判定函数的签名里没有的输入；都是默认值时为 null。 */
    private fun missingInput(case: JsonObject): String? {
        val switches = case.child("switches")
        val switchesOn = switches.flag("union_host_block") == true && switches.flag("product_intercept") == true
        return when {
            case.flag("download") == true -> DOWNLOAD
            case.flag("basic_mode") == true -> BASIC_MODE
            !switchesOn -> SWITCHES
            else -> null
        }
    }

    @Test
    fun vectorFileIsTheUpstreamOne() {
        assertEquals("与 rebate-platform 逐字节相同", "bae74b31e9c04734", LinkPatternVectors.sha16(LinkPatternVectors.NAVIGATION_FILE))
        assertEquals(54, cases.size)
        assertEquals(9, vectors.rows("open_in_browser_cases").size)
    }

    @Test
    fun everyExpressibleNavigationCaseMatches() {
        val skipped = (INEXPRESSIBLE.keys + NORMALISATION_CASES.keys).map { named(it) }
        assertEquals("跳过的条数", 14, skipped.size)
        val run = cases.filterNot { it in skipped }
        assertEquals("实际跑的条数", 40, run.size)
        for (case in run) {
            val note = case.text("note")
            assertEquals("$note：取用的层", case.child("expected").text("table_used"), case.texts("tables").first())
            assertEquals(note, expected(case), decide(case))
        }
    }

    /** 清单里的每一条确实带着判定函数没有的输入，且没有漏列。 */
    @Test
    fun inexpressibleCasesReallyNeedInputsOutsideTheSignature() {
        for ((note, input) in INEXPRESSIBLE) {
            assertEquals(note, input, missingInput(named(note)))
        }
        assertEquals("需要其他输入的用例条数", INEXPRESSIBLE.size, cases.count { missingInput(it) != null })
    }

    /** 按现行 URL 规范化逐条核对；清单须与向量保持同步。 */
    @Test
    fun normalisationCasesFollowTheListedActions() {
        for ((note, actual) in NORMALISATION_CASES) {
            val case = named(note)
            assertEquals("$note：去向", actual, decide(case))
            assertNotEquals("$note：清单需要更新", expected(case), actual)
        }
    }

    @Test
    fun openInBrowserCasesMatch() {
        for (case in vectors.rows("open_in_browser_cases")) {
            val allowed = case.child("expected").flag("can_open_in_browser")
            assertEquals(case.text("note"), allowed, policy.canOpenInBrowser(case.text("url"), current(case)))
        }
    }

    private companion object {
        const val BUNDLED = "bundled"
        const val SWITCHES = "开关不是默认值"
        const val BASIC_MODE = "基本模式"
        const val DOWNLOAD = "下载"

        val FRAMES = setOf("initial", "main", "subframe", "new_window")

        /** 向量的动作 → 客户端的去向。 */
        val ACTIONS =
            mapOf(
                "allow" to ExternalNavAction.LOAD,
                "parse" to ExternalNavAction.TO_NATIVE_PRODUCT,
                "block" to ExternalNavAction.BLOCK,
                "cancel" to ExternalNavAction.CANCEL_REPORT,
            )

        /** 需要签名以外的输入（由容器接线另判）：备注开头 → 缺的输入。 */
        val INEXPRESSIBLE =
            mapOf(
                "product_intercept off: product page is blocked" to SWITCHES,
                "basic mode: no parsing" to BASIC_MODE,
                "union_host_block unreadable" to SWITCHES,
                "union_host_block off (only after option B)" to SWITCHES,
                "union_host_block off governs only" to SWITCHES,
                "both switches off" to SWITCHES,
                "basic mode new window" to BASIC_MODE,
                "download response on an allowed page" to DOWNLOAD,
                "download from a platform domain" to DOWNLOAD,
                "download from a malformed https URL" to DOWNLOAD,
                "blob: download" to DOWNLOAD,
                "data: download" to DOWNLOAD,
            )

        /** URL 规范化由各端现行实现决定，不在本次写法统一的范围；这里按备注开头列出，值为去向。 */
        val NORMALISATION_CASES =
            mapOf(
                "invalid port" to ExternalNavAction.LOAD,
                "lone percent sign" to ExternalNavAction.CANCEL_REPORT,
            )
    }
}
