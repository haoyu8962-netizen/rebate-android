package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.me.MeVisualFixtures
import com.couli.app.routing.RouteDestination
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.favorites
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.SharePayload
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 分享赚选品页（F-SHARE-11）：识别、选中、生成三步都由用户点；选品本身不转链、不生成分享链接。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class ShareHubTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }

    @After fun close() = host.close()

    private fun launch() {
        host.start(HUB)
        host.show { ShareHubRoute(host.access, host.clipboard.clipboard, host.share) {} }
    }

    @Test fun pasteOnlyFillsTheFieldAndOnlyOnTap() {
        launch()
        assertEquals(0, host.clipboard.system.reads)
        rule.onNodeWithTag("hub.paste").performClick()
        rule.onNodeWithText(LINK).assertExists()
        assertEquals(1, host.clipboard.system.reads)
        assertTrue(host.clipboard.requests.isEmpty())
        rule.runOnUiThread { host.clipboard.privacy = PrivacyState.BASIC_MODE }
        rule.onNodeWithTag("hub.paste").performClick()
        assertEquals(1, host.clipboard.system.reads)
    }

    @Test fun recognisingAndChoosingNeverCreateAShareLink() {
        launch()
        rule.onNode(hasSetTextAction()).performTextReplacement(LINK)
        assertTrue(host.clipboard.requests.isEmpty())
        rule.onNodeWithTag("hub.parse").performClick()
        rule.runOnUiThread { host.clipboard.settle() }
        rule.onNodeWithTag("hub.generate").assertDoesNotExist()
        rule.onNodeWithTag("hub.choice").performClick()
        assertTrue(host.clipboard.navigations.isEmpty())
        rule.onNodeWithTag("hub.generate").performClick()
        val (route, params) = host.clipboard.navigations.single()
        assertEquals("ProductShare", route)
        assertEquals(setOf("platform", "product_key"), params.keys)
        assertTrue(host.sent("createShare").isEmpty())
    }

    /** 有可选商品时，查不到和无返利的商品不出行、不报原因和件数（D-32）。 */
    @Test fun favoritesThatCannotEarnCannotBeChosen() {
        launch()
        host.api.reply = {
            MeVisualFixtures.ok(
                favorites(
                    favorite("jd:1", "能分享的音箱"),
                    favorite("jd:2", "没有返利的杯子", basis = "no_rebate"),
                    favorite("jd:3", "下架的旧商品", invalid = true),
                ),
            )
        }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.onAllNodesWithTag("hub.choice").assertCountEquals(1)
        rule.onNodeWithText("没有返利的杯子", substring = true).assertDoesNotExist()
        rule.onNodeWithText("下架的旧商品", substring = true).assertDoesNotExist()
        rule.onNodeWithText("暂时看不到", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("hub.choice").performClick()
        rule.onNodeWithTag("hub.generate").assertExists()
        assertEquals(
            "listFavorites",
            host.api.calls
                .last()
                .operationId,
        )
    }

    @Test fun favoriteBodyViewsTheProductWithoutSelectingOrGeneratingMaterials() {
        launch()
        host.env.routes += "ProductDetail"
        host.api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:3", "收藏的茶杯"))) }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.onNodeWithTag("hub.detail").performScrollTo().performClick()
        val (route, args) = host.clipboard.navigations.single()
        assertEquals("ProductDetail", route)
        assertEquals(JsonPrimitive("jd:3"), args["product_key"])
        rule.onNodeWithTag("hub.generate").assertDoesNotExist()
        assertTrue(host.sent("createShare").isEmpty())
    }

    @Test fun aFavoriteCanOnlyBeSharedByExplicitlyConfirmingTheSelection() {
        launch()
        host.api.reply = { MeVisualFixtures.ok(favorites(favorite("jd:4"))) }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.onNodeWithTag("hub.choice").performScrollTo().performClick()
        assertTrue(host.clipboard.navigations.isEmpty())
        rule.onNodeWithText("去分享").performClick()
        val (route, args) = host.clipboard.navigations.single()
        assertEquals("ProductShare", route)
        assertEquals(json("""{"platform":"jd","product_key":"jd:4"}"""), args)
        assertTrue(host.sent("createShare").isEmpty())
    }

    @Test fun onlyAnEmptyCollectionOffersTheWayHome() {
        launch()
        host.api.reply = { MeVisualFixtures.ok(favorites()) }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.onNodeWithText("收藏夹还没有商品，先去逛逛吧").assertExists()
        rule.onNodeWithText("去首页逛逛").performScrollTo().performClick()
        val destination = host.env.opened.single()
        assertEquals("Home", destination.first)
        assertTrue(host.sent("createShare").isEmpty())
    }

    @Test fun leavingTheEligibleScopeStopsThePickerFromReadingAnotherPage() {
        launch()
        host.api.reply = {
            host.env.scope = "deletion_only"
            MeVisualFixtures.ok(JsonObject(favorites(favorite("jd:1", invalid = true)) + ("next_cursor" to JsonPrimitive("more"))))
        }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.waitForIdle()
        assertEquals(1, host.sent("listFavorites").size)
        rule.onNodeWithTag("hub.choice").assertDoesNotExist()
        rule.onNodeWithText("暂时看不到", substring = true).assertDoesNotExist()
    }

    @Test fun allUnavailableFavoritesShowOneNoticeAndNoClearButton() {
        launch()
        host.api.reply = {
            MeVisualFixtures.ok(favorites(favorite("jd:1", invalid = true), favorite("jd:2", basis = "no_rebate")))
        }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.onNodeWithText("有 2 件收藏的商品暂时看不到").assertExists()
        rule.onNodeWithText("清除").assertDoesNotExist()
        rule.onNodeWithText("去首页逛逛").assertDoesNotExist()
        rule.onAllNodesWithTag("hub.choice").assertCountEquals(0)
        rule.onNodeWithTag("hub.generate").assertDoesNotExist()
    }

    /** 选中后平台关了或进入维护，生成按钮立刻不可用。 */
    @Test fun aClosedPlatformStopsGenerating() {
        launch()
        host.api.reply = { MeVisualFixtures.ok(favorites(favorite())) }
        rule.onNodeWithText("从收藏夹选").performClick()
        rule.onNodeWithTag("hub.choice").performClick()
        rule.runOnUiThread {
            host.clipboard.clipboard.purchaseStatus = { "maintenance" }
            host.clipboard.clipboard.onPurchaseStatusChanged()
        }
        rule.waitForIdle()
        rule.onNodeWithTag("hub.generate").assertIsNotEnabled()
        assertTrue(host.clipboard.navigations.isEmpty())
    }

    @Test fun ordersOpenTheShareTabAndEarningsFollowTheSwitch() {
        launch()
        rule.onNodeWithText("分享订单").performScrollTo().performClick()
        assertEquals("OrderList" to json("""{"scope":"share"}"""), host.env.opened.single())
        host.env.earnings = false
        rule.onNodeWithText("收益看板").performScrollTo().performClick()
        assertEquals(1, host.env.opened.size)
    }

    /** 服务端以 30413 拒绝后，分享赚和邀请好友本次登录内一直不再出现（BR-INV-19 只管这两个）；补填邀请码照旧跟服务端给的资格走；换了账号不受影响。 */
    @Test fun aRestrictedAccountLosesTheEntriesUntilItChanges() {
        launch()
        rule.runOnUiThread {
            assertTrue(host.access.allows(HUB))
            assertTrue(host.access.allows(BACKFILL))
            host.access.restricted()
            host.access.refresh()
            listOf(HUB, "ProductShare", "InviteShare").forEach { assertFalse(it, host.access.allows(it)) }
            assertTrue(host.access.allows(BACKFILL))
            val next = host.access.user.copy(epoch = host.access.user.epoch + 1L)
            host.env.identityFlow.value = next
            PromotionAccess(host.deps, next).apply {
                refresh()
                assertTrue(allows(HUB))
                close()
            }
        }
    }

    /** 商品详情的【分享赚】：资料没取到、未满 18 岁、换了账号都不给；点击时按最新资料再判。 */
    @Test fun theDetailEntryUsesTheLatestProfile() {
        launch()
        val shown = host.deps.repo.state.value
        assertTrue(host.access.detailShareAllowed(shown))
        host.api.reply = {
            MeVisualFixtures.ok(host.profile("invite_code" to JsonNull, "invite_blocked_reason" to JsonPrimitive("self_minor")))
        }
        rule.runOnUiThread { host.access.refresh() }
        rule.waitForIdle()
        assertFalse(host.access.detailShareAllowed(shown))
        host.env.identityFlow.value =
            host.env
                .identity()
                .copy(epoch = 9)
        assertFalse(host.access.detailShareAllowed(shown))
    }

    /** 换登录后，旧分享页的复制和系统分享都失效，也不能再打开。 */
    @Test fun anOldSharePageCannotExportAfterANewSession() =
        runTest {
            host.start(HUB)
            var epoch = 1L
            val share = AppShare(host.api, host.clipboard.routing, { "same" }, { null }, { true }, sessionEpoch = { epoch })
            val page = RouteDestination("ProductShare", """{"platform":"jd","product_key":"jd:1"}""", false)
            val handoff = ShareHandoff { true }
            val old = checkNotNull(share.config(page, "entry", handoff, {}))
            var closed = false
            old.bindLeave { closed = true }
            assertTrue(old.copy("first"))
            epoch++
            assertFalse(old.copy("second"))
            assertFalse(old.handoff.handOff(SharePayload(emptyList(), "old")))
            assertNull(share.config(page, "entry", handoff, {}))
            assertTrue(closed)
            assertTrue(checkNotNull(share.config(page, "fresh", handoff, {})).copy("fresh"))
        }
}
