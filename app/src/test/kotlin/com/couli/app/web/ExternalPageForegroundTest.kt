package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.OTHER_PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import com.couli.core.clipboard.ClipboardSensitive
import com.couli.core.router.UpdateCheck
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 只有第三方页就在用户眼前时才识别商品：到后台、被别的 App 或敏感浮层盖住时，识别作废，回来不补开，再点照常。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
@Suppress("TooManyFunctions") // 每种离开前台的方式、每种浮层时机各一条
class ExternalPageForegroundTest {
    @get:Rule
    val composeRule = createComposeRule()

    // ---------------------------------------------------------------- 识别途中离开前台

    @Test
    fun pausingDropsTheRecognitionAndComingBackDoesNotReopenIt() =
        recognizing { held ->
            hostTo(Lifecycle.State.STARTED)
            assertEquals("一暂停就不再识别", 0, count(ExternalPageHarness.LOADING))
            held.release()
            linger()
            assertEquals("不在背后打开详情", 0, opened.size)
            hostTo(Lifecycle.State.RESUMED)
            assertNothingHappened()
            tapAgain(requests = 2)
        }

    @Test
    fun anAnswerArrivingAfterComingBackIsStillDropped() =
        recognizing { held ->
            hostTo(Lifecycle.State.CREATED)
            hostTo(Lifecycle.State.RESUMED)
            held.release()
            assertNothingHappened()
        }

    @Test
    fun aFailureArrivingWhilePausedSaysNothing() =
        recognizing(ExternalPageWire.offline(held = true)) { held ->
            hostTo(Lifecycle.State.STARTED)
            held.release()
            linger()
            hostTo(Lifecycle.State.RESUMED)
            assertNothingHappened()
        }

    @Test
    fun theSameHoldsInsideTheRealShell() =
        harness {
            hostedFrom(Lifecycle.State.RESUMED)
            openInShell()
            val held = card(held = true)
            tapLink(PRODUCT)
            assertRequests(1)
            hostTo(Lifecycle.State.STARTED)
            hostTo(Lifecycle.State.RESUMED)
            held.release()
            linger()
            assertEquals("回来不补开", listOf("ExternalPage"), stack())
            card()
            tapLink(PRODUCT)
            assertRequests(2)
            assertTrue("再点照常进详情", reached { stack() == ONE_DETAIL })
        }

    @Test
    fun aFirstAddressPausedWhileRecognizingWaitsForTheUser() =
        harness {
            hostedFrom(Lifecycle.State.RESUMED)
            val held = card(held = true)
            open(PRODUCT, loaded = false)
            assertRequests(1)
            hostTo(Lifecycle.State.STARTED)
            held.release()
            linger()
            hostTo(Lifecycle.State.RESUMED)
            linger()
            assertEquals("回来不补开", 0, opened.size)
            assertEquals("回来不自己再识别", 1, requests().size)
            assertEquals("不停在识别中", 0, count(ExternalPageHarness.LOADING))
            card()
            press(RETRY)
            assertRequests(2)
            assertTrue(reached { details().size == 1 })
        }

    // ---------------------------------------------------------------- 不在前台时网页自己又去商品页

    @Test
    fun aHitWhilePausedIsIgnoredAndLaterTapsWork() =
        page {
            hostTo(Lifecycle.State.STARTED)
            tapLink(PRODUCT)
            requestDocument(OTHER_PRODUCT)
            assertDiscarded()
            hostTo(Lifecycle.State.RESUMED)
            assertDiscarded()
            tapAgain(requests = 1)
        }

    @Test
    fun aHitInTheBackgroundIsIgnored() =
        page {
            hostTo(Lifecycle.State.CREATED)
            requestDocument(PRODUCT)
            tapNewWindowLink(OTHER_PRODUCT)
            assertDiscarded()
        }

    @Test
    fun aHitWhilePausedIsStillIgnoredWhenItsTurnComesAfterComingBack() =
        page {
            hostTo(Lifecycle.State.STARTED)
            requestDocument(PRODUCT)
            hostTo(Lifecycle.State.RESUMED)
            assertDiscarded()
            tapAgain(requests = 1)
        }

    @Test
    fun pausingBeforeTheHitGetsItsTurnSendsNothing() =
        page {
            requestDocument(PRODUCT)
            hostTo(Lifecycle.State.STARTED)
            hostTo(Lifecycle.State.RESUMED)
            assertDiscarded()
        }

    // ---------------------------------------------------------------- 敏感浮层

    @Test
    fun aHitUnderASensitiveOverlayIsIgnoredAndLaterTapsWork() =
        page {
            ClipboardSensitive.overlays.forEach { shown ->
                graph.board.overlay = { shown }
                tapLink(PRODUCT)
                requestDocument(OTHER_PRODUCT)
                settle()
            }
            assertDiscarded()
            graph.board.overlay = { null }
            assertDiscarded()
            tapAgain(requests = 1)
        }

    /** 可关闭的更新提示、补同意弹窗。 */
    @Test
    fun aHitUnderAnotherDialogIsIgnoredAndLaterTapsWork() =
        page {
            graph.board.otherDialogShowing = { true }
            tapLink(PRODUCT)
            assertDiscarded()
            graph.board.otherDialogShowing = { false }
            assertDiscarded()
            tapAgain(requests = 1)
        }

