package com.couli.app.purchase

import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.product.ProductTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 没装平台 App 时不出【分享赚】（X-23）：点购买之前就不出，走浏览器、网页版、只有安装说明三种都一样。其余照常。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1050dp-xhdpi")
class PurchaseGuideShareTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PurchaseVisualAppHost(rule, shareable = true) }

    @After fun close() = host.close()

    private fun shares() = rule.onAllNodes(hasTestTag(ProductTags.SHARE)).fetchSemanticsNodes().size

    private fun share(
        card: String,
        installed: String,
        shown: Boolean,
    ) {
        host.ports.installation = installed
        host.launch(card)
        assertEquals(if (shown) 1 else 0, shares())
    }

    @Test fun withoutJdThereIsNoShare() = share("jd_no_coupon_single", "false", shown = false)

    @Test fun withoutPddThereIsNoShare() = share("pdd_coupon", "false", shown = false)

    @Test fun withoutTaobaoThereIsNoShare() = share("tb_coupon_range", "false", shown = false)

    @Test fun anInstalledAppKeepsShare() = share("jd_no_coupon_single", "true", shown = true)

    /** 查不出来不当成没装。 */
    @Test fun anUnknownAppKeepsShare() = share("tb_coupon_range", "unknown", shown = true)

    /** 点了购买才查到没装淘宝、又没有口令：和进页就知道没装一样，购买和【分享赚】都不出。 */
    @Test fun taobaoFoundMissingAtTheTapHidesShare() {
        share("tb_coupon_range", "unknown", shown = true)
        host.ports.installation = "false"
        host.buy()
        host.answer("scheme")
        assertEquals("前提：说没装", true, host.controller.state.value.notInstalled)
        assertEquals("没有【分享赚】", 0, shares())
        assertEquals("没有能点的购买按钮", 0, rule.onAllNodes(hasTestTag(ProductTags.BUY)).fetchSemanticsNodes().size)
    }
}
