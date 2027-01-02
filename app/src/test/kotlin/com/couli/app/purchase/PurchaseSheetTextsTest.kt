package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.trade.PurchaseGuide
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.TradeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 授权说明与下单须知写什么（BR-ID-17、BR-TEXT-12、BR-ATTR-21）：标题按错误码，正文先用后台配置。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class PurchaseSheetTextsTest {
    @get:Rule val rule = createComposeRule()
    private var tips = emptyMap<String, List<String>>()
    private var claims = emptySet<String>()
    private val guide =
        object : PurchaseGuide {
            override fun authTips(platform: String) = tips[platform].orEmpty()

            override fun claimsEnabled(platform: String) = platform in claims
        }
    private val host by lazy { PurchaseVisualTestHost(rule, guide) }

    @After fun close() = host.close()

    private fun inSheet(text: String) = rule.onNode(hasText(text) and hasAnyAncestor(isDialog()), useUnmergedTree = true)

    // ---------------------------------------------------------------- 授权说明

    private fun authTitle(
        card: String,
        code: Int,
        title: String,
    ) {
        host.launch(card)
        host.buy()
        host.fail(code, PurchaseVisualFixtures.auth)
        inSheet(title).assertIsDisplayed()
    }

    @Test fun title30101() = authTitle("tb_coupon_range", 30101, "购买前需完成淘宝授权，用于识别你的订单")

    @Test fun title30102() = authTitle("tb_coupon_range", 30102, "淘宝授权已失效，请重新授权")

    @Test fun title30111() = authTitle("pdd_coupon", 30111, "购买前需完成拼多多授权")

    @Test fun theBuiltInExplanationIsUsedWithoutConfiguration() {
        tips = mapOf("pdd" to listOf("别的平台的说明"))
        authTitle("tb_coupon_range", 30101, "购买前需完成淘宝授权，用于识别你的订单")
        inSheet(BUILT_IN).assertIsDisplayed()
        inSheet("别的平台的说明").assertDoesNotExist()
    }

    @Test fun theConfiguredExplanationReplacesTheBuiltInOne() {
        tips = mapOf("taobao" to listOf("后台配置的第一条", "后台配置的第二条"))
        authTitle("tb_coupon_range", 30101, "购买前需完成淘宝授权，用于识别你的订单")
        inSheet("后台配置的第一条").assertIsDisplayed()
        inSheet("后台配置的第二条").assertIsDisplayed()
        inSheet(BUILT_IN).assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 下单须知

    private fun tip() {
        host.showTip = true
        host.launch()
        host.prepare("tip", rule)
        inSheet("在打开的商品页直接下单").assertIsDisplayed()
    }

    @Test fun onlyOneSentenceByDefault() {
        claims = setOf("jd", "pdd")
        tip()
        inSheet(SECOND).assertDoesNotExist()
    }

    @Test fun theSecondSentenceNeedsTheSwitch() {
        claims = setOf("taobao")
        tip()
        inSheet(SECOND).assertIsDisplayed()
    }

    /** 关掉不算看过，也不外跳；再点购买还会出现，点了主按钮才算。 */
    @Test fun closingIsNotReading() {
        tip()
        rule.onNodeWithContentDescription("关闭").performClick()
        rule.waitForIdle()
        inSheet("下单须知").assertDoesNotExist()
        assertEquals("关掉不算看过", 0, host.count(TradeOperations.MARK_TIP_READ))
        assertTrue("不外跳", host.ports.jumps.isEmpty())

        host.buy()
        host.answer("unchanged")
        inSheet("下单须知").assertIsDisplayed()
        rule.onNodeWithTag(TradeTags.JUMP_TIP).performClick()
        rule.waitForIdle()
        assertEquals(1, host.count(TradeOperations.MARK_TIP_READ))
        assertEquals(1, host.ports.jumps.size)
    }

    private companion object {
        const val BUILT_IN = "授权后，才能识别你在淘宝下的订单并计算返利"
        const val SECOND = "不要加购后隔天再买"
    }
}
