package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.ProductShareHost.Companion.AUTHORIZE
import com.couli.app.share.ProductShareHost.Companion.AUTH_URL
import com.couli.app.share.ProductShareHost.Companion.BIND
import com.couli.app.share.ProductShareHost.Companion.CONTACT
import com.couli.app.share.ProductShareHost.Companion.CREATE
import com.couli.app.share.ProductShareHost.Companion.DISMISS
import com.couli.app.share.ProductShareHost.Companion.LIST
import com.couli.app.share.ProductShareHost.Companion.RETRY
import com.couli.app.share.ProductShareHost.Companion.failure
import com.couli.app.share.ProductShareHost.Companion.materials
import com.couli.app.share.ProductShareHost.Companion.offline
import com.couli.app.share.ProductShareHost.Companion.ok
import com.couli.app.share.ProductShareHost.Companion.unauthorized
import com.couli.core.designsystem.ErrorStateFocus
import com.couli.core.designsystem.ModalFocus
import com.couli.core.network.ApiResult
import com.couli.feature.trade.AuthStepResult
import com.couli.feature.trade.OpenPurchaseController
import com.couli.generated.DefaultTexts
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 分享商品页的【去授权】（BR-ID-10 细则「恢复执行时用哪个幂等键」、BR-ID-17 细则「授权结果只以服务端响应为准」、BR-ID-18、BR-ID-22；
 * design/specs/app-product-share.md §1）：先出授权说明，服务端确认已授权之后自动接着生成一次，用新的幂等键；没有确认就停在本屏。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@Suppress("TooManyFunctions") // 每种结局一条
class ProductShareAuthorizationTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductShareHost(rule) }

    @After fun close() = host.close()

    private fun open(
        code: Int = 30101,
        platform: String = "taobao",
    ) {
        host.server.reply(CREATE, unauthorized(code))
        host.open(platform)
    }

    /** 停在本屏：没有再生成，没有物料，还能再点【去授权】，没有【重试】。 */
    private fun assertStayed() {
        assertEquals("没有自动再生成", 1, host.creates().size)
        host.assertNothingToShare()
        assertEquals("还在本屏，可以再点", 1, host.buttonCount(AUTHORIZE))
        assertEquals(0, host.buttonCount(RETRY))
        assertEquals("没有离开本页", 0, host.backs)
    }

    // ---------------------------------------------------------------- 说明半屏的标题（BR-TEXT-14 表 A 30101 / 30102 / 30111）

    /** 授权过、现在失效的：标题说已失效，不说还没授权；等服务端结果时也一样。 */
    @Test fun theExplanationForAnExpiredAuthorizationSaysItExpired() {
        host.server.hold(BIND)
        open(EXPIRED)
        host.openSheet()
        assertSheetTitle(EXPIRED)
        host.consent()
        assertTrue("正在确认", host.textCount(words("auth.confirming")) > 0)
        assertSheetTitle(EXPIRED)
    }

    /** 失效的那一次授权好了，接着生成却说还没授权：再打开的说明按这一次的原因写。 */
    @Test fun theExplanationFollowsTheLatestReason() {
        host.server.reply(CREATE, unauthorized(EXPIRED), unauthorized(NOT_YET))
        host.open("taobao")
        host.openSheet()
        host.consent()
        assertEquals("前提：又生成了一次", 2, host.creates().size)
        host.tap(AUTHORIZE)
        assertTrue(host.sheetShown())
        assertSheetTitle(NOT_YET)
    }

    @Test fun theExplanationForATaobaoAccountNotYetAuthorizedSaysSo() {
        open(NOT_YET)
        host.openSheet()
        assertSheetTitle(NOT_YET)
    }

    @Test fun theExplanationForAPinduoduoAccountNotYetAuthorizedSaysSo() {
        open(PDD_NOT_YET, "pdd")
        host.openSheet()
        assertSheetTitle(PDD_NOT_YET)
    }

    /** 半屏的标题是 [code] 那一句：页面上的原因和半屏的标题各一处，另外几句哪里都没有。 */
    private fun assertSheetTitle(code: Int) {
        val seen = listOf(NOT_YET, EXPIRED, PDD_NOT_YET).associateWith { host.textCount(words("error.$it")) }
        assertEquals(mapOf(NOT_YET to 0, EXPIRED to 0, PDD_NOT_YET to 0) + (code to 2), seen)
    }

    private fun words(key: String) = checkNotNull(DefaultTexts.text(key)) { key }

    // ---------------------------------------------------------------- 完成

    /** 淘宝：等服务端结果时写「正在确认授权结果」，确认后自动接着生成一次，新键、原请求体。 */
    @Test fun taobaoContinuesOnceWithAFreshKeyAfterTheServerConfirms() {
        val bound = host.server.hold(BIND)
        open()
        host.openSheet()
        host.consent()
        assertEquals("同意后发起授权", 1, host.ports.webGrants.size)
        assertTrue("正在确认", host.textCount(checkNotNull(DefaultTexts.text("auth.confirming"))) > 0)
        assertEquals("结果没回来不生成", 1, host.creates().size)
        bound.complete(ok("""{"platform":"taobao","status":"active"}"""))
        host.settle()
        host.assertReady()
        val (first, second) = host.creates().also { assertEquals(2, it.size) }
        assertNotEquals("授权之后是新的请求", first.idempotencyKey, second.idempotencyKey)
        assertEquals("请求内容不变", first.body, second.body)
        host.awayAndBack()
        assertEquals("只自动生成一次", 2, host.creates().size)
    }

    /** 授权失效走同一条路。 */
    @Test fun anExpiredAuthorizationContinuesTheSameWay() {
        open(30102)
        host.openSheet()
        host.consent()
        host.assertReady()
        assertEquals(
            2,
            host
                .creates()
                .map { it.idempotencyKey }
                .distinct()
                .size,
        )
    }

    /** 拼多多：去了拼多多再回来，问过服务端确认已授权才接着生成。 */
    @Test fun pinduoduoContinuesOnlyAfterTheServerSaysItIsAuthorized() {
        open(30111, "pdd")
        host.openSheet()
        host.consent()
        assertEquals(1, host.ports.apps.size)
        assertEquals("刚跳过去不生成", 1, host.creates().size)
        host.server.binding = "active"
        host.awayAndBack()
        assertEquals(2, host.creates().size)
        assertEquals(
            2,
            host
                .creates()
                .map { it.idempotencyKey }
                .distinct()
                .size,
        )
        host.assertReady("pdd")
        host.awayAndBack()
        assertEquals("再回到前台不再生成", 2, host.creates().size)
    }

    /** 授权完成后生成又说没授权：回到本屏，不自己再走一遍。 */
    @Test fun beingRefusedAgainAfterAuthorizingDoesNotLoop() {
        host.server.reply(CREATE, unauthorized(), unauthorized())
        host.open("taobao")
        host.openSheet()
        host.consent()
        assertEquals(2, host.creates().size)
        assertEquals(1, host.ports.webGrants.size)
        host.assertNothingToShare()
        assertEquals(1, host.buttonCount(AUTHORIZE))
        host.awayAndBack()
        assertEquals(2, host.creates().size)
    }

    /** 授权完成后那一次生成断网：【重试】沿用那一次的新键，不再授权。 */
    @Test fun retryingTheContinuedRequestKeepsItsKey() {
        host.server.reply(CREATE, unauthorized(), offline(), ok(materials()))
        host.open("taobao")
        host.openSheet()
        host.consent()
        host.assertFailure(ProductShareHost.GENERATE_FAILED, RETRY)
        host.tap(RETRY)
        host.assertReady()
        val keys = host.creates().map { it.idempotencyKey }
        assertEquals(3, keys.size)
        assertNotEquals(keys[0], keys[1])
        assertEquals(keys[1], keys[2])
        assertEquals(1, host.ports.webGrants.size)
    }

    // ---------------------------------------------------------------- 回退栈里不止一个分享页

    /** 下面还压着一个分享页：这一页照样能去授权，授权好了接着生成。 */
    @Test fun aSecondSharePageCanAuthorizeToo() {
        host.open("taobao")
        host.server.reply(CREATE, unauthorized())
        host.push("taobao")
        host.openSheet()
        host.consent()
        assertEquals("同意后发起授权", 1, host.ports.webGrants.size)
        host.assertReady()
        assertEquals(3, host.creates().size)
    }

    /** 从上面那个分享页退回来：先前没授权的这一页照样能去授权。 */
    @Test fun anEarlierSharePageCanStillAuthorizeAfterComingBack() {
        open()
        host.push("jd")
        host.assertReady("jd")
        host.back()
        host.openSheet()
        host.consent()
        assertEquals("同意后发起授权", 1, host.ports.webGrants.size)
        host.assertReady()
    }

    // ---------------------------------------------------------------- 没完成：停在本屏

    @Test fun closingTheExplanationStaysHere() {
        open()
        host.openSheet()
        closeSheet()
        assertEquals("没同意就不授权", 0, host.ports.launches)
        assertStayed()
        // 还能再来一次
        host.openSheet()
    }

    private fun closeSheet() {
        rule
            .onAllNodes(hasClickAction() and (hasContentDescription("关闭") or hasAnyDescendant(hasContentDescription("关闭"))))
            .onFirst()
            .performClick()
        host.settle()
    }

    @Test fun cancellingOnTheAuthorizationPageStaysHere() {
        host.ports.step = AuthStepResult.Cancelled
        open()
        host.openSheet()
        host.consent()
        assertEquals(1, host.ports.webGrants.size)
        assertEquals("取消了就没有凭证可交", 0, host.server.calls.count { it.operationId == BIND })
        assertStayed()
    }

    @Test fun aFailedAuthorizationStaysHere() {
        host.ports.step = AuthStepResult.Failed
        open()
        host.openSheet()
        host.consent()
        assertStayed()
    }

    @Test fun anErrorFromTheAuthorizationServiceStaysHere() = bindingAnswers(failure(50303))

    @Test fun losingTheConnectionWhileConfirmingStaysHere() = bindingAnswers(offline())

    @Test fun rateLimitingWhileConfirmingStaysHere() = bindingAnswers(failure(42901, waitMillis = WAIT_MILLIS))

    /** 服务端回了成功却没说已授权（含不认识的状态）：不当成已授权。 */
    @Test fun anUnknownBindingStatusIsNotAuthorized() = bindingAnswers(ok("""{"platform":"taobao","status":"something_new"}"""))

    @Test fun aMissingBindingStatusIsNotAuthorized() = bindingAnswers(ok("""{"platform":"taobao"}"""))

    private fun bindingAnswers(result: ApiResult) {
        host.server.reply(BIND, result)
        open()
        host.openSheet()
        host.consent()
        assertEquals(1, host.server.calls.count { it.operationId == BIND })
        assertStayed()
    }

    // ---------------------------------------------------------------- 被限流：等待期置灰（BR-TEXT-14 表 A 42901）

    /** 提交绑定时被限流：【去授权】置灰、点不动，到时间自己恢复，再走一遍就接着生成。 */
    @Test fun authorizeIsGreyedOutUntilTheWaitIsOver() {
        limitedBy(BIND, WAIT_MILLIS)
        assertWaiting()
        Thread.sleep(WAIT_MILLIS + SLACK_MILLIS)
        host.idleFor(WAIT_MILLIS + SLACK_MILLIS)
        host.buttons(AUTHORIZE).onFirst().assertIsEnabled()
        host.tap(AUTHORIZE)
        assertTrue("又能去授权了", host.sheetShown())
        host.consent()
        host.assertReady()
        assertEquals(2, host.creates().size)
    }

    /** 服务端没说等多久：等 5 秒。 */
    @Test fun withoutARetryAfterTheWaitIsFiveSeconds() {
        limitedBy(BIND, waitMillis = null)
        assertWaiting()
        Thread.sleep(DEFAULT_WAIT_MILLIS - EARLY_MILLIS)
        host.idleFor(DEFAULT_WAIT_MILLIS - EARLY_MILLIS)
        host.buttons(AUTHORIZE).onFirst().assertIsNotEnabled()
        Thread.sleep(EARLY_MILLIS + SLACK_MILLIS)
        host.idleFor(EARLY_MILLIS + SLACK_MILLIS)
        host.buttons(AUTHORIZE).onFirst().assertIsEnabled()
    }

    @Test fun rateLimitingBeforeAuthorizingAlsoGreysOutAuthorize() {
        limitedBy(AUTH_URL, WAIT_MILLIS)
        assertEquals("还没打开授权页", 0, host.ports.launches)
        assertWaiting()
    }

    @Test fun rateLimitingAfterPinduoduoAlsoGreysOutAuthorize() {
        host.server.reply(LIST, failure(42901, waitMillis = WAIT_MILLIS))
        open(30111, "pdd")
        host.openSheet()
        host.consent()
        host.awayAndBack()
        assertWaiting()
    }

    /** 写表 A 的那一句，不说别的原因。 */
    @Test fun rateLimitingSaysTheRequestsAreTooFrequent() {
        limitedBy(BIND, WAIT_MILLIS)
        assertTrue(host.textCount(checkNotNull(DefaultTexts.text("error.42901"))) > 0)
    }

    /** 被限流时只读限流那一句，不把「还没授权」再念一遍。 */
    @Test fun rateLimitingDoesNotReadTheReasonAgain() {
        host.server.reply(BIND, failure(42901, waitMillis = WAIT_MILLIS))
        open()
        val before = host.spoken.toList()
        assertEquals("进来时读一次原因", 1, before.size)
        host.openSheet()
        host.consent()
        assertWaiting()
        assertEquals(1, host.spoken.count { it == before.single() })
    }

    private fun limitedBy(
        operation: String,
        waitMillis: Long?,
    ) {
        host.server.reply(operation, failure(42901, waitMillis = waitMillis))
        open()
        host.openSheet()
        host.consent()
    }

    private fun assertWaiting() {
        assertStayed()
        val asked = host.server.calls.size
        host.buttons(AUTHORIZE).onFirst().assertIsNotEnabled()
        host.buttons(BACK).onFirst().assertIsEnabled()
        host.tap(AUTHORIZE)
        assertFalse("等待期点不动", host.sheetShown())
        assertEquals("什么都没发", asked, host.server.calls.size)
    }

    // ---------------------------------------------------------------- 剪贴板（BR-ID-16：授权进行中回前台不读）

    /** 从授权说明出现到有了结局，一直算敏感浮层；出现的那一刻通知一次。 */
    @Test fun theClipboardIsHeldOffWhileAuthorizing() {
        val bound = host.server.hold(BIND)
        open()
        assertNull("没在授权", host.trade.sensitiveOverlay())
        host.openSheet()
        assertEquals(OpenPurchaseController.OVERLAY_AUTH_SHEET, host.trade.sensitiveOverlay())
        assertEquals(1, host.overlays)
        host.consent()
        assertEquals(OpenPurchaseController.OVERLAY_AUTH_JUMP, host.trade.sensitiveOverlay())
        host.awayAndBack()
        assertEquals("回前台时还在授权", OpenPurchaseController.OVERLAY_AUTH_JUMP, host.trade.sensitiveOverlay())
        bound.complete(ok("""{"platform":"taobao","status":"active"}"""))
        host.settle()
        host.assertReady()
        assertNull("有了结局就不再挡", host.trade.sensitiveOverlay())
        assertEquals(1, host.overlays)
    }

    // ---------------------------------------------------------------- 焦点

    /** 授权说明关掉后，焦点回到页面上的【去授权】。 */
    @Test fun closingTheExplanationReturnsFocusToAuthorize() {
        open()
        // 失败说明读完会先把焦点移到按钮上，等它过去
        host.idleFor(ANNOUNCED_MILLIS)
        host.openSheet()
        host.clearFocus()
        host.buttons(AUTHORIZE).onFirst().assertIsNotFocused()
        closeSheet()
        host.idleFor(ModalFocus.RESTORE_DELAY_MILLIS + SLACK_MILLIS)
        assertFalse(host.sheetShown())
        host.buttons(AUTHORIZE).onFirst().assertIsFocused()
    }

    // ---------------------------------------------------------------- 再授权也没用：换成它自己的说明和出路

    /** 授权服务暂时不可用：只提示，只有【知道了】，不再叫人去授权（BR-ID-24）。 */
    @Test fun anUnavailableAuthorizationServiceOffersOnlyAcknowledge() =
        refused(AUTH_URL, failure(30101, reason = UNAVAILABLE), "error.30101.auth_unavailable", DISMISS)

    @Test fun anUnavailableServiceForAnExpiredAuthorizationOffersOnlyAcknowledge() =
        refused(AUTH_URL, failure(30102, reason = UNAVAILABLE), "error.30102.auth_unavailable", DISMISS)

    @Test fun anAuthorizationServiceLostWhileBindingOffersOnlyAcknowledge() =
        refused(BIND, failure(30101, reason = UNAVAILABLE), "error.30101.auth_unavailable", DISMISS)

    @Test fun anExpiredAuthorizationServiceLostWhileBindingOffersOnlyAcknowledge() =
        refused(BIND, failure(30102, reason = UNAVAILABLE), "error.30102.auth_unavailable", DISMISS)

    /** 授权途中才知道返利被停用：和生成时得知一样，也一样记住（BR-ID-17、BR-ATTR-10）。 */
    @Test fun aBlockedPlatformFoundWhileAuthorizingOffersCustomerService() {
        refused(AUTH_URL, failure(30153), "error.30153", CONTACT, BACK)
        assertTrue(host.share.rebateBlocked("taobao"))
        host.tap(CONTACT)
        assertEquals(listOf("ProductShare"), host.contacts)
    }

    @Test fun aBlockedPlatformFoundWhileBindingOffersCustomerService() {
        refused(BIND, failure(30153), "error.30153", CONTACT, BACK)
        assertTrue(host.share.rebateBlocked("taobao"))
    }

    /** 这个淘宝账号不能用：写不提购买的那一句，找客服；不算这个平台停用。 */
    @Test fun aTaobaoAccountThatCannotBeBoundOffersCustomerService() {
        refused(BIND, failure(30151), "error.30151.auth_manage", CONTACT, BACK)
        assertFalse(host.share.rebateBlocked("taobao"))
    }

    @Test fun aTaobaoAccountRefusedBeforeAuthorizingOffersCustomerService() =
        refused(AUTH_URL, failure(30151), "error.30151.auth_manage", CONTACT, BACK)

    @Test fun aRestrictedChannelFoundWhileBindingOffersCustomerService() = refused(BIND, failure(30103), "error.30103", CONTACT, BACK)

    @Test fun aRestrictedChannelFoundBeforeAuthorizingOffersCustomerService() =
        refused(
            AUTH_URL,
            failure(30103),
            "error.30103",
            CONTACT,
            BACK,
        )

    /** 从拼多多回来，服务端说这个平台的返利已停用。 */
    @Test fun aBlockedPlatformFoundAfterPinduoduoOffersCustomerService() {
        open(30111, "pdd")
        host.openSheet()
        host.consent()
        host.server.binding = "blocked"
        host.awayAndBack()
        assertRefused("error.30153", CONTACT, BACK)
        assertTrue(host.share.rebateBlocked("pdd"))
    }

    private fun refused(
        operation: String,
        result: ApiResult,
        textKey: String,
        vararg exits: String,
    ) {
        host.server.reply(operation, result)
        open()
        host.openSheet()
        host.consent()
        assertRefused(textKey, *exits)
    }

    private fun assertRefused(
        textKey: String,
        vararg exits: String,
    ) {
        host.assertFailure(checkNotNull(DefaultTexts.text(textKey)) { textKey }, *exits)
        assertEquals("不再提示重新授权", 0, host.textCount(checkNotNull(DefaultTexts.text("error.30104.credential_invalid"))))
        assertEquals("没有自动再生成", 1, host.creates().size)
        assertEquals("没有离开本页", 0, host.backs)
    }

    @Test fun comingBackFromPinduoduoUnauthorizedStaysHere() {
        open(30111, "pdd")
        host.openSheet()
        host.consent()
        host.awayAndBack()
        assertTrue("问过服务端", host.server.calls.any { it.operationId == LIST })
        assertStayed()
    }

    /** 从拼多多回来却查不到结果：不当成已授权。 */
    @Test fun anUnknownPinduoduoResultIsNotAuthorized() {
        open(30111, "pdd")
        host.openSheet()
        host.consent()
        host.server.binding = "active"
        host.server.reply(LIST, offline())
        host.awayAndBack()
        assertEquals("没有自动再生成", 1, host.creates().size)
        host.assertNothingToShare()
        assertEquals(1, host.buttonCount(AUTHORIZE))
    }

    // ---------------------------------------------------------------- 次数与重复点击

    /** 用户自己点的不算自动弹出次数；自动弹出次数已经用完也照样能打开。 */
    @Test fun openingItYourselfIsNotAnAutomaticPopUp() {
        open()
        host.openSheet()
        assertEquals(0, host.trade.counter.count("taobao"))
        host.consent()
        host.assertReady()
        assertEquals(0, host.trade.counter.count("taobao"))
    }

    @Test fun itStillOpensAfterTheAutomaticPopUpsAreUsedUp() {
        open()
        rule.runOnUiThread { while (host.trade.counter.tryAutoPop("taobao")) Unit }
        val used = host.trade.counter.count("taobao")
        host.openSheet()
        assertEquals("次数没有变", used, host.trade.counter.count("taobao"))
    }

    @Test fun tappingTwiceAuthorizesOnce() {
        val bound = host.server.hold(BIND)
        open()
        host.openSheet()
        host.consent()
        // 结果还没回来：能点到的【去授权】再点也不会再来一次
        if (host.sheetShown()) host.consent()
        if (host.buttonCount(AUTHORIZE) > 0) host.tap(AUTHORIZE)
        if (host.sheetShown()) host.consent()
        assertEquals(1, host.ports.webGrants.size)
        bound.complete(ok("""{"platform":"taobao","status":"active"}"""))
        host.settle()
        assertEquals(2, host.creates().size)
    }

    // ---------------------------------------------------------------- 换了人、离开了

    @Test fun anAuthorizationFromThePreviousSignInDoesNotContinue() = changedWhileConfirming { host.signInAgain() }

    @Test fun anAuthorizationByThePreviousAccountDoesNotContinue() =
        changedWhileConfirming {
            host.account = "u2"
            host.signInAgain()
        }

    @Test fun leavingThePageDropsTheAuthorizationResult() = changedWhileConfirming { host.pop() }

    private fun changedWhileConfirming(change: () -> Unit) {
        val bound = host.server.hold(BIND)
        open()
        host.openSheet()
        host.consent()
        change()
        bound.complete(ok("""{"platform":"taobao","status":"active"}"""))
        host.settle()
        host.awayAndBack()
        assertEquals("不替现在的人接着生成", 1, host.creates().size)
        host.assertNothingToShare()
    }

    /** 说明关着、同一个人退出又登录：这一页属于上一次登录，点【去授权】不出说明、不生成，只回到来路。 */
    @Test fun authorizingAfterSigningInAgainOnlyGoesBack() {
        open()
        host.signInAgain()
        host.tap(AUTHORIZE)
        assertWentBackOnce()
    }

    @Test fun authorizingTwiceAfterSigningInAgainGoesBackOnlyOnce() {
        open()
        host.signInAgain()
        host.tap(AUTHORIZE)
        host.tap(AUTHORIZE)
        assertWentBackOnce()
    }

    private fun assertWentBackOnce() {
        assertFalse("不出授权说明", host.sheetShown())
        assertEquals(0, host.ports.launches)
        assertEquals("不替这一次登录生成", 1, host.creates().size)
        assertEquals("只返回一次", 1, host.backs)
    }

    /** 说明还开着就换了人：再点【去授权】也不以新的人去授权。 */
    @Test fun anExplanationLeftOpenDoesNotAuthorizeTheNextAccount() {
        open()
        host.openSheet()
        host.account = "u2"
        host.signInAgain()
        if (host.sheetShown()) host.consent()
        assertEquals(0, host.ports.launches)
        assertEquals(0, host.server.calls.count { it.operationId == AUTH_URL || it.operationId == BIND })
        assertEquals(1, host.creates().size)
    }

    // ---------------------------------------------------------------- 装配

    @Test fun theAppGivesTheSharePageItsAuthorizationAndCustomerService() {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
        val module = root.map { File(it, "app/src/main/kotlin/com/couli/app/AppModule.kt") }.first { it.isFile }
        val share =
            module
                .readText()
                .substringAfter("AppShare(")
                .substringBefore("loginEpoch =")
                .replace(Regex("""\s+"""), "")
        assertTrue("AppModule 把 AppTrade 交给 AppShare", "trade=trade" in share)
    }

    private companion object {
        const val NOT_YET = 30101
        const val EXPIRED = 30102
        const val PDD_NOT_YET = 30111
        const val UNAVAILABLE = "auth_unavailable"

        /** 限流等待按真实时钟计；要长过「置灰时再点一下」那几步在忙的机器上花的时间。 */
        const val WAIT_MILLIS = 3_000L
        const val DEFAULT_WAIT_MILLIS = 5_000L
        const val EARLY_MILLIS = 2_000L
        const val SLACK_MILLIS = 200L
        const val ANNOUNCED_MILLIS = ErrorStateFocus.MAX_MILLIS + SLACK_MILLIS

        /** 测试直接打开分享页，没有商品页可回。 */
        const val BACK = "返回"
    }
}
