package com.couli.core.clientcore

import com.couli.generated.DefaultTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 后台改的文字（BR-TEXT-12）：/v1/config.texts → /v1/dict → 包内；变量缺失与写坏的句子。 */
class DeliveredTextsTest {
    private val config = mutableMapOf<String, String>()
    private val dictionary = mutableMapOf<String, String>()
    private val missing = mutableListOf<Pair<String, String>>()
    private val table =
        TextTable(
            drafts = mapOf("draft.plain" to "草稿", "draft.count" to "共 {n} 件", "draft.paid" to "已付定金 {amount}", "draft.old" to "旧键草稿")::get,
            contractKey = { if (it == "draft.old") PLAIN else it },
        )

    private fun deliver() = DefaultTexts.deliver(DeliveredTexts({ config }, { dictionary }))

    @After
    fun tearDown() {
        DefaultTexts.deliver(null)
        TextTemplate.onMissing = { _, _ -> }
    }

    @Test
    fun nothingDeliveredLeavesEveryBundledSentenceAlone() {
        deliver()
        DefaultTexts.allKeys.forEach { assertEquals(DefaultTexts.bundled(it), DefaultTexts.text(it)) }
        assertEquals("草稿", table.text("draft.plain"))
    }

    @Test
    fun configComesBeforeTheDictionaryAndBothBeforeThePackage() {
        deliver()
        dictionary[PLAIN] = "字典的一句"
        assertEquals("字典的一句", DefaultTexts.text(PLAIN))
        config[PLAIN] = "配置的一句"
        assertEquals("配置的一句", DefaultTexts.text(PLAIN))
        assertEquals("草稿键已有正式键的，也跟着改", "配置的一句", table.text("draft.old"))
        dictionary["draft.plain"] = "草稿也能改"
        assertEquals("草稿也能改", table.text("draft.plain"))
    }

    @Test
    fun aKeyThePackageDoesNotHaveStaysAbsent() {
        deliver()
        config["error.99999"] = "新错误码"
        assertNull("有没有这个键只看包内，不受下发影响", DefaultTexts.text("error.99999"))
    }

    @Test
    fun aSentenceThatCannotReplaceTheBundledOneFallsThrough() {
        deliver()
        val bundled = DefaultTexts.bundled(WITH_AMOUNT)!!
        listOf(
            "返 {amount}，仅剩 {left} 天", // 多了变量
            "马上购买", // 少了变量
            "返 {amount} {", // 写坏的占位
            "返 {Amount}",
            " ",
            "返 {amount}\u0007",
            "返 {amount}" + "很".repeat(DeliveredTexts.MAX_LENGTH),
        ).forEach {
            config[WITH_AMOUNT] = it
            assertEquals(it, bundled, DefaultTexts.text(WITH_AMOUNT))
        }
        dictionary[WITH_AMOUNT] = "买，返 {amount}"
        assertEquals("配置那句不能用就看字典", "买，返 {amount}", DefaultTexts.text(WITH_AMOUNT))
    }

    @Test
    fun aSentenceMustKeepTheAgreementsItLinksTo() {
        deliver()
        val agree = "login.agree.text"
        config[agree] = "登录即同意《用户协议》"
        assertEquals(DefaultTexts.bundled(agree), DefaultTexts.text(agree))
        config[agree] = "已读并同意《隐私政策》《用户协议》"
        assertEquals("已读并同意《隐私政策》《用户协议》", DefaultTexts.text(agree))
    }

    @Test
    fun markupIsPlainText() {
        deliver()
        config[PLAIN] = "<b>加粗</b> https://example.test"
        assertEquals("<b>加粗</b> https://example.test", DefaultTexts.text(PLAIN))
    }

    @Test
    fun aMissingVariableUsesTheBundledSentenceWithoutIt() {
        deliver()
        config[WITH_FALLBACK] = "新版 {version} 来了"
        assertEquals("新版 2.0 来了", table.format(WITH_FALLBACK, mapOf("version" to "2.0")))
        listOf<Map<String, String?>>(emptyMap(), mapOf("version" to null), mapOf("version" to "")).forEach {
            assertEquals(DefaultTexts.fallback(WITH_FALLBACK), table.format(WITH_FALLBACK, it))
        }
    }

    @Test
    fun withoutSuchASentenceTheWholeLineIsHiddenAndRecordedOnce() {
        TextTemplate.onMissing = { key, variable -> missing += key to variable }
        deliver()
        config[WITH_AMOUNT] = "买，返 {amount}"
        repeat(2) { assertEquals("", table.format(WITH_AMOUNT, emptyMap())) }
        assertEquals(listOf(WITH_AMOUNT to "amount"), missing)
        assertEquals("共 0 件", table.format("draft.count", mapOf("n" to "0")))
    }

    /** 页面有时只要名称：金额、时间另写一格（订单的「已付定金」）。 */
    @Test
    fun askingForTheNameAloneLeavesOutTheVariable() {
        TextTemplate.onMissing = { key, variable -> missing += key to variable }
        deliver()
        dictionary["draft.paid"] = "定金已付 {amount}"
        assertEquals("定金已付", table.text("draft.paid").trim())
        dictionary.clear()
        assertEquals("已付定金", table.text("draft.paid").trim())
        assertEquals("不算缺变量", emptyList<Pair<String, String>>(), missing)
    }

    @Test
    fun aValueWithBracesIsShownAsItIs() {
        assertEquals("共 {n} 件", table.format("draft.count", mapOf("n" to "{n}")))
        assertFalse(TextTemplate.hasStrayBrace("共 {n} 件"))
    }

    private companion object {
        const val PLAIN = "state.retry"
        const val WITH_AMOUNT = "btn.buy.rebate"
        const val WITH_FALLBACK = "app_update.optional.title"
    }
}
