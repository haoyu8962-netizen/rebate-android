package com.couli.core.wallet

import com.couli.generated.DefaultTexts
import com.couli.generated.WithdrawalSubTextBranch
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提现记录说明句（specs/wallet-vectors.json 的 visualWithdrawSubText 组，三端共用）：客户端只按服务端给的 sub_text_branch 选句，不自己判断条件。
 * 期望取自 BR-WDR-25 细则分支表、BR-TEXT-06 / 07 / 08 与契约字典 texts.default.json；变量缺失按 BR-TEXT-12（没有包内默认的整条不渲染）。
 * 只看对外输出：一张单的 JSON 进、渲染后的句子出。[WithdrawalText.render] 的第一句是说明句，其后是代扣个税，或人工审核时效、已冻结。
 */
class WithdrawalSubTextVectorTest {
    private val root =
        generateSequence(File(System.getProperty("user.dir") ?: ".").canonicalFile) { it.parentFile }
            .first { File(it, "contract.lock").isFile }
    private val group =
        Json
            .parseToJsonElement(File(root, "specs/wallet-vectors.json").readText())
            .jsonObject
            .getValue("visualWithdrawSubText")
            .jsonObject
    private val now =
        group
            .getValue("clock")
            .jsonObject
            .getValue("nowMillis")
            .jsonPrimitive.long
    private val rows = group.getValue("rows").jsonArray.map { it.jsonObject }

    // ------------------------------------------------------------------ 每个分支值

    @Test fun processing() = check("processing_")

    @Test fun autoExpectedSoon() = check("auto_")

    @Test fun manualReviewPending() = check("manual_pending_")

    @Test fun manualReviewOverdue() = check("manual_overdue")

    @Test fun channelProcessing() = check("channel_processing_")

    @Test fun payingDelayed() = check("paying_delayed_")

    @Test fun paidApi() = check("paid_api_")

    @Test fun paidManual() = check("paid_manual_")

    @Test fun rejectedOffset() = check("rejected_offset")

    @Test fun rejected() = check("rejected_", except = "rejected_offset")

    @Test fun failedAccount() = check("failed_account_")

    @Test fun failedOther() = check("failed_other_")

    @Test fun failedManual() = check("failed_manual_")

    /** 契约 hold_days：只有正整数和 null 有含义；其余取值不知道有没有冻结，两句都不能说（BR-TEXT-12）。 */
    @Test
    fun holdDaysOutsideTheContractSaysNeitherSentence() {
        val base = row("failed_manual_with_hold").getValue("item").jsonObject
        val outside = listOf(JsonPrimitive(7.5), JsonPrimitive(true), JsonPrimitive(""), JsonObject(emptyMap()))
        val said = outside.associateWith { render(JsonObject(base + ("hold_days" to it))) }.filterValues { it.isNotEmpty() }
        assertTrue("应当整句不出：$said", said.isEmpty())
    }

    @Test fun wechatBranches() = check("wechat_")

    // ------------------------------------------------------------------ 空值、不认识的值、变量缺失

    /** 契约 WithdrawalSubTextBranch：不认识的值按 processing 显示；空值、缺字段、类型不对同样处理，不丢记录。 */
    @Test fun missingOrUnknownBranchReadsAsProcessing() = check("branch_")

    /** BR-TEXT-12：变量为空、没给或是空字符串，且没有包内默认 → 整条不出，不留空位、不留「{」。 */
    @Test fun sentenceWithMissingReviewDeadlineIsHidden() = check("deadline_")

    @Test fun sentenceWithMissingConfirmDeadlineIsHidden() = check("confirm_deadline_")

    @Test fun sentenceWithEmptyChannelNameIsHidden() = check("channel_name_")

    @Test fun sentenceWithEmptyMaskedAccountIsHidden() = check("masked_account_")

    /** BR-TEXT-10 细则「金额缺失」、BR-TEXT-12：要用到的金额取不到，整句不出；不用它的句子、按钮和到账标签照旧。 */
    @Test fun sentenceWithMissingMoneyIsHidden() = check("money_")

    /** 不认识的状态不出句子；不认识的渠道只出渠道名与脱敏串，不出【修改收款账号】。 */
    @Test fun unknownStatusAndUnknownChannelStayConservative() = check("unknown_")

    /** 驳回原因码为空或不认识：08 没写这时用哪句，只核对不泄露原因码、不留占位和悬空的分号。 */
    @Test
    fun rejectedWithUnknownReasonLeaksNothing() {
        val base = row("rejected_OTHER").getValue("item").jsonObject
        listOf(JsonNull, JsonPrimitive("FUTURE_REASON"), JsonPrimitive("")).forEach { reason ->
            render(JsonObject(base + ("reason_code" to reason))).forEach { line ->
                assertFalse("不显示原因码：$line", line.contains("FUTURE"))
                assertFalse("不显示占位：$line", line.contains("{") || line.contains("null"))
                assertFalse("分号前不能是空的：$line", line.startsWith("；"))
            }
        }
    }

    // ------------------------------------------------------------------ 句子从哪来

