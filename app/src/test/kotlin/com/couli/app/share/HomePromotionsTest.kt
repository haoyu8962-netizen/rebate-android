package com.couli.app.share

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliFormat
import com.couli.core.me.MeView
import com.couli.feature.me.MeSnapshot
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 首页「我的返利」卡什么时候出现、金额什么时候给：
 * 随分享赚的路由开放；只画当前这个账号、已经取到的资料；注销冷静期不画；金额遮罩打开时金额不进任何文字。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h800dp-xhdpi")
class HomePromotionsTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PromotionFixture(rule) }

    @After fun close() = host.close()

    private fun snapshot() = host.deps.repo.state.value

    private fun show(
        snapshot: MeSnapshot = snapshot(),
        hidden: Boolean = false,
    ) = host.show { HomePromotionsContent(host.access, snapshot, hidden) {} }

    @Test fun theCardOpensTogetherWithShareHub() {
        assertFalse(homeBenefitsOpen(setOf("InviteShare", "OrderList", MeView.EARNINGS, BACKFILL)))
        assertFalse(homeBenefitsOpen(emptySet()))
        assertTrue(homeBenefitsOpen(setOf(HUB)))
    }

    @Test fun theMemberSeesTheAccountEstimateAndTheOrderEntry() {
        host.start(HUB)
        val estimate = checkNotNull(snapshot().me).estimatedTotalFen
        show()
        rule.onNodeWithText("我的返利").assertExists()
        rule.onNodeWithText(CouliFormat.money(estimate)).assertExists()
        rule.onNodeWithTag("home.orders").assertExists()
    }

    @Test fun aHiddenAmountIsNotInAnyText() {
        host.start(HUB)
        show(hidden = true)
        rule.onNodeWithText(MeView.MASK).assertExists()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    /** 注销冷静期只能办注销相关的事：首页不出这张卡。 */
    @Test fun aCoolingOffAccountSeesNothing() {
        host.start(HUB)
        host.env.scope = "deletion_only"
        show()
        rule.onNodeWithText("我的返利").assertDoesNotExist()
        rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    /** 资料还没取到、取失败，或者快照是别的账号的：都不画，不把上一个账号的金额带出来。 */
    @Test fun onlyTheCurrentAccountsLoadedProfileIsShown() {
        host.start(HUB)
        val loaded = snapshot()
        val other = host.access.user.copy(epoch = host.access.user.epoch + 1L)
        var state by mutableStateOf(loaded)
        host.show { HomePromotionsContent(host.access, state, false) {} }
        rule.onNodeWithText("我的返利").assertExists()
        listOf(
            loaded.copy(phase = MeSnapshot.LOADING),
            loaded.copy(phase = MeSnapshot.ERROR),
            loaded.copy(identity = other),
        ).forEach { next ->
            state = next
            rule.waitForIdle()
            rule.onNodeWithText("我的返利").assertDoesNotExist()
            rule.onNodeWithText("¥", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }
}
