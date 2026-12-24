package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.feature.product.ProductTags
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 商品详情页不展示口径说明（BR-PRICE-03 细则「商品详情页不展示口径说明」、BR-TEXT-04，负责人 2026-11-05）与正常态取价时间（BR-PRICE-11）：
 * price_basis / price_basis.general、rebate_estimate、入账说明三句都不画；报价降级时的取价提示照常。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
class ProductVisualDisclaimerTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun couponCardShowsNoFinePrint() = assertNoFinePrint("tb_coupon_range")

    @Test fun noCouponCardShowsNoFinePrint() = assertNoFinePrint("jd_no_coupon_single")

    @Test fun amountUnknownShowsNoFinePrint() = assertNoFinePrint("amount_unknown")

    @Test fun rebateGoneShowsNoFinePrint() = assertNoFinePrint("tb_coupon_range", updated = "tb_rebate_gone")

    /** BR-PRICE-11：报价降级时是一整句「取价 HH:mm · 价格可能已变化，以下单页为准」；样例当天 10:00 取价、10:32 打开，不写日期与「今天」。 */
    @Test fun staleQuoteShowsOneFullNoticeOnly() {
        host.launch("stale")
        rule.onAllNodesWithText("取价", substring = true, useUnmergedTree = true).assertCountEquals(1)
        rule.onAllNodesWithText("价格可能已变化", substring = true, useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithText("取价 10:00 · 价格可能已变化，以下单页为准", useUnmergedTree = true).performScrollTo().assertExists()
        assertFinePrintAbsent()
    }

    private fun assertNoFinePrint(
        card: String,
        updated: String? = null,
    ) {
        host.launch(card)
        updated?.let(host::updateTo)
        rule.onNodeWithTag(DETAIL_TITLE_TAG).assertExists()
        rule.onNodeWithText("取价", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("价格可能已变化", substring = true, useUnmergedTree = true).assertDoesNotExist()
        assertFinePrintAbsent()
    }

    private fun assertFinePrintAbsent() {
        rule.onNodeWithTag(ProductTags.DISCLAIMER).assertDoesNotExist()
        listOf("按单件计算", "以平台结算为准", "确认收货后随联盟月度结算入账").forEach {
            rule.onNodeWithText(it, substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }
}