    /** 每句都读契约字典的键（后台改字典，记录页跟着变），不用本机另一份写法。 */
    @Test
    fun everySentenceIsReadFromItsContractKey() {
        val wrong =
            rows.filter { "key" in it.getValue("expect").jsonObject }.mapNotNull { row ->
                val key = row.expect("key")
                val first = render(row.getValue("item").jsonObject, texts = Marked).firstOrNull()
                if (first == "字典<$key>") null else "${row.name()}：期望读 $key，实际「$first」"
            }
        assertTrue(wrong.joinToString("\n", prefix = "${wrong.size} 条不对：\n"), wrong.isEmpty())
    }

    /** 时间写不写年份由传入的此刻决定（BR-TEXT-11），换一个年份的此刻，同一张单改写完整年份。 */
    @Test
    fun deadlineYearDependsOnTheGivenNow() {
        val item = row("manual_pending_same_year").getValue("item").jsonObject
        assertEquals("预计 10-15 10:00 前完成审核", render(item).first())
        assertEquals("预计 2026-10-15 10:00 前完成审核", render(item, nowMillis = now - YEAR_MILLIS).first())
    }

    // ------------------------------------------------------------------ 向量自身

    @Test
    fun vectorsCoverEveryContractBranch() {
        val covered = rows.mapNotNull { (it.getValue("item").jsonObject["sub_text_branch"] as? JsonPrimitive)?.contentOrNull }.toSet()
        WithdrawalSubTextBranch.known.forEach { assertTrue("缺分支 ${it.raw}", it.raw in covered) }
        assertEquals("名称唯一", rows.size, rows.map { it.name() }.toSet().size)
    }

    /** 向量里的第一句就是契约字典那句填上变量，防止两份写法各走各的。 */
    @Test
    fun vectorSentencesMatchTheContractDictionary() {
        rows.filter { "key" in it.getValue("expect").jsonObject }.forEach { row ->
            val template = DefaultTexts.text(row.expect("key"))
            assertNotNull("${row.name()}：契约没有这个键", template)
            val pattern = Regex("\\{[a-z_]+\\}").split(checkNotNull(template)).joinToString(".+") { Regex.escape(it) }
            assertTrue("${row.name()}：与契约字典不同", Regex(pattern).matches(row.lines().first()))
        }
    }

    // ------------------------------------------------------------------ 工具

    /** 逐行核对名称以 [prefix] 开头的用例：句子、标题、【修改收款账号】、到账标签；一次列出全部不符。 */
    private fun check(
        prefix: String,
        except: String? = null,
    ) {
        val picked = rows.filter { it.name().startsWith(prefix) && it.name() != except }
        assertTrue("没有 $prefix 开头的用例", picked.isNotEmpty())
        val wrong =
            picked.flatMap { row ->
                val item = row.getValue("item").jsonObject
                val sla = (row.getValue("slaText") as JsonPrimitive).contentOrNull
                val expect = row.getValue("expect").jsonObject
                val parsed = WalletJson.withdrawal(item) ?: return@flatMap listOf("${row.name()}：整条记录被丢弃")
                val view = WithdrawalText.of(parsed, sla, WalletDraftTexts, now)
                listOfNotNull(
                    differs(row, "句子", row.lines(), WithdrawalText.render(view, WalletDraftTexts)),
                    differs(row, "标题", row.expect("titleKey"), view.titleKey),
                    differs(row, "【修改收款账号】", expect.getValue("showChangeAccount").jsonPrimitive.boolean, view.showChangeAccount),
                    differs(row, "到账标签", (expect.getValue("netKey") as JsonPrimitive).contentOrNull, view.netKey),
                )
            }
        assertTrue(wrong.joinToString("\n", prefix = "${wrong.size} 处不对：\n"), wrong.isEmpty())
    }

    private fun differs(
        row: JsonObject,
        what: String,
        expected: Any?,
        actual: Any?,
    ): String? = if (expected == actual) null else "${row.name()} $what：期望 $expected，实际 $actual"

    private fun render(
        item: JsonObject,
        texts: WalletTexts = WalletDraftTexts,
        nowMillis: Long = now,
    ): List<String> {
        val parsed = WalletJson.withdrawal(item) ?: throw AssertionError("整条记录被丢弃：${item["withdrawal_id"]}")
        return WithdrawalText.render(WithdrawalText.of(parsed, null, texts, nowMillis), texts)
    }

    private fun row(name: String) = rows.single { it.name() == name }

    private fun JsonObject.name(): String = getValue("name").jsonPrimitive.content

    private fun JsonObject.expect(key: String): String =
        getValue("expect")
            .jsonObject
            .getValue(key)
            .jsonPrimitive.content

    private fun JsonObject.lines(): List<String> =
        getValue("expect")
            .jsonObject
            .getValue("lines")
            .jsonArray
            .map { it.jsonPrimitive.content }

    /** 说明句的键一律换成带键名的记号，其余照旧。 */
    private object Marked : WalletTexts by WalletDraftTexts {
        override fun text(key: String): String = mark(key) ?: WalletDraftTexts.text(key)

        override fun format(
            key: String,
            vars: Map<String, String>,
        ): String = mark(key) ?: WalletDraftTexts.format(key, vars)

        private fun mark(key: String): String? =
            if (key.startsWith("withdraw_detail.sub_text.") && key != "withdraw_detail.sub_text.tax_withheld") "字典<$key>" else null
    }

    private companion object {
        const val YEAR_MILLIS = 365L * 24 * 60 * 60 * 1000
    }
}
