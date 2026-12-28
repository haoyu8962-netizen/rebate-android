package com.couli.app.product

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.ConsentEvent
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.UpdateCheck
import com.couli.core.router.UpdateState
import com.couli.feature.product.ProductDetailScreen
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
import org.robolectric.annotation.GraphicsMode

/** 规划/03 §4.1、§4.4：原生手动入口与自动恢复分开验。基本模式得不到强更结果。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailFavoriteUpdateAcceptanceTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var fixture: DetailFavoriteTrendFixture
    private val routing get() = fixture.routing
    private val favorite get() = rule.onNodeWithTag("product_favorite")

    @After
    fun close() {
        if (::fixture.isInitialized) rule.runOnIdle { fixture.close() }
    }

    @Test
    fun basicModeWithoutAVersionCheckCanAskForConsentThenContinueWhenSupported() {
        launch(UpdateCheck.UNKNOWN, privacy = PrivacyState.BASIC_MODE)
        tap()
        assertEquals(listOf("consent"), fixture.navigations)
        assertTrue(fixture.writes.isEmpty())
        rule.runOnIdle {
            routing.update.value = UpdateCheck.CHECKING
            routing.privacy.value = PrivacyState.CONSENTED
            routing.onConsentEvent(ConsentEvent.AGREED)
        }
        rule.waitForIdle()
        assertTrue(fixture.writes.isEmpty())
        setVersion(UpdateCheck.OK)
        assertEquals(listOf("consent", "Login"), fixture.navigations)
        assertTrue(fixture.writes.isEmpty())
        rule.runOnIdle { fixture.finishLogin() }
        assertOneAdd()
    }

    @Test
    fun unknownVersionStillAllowsAMembersExplicitTap() {
        launch(UpdateCheck.UNKNOWN, member = true)
        assertTrue(fixture.writes.isEmpty())
        tap()
        assertOneAdd()
        assertTrue(fixture.navigations.isEmpty())
    }

    @Test
    fun failedCheckDropsTheLoginWriteAndLaterSupportCannotRecreateIt() {
        signInWithPending(UpdateCheck.UNKNOWN)
        assertDiscarded()
    }

    @Test
    fun belowMinimumDropsTheActionAndBlocksManualWrites() {
        signInWithPending(UpdateCheck.BELOW_MIN)
        favorite.assertIsNotEnabled()
        assertDiscarded()
    }

    @Test
    fun anUnfinishedCheckWaitsForASupportedResultAndRestoresOnce() {
        signInWithPending(UpdateCheck.CHECKING)
        assertTrue(routing.router.hasPendingAction)
        setVersion(UpdateCheck.BELOW_RECOMMENDED)
        assertOneAdd()
    }

    @Test
    fun releasedUnknownWinsOverAStillCheckingLiveState() {
        signInWithPending(UpdateCheck.CHECKING)
        assertTrue(routing.router.hasPendingAction)
        // 对应 AppRouting.drain：队列等满 5 秒按 UNKNOWN 交出，而实时状态仍为 CHECKING。
        rule.runOnIdle {
            assertEquals(UpdateState.CHECKING, routing.guardState().updateState)
            routing.router.resumePending(routing.guardState(UpdateState.UNKNOWN), enterPrerequisite = false)
        }
        rule.waitForIdle()
        assertDiscarded()
    }

    @Test
    fun heldFavoriteCannotOutliveAQueueTimeoutWhileTheLiveCheckContinues() {
        holdFavoriteThroughLogin()
        setVersion(UpdateCheck.CHECKING)
        rule.runOnIdle {
            assertEquals(UpdateState.CHECKING, routing.guardState().updateState)
            routing.router.resumePending(routing.guardState(UpdateState.UNKNOWN), enterPrerequisite = false)
        }
        assertNoWriteAfterRelease()
    }

    @Test
    fun heldFavoriteCannotOutliveAnExplicitMinimumVersionFailure() {
        holdFavoriteThroughLogin()
        setVersion(UpdateCheck.BELOW_MIN)
        assertNoWriteAfterRelease()
    }

    @Test
    fun heldFavoriteWithoutARejectedCheckStillResumesOnceAfterRelease() {
        holdFavoriteThroughLogin()
        setVersion(UpdateCheck.CHECKING)
        releaseWhenSupported()
        assertOneAdd()
    }

    @Test
    fun versionChangesDoNotConsumeAnUnrelatedHeldRoute() {
        launch(UpdateCheck.OK)
        val params = JsonObject(mapOf("order_id" to JsonPrimitive("o-1")))
        rule.runOnIdle { routing.router.open(RouteRequest("OrderDetail", params, RouteSource.IN_APP)) }
        holdThroughLogin()
        setVersion(UpdateCheck.UNKNOWN)
        setVersion(UpdateCheck.BELOW_MIN)
        assertTrue(routing.router.hasPendingAction)
        assertFalse("OrderDetail" in fixture.navigations)
        releaseWhenSupported()
        assertEquals(1, fixture.navigations.count { it == "OrderDetail" })
        assertFalse(routing.router.hasPendingAction)
    }

    private fun holdFavoriteThroughLogin() {
        launch(UpdateCheck.OK)
        tap()
        holdThroughLogin()
    }

    private fun holdThroughLogin() {
        assertEquals(listOf("Login"), fixture.navigations)
        assertTrue(routing.router.hasPendingAction)
        rule.runOnIdle {
            routing.router.holdPending()
            fixture.finishLogin()
        }
        rule.waitForIdle()
        assertTrue(routing.router.hasPendingAction)
        assertTrue(fixture.writes.isEmpty())
    }

    private fun releaseWhenSupported() {
        setVersion(UpdateCheck.OK)
        assertTrue("版本变化不能提前解除登录引导的暂缓", routing.router.pendingHeld)
        assertTrue(fixture.writes.isEmpty())
        rule.runOnIdle {
            routing.router.releaseHeldPending()
            routing.router.resumePending()
        }
        rule.waitForIdle()
    }

    private fun assertNoWriteAfterRelease() {
        releaseWhenSupported()
        assertTrue("暂缓期间已遇不可恢复的版本结果，释放后不能补写收藏", fixture.writes.isEmpty())
        assertFalse(routing.router.hasPendingAction)
    }

    private fun launch(
        update: UpdateCheck,
        privacy: PrivacyState = PrivacyState.CONSENTED,
        member: Boolean = false,
    ) {
        fixture = DetailFavoriteTrendFixture(privacy)
        routing.update.value = update
        if (member) fixture.finishLogin()
        val config = fixture.attach()
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides ProductVisualFixtures.images) {
                CouliTheme(darkTheme = false) { ProductDetailScreen(config) }
            }
        }
        rule.waitForIdle()
    }

    private fun tap() {
        favorite.assertIsEnabled().performClick()
        rule.waitForIdle()
    }

    private fun signInWithPending(update: UpdateCheck) {
        launch(UpdateCheck.OK)
        tap()
        assertEquals(listOf("Login"), fixture.navigations)
        assertTrue(routing.router.hasPendingAction)
        rule.runOnIdle {
            routing.update.value = update
            fixture.finishLogin()
        }
        rule.waitForIdle()
        assertTrue("检查中、未知或低于最低版本时，登录完成不得代替用户写入", fixture.writes.isEmpty())
    }

    private fun setVersion(update: UpdateCheck) {
        rule.runOnIdle { routing.update.value = update }
        rule.waitForIdle()
    }

    private fun assertDiscarded() {
        val retained = routing.router.hasPendingAction
        setVersion(UpdateCheck.OK)
        rule.runOnIdle { routing.router.resumePending() }
        rule.waitForIdle()
        assertTrue("稍后查到版本支持也不能补写", fixture.writes.isEmpty())
        assertFalse("第一次按未知或过低处理时就要丢弃写待办", retained)
        assertFalse(routing.router.hasPendingAction)
    }

    private fun assertOneAdd() {
        rule.waitForIdle()
        assertEquals("用户点击或恢复信号本身应完成一次收藏", listOf("addFavorite"), fixture.writes.map { it.operationId })
        rule.runOnIdle { routing.router.resumePending() }
        rule.waitForIdle()
        assertEquals(listOf("addFavorite"), fixture.writes.map { it.operationId })
        assertEquals("member-A", fixture.writes.single().expectedAccount)
        assertFalse(routing.router.hasPendingAction)
    }
}
