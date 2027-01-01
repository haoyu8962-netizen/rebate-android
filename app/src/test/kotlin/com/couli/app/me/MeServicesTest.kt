package com.couli.app.me

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.MeLevel
import com.couli.core.me.MeLocalStore
import com.couli.core.me.MeView
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeEnv
import com.couli.feature.me.MeGates
import com.couli.feature.me.MeIdentity
import com.couli.feature.me.MeTabScreen
import com.couli.feature.me.MeTags
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 「我的」页的入口（app-me D-21、BR-TEXT-28～30）：提现记录进宫格、钱包从余额卡进；原有入口一个不少；更多服务只在会员、读取成功时补上。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 每条行为一个用例
class MeServicesTest {
    @get:Rule val rule = createComposeRule()
    private val service = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val base = MeVisualEnv()
    private var forced = false
    private var now = MeVisualFixtures.now
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs = FlakyPrefs(context.getSharedPreferences(MeLocalStore.NAMESPACE, Context.MODE_PRIVATE))
    private val local =
        MeLocalStore(prefs, context.getSharedPreferences(MeLocalStore.PENDING_NAMESPACE, Context.MODE_PRIVATE)).also { it.clearAll() }
    private lateinit var deps: MeDeps

    /** 取得到的下发图：摘要 → 图；[asked] 是实际要过的。 */
    private val images = mutableMapOf<String, ImageBitmap>()
    private val asked = mutableListOf<String>()
    private val env =
        object : MeEnv by base {
            override fun moreServicesEnabled() = true

            override fun forceUpdateContext() = forced

            override fun servicesOwner(identity: MeIdentity) = "test|${identity.account}"

            override fun webPageAllowed(params: JsonObject) = params["url"].toString().contains("//h5.example.test/")

            override suspend fun verifiedImage(
                url: String,
                sha256: String,
            ): ImageBitmap? {
                asked += sha256
                return images[sha256]
            }
        }
    private val api = Pages()

    @After fun close() {
        service.cancel()
    }

    private fun launch(
        dark: Boolean = false,
        fontScale: Float = 1f,
        extraRoutes: Set<String> = emptySet(),
    ) {
        base.routes = MeVisualFixtures.routes() + setOf("WithdrawRecords", "Rules", "Notice", "WebPage") + extraRoutes
        deps =
            MeDeps(
                api,
                env,
                MeGates(service, clock = { MeVisualFixtures.now }),
                MeDraftTexts,
                local,
                clock = { now },
                service = service,
            )
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                CouliTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) { MeTabScreen(deps, AmountMaskStore(context)) }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun pages() = api.calls.count { it.operationId == "getPage" }

    @Test fun recordsAndWalletEachHaveOneEntryAndNothingElseIsLost() {
        launch()
        val wallet = hasText("钱包") and hasClickAction()
        rule.onAllNodes(wallet).assertCountEquals(1)
        rule.onNode(wallet).performClick()
        rule.onNode(hasText("提现记录") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("Wallet", "WithdrawRecords"), base.opened.map { it.first })
        rule.onNode(wallet and hasAnyAncestor(hasTestTag(MeTags.ME_BALANCE))).assertExists()
        val group = hasAnyAncestor(hasTestTag(MeTags.ME_GRID_PREFIX + MeView.GROUP_ORDERS))
        rule.onAllNodes(group and hasClickAction()).assertCountEquals(3)
        listOf("我的订单", "提现记录", "余额流水").forEach { rule.onNode(group and hasText(it) and hasClickAction()).assertExists() }
        rule.onNode(hasText("找回订单")).assertDoesNotExist()
        listOf("我的订单", "余额流水", "邀请好友", "帮助中心", "联系客服", "授权管理").forEach {
            rule.onNode(hasText(it) and hasClickAction()).performScrollTo().assertIsDisplayed()
        }
        rule.onNodeWithTag("me.settings").assertIsDisplayed()
    }

