package com.couli.app.search

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.pageTexts
import com.couli.app.purchase.settle
import com.couli.app.search.BuyRulesApi.Companion.PENDING_TRACKS
import com.couli.app.search.BuyRulesApi.Companion.fail
import com.couli.app.search.BuyRulesApi.Companion.jump
import com.couli.app.search.BuyRulesHost.Companion.item
import com.couli.feature.product.ProductTags
import java.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 详情页上购买的去向（BR-ATTR-27、BR-TEXT-14 表 C）：点之前就说清楚，点一次就走；淘口令点了才复制。真实页面、导航与购买执行器。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class BuyGuidePageTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { BuyRulesHost(rule) }

    @After fun close() = host.close()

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

    private fun count(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun dialogs() = rule.onAllNodes(isDialog()).fetchSemanticsNodes().size

    private fun clickable(text: String) = rule.onAllNodes(hasText(text) and hasClickAction()).fetchSemanticsNodes().size

    /** 说去向的那几句；拼多多网页版的用字还没定，认平台名加「浏览器」或「网页版」。 */
    private fun guides() = rule.pageTexts().filter { it.startsWith("安装") || (("浏览器" in it || "网页版" in it) && ("京东" in it || "拼多多" in it)) }

    // ---------------------------------------------------------------- 点购买之前

    private fun saysItOpensInTheBrowser(
        platform: String,
        says: (String) -> Boolean,
    ) {
        detail(platform, "false")
        assertTrue("点之前就说明：${rule.pageTexts()}", guides().size == 1 && says(guides().single()))
        assertEquals("说明不是按钮", 0, clickable(guides().single()))
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed().assertIsEnabled()
        assertEquals("还没发请求", 0, host.opens())

        host.api.open = { jump("h5", WEB) }
        host.buyInDetail()
        rule.settle(SHORT)
        assertEquals("点一次就走", listOf("browser:$WEB"), host.ports.jumps)
        assertEquals("没有等待层", 0, dialogs())
        assertEquals(1, host.opens())
    }

    @Test fun jdSaysItOpensInTheBrowser() = saysItOpensInTheBrowser("jd") { it == "将通过浏览器打开京东" }

    @Test fun pddSaysItOpensOnTheWeb() = saysItOpensInTheBrowser("pdd") { "拼多多" in it }

    /** 明确没装淘宝、手上又没有口令：一行说明，没有能点的购买按钮。 */
    @Test fun withoutTaobaoThereIsOnlyTheSentence() {
        detail("taobao", "false")
        assertEquals(listOf(INSTALL), guides())
        assertEquals("说明不是按钮", 0, clickable(INSTALL))
        assertEquals("没有能点的购买按钮", 0, count(ProductTags.BUY))
        assertFalse("没有口令就不给", host.shows(COPY))
        assertEquals(0, host.opens())
    }

    private fun saysNothing(installed: String) {
        for (platform in listOf("jd", "pdd", "taobao")) assertEquals(platform, emptyList<String>(), guidesOf(platform, installed))
    }

    private fun guidesOf(
        platform: String,
        installed: String,
    ): List<String> {
        val item = item("$platform:1", "第一件", platform)
        host.ports.installation = installed
        host.openDetail(item)
        assertEquals("$platform：购买照常", 1, count(ProductTags.BUY))
        return guides().also { host.back() }
    }

    /** 装了，或者查不出来：点之前什么都不说（查不出来不当成没装）。 */
    @Test fun anInstalledOrUnknownAppNeedsNoSentence() {
        host.api.items = listOf("jd", "pdd", "taobao").map { item("$it:1", "第一件", it) }
        host.search("jd")
        saysNothing("true")
        saysNothing("unknown")
    }

    /** 已经知道买不了：去向也不用说了。 */
    @Test fun anUnbuyableProductHasNoDirections() {
        detail("jd", "false")
        assertEquals("前提：点之前有说明", listOf("将通过浏览器打开京东"), guides())
        host.api.open = { fail(30141, """{"availability":"off_shelf"}""") }
        host.buyInDetail()
        assertTrue("${rule.pageTexts()}", host.waitFor("商品已下架"))
        rule.settle()
        assertEquals(emptyList<String>(), guides())
        assertEquals(emptyList<String>(), host.ports.jumps)
    }

    // ---------------------------------------------------------------- 淘口令

    private fun offerCode() {
        detail("taobao", "unknown")
        host.api.open = { jump("copy_tpwd", CODE) }
        host.buyInDetail()
        rule.settle()
        assertEquals("没点之前剪贴板不变", emptyList<String>(), host.ports.copies)
        assertFalse("不说已复制", host.shows(COPIED))
        assertEquals("说明在旁边", listOf(INSTALL), guides())
        assertEquals("给出按钮", 1, clickable(COPY))
    }

    private fun tapCopy() {
        rule.onNode(hasText(COPY) and hasClickAction()).performClick()
        rule.settle(SHORT)
    }

    @Test fun theClipboardChangesOnlyAfterTheTap() {
        offerCode()
        tapCopy()
        assertEquals(listOf(CODE), host.ports.copies)
        assertTrue("${rule.pageTexts()}", host.shows(COPIED))
        assertEquals("不重新要方案", 1, host.opens())
        assertEquals("不弹框", 0, dialogs())
        host.leaveAndReturn()
        assertEquals("复制成功算外跳：回来拉一次", 1, host.api.count(PENDING_TRACKS))
    }

    /** 按钮此刻的点击回调：之后再调，就是这一下到得晚。 */
    private fun SemanticsNodeInteraction.tapAction(): () -> Boolean =
        checkNotNull(fetchSemanticsNode().config[SemanticsActions.OnClick].action) { "没有点击动作" }

    /** 连点购买，第二下在按钮换成【复制淘口令】之前就发出：不当成复制。 */
    @Test fun aSecondPurchaseTapIsNotACopy() {
        detail("taobao", "unknown")
        host.api.open = { jump("copy_tpwd", CODE) }
        val purchase = rule.onNodeWithTag(ProductTags.BUY).tapAction()
        rule.runOnUiThread {
            purchase()
            purchase()
        }
        rule.settle()
        assertEquals("没点过【复制淘口令】，剪贴板不变", emptyList<String>(), host.ports.copies)
        assertFalse("不说已复制", host.shows(COPIED))
        assertEquals("给出按钮", 1, clickable(COPY))
        tapCopy()
        assertEquals("自己点了才复制", listOf(CODE), host.ports.copies)
    }

    /** 点击在进了后台之后才送到：不写剪贴板；回来再点照常。 */
    @Test fun aCopyTapDeliveredInTheBackgroundDoesNothing() {
        offerCode()
        val copy = rule.onNode(hasText(COPY) and hasClickAction()).tapAction()
        host.goToBackground()
        rule.runOnUiThread { copy() }
        rule.settle(SHORT)
        assertEquals("后台不写剪贴板", emptyList<String>(), host.ports.copies)
        host.comeBack()
        assertEquals("回来也不补", emptyList<String>(), host.ports.copies)
        assertFalse(host.shows(COPIED))
        tapCopy()
        assertEquals(listOf(CODE), host.ports.copies)
    }

    /** 口令过期后连点：第一下重新要方案，第二下还是旧按钮发出的，不替用户复制新口令。 */
    @Test fun aTapOnTheOlderCopyButtonDoesNotCopyTheNewCode() {
        detail("taobao", "unknown")
        host.api.open = { jump("copy_tpwd", CODE, expireAt = Instant.now().plusMillis(VALID_MILLIS).toString()) }
        host.buyInDetail()
        rule.settle()
        val older = rule.onNode(hasText(COPY) and hasClickAction()).tapAction()
        // 页面按真实的墙上时钟判过期
        Thread.sleep(VALID_MILLIS + 1)
        host.api.open = { jump("copy_tpwd", NEW_CODE) }
        rule.runOnUiThread {
            older()
            older()
        }
        rule.settle()
        assertEquals("前提：重新要了一次方案", 2, host.opens())
        assertEquals("新口令等用户点", emptyList<String>(), host.ports.copies)
        assertFalse(host.shows(COPIED))
        tapCopy()
        assertEquals(listOf(NEW_CODE), host.ports.copies)
    }

    /** 页面上的口令过期之后，服务端说这个链接失效了；商品已经有了新的链接。 */
    private fun linkIsGone() {
        // 页面按真实的墙上时钟判过期
        Thread.sleep(VALID_MILLIS + 1)
        host.api.open = { fail(30144) }
        host.api.items = listOf(JsonObject(item(TAOBAO_ITEM, "第一件", "taobao") + ("link_id" to JsonPrimitive(NEW_LINK))))
        tapCopy()
        rule.settle()
        assertEquals("前提：重新要了一次方案", 2, host.opens())
        assertEquals("旧口令的按钮收起", 0, clickable(COPY))
        assertEquals("安装说明一起收起", emptyList<String>(), guides())
        assertEquals("购买按钮回来", 1, count(ProductTags.BUY))
        assertEquals("不复制", emptyList<String>(), host.ports.copies)
    }

    /** 收起之后点一次就是普通的购买：用新链接，新口令等用户点。 */
    private fun buysWithTheNewLink() {
        host.api.open = { jump("copy_tpwd", NEW_CODE) }
        host.buyInDetail()
        rule.settle()
        assertEquals(listOf(OLD_LINK, OLD_LINK, NEW_LINK), host.api.openedLinks())
        assertEquals("新口令等用户点", emptyList<String>(), host.ports.copies)
        tapCopy()
        assertEquals(listOf(NEW_CODE), host.ports.copies)
    }

    private fun shortCode() = jump("copy_tpwd", CODE, expireAt = Instant.now().plusMillis(VALID_MILLIS).toString())

    /** 重新要口令时链接失效（30144）：不停在【复制淘口令】上，下一次点击用换好的商品照常购买。 */
    @Test fun aCodeWhoseLinkIsGoneGivesWayToBuyingAgain() {
        detail("taobao", "unknown")
        host.api.open = ::shortCode
        host.buyInDetail()
        rule.settle()
        assertEquals("前提：给出按钮", 1, clickable(COPY))
        linkIsGone()
        buysWithTheNewLink()
    }

    /** 从搜索列表点的购买，口令带到详情里：链接失效之后一样。 */
    @Test fun aCodeFromTheListWhoseLinkIsGoneGivesWayToBuyingAgain() {
        host.ports.installation = "unknown"
        host.api.items = listOf(item(TAOBAO_ITEM, "第一件", "taobao"))
        host.search("taobao")
        host.api.open = ::shortCode
        host.buy(TAOBAO_ITEM)
        rule.settle()
        assertEquals("前提：在详情里", BuyRulesHost.DETAIL, host.topRoute())
        assertEquals("前提：给出按钮", 1, clickable(COPY))
        linkIsGone()
        buysWithTheNewLink()
    }

    /** 重新要口令没有结果：按钮留着，再点一次重新要。 */
    @Test fun aCodeThatCouldNotBeFetchedKeepsItsButton() {
        detail("taobao", "unknown")
        host.api.open = ::shortCode
        host.buyInDetail()
        rule.settle()
        Thread.sleep(VALID_MILLIS + 1)
        host.api.open = { fail(50001) }
        tapCopy()
        rule.settle()
        assertEquals("前提：重新要了一次方案", 2, host.opens())
        assertEquals("按钮留着", 1, clickable(COPY))
        host.api.open = { jump("copy_tpwd", NEW_CODE) }
        tapCopy()
        rule.settle()
        assertEquals(3, host.opens())
        assertEquals("新口令等用户点", emptyList<String>(), host.ports.copies)
        tapCopy()
        assertEquals(listOf(NEW_CODE), host.ports.copies)
    }

    private fun codeIsGoneAfter(change: () -> Unit) {
        offerCode()
        change()
        if (clickable(COPY) > 0) tapCopy()
        assertEquals("不替现在的人复制", emptyList<String>(), host.ports.copies)
        assertFalse(host.shows(COPIED))
        assertEquals("不发请求", 1, host.opens())
    }

    @Test fun anotherAccountDoesNotGetTheCode() = codeIsGoneAfter { host.switchTo("member-b") }

    @Test fun signingInAgainDoesNotKeepTheCode() = codeIsGoneAfter { host.signInAgain() }

    @Test fun signingOutDoesNotKeepTheCode() = codeIsGoneAfter { host.signOut() }

    private companion object {
        const val WEB = "https://item.example.test/1"
        const val CODE = "FIXTURE-VALUE"
        const val NEW_CODE = "FIXTURE-NEW-VALUE"
        const val VALID_MILLIS = 1_000L
        const val TAOBAO_ITEM = "taobao:1"
        const val OLD_LINK = "link-$TAOBAO_ITEM"
        const val NEW_LINK = "link-new"
        const val INSTALL = "安装淘宝后下单才有返利"
        const val COPY = "复制淘口令"
        const val COPIED = "已复制淘口令"

        /** 够页面更新，不够任何「过一会儿自动继续」。 */
        const val SHORT = 300L
    }
}
