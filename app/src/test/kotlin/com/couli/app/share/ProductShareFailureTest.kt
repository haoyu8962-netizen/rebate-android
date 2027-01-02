package com.couli.app.share

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.ProductShareHost.Companion.AUTHORIZE
import com.couli.app.share.ProductShareHost.Companion.CONTACT
import com.couli.app.share.ProductShareHost.Companion.CREATE
import com.couli.app.share.ProductShareHost.Companion.DISMISS
import com.couli.app.share.ProductShareHost.Companion.GENERATE_FAILED
import com.couli.app.share.ProductShareHost.Companion.PROMO
import com.couli.app.share.ProductShareHost.Companion.RETRY
import com.couli.app.share.ProductShareHost.Companion.SHARE_URL
import com.couli.app.share.ProductShareHost.Companion.TO_PRODUCT
import com.couli.app.share.ProductShareHost.Companion.TPWD
import com.couli.app.share.ProductShareHost.Companion.changed
import com.couli.app.share.ProductShareHost.Companion.failure
import com.couli.app.share.ProductShareHost.Companion.materials
import com.couli.app.share.ProductShareHost.Companion.offline
import com.couli.app.share.ProductShareHost.Companion.ok
import com.couli.app.share.ProductShareHost.Companion.unauthorized
import com.couli.app.share.PromotionFixture.Companion.card
import com.couli.app.share.PromotionFixture.Companion.favorite
import com.couli.app.share.PromotionFixture.Companion.json
import com.couli.feature.product.ShareTags
import com.couli.generated.DefaultTexts
import java.time.Duration
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 分享商品页生成失败（F-SHARE-10；BR-TEXT-14 表 A / B / C、BR-ATTR-10、BR-ID-17、BR-ID-24；design/specs/app-product-share.md §1）：
 * 原因与出路写在页面里，每种原因只给它自己的出路；这时没有任何分享物料。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@Suppress("TooManyFunctions") // 每种原因一条
class ProductShareFailureTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductShareHost(rule) }

    @After fun close() = host.close()

    private fun words(key: String) = checkNotNull(DefaultTexts.text(key)) { key }

    // ---------------------------------------------------------------- 每种原因一种出路

    /** 断网、服务端临时失败：只有【重试】；每次重试沿用原来的幂等键和请求体，最后成功了照常出内容。 */
    @Test fun aTemporaryFailureOffersOnlyRetryWithTheSameKey() {
        host.server.reply(CREATE, offline(), failure(50303), ok(materials()))
        host.open()
        host.assertFailure(GENERATE_FAILED, RETRY)
        host.tap(RETRY)
        host.assertFailure(GENERATE_FAILED, RETRY)
        host.tap(RETRY)
        host.assertReady()
        assertEquals(3, host.creates().size)
        assertEquals(
            1,
            host
                .creates()
                .map { it.idempotencyKey to it.body }
                .distinct()
                .size,
        )
    }

    /** 服务端出错、依赖超时、不认识的 5xxxx 都不是授权类错误：和断网同一句（BR-TEXT-14 表 C share.generate_failed），只有【重试】。 */
    @Test fun aServerErrorUsesTheShareFailureSentence() {
        host.server.reply(CREATE, failure(50001), failure(50401), failure(59999))
        host.open()
        repeat(2) {
            host.assertFailure(GENERATE_FAILED, RETRY)
            host.tap(RETRY)
        }
        host.assertFailure(GENERATE_FAILED, RETRY)
        assertEquals(3, host.creates().size)
    }

    @Test fun aTaobaoAccountNotYetAuthorizedIsSentToAuthorize() = needsAuthorization(30101, "taobao")

    @Test fun anExpiredTaobaoAuthorizationIsSentToAuthorize() = needsAuthorization(30102, "taobao")

    @Test fun aPinduoduoAccountNotYetAuthorizedIsSentToAuthorize() = needsAuthorization(30111, "pdd")

    private fun needsAuthorization(
        code: Int,
        platform: String,
    ) {
        host.server.reply(CREATE, unauthorized(code))
        host.open(platform, product(platform))
        host.assertFailure(words("error.$code"), AUTHORIZE, TO_PRODUCT)
        host.tap(TO_PRODUCT)
        assertEquals(1, host.backs)
        assertEquals("返回不再请求", 1, host.creates().size)
    }

    @Test fun whenTheAuthorizationServiceIsDownThereIsOnlyAcknowledge() = serviceDown(30101)

    @Test fun whenTheServiceIsDownForAnExpiredAuthorizationThereIsOnlyAcknowledge() = serviceDown(30102)

    private fun serviceDown(code: Int) {
        host.server.reply(CREATE, failure(code, reason = "auth_unavailable"))
        host.open("taobao", product("taobao"))
        host.assertFailure(words("error.$code.auth_unavailable"), DISMISS)
        host.tap(DISMISS)
        assertEquals("回到进来的那一页", 1, host.backs)
        assertEquals("不重试", 1, host.creates().size)
        assertEquals("不拉起授权", 0, host.ports.launches)
    }

    /** 返利被停用：不出收益、口令，也没有复制、保存、分享；只有【联系客服】【返回商品】。 */
    @Test fun aBlockedPlatformOffersCustomerServiceAndTheProductOnly() {
        host.server.reply(CREATE, failure(30153))
        host.open("taobao", product("taobao"))
        host.assertFailure(words("error.30153"), CONTACT, TO_PRODUCT)
        assertEquals("商品卡里的返利也不出现", 0, host.textCount("2.34", substring = true))
        host.tap(CONTACT)
        assertEquals("走统一客服出口", listOf("ProductShare"), host.contacts)
        assertEquals("找客服时留在本页", 0, host.backs)
        host.tap(TO_PRODUCT)
        assertEquals(1, host.backs)
        assertEquals(1, host.creates().size)
    }

    /** 限流：【重试】置灰到时间走完，走完了自己恢复，重试仍用原来的幂等键。 */
    @Test fun rateLimitingGreysOutRetryUntilTheWaitIsOver() {
        host.server.reply(CREATE, failure(42901, waitMillis = WAIT_MILLIS), ok(materials()))
        host.open()
        host.assertFailure(words("error.42901"), RETRY)
        host.buttons(RETRY).onFirst().assertIsNotEnabled()
        host.tap(RETRY)
        assertEquals("置灰时点了不发", 1, host.creates().size)
        Thread.sleep(WAIT_MILLIS + 100)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(WAIT_MILLIS + 100))
        host.settle()
        host.buttons(RETRY).onFirst().assertIsEnabled()
        host.tap(RETRY)
        host.assertReady()
        assertEquals(
            1,
            host
                .creates()
                .map { it.idempotencyKey }
                .distinct()
                .size,
        )
    }

    // ---------------------------------------------------------------- 回了成功，却缺下单要用的那一段（BR-TEXT-20 细则「分享页文案」、BR-ATTR-10）

    /** 淘宝没有口令：不拿链接代替。 */
    @Test fun aTaobaoShareWithoutATokenIsNotUsable() = notUsable("taobao", "tpwd" to JsonNull)

    /** 有口令，文案里却没有口令那一行，只有链接行。 */
    @Test fun aTaobaoShareWithoutItsTokenLineIsNotUsable() =
        notUsable("taobao", "tpwd_line" to JsonNull, "link_line" to JsonPrimitive("下单链接 $SHARE_URL"))

    /** 京东只有淘宝口令：不拿口令代替链接。 */
    @Test fun aJdShareWithOnlyATaobaoTokenIsNotUsable() =
        notUsable("jd", "link_line" to JsonNull, "tpwd" to JsonPrimitive(TPWD), "tpwd_line" to JsonPrimitive("复制 $TPWD 打开淘宝"))

    /** 拼多多的链接行只有空白。 */
    @Test fun aPinduoduoShareWithABlankLinkLineIsNotUsable() = notUsable("pdd", "link_line" to JsonPrimitive("   "))

    /** 整份不用：和生成失败一样只给【重试】，重试回来完整的才能复制。 */
    private fun notUsable(
        platform: String,
        vararg values: Pair<String, JsonElement>,
    ) {
        host.server.reply(CREATE, changed(platform, *values))
        host.open(platform)
        host.assertFailure(GENERATE_FAILED, RETRY)
        host.tap(RETRY)
        host.assertReady(platform)
        rule.onNodeWithTag(ShareTags.COPY_TEXT).performClick()
        host.settle()
        val needed = if (platform == "taobao") TPWD else SHARE_URL
        assertTrue(host.copied.single(), needed in host.copied.single())
        assertEquals(2, host.creates().size)
    }

    /** 京东的回包多带了淘宝口令：单独复制的仍是下单链接。 */
    @Test fun aJdShareCopiesItsLinkEvenWhenATokenComesAlong() = copiesItsLink("jd")

    @Test fun aPinduoduoShareCopiesItsLinkEvenWhenATokenComesAlong() = copiesItsLink("pdd")

    private fun copiesItsLink(platform: String) {
        host.server.reply(CREATE, changed(platform, "tpwd" to JsonPrimitive(TPWD)))
        host.open(platform)
        host.assertReady(platform)
        rule.onNodeWithTag(ShareTags.COPY_ONLY).assertTextEquals("只复制链接").performClick()
        host.settle()
        assertEquals(listOf(SHARE_URL), host.copied)
    }

    // ---------------------------------------------------------------- 页面上还留着什么

    /** 失败时商品还看得到，也没有上一次生成留下的东西。 */
    @Test fun theProductStaysOnThePageAboveTheReason() {
        host.server.reply(CREATE, offline())
        host.open("taobao", product("taobao"))
        assertEquals("商品摘要还在", 1, host.textCount("复古蓝牙音箱", substring = true))
        host.assertFailure(GENERATE_FAILED, RETRY)
    }

    /** 从分享赚进来的没有商品页可回：按钮写「返回」。 */
    @Test fun fromTheShareHubTheWayBackIsJustBack() {
        host.server.reply(CREATE, failure(30153))
        host.openHub(favorite("jd:7"))
        rule.onNodeWithTag("hub.share").performClick()
        host.settle()
        host.enterFromHub("jd", "jd:7")
        host.assertFailure(words("error.30153"), CONTACT, "返回")
        host.tap("返回")
        assertEquals(1, host.backs)
    }

    // ---------------------------------------------------------------- 记住停用的平台

    /** 停用按平台记在这次使用里；别的平台不受影响，同一个人退出又登录、换了账号都不沿用。 */
    @Test fun aBlockedPlatformIsRememberedForThisSessionOnly() {
        host.server.reply(CREATE, failure(30153))
        host.open("taobao")
        assertTrue("淘宝记成已停用", host.share.rebateBlocked("taobao"))
        assertFalse(host.share.rebateBlocked("jd"))
        host.signInAgain()
        assertFalse("重新登录后不沿用", host.share.rebateBlocked("taobao"))
        host.account = "u2"
        assertFalse("换了账号不沿用", host.share.rebateBlocked("taobao"))
    }

    /** 只有 30153 是停用：没授权、授权服务不可用、断网都不记。 */
    @Test fun otherFailuresAreNotRememberedAsBlocked() {
        host.server.reply(CREATE, offline(), failure(30101, reason = "auth_unavailable"))
        host.open("taobao")
        assertFalse(host.share.rebateBlocked("taobao"))
        host.tap(RETRY)
        assertFalse(host.share.rebateBlocked("taobao"))
    }

    // ---------------------------------------------------------------- 换了人之后迟到的结果

    /** 生成还在路上，同一个人退出又登录：上一次登录要来的物料不显示。 */
    @Test fun materialsFromThePreviousSignInNeverShow() {
        val late = host.server.hold(CREATE)
        host.open("taobao")
        host.signInAgain()
        late.complete(ok(materials()))
        host.settle()
        host.assertNothingToShare()
    }

    /** 断网失败之后同一个人退出又登录：这一页属于上一次登录，点【重试】不再生成，只回到来路。 */
    @Test fun retryingAfterSigningInAgainOnlyGoesBack() {
        failThenSignInAgain()
        host.tap(RETRY)
        assertWentBackOnce()
    }

    @Test fun retryingTwiceAfterSigningInAgainGoesBackOnlyOnce() {
        failThenSignInAgain()
        host.tap(RETRY)
        host.tap(RETRY)
        assertWentBackOnce()
    }

    private fun failThenSignInAgain() {
        host.server.reply(CREATE, offline())
        host.open("taobao", product("taobao"))
        host.assertFailure(GENERATE_FAILED, RETRY)
        host.signInAgain()
    }

    private fun assertWentBackOnce() {
        assertEquals("不替这一次登录生成", 1, host.creates().size)
        assertEquals("只返回一次", 1, host.backs)
        host.assertNothingToShare()
    }

    /** 换了账号也一样。 */
    @Test fun materialsForThePreviousAccountNeverShow() {
        val late = host.server.hold(CREATE)
        host.open("taobao")
        host.account = "u2"
        host.signInAgain()
        late.complete(ok(materials()))
        host.settle()
        host.assertNothingToShare()
    }

    /** 上一次登录问来的「已停用」既不显示，也不记到这一次登录名下。 */
    @Test fun aLateBlockedAnswerIsNotHeldAgainstTheNextSignIn() {
        val late = host.server.hold(CREATE)
        host.open("taobao")
        host.signInAgain()
        late.complete(failure(30153))
        host.settle()
        assertEquals(0, host.textCount(words("error.30153")))
        assertFalse(host.share.rebateBlocked("taobao"))
    }

    // ---------------------------------------------------------------- 复制出去的文案

    /** 收益只给分享者自己看：页面上有，复制出去的文案里没有。 */
    @Test fun theCopiedTextHasNoEarnings() {
        host.open()
        assertNotEquals("页面上看得到", 0, host.textCount(PROMO, substring = true))
        rule.onNodeWithTag(ShareTags.COPY_TEXT).performClick()
        host.settle()
        val text = host.copied.single()
        assertTrue(text, TPWD in text)
        listOf(PROMO, "7654", "收益").forEach { assertFalse("「$it」在：$text", it in text) }
    }

    /** 服务端没给收益：不写 0，其余照常。 */
    @Test fun missingEarningsAreNotShownAsZero() {
        host.server.reply(CREATE, ok(materials(promo = null)))
        host.open()
        host.assertReady()
        rule.onNodeWithTag(ShareTags.EST_PROMO).assertDoesNotExist()
        assertEquals(0, host.textCount("¥0", substring = true))
    }

    private fun product(platform: String) = json(card(ProductShareHost.KEY).replace("\"platform\":\"jd\"", "\"platform\":\"$platform\""))

    private companion object {
        /** 按真实时钟计；要长过「置灰时再点一下」那几步在忙的机器上花的时间。 */
        const val WAIT_MILLIS = 3_000L
    }
}
