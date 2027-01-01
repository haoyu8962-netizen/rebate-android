package com.couli.app.me

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/** 账号状态页与申诉页规则用例共用的报文（契约 RiskInfo、Appeal、AppealListData 的形状）与看页面的断言；不实现产品规则。 */
@Suppress("TooManyFunctions")
internal class RiskAppealKit(
    private val rule: ComposeContentTestRule,
) : AutoCloseable {
    val host = RiskVisualTestHost(rule)
    val api get() = host.api

    override fun close() = host.close()

    // ---------------------------------------------------------------- 服务端现在的答复

    fun server(
        risk: JsonObject,
        vararg appeals: JsonObject,
        bindings: List<JsonElement> = emptyList(),
    ) {
        val me = RiskVisualFixtures.obj("profile") + mapOf("risk" to risk, "union_bindings" to JsonArray(bindings))
        api.answers[RiskVisualApi.GET_ME] = RiskVisualFixtures.ok(JsonObject(me))
        api.answers[RiskVisualApi.LIST_APPEALS] = page(*appeals)
    }

    fun lists(): List<ApiCall> = api.calls.filter { it.operationId == RiskVisualApi.LIST_APPEALS }

    fun submits(): Int = api.count(RiskVisualApi.SUBMIT)

    /** 从现在起挂住 [operation] 里满足 [only] 的请求；之前已经挂住的各等各的放行器。答复按放行那一刻的 [server]。 */
    fun hold(
        operation: String,
        only: (ApiCall) -> Boolean = { true },
    ): CompletableDeferred<Unit> {
        api.holdOp = operation
        api.holdIf = only
        return host.holdSubmit()
    }

    fun holdList(): CompletableDeferred<Unit> = hold(RiskVisualApi.LIST_APPEALS)

    /** 第一页照常答复，挂住往后的页。 */
    fun holdLaterPages(): CompletableDeferred<Unit> = hold(RiskVisualApi.LIST_APPEALS) { it.query.orEmpty().contains("cursor=") }

    // ---------------------------------------------------------------- 打开页面

    fun openRisk(entered10006: Boolean = false) = open(RiskVisualTestHost.RISK_NOTICE, entered10006)

    fun openAppeal(entered10006: Boolean = false) = open(RiskVisualTestHost.APPEAL, entered10006)

    private fun open(
        route: String,
        entered10006: Boolean,
    ) {
        host.launchStack(route, entered10006)
        read()
    }

    /** 读取都有了结果：不再显示加载中。 */
    fun read() {
        val loading = AppMeTexts.text("me.loading")
        eventually("页面读完") { api.count(RiskVisualApi.GET_ME) > 0 && says().none { it.contains(loading) } }
    }

    /** 等到 [condition] 成立；等不到就是断言失败，并带上页面上的文字。 */
    fun eventually(
        what: String,
        condition: () -> Boolean,
    ) {
        val reached = runCatching { host.settle(what, condition) }.isSuccess
        assertTrue("$what：${says()}", reached)
    }

    fun switchTo(
        account: String,
        epoch: Long,
    ) {
        rule.runOnUiThread { host.env.identityFlow.value = RiskVisualEnv.member(account, epoch) }
        read()
    }

    // ---------------------------------------------------------------- 看页面

    fun says(): List<String> =
        rule
            .onRoot()
            .fetchSemanticsNode()
            .pvFlatten()
            .spokenAll()

    fun assertSays(sentence: String) = assertTrue("应出现「$sentence」：${says()}", says().any { it.contains(sentence) })

    fun assertNeverSays(vararg phrases: String) =
        phrases.forEach { phrase ->
            assertEquals("不应出现「$phrase」", emptyList<String>(), says().filter { it.contains(phrase) })
        }

    fun hasBack(): Boolean =
        rule
            .onAllNodes(hasContentDescription(AppMeTexts.text("me.back")), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .isNotEmpty()

    /** 申诉页：没有表单，也没有再次提交的入口。 */
    fun assertNoWayToAppeal(why: String) {
        assertFalse("$why：没有表单", host.has(MeTags.APPEAL_INPUT) || host.has(MeTags.APPEAL_SUBMIT))
        assertFalse("$why：没有再次提交的入口", host.has(MeTags.APPEAL_AGAIN))
    }

    /** 申诉页：现在能申诉——表单已打开，或给了再次提交的入口。 */
    fun assertCanAppeal(why: String) = assertTrue("$why：能提交申诉：${says()}", host.has(MeTags.APPEAL_INPUT) || host.has(MeTags.APPEAL_AGAIN))

    /** 账号状态页：不给【提交申诉】，出口还在。 */
    fun assertRiskOffersNoSubmit(why: String) {
        assertTrue("$why：在账号状态页", host.has(MeTags.RISK_PAGE))
        assertFalse("$why：没有主按钮", host.has(MeTags.RISK_PRIMARY))
        assertEquals("$why：没有【提交申诉】", 0, host.count("提交申诉"))
    }

    fun assertRiskOffersSubmit(why: String) = assertEquals("$why：给【提交申诉】：${says()}", 1, host.count("提交申诉"))

    // ---------------------------------------------------------------- 表单

    /** 打开表单（维持的先点【再次申诉】）并写好说明。 */
    fun fill() {
        if (host.has(MeTags.APPEAL_AGAIN)) host.tap(MeTags.APPEAL_AGAIN)
        assertTrue("表单已打开", host.has(MeTags.APPEAL_INPUT))
        host.input(RiskVisualFixtures.input)
    }

    /** 输入框里现在的文字。 */
    fun typed(): String =
        host
            .editable()
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    /** 表单还在、写好的说明还在，但【提交申诉】点不了，点了也不发请求。 */
    fun assertSubmitPaused(why: String) {
        val before = submits()
        assertTrue("$why：表单还在：${says()}", host.has(MeTags.APPEAL_INPUT))
        assertEquals("$why：写好的说明还在", RiskVisualFixtures.input, typed())
        host.node(MeTags.APPEAL_SUBMIT).assertIsNotEnabled()
        host.tap(MeTags.APPEAL_SUBMIT)
        assertEquals("$why：不发提交请求", before, submits())
    }

    /** 写好的说明还在，【提交申诉】能点，点一次发一次请求并切到进度。 */
    fun assertSubmitsOnce(why: String) {
        val before = submits()
        api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.ok(RiskVisualFixtures.submitted(RiskVisualFixtures.input))
        assertTrue("$why：表单还在：${says()}", host.has(MeTags.APPEAL_INPUT))
        assertEquals("$why：写好的说明还在", RiskVisualFixtures.input, typed())
        host.node(MeTags.APPEAL_SUBMIT).assertIsEnabled()
        host.tap(MeTags.APPEAL_SUBMIT)
        assertEquals("$why：发一次提交请求", before + 1, submits())
        assertTrue("$why：切到申诉进度", host.has(MeTags.APPEAL_PROGRESS))
    }

    /** 提交，服务端答复次数已用完。 */
    fun submitUsedUp() {
        api.answers[RiskVisualApi.SUBMIT] = RiskVisualFixtures.failure(USED_UP)
        fill()
        host.tap(MeTags.APPEAL_SUBMIT)
        eventually("30418 提示") { says().any { it.contains(USED_UP_TEXT) } }
        assertNoWayToAppeal("次数已用完")
    }

    companion object {
        const val UNTIL = "2026-11-30T00:00:00+08:00"
        const val USED_UP = 30418
        const val USED_UP_TEXT = "这项申诉的次数已用完，不能再提交申诉"

        /** 样例输入：[prev] 为 null 表示报文里没有这个字段。 */
        fun risk(
            state: String,
            prev: JsonElement? = JsonNull,
            until: String? = null,
        ) = JsonObject(
            buildMap {
                put("state", JsonPrimitive(state))
                put("reason_category", if (state == "normal") JsonNull else JsonPrimitive("abnormal_trade"))
                put("frozen_until", JsonPrimitive(until))
                prev?.let { put("prev_risk_state", it) }
            },
        )

        fun appealing(prev: String) = risk("appealing", JsonPrimitive(prev))

        /** [can] 为 null 表示报文里没有 can_resubmit。 */
        fun appeal(
            status: String,
            can: Boolean? = false,
            target: String = "account",
            id: String = "appeal-kit-$target-$status",
        ) = JsonObject(
            buildMap {
                put("appeal_id", JsonPrimitive(id))
                put("target_type", JsonPrimitive(target))
                put("target_id", if (target == "order") JsonPrimitive("order-kit-1") else JsonNull)
                put("status", JsonPrimitive(status))
                put("content", JsonPrimitive("测试申诉，请核查。"))
                put("created_at", JsonPrimitive("2026-11-02T15:00:00+08:00"))
                put("closed_at", if (status == "processing") JsonNull else JsonPrimitive("2026-11-04T16:30:00+08:00"))
                put("attempt_no", JsonPrimitive(1))
                can?.let { put("can_resubmit", JsonPrimitive(it)) }
            },
        )

        fun page(
            vararg items: JsonObject,
            next: String? = null,
        ): ApiResult = RiskVisualFixtures.ok(JsonObject(mapOf("items" to JsonArray(items.toList()), "next_cursor" to JsonPrimitive(next))))

        fun taobao(status: String) = JsonObject(mapOf("platform" to JsonPrimitive("taobao"), "status" to JsonPrimitive(status)))
    }
}
