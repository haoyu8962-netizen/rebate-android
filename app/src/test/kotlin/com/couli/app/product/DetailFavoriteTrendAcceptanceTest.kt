package com.couli.app.product

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.ConsentEvent
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.router.PrivacyState
import com.couli.core.router.SessionState
import com.couli.feature.product.ProductDetailScreen
import com.couli.generated.DefaultTexts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** APP-16 / AC-S1-139、141。真实页面、真实待办。模拟登录完成时只更新生产使用的会话和路由信号。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailFavoriteTrendAcceptanceTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var fixture: DetailFavoriteTrendFixture

    @After
    fun close() {
        if (::fixture.isInitialized) rule.runOnIdle { fixture.close() }
    }

    @Test
    fun guestFavoriteWaitsForLoginAndHeldReleaseThenTheNextTapRemovesIt() {
        launch()
        tapFavorite()
        assertEquals(listOf("Login"), fixture.navigations)
        assertTrue(fixture.routing.router.hasPendingAction)
        assertTrue(fixture.writes.isEmpty())

        // 第三方登录可能先交出会话，稍后才结束绑手机引导。在此之前不能恢复写请求。
        rule.runOnIdle {
            fixture.routing.router.holdPending()
            fixture.finishLogin()
        }
        rule.waitForIdle()
        assertTrue(fixture.writes.isEmpty())
        assertTrue(fixture.routing.router.hasPendingAction)
        rule.runOnIdle {
            fixture.routing.router.releaseHeldPending()
            fixture.routing.router.resumePending()
        }
        assertSingleAdd()
        tapFavorite()
        assertEquals(listOf("addFavorite", "removeFavorite"), fixture.writes.map { it.operationId })
        val remove = fixture.writes.last()
        assertEquals("member-A", remove.expectedAccount)
        assertEquals(fixture.writes.first().pathParams, remove.pathParams)
    }

    @Test
    fun basicModeNeedsConsentThenLoginBeforeOneWrite() {
        launch(PrivacyState.BASIC_MODE)
        tapFavorite()
        assertEquals(listOf("consent"), fixture.navigations)
        assertTrue(fixture.writes.isEmpty())
        agree()
        assertEquals(listOf("consent", "Login"), fixture.navigations)
        assertTrue("同意隐私协议并不代表登录成功", fixture.writes.isEmpty())
        assertTrue(fixture.routing.router.hasPendingAction)
        rule.runOnIdle { fixture.finishLogin() }
        assertSingleAdd()
    }

    @Test
    fun decliningConsentRetiresTheActionEvenIfTheUserSignsInLater() {
        launch(PrivacyState.BASIC_MODE)
        tapFavorite()
        assertEquals(listOf("consent"), fixture.navigations)
        rule.runOnIdle { fixture.routing.onConsentEvent(ConsentEvent.DECLINED) }
        rule.waitForIdle()
        assertFalse(fixture.routing.router.hasPendingAction)
        agree()
        assertEquals("后来主动开启完整功能不能再拉起旧登录", listOf("consent"), fixture.navigations)
        rule.runOnIdle { fixture.finishLogin() }
        rule.waitForIdle()
        assertTrue("后来登录不得替用户收藏", fixture.writes.isEmpty())
    }

    @Test
    fun theFoldedTrendUsesDetailPriceRecordedLowAndServerModeForDistinctPurposes() {
        launch()
        assertEquals(listOf("getProduct"), fixture.calls.map { it.operationId })
        val title = checkNotNull(DefaultTexts.text("price_trend.title"))
        rule.onNodeWithText(title).performScrollTo().performClick()
        rule.waitForIdle()
        val request = fixture.calls.single { it.operationId == "getProductPriceTrend" }
        assertEquals(mapOf("product_key" to "tb:visual-milk"), request.pathParams)
        assertEquals("platform=taobao", request.query)
        assertTrue(fixture.writes.isEmpty())

        val labels = accessibleLabels()
        val all = labels.joinToString(" ")
        listOf("price_trend.source", "price_trend.mode", "price_trend.mode.note").forEach { key ->
            assertTrue(key, checkNotNull(DefaultTexts.text(key)) in all)
        }
        assertTrue("最常见价必须照接口返回的分值展示", CouliFormat.money(4512L) in all)
        val summary = labels.firstOrNull { it.contains("以来我们记录到的价格") }
        assertNotNull("合并后的读屏树不能只剩折线", summary)
        val spoken = checkNotNull(summary)
        assertTrue("起始日期使用窗口内第一条记录", "10-02" in spoken)
        assertTrue("详情的当前报价不取折线尾点", "46.78" in spoken && "51.34" !in spoken)
        assertTrue("曾为的价格来自日记录，不能用最常见价", "43.89" in spoken && "45.12" !in spoken)
        assertFalse("不能写或读出比较性承诺", listOf("最低", "史低", "最佳", "划算").any { it in all })
    }

    private fun launch(initial: PrivacyState = PrivacyState.CONSENTED) {
        fixture = DetailFavoriteTrendFixture(initial)
        val config = fixture.attach()
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides ProductVisualFixtures.images) {
                CouliTheme(darkTheme = false) { ProductDetailScreen(config) }
            }
        }
        rule.waitForIdle()
    }

    private fun tapFavorite() {
        rule.onNodeWithTag("product_favorite").performClick()
        rule.waitForIdle()
    }

    private fun agree() {
        rule.runOnIdle {
            fixture.routing.privacy.value = PrivacyState.CONSENTED
            fixture.routing.onConsentEvent(ConsentEvent.AGREED)
        }
        rule.waitForIdle()
    }

    private fun assertSingleAdd() {
        rule.waitForIdle()
        assertFalse("成功后必须消费这次待办", fixture.routing.router.hasPendingAction)
        val call = fixture.writes.single()
        assertEquals("addFavorite", call.operationId)
        assertEquals(mapOf("platform" to "taobao", "product_key" to "tb:visual-milk"), call.pathParams)
        assertEquals("member-A", call.expectedAccount)
        assertNotNull(call.ownership)
        rule.runOnIdle {
            fixture.routing.updateSession(SessionState.PHONE_BOUND, resumePending = true)
            fixture.routing.router.resumePending()
            fixture.routing.drain()
        }
        rule.waitForIdle()
        assertEquals("重复会话通知不能再收藏一次", 1, fixture.writes.size)
    }

    private fun accessibleLabels(): List<String> =
        rule
            .onAllNodes(SemanticsMatcher("可访问节点") { true })
            .fetchSemanticsNodes()
            .flatMap { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                    node.config
                        .getOrNull(SemanticsProperties.Text)
                        .orEmpty()
                        .map { it.text }
            }
}
