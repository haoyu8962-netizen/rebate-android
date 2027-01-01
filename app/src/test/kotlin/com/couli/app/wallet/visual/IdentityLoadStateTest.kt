package com.couli.app.wallet.visual

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.feature.wallet.LABOR_LOADING_TAG
import com.couli.feature.wallet.PAYOUT_LOADING_TAG
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 收款账号、劳务协议的首次加载与整块加载失败（BR-TEXT-14 表 C state.loading、state.load_failed.*、state.timeout、net.unavailable）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IdentityLoadStateTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PayoutIdentityVisualHost(rule) }
    private val p by lazy { PayoutIdentityProbe(rule) }

    @After fun close() = host.close()

    @Test fun payoutLoadingShowsASkeletonReadAsLoadingThenTheAccount() {
        val hold = CompletableDeferred<Unit>()
        host.api.payout = PayoutIdentityVisualFixtures.ok(PayoutIdentityVisualFixtures.payout("boundAlipay"))
        host.api.payoutHold = hold
        host.launch(PayoutIdentityPage.PAYOUT)
        assertLoading(PAYOUT_LOADING_TAG)
        p.tag(WalletTags.PAYOUT_BOUND).assertDoesNotExist()
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        p.tag(PAYOUT_LOADING_TAG).assertDoesNotExist()
        p.tag(WalletTags.PAYOUT_BOUND).assertExists()
    }

    @Test fun laborLoadingShowsASkeletonReadAsLoadingThenTheText() {
        val hold = CompletableDeferred<Unit>()
        host.backends.readHold = hold
        host.launch(PayoutIdentityPage.LABOR)
        assertLoading(LABOR_LOADING_TAG)
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
        p.tag(LABOR_LOADING_TAG).assertDoesNotExist()
        p.tag(WalletTags.LABOR_TEXT).assertExists()
    }

    @Test fun payoutOffline() = payoutFailure(transport("disconnect"), OFFLINE, "请检查网络后重试")

    @Test fun payoutTimeout() = payoutFailure(transport("timeout"), FAILED, "网络不稳定，请重试")

    @Test fun payoutGatewayPageIsNotCalledOffline() = payoutFailure(transport("no_envelope"), FAILED, "内容没有加载出来，请重试")

    @Test fun payoutServerErrorKeepsItsOwnSentenceAndTrace() =
        payoutFailure(
            WithdrawVisualFixtures.failure(),
            FAILED,
            "出了点问题，请稍后再试（abc123）",
        )

    @Test fun laborOffline() = laborFailure(transport("disconnect"), OFFLINE, "请检查网络后重试")

    @Test fun laborTimeout() = laborFailure(transport("timeout"), FAILED, "网络不稳定，请重试")

    @Test fun laborTextUnavailableHasNoCode() = laborFailure(ApiResult.LocalReject("labor_text_unavailable"), FAILED, "内容没有加载出来，请重试")

    @Test fun laborServerErrorKeepsItsOwnSentenceAndTrace() = laborFailure(WithdrawVisualFixtures.failure(), FAILED, "出了点问题，请稍后再试（abc123）")

    private fun payoutFailure(
        answer: ApiResult,
        title: String,
        message: String,
    ) {
        host.api.payout = answer
        host.launch(PayoutIdentityPage.PAYOUT)
        p.tag(WalletTags.PAYOUT_LOAD_ERROR).assertExists()
        assertShown(title, message)
        host.api.payout = PayoutIdentityVisualFixtures.ok(PayoutIdentityVisualFixtures.payout("boundAlipay"))
        tapRetry()
        p.tag(WalletTags.PAYOUT_LOAD_ERROR).assertDoesNotExist()
        p.tag(WalletTags.PAYOUT_BOUND).assertExists()
        assertEquals("重试只读不写", 0, host.api.writes().size)
    }

    private fun laborFailure(
        answer: ApiResult,
        title: String,
        message: String,
    ) {
        host.backends.currentAnswer = answer
        host.launch(PayoutIdentityPage.LABOR)
        assertShown(title, message)
        host.backends.currentAnswer = PayoutIdentityVisualFixtures.ok(PayoutIdentityVisualFixtures.labor())
        tapRetry()
        assertEquals("点一次重读一次", 2, host.backends.reads)
        p.tag(WalletTags.LABOR_ERROR).assertDoesNotExist()
        p.tag(WalletTags.LABOR_TEXT).assertExists()
        assertEquals(0, host.backends.signs.size)
    }

    private fun assertShown(
        title: String,
        message: String,
    ) {
        assertEquals("标题", 1, count(title))
        assertEquals("说明", 1, count(message))
        if (title != OFFLINE) assertEquals("没断网不说断网", 0, count(OFFLINE))
    }

    private fun assertLoading(tag: String) {
        val node = p.tag(tag).fetchSemanticsNode()
        val density = node.layoutInfo.density.density
        assertTrue("骨架有高度：${node.boundsInRoot}", node.boundsInRoot.height >= MIN_SKELETON * density)
        assertEquals(listOf("加载中"), node.config.getOrNull(SemanticsProperties.ContentDescription))
    }

    private fun tapRetry() {
        p.text("重试").performTouchInput { click(center) }
        rule.waitForIdle()
    }

    private fun count(text: String): Int = rule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun transport(kind: String) = ApiResult.TransportFailure(kind, null, null, false)

    private companion object {
        const val OFFLINE = "网络不可用"
        const val FAILED = "加载失败"
        const val MIN_SKELETON = 120f
    }
}
