package com.couli.core.wallet

import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import java.io.File
import java.time.OffsetDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 钱包首页三端共用的两组向量（specs/wallet-vectors.json 的 visualWalletRiskBanner、visualWalletWithdrawTap）：
 * - 「提现已暂停」提示条：BR-TEXT-01、BR-TEXT-11、BR-TEXT-14 表 C、BR-TEXT-23 细则；
 * - 点【提现】先问 getWithdrawRules 之后的去向：BR-WDR-05 细则「冻结时的【提现】按钮」、规格 app-wallet §1、§2。
 */
class WalletHomeVectorTest {
    private val vectors: JsonObject by lazy {
        val root =
            generateSequence(File(System.getProperty("user.dir")).canonicalFile) { it.parentFile }
                .first { File(it, "contract.lock").isFile }
        Json.parseToJsonElement(File(root, "specs/wallet-vectors.json").readText()).jsonObject
    }

    private fun rows(group: String) = vectors.getValue(group).jsonArray.map { it.jsonObject }

    private fun JsonObject.str(key: String): String? = get(key)?.jsonPrimitive?.contentOrNull

    private fun summary(reason: String?) = WalletSummary(1000, 1000, 0, 0, 1019, 269, 750, 450, "2026-11", false, 0, reason, true)

    private fun banner(
        reason: String?,
        risk: AccountRisk?,
        now: String = NOW,
    ): RiskBanner =
        WalletSummaryView
            .of(summary(reason), masked = false, nowMs = OffsetDateTime.parse(now).toInstant().toEpochMilli(), risk = risk)
            .riskBanner

    /** 逐条跑完再一起报，失败信息带用例名、期望和实际。 */
    private fun check(failures: List<String>) = assertTrue(failures.joinToString("\n"), failures.isEmpty())

    @Test
    fun riskBannerLineFollowsTheAccountRisk() {
        val cases = rows("visualWalletRiskBanner")
        assertEquals("用例名唯一", cases.size, cases.map { it.str("name") }.toSet().size)
        check(
            cases.mapNotNull { row ->
                val shown = bannerOf(row)
                val expect = row.getValue("expect").jsonObject
                val actual = if (shown.show) shown.line(WalletDraftTexts) else null
                "${row.str("name")}：应为「${expect.str("text")}」，实为「$actual」".takeIf { actual != expect.str("text") }
            },
        )
    }

    @Test
    fun riskBannerOpensTheNoticeOnlyWhenTheAccountIsFrozen() {
        check(
            rows("visualWalletRiskBanner").mapNotNull { row ->
                val expected =
                    row
                        .getValue("expect")
                        .jsonObject["opensNotice"]
                        ?.jsonPrimitive
                        ?.boolean ?: false
                "${row.str("name")}：可点应为 $expected".takeIf { bannerOf(row).opensNotice != expected }
            },
        )
    }

    private fun bannerOf(row: JsonObject): RiskBanner {
        val risk =
            row.getValue("risk").takeIf { it != JsonNull }?.jsonObject?.let {
                AccountRisk(checkNotNull(it.str("state")), it.str("reason_category"), it.str("frozen_until"))
            }
        return banner(row.str("riskPausedReason"), risk, checkNotNull(row.str("nowIso")))
    }

    @Test
    fun unreadableExpiryIsNeverShownRaw() {
        val shown = banner("account_frozen", AccountRisk("frozen", "abnormal_trade", "fixture-not-a-time"))
        assertTrue(shown.show)
        val line = shown.line(WalletDraftTexts)
        assertTrue(line, line.startsWith("提现已暂停"))
        assertFalse(line, line.contains("fixture-not-a-time"))
        assertFalse("没有可用的到期时间就不说恢复", line.contains("恢复"))
    }

    @Test
    fun accountRiskNeverGreysOutWithdraw() {
        val now = OffsetDateTime.parse(NOW).toInstant().toEpochMilli()
        listOf(null, AccountRisk("frozen", "abnormal_trade"), AccountRisk("normal")).forEach { risk ->
            assertTrue("$risk", WalletSummaryView.of(summary("account_frozen"), false, now, risk = risk).withdrawEnabled)
        }
    }

    @Test
    fun withdrawTapStaysOnlyForAnAccountFrozenAnswer() {
        check(
            rows("visualWalletWithdrawTap").mapNotNull { row ->
                val expect = row.getValue("expect").jsonObject
                val expected = WithdrawTap(expect.getValue("opensWithdraw").jsonPrimitive.boolean, expect.str("noticeKey"))
                val actual = WithdrawTap.of(result(row.getValue("result").jsonObject))
                "${row.str("name")}：应为 $expected，实为 $actual".takeIf { actual != expected }
            },
        )
    }

    @Test
    fun frozenNoticeIsTheContractSentence() {
        val rules = rows("visualWalletWithdrawTap").first().getValue("result").jsonObject
        val key = WithdrawTap.of(result(rules)).noticeKey
        assertEquals("提现已暂停，如有疑问请联系客服", key?.let(WalletDraftTexts::text))
        assertNull("不停在本页时没有提示", WithdrawTap.of(ApiResult.TransportFailure("timeout", null, null, false)).noticeKey)
    }

    private fun result(row: JsonObject): ApiResult =
        when (row.str("kind")) {
            "ok" -> {
                ApiResult.Success(row.getValue("data"), "trace-000123", null)
            }

            "transport" -> {
                ApiResult.TransportFailure("timeout", null, null, false)
            }

            else -> {
                val code = row.getValue("code").jsonPrimitive.int
                val effect = ErrorEffect(code, ErrorEffectKind.TOAST, ReplayMode.NONE, false)
                ApiResult.Failure(code, "", JsonObject(emptyMap()), "trace-000123", effect, null)
            }
        }

    private companion object {
        const val NOW = "2026-10-22T10:32:00+08:00"
    }
}