    @Test
    fun aHitUnderTheForcedUpdateIsIgnored() =
        page {
            composeRule.runOnUiThread { graph.routing.update.value = UpdateCheck.BELOW_MIN }
            tapLink(PRODUCT)
            assertDiscarded()
        }

    @Test
    fun anAnswerArrivingUnderASensitiveOverlayOpensNothing() =
        recognizing { held ->
            graph.board.overlay = { ClipboardSensitive.OVERLAY_OAUTH }
            held.release()
            assertNothingHappened()
        }

    @Test
    fun anAuthorizationSheetThatCameAndWentStillDropsTheAnswer() =
        recognizing { held ->
            graph.board.overlay = { ClipboardSensitive.OVERLAY_AUTH_SHEET }
            composeRule.runOnUiThread { graph.board.onSensitiveOverlay() }
            graph.board.overlay = { null }
            held.release()
            assertNothingHappened()
            tapAgain(requests = 2)
        }

    @Test
    fun aFirstAddressUnderASensitiveOverlayWaitsForTheUser() =
        harness {
            hostedFrom(Lifecycle.State.RESUMED)
            card()
            graph.board.overlay = { ClipboardSensitive.OVERLAY_AUTH_SHEET }
            open(PRODUCT, loaded = false)
            linger()
            assertEquals("不发识别请求", 0, requests().size)
            assertEquals(0, opened.size)
            assertEquals("不停在识别中", 0, count(ExternalPageHarness.LOADING))
            graph.board.overlay = { null }
            press(RETRY)
            assertRequests(1)
            assertTrue(reached { details().size == 1 })
        }

    // ---------------------------------------------------------------- 第一个地址就是商品，页面还在进场

    @Test
    fun aFirstAddressIsRecognizedEvenIfThePageIsStillEntering() = assertRecognizedFrom(Lifecycle.State.STARTED)

    @Test
    fun aFirstAddressIsRecognizedEvenIfThePageHasOnlyJustBeenCreated() = assertRecognizedFrom(Lifecycle.State.CREATED)

    @Test
    fun aFirstAddressLeftBeforeItFinishedEnteringOpensNothingBehindTheUser() =
        harness {
            hostedFrom(Lifecycle.State.STARTED)
            val held = card(held = true)
            open(PRODUCT, loaded = false)
            hostTo(Lifecycle.State.CREATED)
            held.release()
            linger()
            assertEquals("不在背后打开详情", 0, opened.size)
        }

    @Test
    fun aFirstAddressOpenedDuringThePageTransitionLeavesNoEmptyPageBehind() =
        harness {
            openInShell()
            popTop()
            settle()
            card()
            beforeRedraw {
                navigate("ExternalPage", JsonObject(mapOf("url" to JsonPrimitive(PRODUCT))))
                turnUntil { stack() == ONE_DETAIL }
            }
            assertTrue("进场途中也照常进详情", reached { stack() == ONE_DETAIL })
            assertRequests(1)
            reached { hitOutcomes().isNotEmpty() }
            assertEquals(PARSED, hitOutcomes())
            popTop()
            assertTrue("返回时空容器跟着关掉", reached { stack().isEmpty() })
        }

    // ---------------------------------------------------------------- 装配

    private fun harness(block: ExternalPageHarness.() -> Unit) = ExternalPageHarness(composeRule).use(block)

    /** 前台开着一个品牌页；识别默认会成功。 */
    private fun page(block: ExternalPageHarness.() -> Unit) =
        harness {
            hostedFrom(Lifecycle.State.RESUMED)
            card()
            open()
            block()
        }

    /** 点了商品、识别请求已经发出、结果还没回来。 */
    private fun recognizing(
        reply: ExternalPageWire.Reply = ExternalPageWire.results(CARD, held = true),
        block: ExternalPageHarness.(ExternalPageWire.Reply) -> Unit,
    ) = page {
        ExternalPageWire.reply = reply
        tapLink(PRODUCT)
        assertRequests(1)
        block(reply)
    }

    private fun assertRecognizedFrom(entering: Lifecycle.State) =
        harness {
            hostedFrom(entering)
            card()
            open(PRODUCT, loaded = false)
            linger()
            hostTo(Lifecycle.State.RESUMED)
            assertTrue("进场后照常进详情", reached { details().size == 1 })
            linger()
            assertEquals("只识别一次", 1, requests().size)
            assertEquals("只打开一次", 1, opened.size)
            assertEquals(PARSED, hitOutcomes())
        }

    private fun ExternalPageHarness.assertNothingHappened() {
        linger()
        assertEquals("不打开任何页面", 0, opened.size)
        assertNoPrompt()
        assertEquals("不显示加载中", 0, count(ExternalPageHarness.LOADING))
        assertEquals("不记成识别过", emptyList<List<String>>(), hitOutcomes())
    }

    private fun ExternalPageHarness.tapAgain(requests: Int) {
        card()
        tapLink(PRODUCT)
        assertRequests(requests)
        assertTrue("再点照常进详情", reached { details().size == 1 })
    }

    private fun card(held: Boolean = false) = ExternalPageWire.results(CARD, held).also { ExternalPageWire.reply = it }

    private companion object {
        const val CARD = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"tb:1","platform":"taobao"}}"""
        val ONE_DETAIL = listOf("ExternalPage", "ProductDetail")
        val PARSED = listOf(listOf("taobao", "product", "initial", "parse_ok"))
    }
}
