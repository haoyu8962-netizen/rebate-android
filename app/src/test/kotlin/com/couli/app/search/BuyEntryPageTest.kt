package com.couli.app.search

import android.app.Application
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.settle
import com.couli.app.search.BuyRulesApi.Companion.jump
import com.couli.app.search.BuyRulesHost.Companion.item
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ProductTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 购买从哪一页发起、去向说明跟着本机的变化走（BR-ATTR-27）。真实页面、导航与购买执行器。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class BuyEntryPageTest {
    @get:Rule val rule = createComposeRule()
    private var privacy = PrivacyState.CONSENTED
    private val host by lazy { BuyRulesHost(rule, privacy) }

    @After fun close() = host.close()

    private fun canBuy() = rule.onAllNodes(hasTestTag(ProductTags.BUY)).fetchSemanticsNodes().isNotEmpty()

    private fun detail(
        platform: String,
        installed: String,
    ) {
        host.ports.installation = installed
        val item = item("$platform:1", "第一件", platform)
        host.api.items = listOf(item)
        host.detail(item)
        assertTrue("前提：详情就绪", host.shows("第一件"))
    }

    // ---------------------------------------------------------------- 外跳记在发起的那一页

    @Test fun buyingInTheListIsReportedFromSearch() {
        host.api.items = listOf(item("jd:1", "第一件"))
        host.search()
        host.buy("jd:1")
        rule.settle()
        assertEquals(listOf("Search"), host.jumpPages())
    }

    @Test fun buyingInTheDetailIsReportedFromTheDetail() {
        detail("jd", "true")
        host.buyInDetail()
        rule.settle()
        assertEquals(listOf("ProductDetail"), host.jumpPages())
    }

    /** 列表上要到的淘口令带到详情里等用户点；点的那一下记在详情。 */
    @Test fun theCodeFromTheListWaitsInTheDetail() {
        host.ports.installation = "unknown"
        host.api.items = listOf(item("taobao:1", "第一件", "taobao"))
        host.search("taobao")
        host.api.open = { jump("copy_tpwd", CODE) }
        host.buy("taobao:1")
        rule.settle()
        assertEquals("先打开详情", "ProductDetail", host.topRoute())
        assertEquals("没点不复制", emptyList<String>(), host.ports.copies)
        rule.onNode(hasText("复制淘口令") and hasClickAction()).performClick()
        rule.settle(SHORT)
        assertEquals(listOf(CODE), host.ports.copies)
        assertEquals("不重新要方案", 1, host.opens())
        assertEquals(listOf("ProductDetail"), host.jumpPages())
    }

    // ---------------------------------------------------------------- 说明跟着本机走

    @Test fun installingTheAppBringsTheButtonBack() {
        detail("taobao", "false")
        assertTrue(host.shows(INSTALL))
        assertFalse("没有购买按钮", canBuy())
        host.ports.installation = "true"
        host.leaveAndReturn()
        assertFalse("装上了就不用说", host.shows(INSTALL))
        assertTrue(canBuy())
    }

    @Test fun removingTheAppShowsTheSentence() {
        detail("jd", "true")
        assertFalse(host.shows(BROWSER))
        host.ports.installation = "false"
        host.leaveAndReturn()
        assertTrue(host.shows(BROWSER))
        assertTrue(canBuy())
    }

    /** 进页时查不出装没装、有购买按钮；点下去那一刻查到没装，方案里又没有口令。 */
    private fun foundMissingAtTheTap(platform: String) {
        detail(platform, "unknown")
        assertTrue("前提：点之前能买", canBuy())
        host.ports.installation = "false"
        host.ports.launches = false
        host.buyInDetail()
        rule.settle()
        assertEquals("前提：发过一次", 1, host.opens())
    }

    /** 点了才查到没装淘宝：和进页就知道没装一样，只有一行说明；回来还是没装就照旧，装上了购买按钮回来、能再买。 */
    @Test fun taobaoFoundMissingAtTheTapLeavesOnlyTheSentenceUntilInstalled() {
        foundMissingAtTheTap("taobao")
        assertTrue(host.shows(INSTALL))
        assertFalse("没有购买按钮", canBuy())
        host.leaveAndReturn()
        assertTrue("还是没装", host.shows(INSTALL))
        assertFalse(canBuy())
        host.ports.installation = "true"
        host.leaveAndReturn()
        assertFalse("装上了就不用说", host.shows(INSTALL))
        assertTrue("购买按钮回来", canBuy())
        host.buyInDetail()
        rule.settle()
        assertEquals("能再买", 2, host.opens())
    }

    /** 回来之后查不出装没装：不当成没装，购买按钮回来，不会停在没有按钮的页面上。 */
    @Test fun anUnknownAppAfterReturningBringsTheButtonBack() {
        foundMissingAtTheTap("taobao")
        assertFalse("前提：没有购买按钮", canBuy())
        host.ports.installation = "unknown"
        host.leaveAndReturn()
        assertTrue("购买按钮回来", canBuy())
        assertFalse(host.shows(INSTALL))
    }

    /** 点了才查到没装淘宝、但有口令：按钮是【复制淘口令】，不收起。 */
    @Test fun aCodeKeepsTheButtonWhenTaobaoIsFoundMissing() {
        host.api.open = { jump("copy_tpwd", CODE) }
        foundMissingAtTheTap("taobao")
        assertTrue(host.shows(INSTALL))
        rule.onNode(hasText("复制淘口令") and hasClickAction()).performClick()
        rule.settle(SHORT)
        assertEquals(listOf(CODE), host.ports.copies)
    }

    /** 京东、拼多多有浏览器可走：点了才查到没装也留着购买按钮。 */
    private fun theButtonStays(platform: String) {
        foundMissingAtTheTap(platform)
        assertTrue("$platform：购买按钮还在", canBuy())
    }

    @Test fun jdFoundMissingAtTheTapKeepsTheButton() = theButtonStays("jd")

    @Test fun pddFoundMissingAtTheTapKeepsTheButton() = theButtonStays("pdd")

    /** 同意隐私政策之前一次都不查装没装，也就不说（进页、来回切换、点购买都一样）；同意之后马上查、马上说。 */
    private fun nothingIsCheckedWithoutConsent(state: PrivacyState) {
        privacy = state
        detail("jd", "false")
        host.leaveAndReturn()
        host.leaveAndReturn()
        assertEquals("$state：没同意不查", emptyList<String>(), host.ports.installedChecks)
        assertFalse(host.shows(BROWSER))
        host.consent()
        assertEquals("$state：同意之后只查这件商品的平台", setOf("jd"), host.ports.installedChecks.toSet())
        assertTrue(host.shows(BROWSER))
        val checked = host.ports.installedChecks.size
        host.leaveAndReturn()
        assertTrue("同意之后回来会再看一次", host.ports.installedChecks.size > checked)
        assertEquals(setOf("jd"), host.ports.installedChecks.toSet())
    }

    @Test fun nothingIsCheckedBeforeConsent() = nothingIsCheckedWithoutConsent(PrivacyState.BASIC_MODE)

    @Test fun nothingIsCheckedBeforeTheUserDecides() = nothingIsCheckedWithoutConsent(PrivacyState.NOT_DECIDED)

    /** 基本模式点购买先去补同意：这一下也不查。 */
    @Test fun buyingInBasicModeChecksNothing() {
        privacy = PrivacyState.BASIC_MODE
        detail("jd", "true")
        host.buyInDetail()
        rule.settle()
        assertEquals(emptyList<String>(), host.ports.installedChecks)
        assertEquals("不发 open", 0, host.opens())
    }

    /** 用户还没决定时点购买：这一下也不查。 */
    @Test fun buyingBeforeTheUserDecidesChecksNothing() {
        privacy = PrivacyState.NOT_DECIDED
        detail("jd", "true")
        host.buyInDetail()
        rule.settle()
        assertEquals(emptyList<String>(), host.ports.installedChecks)
    }

    /** 撤回同意之后，页面上留着安装说明也不再查。 */
    @Test fun withdrawingConsentStopsTheChecks() = noChecksOnceConsentIsGone { host.withdraw() }

    /** 重新等用户决定时也一样：没有明确同意就不查。 */
    @Test fun waitingForANewDecisionStopsTheChecks() = noChecksOnceConsentIsGone { host.undecide() }

    private fun noChecksOnceConsentIsGone(change: () -> Unit) {
        detail("taobao", "unknown")
        host.api.open = { jump("copy_tpwd", CODE) }
        host.buyInDetail()
        rule.settle()
        assertTrue("前提：页面上有安装说明", host.shows(INSTALL))
        change()
        val checked = host.ports.installedChecks.size
        host.leaveAndReturn()
        host.leaveAndReturn()
        assertEquals(checked, host.ports.installedChecks.size)
    }

    private companion object {
        const val CODE = "FIXTURE-VALUE"
        const val INSTALL = "安装淘宝后下单才有返利"
        const val BROWSER = "将通过浏览器打开京东"
        const val SHORT = 300L
    }
}