    /** 账户没读出来时不画余额卡、不编一个 0；也不去要更多服务。 */
    @Test fun whenTheAccountFailsToLoadNoBalanceIsMadeUp() {
        api.me = MeVisualFixtures.offline()
        launch()
        rule.onNodeWithTag(MeTags.ME_BALANCE).assertDoesNotExist()
        rule.onNode(hasText("¥0.00")).assertDoesNotExist()
        rule.onNode(hasText("钱包") and hasClickAction()).performScrollTo().assertIsDisplayed()
        assertEquals(0, pages())
    }

    /** 隐藏金额打开时，余额和预估都遮住，读屏也不念数字。 */
    @Test fun hiddenAmountsStayHiddenEverywhere() {
        launch()
        rule.onNodeWithContentDescription("隐藏金额").performClick()
        rule.waitForIdle()
        val money =
            rule
                .onAllNodes(
                    hasText("¥", substring = true) or
                        androidx.compose.ui.test
                            .hasContentDescription("元", substring = true),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertTrue("隐藏后不应再有金额：${money.size}", money.isEmpty())
        rule.onAllNodes(hasText("****", substring = true), useUnmergedTree = true).fetchSemanticsNodes().let { assertTrue(it.size >= 2) }
    }

    /** 只为注销而登录的会话、被强制更新拦住的会话，都不去要更多服务。 */
    @Test fun restrictedSessionsNeverAskForServices() {
        base.scope = "deletion_only"
        api.page = services("买前必读" to "Rules")
        launch()
        assertEquals(0, pages())
        rule.onNodeWithText("买前必读").assertDoesNotExist()
    }

    @Test fun aForcedUpdateNeverAsksForServices() {
        forced = true
        api.page = services("买前必读" to "Rules")
        launch()
        assertEquals(0, pages())
        rule.onNodeWithText("买前必读").assertDoesNotExist()
    }

    @Test fun servicesFromTheServerJoinTheLastGroup() {
        api.page = services("买前必读" to "Rules")
        launch()
        rule.onNode(hasText("买前必读") and hasAnyAncestor(hasTestTag(MeTags.ME_GRID_PREFIX + "more"))).performScrollTo().performClick()
        assertEquals("Rules", base.opened.single().first)
        assertEquals(1, pages())
    }

    @Test fun aFailedReadKeepsTheBuiltInEntries() {
        launch()
        assertEquals(1, pages())
        listOf("帮助中心", "联系客服", "授权管理").forEach { rule.onNodeWithText(it).assertExists() }
        rule.onNode(hasText("加载", substring = true)).assertDoesNotExist()
    }

    @Test fun aServerEntryNeverDuplicatesABuiltInOne() {
        api.page = services("帮助中心" to "Rules", "联系客服" to "Notice")
        launch()
        listOf("帮助中心", "联系客服").forEach { rule.onAllNodesWithText(it).assertCountEquals(1) }
    }

    @Test fun guestsNeverAskForServices() {
        base.identityFlow.value = MeIdentity(MeLevel.GUEST, null, 2, CallEpochs(0, 0))
        launch()
        assertTrue(api.calls.isEmpty())
        rule.onNodeWithText("提现记录").assertDoesNotExist()
        listOf("帮助中心", "设置").forEach { rule.onNodeWithText(it).assertExists() }
    }

    @Test fun servicesLeaveWithTheAccount() {
        api.page = services("买前必读" to "Rules")
        launch()
        rule.onNodeWithText("买前必读").assertExists()
        rule.runOnUiThread { base.identityFlow.value = MeIdentity(MeLevel.GUEST, null, 2, CallEpochs(0, 0)) }
        rule.waitForIdle()
        rule.onNodeWithText("买前必读").assertDoesNotExist()
    }

    // ---------------------------------------------------------------- 缓存（app-me §4，BR-TEXT-28「回落」）

    /** 上次进来时（[fetchedAt]）取到并存下的一页。 */
    private fun remember(
        page: String,
        account: String = "me-visual-a",
        fetchedAt: Long = now,
    ) = local.saveServices("test|$account", page, fetchedAt)

    /** 离开再进来，新的应答一直没回来：这时页面上只有本机缓存。 */
    private fun comeBackWithoutAnAnswer() {
        api.gate = CompletableDeferred()
        rule.runOnUiThread { deps.tab.leave() }
        rule.waitForIdle()
    }

    private fun assertShown(
        title: String,
        shown: Boolean,
        message: String,
    ) = assertEquals(message, if (shown) 1 else 0, rule.onAllNodesWithText(title).fetchSemanticsNodes().size)

    private fun release() {
        api.gate?.complete(Unit)
        rule.waitForIdle()
    }

    @Test fun lastTimesServicesShowUntilTheNewOnesArrive() {
        remember(page(entry("旧活动", "Rules")))
        api.gate = CompletableDeferred()
        api.page = success(page(entry("新活动", "Notice")))
        launch()
        rule.onNodeWithText("旧活动").assertExists()
        release()
        rule.onNodeWithText("旧活动").assertDoesNotExist()
        rule.onNodeWithText("新活动").assertExists()
        assertTrue("换成新的一份", local.services("test|me-visual-a").orEmpty().contains("新活动"))
    }

    @Test fun aFailedOrEmptyReadFallsBackToTheBuiltInEntries() {
        remember(page(entry("旧活动", "Rules")))
        launch()
        assertEquals(1, pages())
        rule.onNodeWithText("旧活动").assertDoesNotExist()
        rule.onNodeWithText("授权管理").assertExists()
        assertNotNull("这次没拉到，下次进来仍可先显示", local.services("test|me-visual-a"))

        api.page = success("""{"page_key":"me","version":4,"ttl_sec":600,"sections":[]}""")
        refresh()
        assertNull("服务端说没有了就不留旧的", local.services("test|me-visual-a"))
    }

    /** 有效期（契约 ttl_sec）从取到那一刻算起，进来几次都不重新起算。 */
    @Test fun comingBackNeverRenewsTheCache() {
        api.page = success(page(entry("旧活动", "Rules")))
        launch()
        pass(seconds = TTL - 200)
        comeBackWithoutAnAnswer()
        assertShown("旧活动", true, "还在有效期内")
        pass(seconds = 199)
        comeBackWithoutAnAnswer()
        assertShown("旧活动", true, "最后一秒")
        pass(seconds = 1)
        assertShown("旧活动", false, "到点当场消失")
        comeBackWithoutAnAnswer()
        assertShown("旧活动", false, "再进来也没有")
    }

    @Test fun aCacheThatExpiredWhileTheAppWasClosedIsNotShown() {
        remember(page(entry("旧活动", "Rules")), fetchedAt = now - TTL * 1000)
        api.gate = CompletableDeferred()
        launch()
        assertEquals(1, pages())
        assertShown("旧活动", false, "重开时已过期")
    }

    @Test fun aCacheReadAfterARestartKeepsItsOriginalDeadline() {
        remember(page(entry("旧活动", "Rules")), fetchedAt = now - (TTL - 5) * 1000)
        api.gate = CompletableDeferred()
        launch()
        assertShown("旧活动", true, "还剩 5 秒")
        pass(seconds = 5)
        assertShown("旧活动", false, "到点消失")
    }

    /** 服务端又给了一次同样的内容，有效期按这一次算。 */
    @Test fun theSamePageFetchedAgainStartsANewPeriod() {
        api.page = success(page(entry("旧活动", "Rules")))
        launch()
        pass(seconds = TTL - 200)
        refresh()
        assertEquals(2, pages())
        pass(seconds = 250)
        comeBackWithoutAnAnswer()
        assertShown("旧活动", true, "第二次取到之后 250 秒")
        pass(seconds = TTL - 250)
        assertShown("旧活动", false, "第二次取到之后满一个有效期")
    }

    /** 本机时间早于取到的时刻，算不出过了多久，按失效处理。 */
    @Test fun aCacheFromTheFutureIsNotShown() {
        remember(page(entry("旧活动", "Rules")), fetchedAt = now + 60_000)
        api.gate = CompletableDeferred()
        launch()
        assertShown("旧活动", false, "本机时间往回调过")
    }

    @Test fun turningTheClockBackNeverKeepsAnEntryLonger() {
        api.page = success(page(entry("旧活动", "Rules")))
        launch()
        assertShown("旧活动", true, "刚取到")
        now -= 3_600_000
        api.gate = CompletableDeferred()
        refresh()
        elapse(seconds = TTL)
        assertShown("旧活动", false, "实际已过一个有效期")
    }

    /** 30701：页面不存在、没有已发布的版本，或没有给这次请求的版本（getPage）。 */
    @Test fun aPageTakenDownByTheServerLeavesAtOnceAndStaysGone() {
        remember(page(entry("旧活动", "Rules")))
        api.gate = CompletableDeferred()
        api.page = MeVisualFixtures.failure(30701)
        launch()
        assertShown("旧活动", true, "应答回来之前")
        release()
        assertShown("旧活动", false, "服务端已撤下")
        assertNull(local.services("test|me-visual-a"))
        rule.onNodeWithText("授权管理").assertExists()
        comeBackWithoutAnAnswer()
        assertShown("旧活动", false, "再进来也没有")
    }

    @Test fun aPageTakenDownStaysGoneEvenWhenTheDiskCannotBeWritten() {
        remember(page(entry("旧活动", "Rules")))
        local.markGuideClosed(7L)
        prefs.failing = true
        api.page = MeVisualFixtures.failure(30701)
        launch()
        assertShown("旧活动", false, "服务端已撤下")
        comeBackWithoutAnAnswer()
        assertShown("旧活动", false, "没清掉之前也不读旧内容")
        prefs.failing = false
        assertNull(local.services("test|me-visual-a"))
        assertTrue("能写之后补删", prefs.all.values.none { "旧活动" in it.toString() })
        assertEquals("设备级偏好还在", 7L, local.guideClosedAt())
    }

    @Test fun aDroppedConnectionKeepsTheCacheOnlyUntilItsDeadline() {
        remember(page(entry("旧活动", "Rules")))
        api.page = MeVisualFixtures.offline()
        launch()
        assertNotNull("断网不清缓存", local.services("test|me-visual-a"))
        pass(seconds = TTL - 1)
        comeBackWithoutAnAnswer()
        assertShown("旧活动", true, "仍在有效期内")
        pass(seconds = 1)
        comeBackWithoutAnAnswer()
        assertShown("旧活动", false, "过期之后不再用")
    }

    @Test fun aCachedEntryPastItsEndIsNotShown() {
        val ended = ""","end_at":"${at(-1)}""""
        remember(page(entry("已结束", "Rules", extra = ended), entry("还在", "Notice")))
        api.gate = CompletableDeferred()
        launch()
        rule.onNodeWithText("已结束").assertDoesNotExist()
        rule.onNodeWithText("还在").assertExists()
    }

    @Test fun anotherAccountsCacheIsNeverShown() {
        remember(page(entry("别人的", "Rules")), account = "me-visual-b")
        api.gate = CompletableDeferred()
        launch()
        assertEquals(1, pages())
        rule.onNodeWithText("别人的").assertDoesNotExist()
    }

    private fun refresh() {
        rule.runOnUiThread { checkNotNull(deps.tab.bound).refresh(pull = true) }
        rule.waitForIdle()
    }

    @Test fun shownServicesStayWhileTheProfileRefreshes() {
        api.page = services("买前必读" to "Rules")
        launch()
        api.gate = CompletableDeferred()
        refresh()
        assertEquals("资料换了一版，正在重新拉", 2, pages())
        rule.onNodeWithText("买前必读").assertExists()
        release()
        rule.onNodeWithText("买前必读").assertExists()
    }

    /** 从下一页返回、切回本 Tab 都是新的一次进入：新结果没回来也不少一格。 */
    @Test fun comingBackKeepsTheServicesInPlace() {
        api.page = services("买前必读" to "Rules")
        launch()
        api.gate = CompletableDeferred()
        rule.runOnUiThread { deps.tab.leave() }
        rule.waitForIdle()
        rule.onNodeWithText("买前必读").assertExists()
    }

    // ---------------------------------------------------------------- 图标、徽标与去处（BR-TEXT-29 / 30）

    @Test fun anEntryWorksWithOrWithoutItsPicture() {
        images["1".repeat(64)] = picture()
        api.page = success(page(entry("有图", "Rules", digest = "1"), entry("没图", "Notice", digest = "2")))
        launch()
        assertEquals(setOf("1".repeat(64), "2".repeat(64)), asked.toSet())
        listOf("有图", "没图").forEach { rule.onNodeWithText(it).performScrollTo().performClick() }
        assertEquals(listOf("Rules", "Notice"), base.opened.map { it.first })
    }

    /** 文字徽标接在格名后面读；到了时刻只有徽标消失，格子还能点。 */
    @Test fun aTextBadgeIsReadAfterTheNameAndLeavesOnTime() {
        val badge = ""","badge":{"kind":"text","text":"新","expire_at":"${at(5)}"}"""
        api.page = success(page(entry("买前必读", "Rules", extra = badge)))
        launch()
        rule.onNodeWithContentDescription("买前必读 新").assertExists()
        pass(seconds = 5)
        rule.onNodeWithContentDescription("买前必读 新").assertDoesNotExist()
        rule.onNodeWithText("买前必读").performScrollTo().performClick()
        assertEquals("Rules", base.opened.single().first)
    }

    @Test fun anEntryLeavesTheMomentItEnds() {
        api.page = success(page(entry("双十一", "Rules", extra = ""","end_at":"${at(5)}""""), entry("常驻", "Notice")))
        launch()
        rule.onNodeWithText("双十一").assertExists()
        pass(seconds = 5)
        rule.onNodeWithText("双十一").assertDoesNotExist()
        rule.onNodeWithText("常驻").assertExists()
    }

    @Test fun onlyTrustedWebPagesAndReleasedRoutesShow() {
        api.page =
            success(
                page(
                    entry("热销榜", "HotRankList"),
                    entry("别处", "WebPage", params = """{"url":"https://other.example.test/"}"""),
                    entry("我的提现", "WithdrawRecords"),
                    entry("专题", "WebPage", params = """{"url":"https://h5.example.test/topic"}"""),
                ),
            )
        launch()
        listOf("热销榜", "别处", "我的提现").forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        rule.onNodeWithText("专题").performScrollTo().performClick()
        val (route, params) = base.opened.single()
        assertEquals("WebPage", route)
        assertTrue(params["url"].toString().contains("h5.example.test/topic"))
    }

    /** 「推广与邀请」由客户端固定，封禁说明和申诉也不由后台放入口（BR-TEXT-28）：本端放行了这些页，宫格里照样没有。 */
    @Test fun fixedGroupsAndRiskPagesNeverAppearAmongTheServices() {
        val product = """{"platform":"taobao","product_key":"taobao:1"}"""
        api.page =
            success(
                page(
                    entry("分享商品", "ProductShare", params = product),
                    entry("我的好友", "InvitedFriends"),
                    entry("升级", "LevelUpgrade"),
                    entry("账号说明", "RiskNotice"),
                    entry("去申诉", "Appeal"),
                    entry("常驻", "Notice"),
                ),
            )
        launch(extraRoutes = setOf("ProductShare", "InvitedFriends", "LevelUpgrade", "RiskNotice", "Appeal"))
        rule.onNodeWithText("常驻").assertExists()
        val shown =
            listOf("分享商品", "我的好友", "升级", "账号说明", "去申诉").filter {
                rule.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty()
            }
        assertEquals(emptyList<String>(), shown)
    }

    /** 显示之后路由被关掉，点了也不打开。 */
    @Test fun aRouteClosedAfterRenderingDoesNotOpen() {
        api.page = services("买前必读" to "Rules")
        launch()
        base.routes = base.routes - "Rules"
        rule.onNodeWithText("买前必读").performScrollTo().performClick()
        assertTrue(base.opened.isEmpty())
    }

    @Test fun badgesLight() = captureBadges("MeServices-badges-light")

    @Test fun badgesDark() = captureBadges("MeServices-badges-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h2600dp-xhdpi")
    fun badgesFont200() = captureBadges("MeServices-badges-font200-w320", fontScale = 2f)

    private fun captureBadges(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        images["1".repeat(64)] = picture()
        api.page =
            success(
                page(
                    entry("签到说明", "Rules", extra = ""","badge":{"kind":"text","text":"新"}""", digest = "1"),
                    entry("双十一", "Notice", extra = ""","badge":{"kind":"text","text":"热卖"}""", digest = "2"),
                    entry("活动", "WebPage", ""","badge":{"kind":"dot"}""", """{"url":"https://h5.example.test/a"}""", "1"),
                    entry("专题", "WebPage", ""","badge":{"kind":"dot"}""", """{"url":"https://h5.example.test/b"}""", "2"),
                ),
            )
        launch(dark, fontScale)
        rule.onRoot().captureRoboImage("src/test/snapshots/me-v/$name.png")
    }

    /** 冒充一张下发图：彩色圆底加白块，看得出没有被染色。 */
    private fun picture(): ImageBitmap =
        Bitmap
            .createBitmap(120, 120, Bitmap.Config.ARGB_8888)
            .also { bitmap ->
                val canvas = Canvas(bitmap)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                paint.color = 0xFF2E7D6B.toInt()
                canvas.drawCircle(60f, 60f, 56f, paint)
                paint.color = 0xFFFFFFFF.toInt()
                canvas.drawRect(38f, 44f, 82f, 76f, paint)
            }.asImageBitmap()

    /** 墙上时间和主线程计时器一起往前走。 */
    private fun pass(seconds: Long) {
        now += seconds * 1000
        elapse(seconds)
    }

    /** 只有计时器往前走，墙上时间不变。 */
    private fun elapse(seconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
        rule.waitForIdle()
    }

    /** 距现在 [seconds] 秒的时刻，按后台的写法（+08:00）。 */
    private fun at(seconds: Long): String =
        Instant
            .ofEpochMilli(now)
            .plusSeconds(seconds)
            .atOffset(ZoneOffset.ofHours(8))
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    private fun entry(
        title: String,
        route: String,
        extra: String = "",
        params: String = "{}",
        digest: String = "c",
    ): String {
        val hash = digest.repeat(64)
        return """{"title":"$title","icon":{"url":"https://img.example.test/$hash.png","sha256":"$hash"},""" +
            """"action":{"route":"$route","params":$params}$extra}"""
    }

    private fun page(vararg entries: String) =
        """{"page_key":"me","version":3,"ttl_sec":600,"sections":[{"id":"more_services","type":"icon_grid","version":1,""" +
            """"data_source":{"kind":"static","items":[${entries.joinToString(",")}]}}]}"""

    private fun success(page: String): ApiResult = ApiResult.Success(Json.parseToJsonElement(page).jsonObject, "me-services", null)

    @Test fun servicesLight() = capture("MeServices-light")

    @Test fun servicesDark() = capture("MeServices-dark", dark = true)

    @Test
    @Config(qualifiers = "w390dp-h2600dp-xhdpi")
    fun servicesFont200() = capture("MeServices-font200-w390", fontScale = 2f)

    private fun capture(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        api.page = services("买前必读" to "Rules")
        launch(dark, fontScale)
        rule.onRoot().captureRoboImage("src/test/snapshots/me-v/$name.png")
    }

    private fun services(vararg entries: Pair<String, String>): ApiResult {
        val hash = "b".repeat(64)
        val items =
            entries.joinToString(",") { (title, route) ->
                """{"title":"$title","icon":{"url":"https://img.example.test/$hash.svg","sha256":"$hash"},"action":{"route":"$route"}}"""
            }
        val page =
            """{"page_key":"me","version":3,"ttl_sec":600,"sections":[{"id":"more_services","type":"icon_grid","version":1,
            "data_source":{"kind":"static","items":[$items]}}]}"""
        return ApiResult.Success(Json.parseToJsonElement(page).jsonObject, "me-services", null)
    }

    private companion object {
        /** 测试页面的 ttl_sec。 */
        const val TTL = 600L
    }

    private class Pages : PageApi {
        var me: ApiResult = MeVisualFixtures.ok()
        var page: ApiResult = MeVisualFixtures.failure()
        val calls = mutableListOf<ApiCall>()

        /** 扣住更多服务的应答，直到放开。 */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            if (call.operationId != "getPage") return me
            gate?.await()
            return page
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }
}
