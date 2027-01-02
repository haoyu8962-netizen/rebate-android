package com.couli.app.agent

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardPreferences
import com.couli.app.clipboard.ClipboardScreens
import com.couli.app.clipboard.SAMPLE_SALT
import com.couli.app.clipboard.SampleCipher
import com.couli.app.clipboard.connect
import com.couli.app.clipboard.connectPurchaseStatus
import com.couli.app.clipboard.regressionImportPreferences
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.routing.RoutingPrivacyHooks
import com.couli.app.shell.AppShell
import com.couli.app.shell.ShellDraftTexts
import com.couli.app.trade.AndroidJumpPorts
import com.couli.app.trade.AppTrade
import com.couli.core.agent.AgentCall
import com.couli.core.agent.AgentClipView
import com.couli.core.agent.AgentContractPort
import com.couli.core.agent.AgentHttpResult
import com.couli.core.agent.AgentSse
import com.couli.core.agent.AgentStreamHandle
import com.couli.core.agent.AgentStreamSink
import com.couli.core.agent.AgentTimer
import com.couli.core.clientcore.ClientPlatformRaw
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clientcore.PrivacyStateRaw
import com.couli.core.clientcore.TrackerQueue
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.SystemClipboard
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.InFlightCalls
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.ReplayMode
import com.couli.core.network.UpdateRaw
import com.couli.core.privacy.CredentialCleanerRegistry
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.PrivacyStore
import com.couli.core.privacy.RetryScheduler
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import com.couli.core.router.SessionState
import com.couli.core.router.UpdateCheck
import com.couli.core.tradejump.UnavailableBaichuan
import com.couli.feature.agent.AgentTags
import com.couli.feature.login.PendingInviteCode
import com.couli.feature.trade.TradeOperations
import com.couli.feature.trade.TradeTags
import com.couli.feature.trade.UnavailableWebCodeAuthorizer
import java.io.File
import java.time.Duration
import java.time.OffsetDateTime
import javax.inject.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * AI 助手页的粘贴与回前台识别（ORD-48、ORD-49；BR-ID-16、BR-AI-15 细则、BR-TEXT-14、BR-PRICE-08、规划/03 §4.6）。真实的外壳、路由、剪贴板识别链路、
 * Agent 控制器与购买执行器；替身只有系统剪贴板、接口端口、Agent 流和时钟。结果一律看页面上的字、发出的请求、读剪贴板的次数。
 * 一次粘贴或识别的全部内容（来源行、加载、卡片或提示）在一个 [AgentTags.CLIP] 节点里。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("LargeClass", "TooManyFunctions")
class AgentPasteFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var now = OffsetDateTime.parse("2026-12-31T10:00:00+08:00").toInstant().toEpochMilli()
    private lateinit var routing: AppRouting
    private lateinit var privacy: AppPrivacy
    private lateinit var tokens: MemorySessionTokens
    private lateinit var client: ApiClient
    private lateinit var clipboard: AppClipboard
    private lateinit var agent: AppAgent
    private lateinit var nav: NavHostController
    private val inFlight = InFlightCalls()
    private val system = Board()
    private val api = Api()
    private val port = Port()
    private val announced = mutableListOf<String>()
    private val pendingInvite = PendingInviteCode()
    private val disk = Disk(context.getSharedPreferences(CouliPreferenceNamespaces.CLIPBOARD, Context.MODE_PRIVATE))

    /** 剪贴板识别此刻看到的远程 features.flags（[launch] 之后可改）。 */
    private var flagsNow = ""

    // ---------------------------------------------------------------- 手动粘贴：直接识别

    @Test
    fun onePasteTapReadsOnceAndShowsTheCardInTheConversation() {
        launch()
        system.content = ClipRead.Text("$PRIVATE\n$LINK\n「$TITLE」")
        paste()
        assertEquals("点一下读一次", 1, system.reads)
        assertEquals("读到就识别，不用再点发送", 1, api.parses.size)
        assertEquals("不经 AI", 0, port.streams.size)
        assertEquals("输入框不填内容", "", inputText())
        val texts = clipTexts()
        assertTrue("$texts", texts.says("你复制的商品"))
        assertTrue("$texts", texts.says(TITLE) && texts.says("29.9") && texts.says("2.69"))
        assertEquals("不改写剪贴板", 0, system.writes)
        assertNoSheet()
    }

    @Test
    fun onlyTheLinkAndTitleAreUploaded() {
        launch()
        system.content = ClipRead.Text("$PRIVATE\n$LINK\n「$TITLE」")
        paste()
        assertEquals(1, api.parses.size)
        val body = json(checkNotNull(api.parses.single().body))
        assertEquals(setOf("text", "scene"), body.keys)
        assertEquals("clipboard", body.string("scene"))
        val text = body.string("text").orEmpty()
        assertTrue(text, LINK in text && TITLE in text)
        assertFalse("链接和标题以外的字不上传", PRIVATE in text)
        assertFalse("也不显示出来", allTexts().says(PRIVATE))
    }

    /** 有一件的平台关着：它的链接和标题都不上传，只带所发那一件自己的标题（BR-ID-16 细则「服务端开关」）。 */
    @Test
    fun theTitleOfAClosedPlatformIsNotUploaded() {
        launch(flags = """"clipboard.enabled.jd":false""")
        system.content = ClipRead.Text("「蓝牙耳机」$JD\n「$TITLE」$LINK")
        paste()
        val body = json(checkNotNull(api.parses.single().body))
        assertEquals("$LINK\n$TITLE", body.string("text"))
    }

    /** 平台关着没有发、别的已经发满三条，断网：那个平台再开，重试发的还是同一份，不带没发那一件的标题和链接。 */
    @Test
    fun retryingAfterAPlatformReopensUploadsTheSameThing() {
        launch(flags = JD_OFF)
        api.reply = OFFLINE
        system.content = ClipRead.Text("「$KETTLE」$JD\n$THREE_LINKS")
        paste()
        flagsNow = ""
        clickText(RETRY)
        val bodies = api.parses.map { json(checkNotNull(it.body)) }
        assertEquals(listOf(THREE_LINKS, THREE_LINKS), bodies.map { it.string("text") })
        assertEquals("整个请求体都一样", bodies.first(), bodies.last())
    }

    @Test
    fun theLocalResultIsNotMarkedAsAnAiReplyAndCarriesNoCommissionNotice() {
        launch()
        paste()
        val texts = clipTexts()
        assertTrue("$texts", texts.says(TITLE))
        assertEquals(0, composeRule.onAllNodes(hasTestTag(AgentTags.AI_LABEL) and IN_CLIP, true).fetchSemanticsNodes().size)
        assertFalse("$texts", texts.any { "佣金" in it || "AI 生成" in it })
    }

    @Test
    fun aPlaceholderShowsWhileRecognizingAndRepeatedTapsDoNothing() {
        launch()
        val reply = api.hold()
        tapTwice(pasteNode())
        assertEquals("连点只读一次", 1, system.reads)
        assertEquals(1, api.parses.size)
        assertTrue("识别中有读屏文字：${clipTexts()}", clipTexts().says("加载中"))
        paste()
        assertEquals("识别中再点不读", 1, system.reads)
        finish(reply, card())
        assertEquals("原地换成结果，不多出一块", 1, clips())
        assertTrue(clipTexts().says(TITLE))
        assertFalse(clipTexts().says("加载中"))
    }

    @Test
    fun tappingTheCardOpensTheProductAndTheCardIsStillThereOnReturn() {
        launch()
        paste()
        assertEquals(1, clips())
        clickText(TITLE, substring = true)
        assertEquals("ProductDetail", topRoute())
        composeRule.runOnUiThread { nav.popBackStack() }
        settle()
        assertTrue("返回后结果还在", clipTexts().says(TITLE))
        assertEquals("返回不重新识别", 1, api.parses.size)
        assertEquals(1, system.reads)
    }

    @Test
    fun buyingFromThePastedCardOpensThatLinkOnce() {
        launch()
        paste()
        assertEquals(1, clips())
        api.hold()
        val buy = composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY)
        assertEquals("卡上有一个购买按钮", 1, buy.fetchSemanticsNodes().size)
        tapTwice(buy.fetchSemanticsNodes().single())
        val opens = api.calls.filter { it.operationId == TradeOperations.OPEN_LINK }
        assertEquals(listOf(LINK_ID), opens.map { it.pathParams["link_id"] })
    }

    /** 一次粘贴几件，点了其中一件的购买还没回来，又重试了整块：购买结果不写到换上来的卡上。 */
    @Test
    fun aPurchaseReplyFromBeforeTheRetryDoesNotChangeTheCardsShownByIt() {
        assertRetriedCardUntouched(opened(priceChanged = false))
    }

    @Test
    fun anOffShelfReplyFromBeforeTheRetryDoesNotChangeTheCardsShownByIt() {
        assertRetriedCardUntouched(failure(30141))
    }

    /** 整块重试之后，里面那件还没走完的购买到此为止：改价确认、授权、去登录都不再冒出来。 */
    @Test
    fun aChangedPriceFromBeforeTheRetryIsNotAskedAbout() {
        assertRetriedCardUntouched(opened())
    }

    @Test
    fun aPurchaseFromBeforeTheRetryDoesNotAskForAuthorization() {
        assertRetriedCardUntouched(failure(30101))
    }

    @Test
    fun aPurchaseFromBeforeTheRetryDoesNotLeadToSigningIn() {
        assertRetriedCardUntouched(failure(10001))
    }

    /** 已经超时的那次：超时条随整块重试收起，换上来的卡马上能买，发的是新卡自己的链接。 */
    @Test
    fun aTimedOutPurchaseEndsWithTheRetryAndTheNewCardCanBeBoughtAtOnce() {
        showTwoOfWhichOneFailed()
        val old = buyFirst()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
        settle()
        assertEquals("先有超时条", 1, tagged(TradeTags.TIMEOUT))
        api.reply = rows(cardRow(price = "3190").replace(LINK_ID, NEW_LINK_ID))
        clickText(RETRY)
        assertTrue("${clipTexts()}", clipTexts().says("31.9"))
        assertNoPurchaseLeft()
        val fresh = buyFirst()
        assertEquals(listOf(LINK_ID, NEW_LINK_ID), opens().map { it.pathParams["link_id"] })
        assertEquals("不沿用上一次的购买", 2, opens().map { it.idempotencyKey }.toSet().size)
        finish(old, opened(priceChanged = false))
        assertEquals("上一次的应答不外跳", null, started())
        finish(fresh, opened(priceChanged = false))
        assertEquals("新点的照常去购买", JUMP, started())
    }

    @Test
    fun anotherBlocksPurchaseGoesOnWhenThisOneIsRetried() {
        launch()
        api.reply = OFFLINE
        paste()
        api.reply = card()
        paste()
        val open = buyFirst()
        clickText(RETRY)
        assertEquals("重试的是另一块", 3, api.parses.size)
        finish(open, opened(priceChanged = false))
        assertEquals(JUMP, started())
    }

    @Test
    fun aRecommendedProductsPurchaseGoesOnWhenThePastedBlockIsRetried() {
        launch()
        api.reply = OFFLINE
        paste()
        send(FIRST)
        finishAnswer("normal")
        val open = api.hold()
        val buy = composeRule.onAllNodes(hasClickAction() and !IN_CLIP and BUY)[0]
        runCatching { buy.performScrollTo() }
        buy.performClick()
        settle()
        assertEquals(1, opens().size)
        api.reply = card()
        clickText(RETRY)
        assertTrue("${clipTexts()}", clipTexts().says(TITLE))
        finish(open, opened(priceChanged = false))
        assertEquals(JUMP, started())
    }

    /** 粘贴查到的商品点购买才知道买不了（BR-PRICE-14、BR-PRICE-08）：卡不改，末尾说一句，只带【搜相似商品】；别处也照这份记录显示。 */
    @Test
    fun aPastedCardThatCannotBeBoughtIsExplainedAtTheEnd() {
        for ((code, sentence) in listOf(30121 to "京东这个商品暂不支持返利", 30141 to "商品已下架", 30148 to NO_REBATE)) {
            if (code == 30121) launch() else newChat()
            clipboard.unbuyable?.clear()
            api.calls.clear()
            api.reply = card()
            paste()
            val shown = clipTexts()
            finish(buyFirst(), failure(code))
            assertEquals("$code 卡不改", shown, clipTexts())
            assertEquals("$code 不弹框", 0, composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
            val said = goneTexts()
            assertTrue("$code $said", said.says(sentence) && said.says(TITLE) && said.says(SIMILAR) && !said.says("换一批"))
            assertEquals(code, clipboard.unbuyable?.code("taobao", "tb:1"))
            // 再点：不再发请求，也不重复加
            composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY)[0].performClick()
            settle()
            assertEquals("$code", 1, opens().size)
            assertEquals("$code", 1, tagged(AgentTags.GONE))
            // 再粘贴一次同一件：直接说那一句，不再出卡
            paste()
            assertEquals("$code 只有第一次出了卡", 1, composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY).fetchSemanticsNodes().size)
            assertEquals(
                "$code",
                sentence,
                blocks()
                    .last()
                    .items
                    .single()
                    .text,
            )
        }
    }

    /** 拼多多直链的卡没有商品键（BR-PRICE-08）：同一个链接再点，不再发请求，也不重复加；另一个链接照常去买。 */
    @Test
    fun aPastedCardWithoutAProductKeyIsRememberedByItsLink() {
        launch()
        val row = cardRow().replace(""""product_key":"tb:1"""", """"product_key":null""").replace(""""taobao"""", """"pdd"""")
        system.content = ClipRead.Text("$PDD\n$OTHER_PDD")
        api.reply = rows(row, row.replace(LINK_ID, OTHER_LINK_ID).replace(TITLE, OTHER_TITLE))
        paste()
        finish(buyFirst(), failure(30148))
        assertTrue("${goneTexts()}", goneTexts().says(NO_REBATE) && goneTexts().says(TITLE))

        // 说明加在末尾，卡可能滚出去了
        fun tapBuy(index: Int) {
            val buy = composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY)[index]
            runCatching { buy.performScrollTo() }
            buy.performClick()
            settle()
        }
        tapBuy(0)
        assertEquals(listOf(LINK_ID), opens().map { it.pathParams["link_id"] })
        assertEquals(1, tagged(AgentTags.GONE))
        tapBuy(1)
        assertEquals(listOf(LINK_ID, OTHER_LINK_ID), opens().map { it.pathParams["link_id"] })
    }

    @Test
    fun searchingForSimilarProductsFromTheLineUsesTheTitleOnTheSamePlatform() {
        refusePasted()
        composeRule.onNodeWithTag(AgentTags.GONE_SEARCH).performClick()
        settle()
        assertEquals("Search", topRoute())
        assertEquals(TITLE to "taobao", topParams().string("q") to topParams().string("platform"))
        composeRule.runOnUiThread { nav.popBackStack() }
        settle()
        assertEquals("回来还在", 1, tagged(AgentTags.GONE))
    }

    /** 提示只在这段对话里：【新对话】、换账号、退出、撤回同意之后都没有了。 */
    @Test
    fun theLineGoesAwayWithTheConversation() {
        launch()
        val leaves =
            listOf(::newChat, ::switchAccount, ::signOut, {
                composeRule.runOnUiThread { privacy.withdraw() }
                settle()
            })
        leaves.forEachIndexed { i, leave ->
            if (tokens.accessToken == null) signIn("user-c")
            clipboard.unbuyable?.clear()
            paste()
            finish(buyFirst(), failure(30141))
            assertEquals("$i", 1, tagged(AgentTags.GONE))
            leave()
            assertEquals("$i", 0, tagged(AgentTags.GONE))
        }
    }

    /** 已经在本页时再点一次底栏的 AI：回到第一条。 */
    @Test
    fun tappingTheTabAgainGoesBackToTheTop() {
        launch()
        send(FIRST)
        finishAnswer("normal")
        repeat(3) {
            send(SECOND)
            finishAnswer("normal")
        }
        val visible = { composeRule.onAllNodes(textMatcher(FIRST)).fetchSemanticsNodes().size }
        assertEquals(0, visible())
        composeRule.onNode(hasClickAction() and textMatcher(ShellDraftTexts.TAB_AGENT)).performClick()
        settle()
        assertEquals(1, visible())
        assertEquals("还在本页", null, topRoute())
    }

    /** 购买被限流的那段时间里重试：换上来的卡同样要等。 */
    @Test
    fun aRetryDoesNotLiftThePurchaseRateLimit() {
        showTwoOfWhichOneFailed()
        finish(buyFirst(), failure(42901, disableMillis = 60_000))
        api.reply = card()
        clickText(RETRY)
        assertTrue("${clipTexts()}", clipTexts().says(TITLE))
        composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY)[0].assertIsNotEnabled().performClick()
        settle()
        assertEquals("等待期内不再发购买", 1, opens().size)
    }

    // ---------------------------------------------------------------- 手动粘贴：没有可识别的内容

    @Test
    fun plainTextIsNeverUploadedAndLeadsToAnEmptySearch() {
        launch()
        system.content = ClipRead.Text(PRIVATE)
        paste()
        assertEquals(1, system.reads)
        assertEquals("普通文字不发任何请求", 0, api.calls.size)
        assertEquals(0, port.streams.size)
        assertUnrecognized()
        assertFalse("复制的字不显示", allTexts().says(PRIVATE))
        clickText(BY_NAME)
        assertEquals("Search", topRoute())
        assertEquals("搜索框留空", "", topParams().string("q").orEmpty())
    }

    @Test
    fun plainTextWithAQuotedNameStillLeadsToAnEmptySearch() {
        launch()
        system.content = ClipRead.Text("昨天看到「$TITLE」还不错")
        paste()
        assertEquals(0, api.calls.size)
        assertUnrecognized()
        clickText(BY_NAME)
        assertEquals("Search", topRoute())
        assertEquals("", topParams().string("q").orEmpty())
    }

    @Test
    fun anEmptyClipboardSaysTheSameWithoutARequest() {
        launch()
        for ((index, content) in listOf(ClipRead.Text(""), ClipRead.Text("  \n "), ClipRead.Unavailable).withIndex()) {
            system.content = content
            paste()
            assertEquals("$content", index + 1, system.reads)
            assertEquals("$content", 0, api.calls.size)
            assertUnrecognized()
        }
    }

    @Test
    fun aFriendInviteIsNotTreatedAsAnUnrecognizedProduct() {
        launch()
        system.content = ClipRead.Text(INVITE)
        paste()
        assertEquals(1, system.reads)
        assertEquals(0, api.calls.size)
        assertEquals("", inputText())
        assertFalse(allTexts().says(UNRECOGNIZED))
    }

    /** BR-INV-04 细则的例子：出过条的同一段文字，24 小时内再粘贴静默，满 24 小时再出。 */
    @Test
    fun aGuestIsAskedAboutTheSameInviteOnceADay() {
        launch(guest = true)
        system.content = ClipRead.Text(INVITE)
        paste()
        assertEquals(1, invites())
        assertTrue("${allTexts()}", allTexts().says("K7M2QX"))
        closeInvite()
        assertEquals(0, invites())
        for (wait in listOf(HOUR_MS, DAY_MS - HOUR_MS - 1)) {
            now += wait
            paste()
            assertEquals("24 小时内同一段文字不再出条", 0, invites())
            assertEquals("也不说识别不了", 0, clips())
        }
        now += 1
        paste()
        assertEquals("满 24 小时再出", 1, invites())
        assertEquals("每次点都读了剪贴板", 4, system.reads)
        assertEquals("邀请内容不上传", 0, api.calls.size)
    }

    /** BR-INV-04：回到本页识别到好友邀请，游客看到的确认条与自己点粘贴时是同一个；确认前只在本机。 */
    @Test
    fun aGuestReturningWithAnInviteIsAskedOnThisPage() {
        launch(auto = true, guest = true)
        returnWith(ClipRead.Text(INVITE))
        assertEquals(1, system.reads)
        assertEquals("识别到好友邀请就在本页问一声", 1, invites())
        assertTrue("${allTexts()}", allTexts().says("K7M2QX"))
        assertEquals("不当成认不出的商品", 0, clips())
        assertEquals("确认前不记", null, pendingInvite.peek())
        inviteButton("绑定").performClick()
        settle()
        assertEquals(0, invites())
        assertEquals("K7M2QX", pendingInvite.peek())
        assertEquals("邀请内容不上传", 0, api.calls.size)
    }

    @Test
    fun anInviteAskedAboutOnReturnIsNotAskedAgainByPastingOrOnHome() {
        launch(auto = true, guest = true)
        returnWith(ClipRead.Text(INVITE))
        assertEquals(1, invites())
        closeInvite()
        paste()
        assertEquals("自己点粘贴也不再问", 0, invites())
        assertEquals("也不说识别不了", 0, clips())
        returnWith(ClipRead.Text(INVITE))
        assertEquals(0, invites())
        open("Home")
        returnWith(ClipRead.Text(INVITE))
        assertEquals("首页也不再问", 0, homeInvites())
        now += DAY_MS
        returnWith(ClipRead.Text(INVITE))
        assertEquals("满 24 小时再问", 1, homeInvites())
        assertEquals(0, api.calls.size)
    }

    @Test
    fun anInviteAskedAboutOnHomeIsNotAskedAgainOnThisPage() {
        launch(auto = true, guest = true)
        open("Home")
        returnWith(ClipRead.Text(INVITE))
        assertEquals(1, homeInvites())
        open(AGENT)
        assertEquals("换页不把条带过来", 0, invites())
        returnWith(ClipRead.Text(INVITE))
        assertEquals(0, invites())
        paste()
        assertEquals(0, invites())
        assertEquals(0, clips())
    }

    @Test
    fun aSignedInUserReturningWithAnInviteSeesNothing() {
        launch(auto = true)
        returnWith(ClipRead.Text(INVITE))
        assertEquals(1, system.reads)
        assertEquals(0, invites())
        assertNothingShown()
        assertEquals(0, api.calls.size)
    }

    /** BR-INV-04：自动识别先记下这一次再问；记不下来就不问，以后能记了再问。 */
    @Test
    fun anInviteThatCannotBeRememberedIsNotAskedAboutOnReturn() {
        launch(auto = true, guest = true)
        returnWith(ClipRead.Text(INVITE))
        assertEquals("存得下时照常问", 1, invites())
        closeInvite()
        disk.full = true
        returnWith(ClipRead.Text(OTHER_INVITE))
        assertEquals("读到了", 2, system.reads)
        assertEquals(0, invites())
        assertEquals(0, clips())
        disk.full = false
        returnWith(ClipRead.Text(OTHER_INVITE))
        assertEquals(1, invites())
        assertEquals(0, api.calls.size)
    }

    /** 登录又退出之后，登录前那条确认条的按钮不再起作用。 */
    @Test
    fun anInviteAskedAboutBeforeSigningInCannotBeConfirmedAfterSigningOut() {
        launch(auto = true, guest = true)
        returnWith(ClipRead.Text(INVITE))
        val confirm = checkNotNull(inviteButton("绑定").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        signIn("user-a")
        assertEquals("登录后条就没了", 0, invites())
        signOut()
        assertEquals("退出也不再出现", 0, invites())
        composeRule.runOnUiThread { confirm() }
        settle()
        assertEquals(0, invites())
        assertEquals("不记待绑定的码", null, pendingInvite.peek())
        assertEquals("不发绑定请求", 0, api.calls.size)
    }

    // ---------------------------------------------------------------- 手动粘贴：不出卡的各种结果

    @Test
    fun anUnrecognizedLinkOffersSearchWithTheQuotedTitle() {
        launch()
        api.reply = rows("""{"error_code":30132}""")
        system.content = ClipRead.Text("$PRIVATE\n$LINK 「$TITLE」")
        paste()
        assertEquals(1, api.parses.size)
        assertUnrecognized()
        clickText(BY_NAME)
        assertEquals("Search", topRoute())
        assertEquals(TITLE, topParams().string("q"))
    }

    @Test
    fun aPinduoduoLinkWithoutAProductNumberHasItsOwnWords() {
        launch()
        api.reply = rows("""{"hit":{"platform":"pdd","kind":"url","raw":"$PDD"},"error_code":30132}""")
        system.content = ClipRead.Text(PDD)
        paste()
        val texts = clipTexts()
        assertTrue("$texts", texts.says("暂时无法识别这个拼多多链接") && texts.says(BY_NAME))
        assertFalse("$texts", texts.says(UNRECOGNIZED))
    }

    @Test
    fun aClosedPlatformIsNotUploadedAndOffersSearch() {
        launch(flags = """"clipboard.enabled.taobao":false""")
        paste()
        assertEquals(1, system.reads)
        assertEquals("平台关闭时不上传", 0, api.calls.size)
        val texts = clipTexts()
        assertTrue("$texts", texts.says("暂不支持这个链接或平台") && texts.says(BY_NAME))
    }

    @Test
    fun aProductWithoutRebateShowsNoCardAndOffersSimilarOnes() {
        launch()
        api.reply = card(basis = "no_rebate", rebate = "0")
        system.content = ClipRead.Text("$LINK 「$TITLE」")
        paste()
        assertNoRebate()
        clickText(SIMILAR)
        assertEquals("Search", topRoute())
        assertEquals(TITLE to "taobao", topParams().let { it.string("q") to it.string("platform") })
        composeRule.runOnUiThread { nav.popBackStack() }
        settle()
        assertNoRebate()
        assertEquals("返回不重新识别", 1, api.parses.size)
    }

    @Test
    fun aZeroRebateIsTreatedAsNoRebate() {
        launch()
        api.reply = card(rebate = "0")
        paste()
        assertNoRebate()
    }

    @Test
    fun aMissingRebateNeverShowsAsZero() {
        launch()
        api.reply = card(rebate = null)
        paste()
        assertEquals(1, clips())
        assertFalse("${clipTexts()}", clipTexts().any { ZERO.containsMatchIn(it) })
    }

    @Test
    fun anUnpromotedProductWithoutATitleOffersSearchByName() {
        launch()
        api.reply = rows("""{"error_code":30148}""")
        paste()
        val texts = clipTexts()
        assertTrue("$texts", texts.says(NO_REBATE) && texts.says(BY_NAME))
        assertFalse("$texts", texts.says(SIMILAR))
        clickText(BY_NAME)
        assertEquals("平台仍是原商品的", null to "taobao", topParams().let { it.string("q") to it.string("platform") })
    }

    @Test
    fun anOffShelfProductShowsNoCard() {
        launch()
        system.content = ClipRead.Text("$LINK 「$TITLE」")
        for (reply in listOf(rows("""{"error_code":30141}"""), card(availability = "off_shelf"))) {
            api.reply = reply
            paste()
            val texts = clipTexts()
            assertTrue("$texts", texts.says("商品已下架") && texts.says(SIMILAR))
            assertFalse("$texts", texts.any { "29.9" in it || "2.69" in it })
        }
        assertEquals(2, api.parses.size)
    }

    /** 说过买不了的商品，这次使用里再粘贴还是那一句；换了账号照常出卡（BR-PRICE-14、BR-PRICE-08）。 */
    @Test
    fun aRefusedProductIsStillRefusedWhenPastedAgain() {
        launch()
        api.reply = card(basis = "no_rebate", rebate = "0")
        paste()
        assertNoRebate()
        api.reply = card()
        paste()
        assertEquals(2, api.parses.size)
        assertNoRebate()
        switchAccount()
        paste()
        assertTrue("${clipTexts()}", clipTexts().says(TITLE) && clipTexts().says("2.69"))
    }

    @Test
    fun aPlatformWithoutRebateSupportShowsOneSentenceAndNoButton() {
        launch(platformStatus = "not_launched")
        paste()
        assertPlatformUnsupported()
    }

    @Test
    fun aProductWithoutAPriceShowsNoZeroPrice() {
        launch()
        api.reply = card(availability = "price_unavailable", price = "0", rebate = "0")
        paste()
        val texts = clipTexts()
        assertTrue("查不到价格的商品照常出卡：$texts", texts.says(TITLE))
        assertFalse("$texts", texts.any { ZERO.containsMatchIn(it) })
        assertFalse("$texts", texts.says(NO_REBATE))
    }

    @Test
    fun severalLinksShowCardsAndOneLineForEachOfTheRest() {
        launch()
        system.content = ClipRead.Text("$LINK 「$TITLE」\n$OTHER_LINK 「$OTHER_TITLE」")
        api.reply =
            rows(
                cardRow(),
                """{"hit":{"platform":"taobao","kind":"url","raw":"$OTHER_LINK"},"error_code":30141}""",
            )
        paste()
        val texts = clipTexts()
        assertEquals("几件商品在同一块里", 1, clips())
        assertTrue("$texts", texts.says("你复制的 2 件商品"))
        assertTrue("$texts", texts.says(TITLE) && texts.says("2.69"))
        assertTrue("不出卡的那件带着商品名：$texts", texts.says(OTHER_TITLE) && texts.says("商品已下架"))
    }

    @Test
    fun whenRowsCannotBeMatchedToTheCopiedLinksNoNameIsGuessed() {
        launch()
        system.content = ClipRead.Text("$LINK 「$TITLE」\n$OTHER_LINK 「$OTHER_TITLE」\n$THIRD_LINK 「$THIRD_TITLE」")
        api.reply = rows(cardRow().replace(Regex(""""hit":\{[^}]*\},"""), ""), """{"error_code":30132}""")
        paste()
        val texts = clipTexts()
        assertTrue("件数按复制的链接算：$texts", texts.says("你复制的 3 件商品"))
        assertTrue("$texts", texts.says(TITLE) && texts.says(UNRECOGNIZED))
        assertFalse("分不清是哪一件就不写名字：$texts", texts.says(OTHER_TITLE) || texts.says(THIRD_TITLE))
        clickText(BY_NAME)
        assertEquals("Search", topRoute())
        assertEquals("也不拿猜的名字去搜", "", topParams().string("q").orEmpty())
    }

    /** 一次只查三条：重复的那条也占一条，没发出去的第四条不参与对名字。 */
    @Test
    fun aLinkThatWasNotSentNeverLendsItsNameToAnother() {
        launch()
        system.content = ClipRead.Text(REPEATED_LINKS)
        val noHit = cardRow().replace(Regex(""""hit":\{[^}]*\},"""), "")
        api.reply = rows(noHit, noHit, """{"error_code":30132}""")
        paste()
        assertFalse(THIRD_LINK in checkNotNull(api.parses.single().body))
        val texts = clipTexts()
        assertTrue("三条对三条，说得出是哪一件：$texts", texts.says(OTHER_TITLE))
        assertFalse("没查的那件不出现：$texts", texts.says(THIRD_TITLE))
        clickText(BY_NAME)
        assertEquals("Search", topRoute())
        assertEquals(OTHER_TITLE, topParams().string("q"))
    }

    @Test
    fun withARepeatedLinkFewerRowsBackMeansNoNameIsGuessed() {
        launch()
        system.content = ClipRead.Text(REPEATED_LINKS.lines().dropLast(1).joinToString("\n"))
        api.reply = rows(cardRow().replace(Regex(""""hit":\{[^}]*\},"""), ""), """{"error_code":30132}""")
        paste()
        val texts = clipTexts()
        assertTrue("$texts", texts.says(UNRECOGNIZED))
        assertFalse("可能是重复的那条，不猜：$texts", texts.says(OTHER_TITLE))
        clickText(BY_NAME)
        assertEquals("", topParams().string("q").orEmpty())
    }

    /** 件数按复制的链接算（BR-PRICE-08 细则），服务端一条都没回也一样；回到本页识别与自己点粘贴相同。 */
    @Test
    fun threeLinksThatCouldNotBeLookedUpStillSayThree() {
        launch(auto = true)
        api.reply = OFFLINE
        returnWith(ClipRead.Text(THREE_LINKS))
        assertOffline(1)
        newChat()
        paste()
        assertOffline(2)
        flagsNow = """"clipboard.enabled.taobao":false"""
        clickText(RETRY)
        assertTrue("重试时平台关了，件数不变：${clipTexts()}", clipTexts().says(THREE) && clipTexts().says("暂不支持这个链接或平台"))
        assertEquals(2, api.parses.size)
    }

    @Test
    fun threeLinksWithOneRowBackStillSayThree() {
        launch(auto = true)
        returnWith(ClipRead.Text(THREE_LINKS))
        assertOneOfThree(1)
        newChat()
        paste()
        assertOneOfThree(2)
    }

    @Test
    fun theSameLinkTwiceIsOneProduct() {
        launch()
        system.content = ClipRead.Text("$LINK\n$LINK")
        paste()
        assertTrue("${clipTexts()}", clipTexts().says("你复制的商品") && clipTexts().says(TITLE))
    }

    /** 淘宝分享文案里的链接和口令说的是同一件。 */
    @Test
    fun aShareWithALinkAndATokenIsOneProduct() {
        launch()
        system.content = ClipRead.Text("「$TITLE」$LINK ￥Zx8Cv7Bn6Mq￥")
        paste()
        assertTrue("${clipTexts()}", clipTexts().says("你复制的商品") && clipTexts().says(TITLE))
    }

    // ---------------------------------------------------------------- 商品名只用查的那一件自己的（BR-TEXT-14 表 A 30131、30132）

    @Test
    fun aNameWrittenOnItsOwnLineIsSearchedFor() {
        launch()
        assertSearches("$LINK\n「$TITLE」", TITLE)
        assertSearches("「$TITLE」\n$LINK", TITLE)
    }

    /** 同一个链接复制了几遍还是一件：名字写在另一行，也就是它的。 */
    @Test
    fun theSameLinkTwiceStillSearchesForTheNameOnAnotherLine() {
        launch()
        assertSearches("$LINK\n$LINK\n「$TITLE」", TITLE)
    }

    @Test
    fun theSameLinkMoreOftenThanCanBeSentIsStillOneProduct() {
        launch()
        assertSearches("$LINK\n$LINK\n$LINK\n$LINK\n「$TITLE」", TITLE)
    }

    /** 一次只发三条：没轮到的那件，名字不拿来说已经查的那件。 */
    @Test
    fun theNameOfALinkThatDidNotFitIsNotSearchedFor() {
        launch()
        assertSearches(ONE_LINK_AND_ONE_NOT_SENT, "")
        val sent = checkNotNull(api.parses.single().body)
        assertTrue(sent, LINK in sent && THIRD_LINK !in sent)
    }

    /** 已下架、暂无返利也一样：说的是查的那件，不给【搜相似商品】去搜另一件；回到本页识别与自己点粘贴相同。 */
    @Test
    fun theNameOfALinkThatDidNotFitIsNotUsedToFindSimilarOnes() {
        launch(auto = true)
        api.reply = rows("""{"error_code":30141}""")
        returnWith(ClipRead.Text(ONE_LINK_AND_ONE_NOT_SENT))
        assertOnlySearchByName("")
        newChat()
        api.reply = rows("""{"error_code":30148}""")
        paste()
        assertOnlySearchByName("")
        assertEquals(2, api.parses.size)
    }

    @Test
    fun theNameOfALinkOnAClosedPlatformIsNotSearchedFor() {
        launch(flags = JD_OFF)
        assertSearches("$LINK\n$JD 「$KETTLE」", "", HIT_NOT_FOUND)
        val sent = checkNotNull(api.parses.single().body)
        assertTrue(sent, LINK in sent && JD !in sent)
    }

    @Test
    fun theNameOfALinkFromAnUnsupportedSiteIsNotSearchedFor() {
        launch()
        assertSearches("$LINK\n$UNSUPPORTED_LINK 「$KETTLE」", "")
        val sent = checkNotNull(api.parses.single().body)
        assertTrue(sent, LINK in sent && UNSUPPORTED_LINK !in sent)
    }

    /** 查的那件自己写了名字：旁边有没查的，照样用它自己的。 */
    @Test
    fun theLinkThatWasSentKeepsItsOwnName() {
        launch(flags = JD_OFF)
        assertSearches("$LINK 「$TITLE」\n$LINK\n$LINK\n$THIRD_LINK 「$THIRD_TITLE」", TITLE)
        assertSearches("$JD 「$KETTLE」\n$LINK 「$TITLE」", TITLE)
    }

    @Test
    fun retryingDoesNotSearchForTheNameOfALinkThatDidNotFit() {
        launch()
        api.reply = OFFLINE
        system.content = ClipRead.Text(ONE_LINK_AND_ONE_NOT_SENT)
        paste()
        api.reply = rows(NOT_FOUND)
        clickText(RETRY)
        assertEquals(2, api.parses.size)
        assertUnrecognized()
        assertOnlySearchByName("")
    }

    /** 重试前平台关了，不再上传：只有一件的带上它的名字，几件或还有没轮到的就不带。 */
    @Test
    fun whenThePlatformClosesBeforeTheRetryOnlyASingleProductsNameIsSearchedFor() {
        launch()
        val two = "$LINK 「$TITLE」\n$OTHER_LINK 「$OTHER_TITLE」"
        for ((text, word) in listOf("$LINK\n「$TITLE」" to TITLE, ONE_LINK_AND_ONE_NOT_SENT to "", two to "")) {
            flagsNow = ""
            api.reply = OFFLINE
            system.content = ClipRead.Text(text)
            paste()
            val before = api.parses.size
            flagsNow = """"clipboard.enabled.taobao":false"""
            clickText(RETRY)
            assertEquals("平台关掉后不再上传", before, api.parses.size)
            assertTrue("${clipTexts()}", clipTexts().says(NOT_SUPPORTED))
            assertOnlySearchByName(word)
            newChat()
        }
    }

    /** 一条都没上传的也一样：只有一件才带名字，几件只说一句时分不清要搜哪一件。 */
    @Test
    fun severalLinksOnAClosedPlatformAreNotGuessed() {
        launch(flags = JD_OFF)
        for ((text, word) in listOf("$JD\n「$KETTLE」" to KETTLE, "$JD\n$OTHER_JD 「$KETTLE」" to "")) {
            system.content = ClipRead.Text(text)
            paste()
            assertTrue("${clipTexts()}", clipTexts().says(NOT_SUPPORTED))
            assertOnlySearchByName(word)
            newChat()
        }
        assertEquals("平台关闭时不上传", 0, api.parses.size)
    }

    /** 平台关着时，同一个链接复制了几遍也还是一件。 */
    @Test
    fun theSameLinkTwiceOnAClosedPlatformIsStillOneProduct() {
        launch(flags = JD_OFF)
        system.content = ClipRead.Text("$JD\n$JD\n「$KETTLE」")
        paste()
        assertTrue("${clipTexts()}", clipTexts().says(NOT_SUPPORTED))
        assertOnlySearchByName(KETTLE)
        assertEquals("平台关闭时不上传", 0, api.parses.size)
    }

    // ---------------------------------------------------------------- 手动粘贴：没查成与重试

    @Test
    fun offlineRetryReusesTheSameContentWithoutReadingAgain() {
        launch()
        api.reply = OFFLINE
        paste()
        val texts = clipTexts()
        assertTrue("$texts", texts.says("网络不可用") && texts.says("请检查网络后重试") && RETRY in texts)
        system.content = ClipRead.Text(OTHER_LINK)
        clickText(RETRY)
        assertEquals("重试不读剪贴板", 1, system.reads)
        assertEquals(2, api.parses.size)
        assertTrue("再失败还能重试：${clipTexts()}", RETRY in clipTexts())
        val reply = api.hold()
        tapTwice(clickable(RETRY).fetchSemanticsNode())
        assertEquals("连点只重试一次", 3, api.parses.size)
        finish(reply, card())
        assertEquals(
            "三次发的是同一份内容",
            1,
            api.parses
                .map { it.body }
                .toSet()
                .size,
        )
        assertEquals(1, clips())
        assertTrue(clipTexts().says(TITLE))
        assertFalse(RETRY in clipTexts())
        assertEquals(1, system.reads)
    }

    @Test
    fun aTimeoutHasItsOwnWordsAndCanBeRetried() {
        launch()
        api.reply = ApiResult.TransportFailure("timeout", null, null, false)
        paste()
        val texts = clipTexts()
        assertTrue("$texts", texts.says("网络不稳定，请重试") && RETRY in texts)
        assertFalse("$texts", texts.says("网络不可用"))
    }

    @Test
    fun anUnknownErrorCodeFallsBackToTheGeneralSentenceWithRetry() {
        launch()
        api.reply = failure(59999)
        paste()
        val texts = clipTexts()
        assertTrue("$texts", texts.any { it.startsWith("出了点问题，请稍后再试") } && RETRY in texts)
        assertFalse("$texts", texts.any { "59999" in it || "{trace6}" in it })
    }

    @Test
    fun rateLimitingStopsFurtherReadsAndRequests() {
        launch()
        api.reply = failure(42901, disableMillis = 60_000)
        paste()
        assertEquals(1, api.parses.size)
        assertTrue(allTexts().says("操作太频繁，请稍后再试"))
        api.reply = card()
        paste()
        assertEquals("限流期间点了也不读", 1, system.reads)
        assertEquals(1, api.parses.size)
    }

    // ---------------------------------------------------------------- 迟到的结果

    @Test
    fun aResultArrivingAfterPrivacyIsWithdrawnIsDropped() {
        launch()
        val reply = api.hold()
        paste()
        assertEquals(1, api.parses.size)
        composeRule.runOnUiThread { privacy.withdraw() }
        settle()
        finish(reply, card())
        assertNothingShown()
    }

    @Test
    fun aResultRequestedByThePreviousAccountIsDropped() {
        launch()
        val reply = api.hold()
        paste()
        assertEquals("请求绑定发起时的账号", listOf<String?>("user-a"), api.parses.map { it.expectedAccount })
        switchAccount()
        finish(reply, card())
        assertNothingShown()
    }

    /** 退出后又登录回同一个账号，也算换过登录：登录前发起的结果不出。 */
    @Test
    fun aResultRequestedBeforeSigningOutIsDroppedAfterTheSameAccountSignsBackIn() {
        launch()
        val reply = api.hold()
        paste()
        assertEquals(1, api.parses.size)
        signOut()
        assertNothingShown()
        signIn("user-a")
        finish(reply, card())
        assertNothingShown()
        paste()
        assertEquals("重新登录后照常能查", listOf<String?>("user-a", "user-a"), api.parses.map { it.expectedAccount })
        assertTrue("${clipTexts()}", clipTexts().says(TITLE))
    }

    @Test
    fun aPasteInterruptedByTheBackgroundStaysDroppedAfterComingBack() {
        launch()
        val reply = api.hold()
        paste()
        assertEquals(1, api.parses.size)
        returnWith(ClipRead.Text(LINK))
        assertNothingShown()
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsEnabled()
        finish(reply, card())
        assertNothingShown()
    }

    @Test
    fun aRetryInterruptedByTheBackgroundKeepsTheEarlierLineAfterComingBack() {
        launch()
        api.reply = OFFLINE
        paste()
        val reply = api.hold()
        clickText(RETRY)
        assertEquals(2, api.parses.size)
        returnWith(ClipRead.Text(LINK))
        finish(reply, card())
        assertOnlyTheOfflineLine()
        clickable(RETRY).assertIsEnabled()
    }

    // ---------------------------------------------------------------- 查的过程中对话不能再接收结果

    @Test
    fun aPasteInProgressIsDroppedWhenTheAiConsentLapses() {
        launch()
        assertPasteDropped { checkNotNull(agent.controller.value).consentLapsed() }
    }

    @Test
    fun aPasteInProgressIsDroppedWhenTheConversationTurnsOutExpired() {
        port.history += historyPage(next = "earlier")
        port.history += historyPage(expired = true)
        launch()
        assertPasteDropped(::loadEarlier)
        assertTrue("${allTexts()}", allTexts().says(ENDED))
    }

    @Test
    fun aRetryInProgressIsDroppedWhenTheAiConsentLapses() {
        launch()
        assertRetryDropped { checkNotNull(agent.controller.value).consentLapsed() }
    }

    @Test
    fun aRetryInProgressIsDroppedWhenTheConversationTurnsOutExpired() {
        port.history += historyPage(next = "earlier")
        port.history += historyPage(expired = true)
        launch()
        assertRetryDropped(::loadEarlier)
        clickable(RETRY).assertIsNotEnabled()
    }

    /** 轮到结果显示时对话刚变得不能接收，通知还没到剪贴板识别。 */
    @Test
    fun aResultArrivingInTheSameMomentAsTheConsentLapseIsDropped() {
        launch()
        val reply = api.hold()
        paste()
        composeRule.runOnUiThread {
            CoroutineScope(Dispatchers.Main.immediate).launch {
                reply.complete(card())
                checkNotNull(agent.controller.value).consentLapsed()
            }
        }
        settle()
        assertNothingShown()
        assertEquals("重新同意后也不会冒出来", 0, blocks().size)
    }

    @Test
    fun theShownResultIsClearedWhenTheAccountChanges() {
        launch()
        paste()
        assertEquals(1, clips())
        switchAccount()
        assertNothingShown()
    }

    @Test
    fun aResultArrivingAfterLeavingThePageIsDropped() {
        launch()
        val reply = api.hold()
        paste()
        assertEquals(1, api.parses.size)
        open("Home")
        finish(reply, card())
        assertNothingShown()
        open(AGENT)
        assertNothingShown()
    }

    @Test
    fun aResultArrivingAfterASensitiveLayerAppearsIsDropped() {
        launch()
        val reply = api.hold()
        paste()
        assertEquals(1, api.parses.size)
        composeRule.runOnUiThread {
            clipboard.overlay = { "auth_sheet" }
            clipboard.onSensitiveOverlay()
        }
        settle()
        finish(reply, card())
        assertNothingShown()
        composeRule.runOnUiThread {
            clipboard.overlay = { null }
            clipboard.onDialogsChanged()
        }
        settle()
        assertNothingShown()
    }

    @Test
    fun aNewConversationStartsWithoutTheOldResult() {
        launch()
        paste()
        assertEquals(1, clips())
        newChat()
        assertNothingShown()
    }

    @Test
    fun aNewConversationDropsThePasteInProgressAndTheNextPasteWorksAtOnce() {
        launch()
        val old = api.hold()
        paste()
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsNotEnabled()
        newChat()
        assertNothingShown()
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsEnabled()
        paste()
        assertEquals("不等旧请求回来就能再查", 2, api.parses.size)
        assertEquals(1, clips())
        finish(old, rows("""{"error_code":30132}"""))
        assertEquals("旧请求的结果不进新对话", 1, clips())
        assertTrue("${clipTexts()}", clipTexts().says(TITLE) && !clipTexts().says(UNRECOGNIZED))
    }

    @Test
    fun aNewConversationDropsTheRetryInProgressAndPasteWorksAtOnce() {
        launch()
        api.reply = OFFLINE
        paste()
        val old = api.hold()
        clickText(RETRY)
        assertEquals("重试在途", 2, api.parses.size)
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsNotEnabled()
        newChat()
        assertNothingShown()
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsEnabled()
        finish(old, card())
        assertNothingShown()
        api.reply = card()
        paste()
        assertEquals("新对话里照常能查", 3, api.parses.size)
        assertEquals(1, clips())
        assertTrue("${clipTexts()}", clipTexts().says(TITLE))
    }

    @Test
    fun aNewConversationDropsTheAutomaticLookupInProgressWithoutStartingOver() {
        launch(auto = true)
        val old = api.hold()
        returnWith(ClipRead.Text(LINK))
        assertEquals(1, api.parses.size)
        newChat()
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsEnabled()
        finish(old, card())
        assertNothingShown()
        assertEquals("这一轮已经读过，不再读", 1, system.reads)
        assertEquals(1, api.parses.size)
        paste()
        assertTrue("自己点的照常：${clipTexts()}", clipTexts().says(TITLE))
    }

    /** 轮到结果显示时对话已经换了，而换对话的通知还没到剪贴板识别：在主线程协程里做，结果排在通知前面。 */
    @Test
    fun aResultArrivingInTheSameMomentAsTheNewConversationIsDropped() {
        launch(auto = true)
        val old = api.hold()
        returnWith(ClipRead.Text(LINK))
        assertEquals(1, api.parses.size)
        composeRule.runOnUiThread {
            CoroutineScope(Dispatchers.Main.immediate).launch {
                val c = checkNotNull(agent.controller.value)
                old.complete(card())
                c.newChat(c.snapshot.value.page)
            }
        }
        settle()
        assertNothingShown()
    }

    @Test
    fun nothingIsUploadedWhenTheConversationStopsAcceptingResultsDuringTheRead() {
        launch()
        system.onRead = { checkNotNull(agent.controller.value).consentLapsed() }
        paste()
        assertEquals(1, system.reads)
        assertEquals(0, api.calls.size)
        assertNothingShown()
    }

    // ---------------------------------------------------------------- 回到本页自动识别

    @Test
    fun returningToThisPageRecognizesOnceInTheConversation() {
        launch(auto = true)
        returnWith(ClipRead.Text(LINK))
        assertEquals(1, system.reads)
        assertEquals(1, api.parses.size)
        assertEquals("不经 AI", 0, port.streams.size)
        assertTrue("${clipTexts()}", clipTexts().says("你复制的商品") && clipTexts().says(TITLE))
        assertNoSheet()
    }

    @Test
    fun anAutomaticLookupShowsNothingUntilThereIsAResult() {
        launch(auto = true)
        val reply = api.hold()
        returnWith(ClipRead.Text(LINK))
        assertEquals(1, api.parses.size)
        assertEquals("识别中不先占一块", 0, clips())
        assertFalse(allTexts().says("加载中"))
        finish(reply, card())
        assertEquals(1, clips())
        assertTrue(clipTexts().says(TITLE))
    }

    @Test
    fun theSameContentIsRecognizedOnlyOnceAcrossReturnsButAPasteTapStillWorks() {
        launch(auto = true)
        returnWith(ClipRead.Text(LINK))
        returnWith(ClipRead.Text(LINK))
        assertEquals("同一内容回前台只识别一次", 1, api.parses.size)
        assertTrue(clips() <= 1)
        paste()
        assertEquals("自己点粘贴不受去重影响", 2, api.parses.size)
        assertTrue(clipTexts().says(TITLE))
    }

    @Test
    fun plainTextOnReturnStaysSilentAndOnThePhone() {
        launch(auto = true)
        returnWith(ClipRead.Text(PRIVATE))
        assertEquals("本页回前台按统一规则读一次", 1, system.reads)
        assertEquals(0, api.calls.size)
        assertNothingShown()
        assertFalse(allTexts().says(PRIVATE))
    }

    @Test
    fun aClosedPlatformStaysSilentOnReturn() {
        launch(auto = true, flags = """"clipboard.enabled.taobao":false""")
        returnWith(ClipRead.Text(LINK))
        assertEquals(1, system.reads)
        assertEquals(0, api.calls.size)
        assertNothingShown()
    }

    @Test
    fun aPlatformWithoutRebateSupportAlsoSpeaksOnReturn() {
        launch(auto = true, platformStatus = "not_launched")
        returnWith(ClipRead.Text(LINK))
        assertPlatformUnsupported()
    }

    @Test
    fun whenAutomaticReadingIsOffRemotelyOnlyThePasteTapReads() {
        launch(auto = true, flags = """"clipboard.auto_read.android":false""")
        returnWith(ClipRead.Text(LINK))
        assertEquals("远程关闭后回前台不读", 0, system.reads)
        assertEquals(0, api.calls.size)
        paste()
        assertEquals("手动粘贴照常", 1, system.reads)
        assertTrue(clipTexts().says(TITLE))
    }

    @Test
    fun whenTheUserTurnedAutomaticReadingOffOnlyThePasteTapReads() {
        launch(auto = false)
        returnWith(ClipRead.Text(LINK))
        assertEquals(0, system.reads)
        paste()
        assertEquals(1, system.reads)
        assertTrue(clipTexts().says(TITLE))
    }

    @Test
    fun turningAutomaticReadingOffDropsTheOneInProgress() {
        launch(auto = true)
        val reply = api.hold()
        returnWith(ClipRead.Text(LINK))
        assertEquals(1, api.parses.size)
        composeRule.runOnUiThread { clipboard.setAutoSwitch(false) }
        settle()
        finish(reply, card())
        assertNothingShown()
    }

    @Test
    fun anAutomaticLookupThatFailedCanBeRetriedWithTheSameContent() {
        launch(auto = true)
        api.reply = OFFLINE
        returnWith(ClipRead.Text(LINK))
        assertTrue("${clipTexts()}", clipTexts().says("网络不可用") && RETRY in clipTexts())
        api.reply = card()
        system.content = ClipRead.Text(OTHER_LINK)
        clickText(RETRY)
        assertEquals(1, system.reads)
        assertEquals(
            1,
            api.parses
                .map { it.body }
                .toSet()
                .size,
        )
        assertEquals(1, clips())
        assertTrue(clipTexts().says(TITLE))
    }

    @Test
    fun anAutomaticLookupOfAnUnsupportedLinkStaysSilent() {
        launch(auto = true)
        api.reply = rows("""{"error_code":30131}""")
        returnWith(ClipRead.Text(LINK))
        assertEquals(1, api.parses.size)
        assertNothingShown()
    }

    @Test
    fun aPageWaitingForAiConsentNeitherReadsNorUploads() {
        launch(auto = true)
        send(FIRST)
        composeRule.runOnUiThread {
            val sink = port.streams.last()
            sink.onHeaders(HTTP_FORBIDDEN, mapOf("Content-Type" to "application/json"))
            sink.onData("""{"code":10004,"msg":"","data":{"consent_type":"ai_third_party"},"trace_id":"trace-consent"}""")
            sink.onEnd()
        }
        settle()
        returnWith(ClipRead.Text(LINK))
        assertEquals("结果没处显示时不读", 0, system.reads)
        assertEquals(0, api.parses.size)
    }

    @Test
    fun aPlatformTurnedOffBeforeTheRetryIsNotUploaded() {
        launch()
        api.reply = OFFLINE
        paste()
        flagsNow = """"clipboard.enabled.taobao":false"""
        clickText(RETRY)
        assertEquals("平台关掉后不再上传", 1, api.parses.size)
        assertTrue("${clipTexts()}", clipTexts().says("暂不支持这个链接或平台") && clipTexts().says(BY_NAME))
    }

    // ---------------------------------------------------------------- 与 AI 的次数、消息互不相干

    @Test
    fun pastingStillWorksAfterTheDailyQuotaIsUsedUp() {
        launch()
        send("帮我找纯牛奶")
        useUpQuota()
        composeRule.onNodeWithTag(AgentTags.INPUT).assertIsNotEnabled()
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsEnabled()
        paste()
        assertEquals(1, api.parses.size)
        assertTrue(clipTexts().says(TITLE))
        assertEquals("没有新的 AI 消息", 1, port.streams.size)
        assertTrue("次数用完的说明还在", allTexts().says("今日次数已用完，明天恢复"))
        composeRule.onNodeWithTag(AgentTags.INPUT).assertIsNotEnabled()
    }

    @Test
    fun pastingStillWorksWhenTheAiIsTemporarilyDown() {
        launch()
        send(FIRST)
        finishAnswer("error-search-fallback")
        assertTrue("前提：AI 暂不可用：${allTexts()}", allTexts().says("AI 暂不可用"))
        composeRule.onNodeWithTag(AgentTags.PASTE).assertIsEnabled()
        paste()
        assertEquals(1, api.parses.size)
        assertTrue(clipTexts().says(TITLE))
    }

    @Test
    fun aScreenReaderHearsEachResultOnce() {
        launch()
        composeRule.runOnUiThread { agent.setScreenReader(true) }
        settle()
        paste()

        fun heard() = announced.count { "你复制的商品" in it && TITLE in it }
        assertEquals("$announced", 1, heard())
        send(FIRST)
        finishAnswer()
        assertEquals("对话继续时不重复：$announced", 1, heard())
        open("Home")
        open(AGENT)
        assertEquals("离开再回来不重复：$announced", 1, heard())
        paste()
        assertEquals("新的结果照常播报：$announced", 2, heard())
    }

    @Test
    fun aScreenReaderHearsTheRetriedResultEvenWhenItIsNotTheLastOne() {
        launch()
        composeRule.runOnUiThread { agent.setScreenReader(true) }
        settle()
        api.reply = OFFLINE
        paste()
        paste()
        assertEquals(2, clips())

        fun failures() = announced.count { "网络不可用" in it }

        fun cards() = announced.count { TITLE in it }
        assertEquals("$announced", 2 to 0, failures() to cards())
        api.reply = card()
        clickText(RETRY)
        assertEquals(3, api.parses.size)
        assertEquals("先出的那一块重试出结果也要播报：$announced", 2 to 1, failures() to cards())
        open("Home")
        open(AGENT)
        assertEquals("离开再回来不重复：$announced", 2 to 1, failures() to cards())
        api.hold()
        clickText(RETRY)
        assertEquals(4, api.parses.size)
        open("Home")
        open(AGENT)
        assertEquals("重试没有结果就取消的不算新结果：$announced", 2 to 1, failures() to cards())
    }

    @Test
    fun theNextAiMessageCarriesNothingFromTheClipboardAndKeepsTimeOrder() {
        launch()
        send(FIRST)
        finishAnswer()
        system.content = ClipRead.Text("$LINK 「$TITLE」")
        paste()
        assertEquals(1, clips())
        send(SECOND)
        val body = port.bodies.last()
        assertTrue(SECOND in body)
        for (word in listOf(LINK, TITLE, "product_key", LINK_ID)) assertFalse("发给 AI 的内容不含 $word", word in body)
        val tops = listOf(FIRST, "你复制的商品", SECOND).map(::topOf)
        assertEquals("按时间先后从上往下排", tops.sorted(), tops)
    }

    // ---------------------------------------------------------------- 断言

    private fun assertUnrecognized() {
        val texts = clipTexts()
        assertTrue("$texts", texts.says("你复制的商品") && texts.says(UNRECOGNIZED) && texts.says(BY_NAME))
        assertFalse("$texts", texts.says("加载中"))
    }

    /** 粘贴 [text]、服务端认不出：【用商品名搜索】带过去的是 [word]。查完回到一段新对话。 */
    private fun assertSearches(
        text: String,
        word: String,
        row: String = NOT_FOUND,
    ) {
        api.reply = rows(row)
        system.content = ClipRead.Text(text)
        paste()
        assertUnrecognized()
        assertOnlySearchByName(word)
        newChat()
    }

    /** 块里只给【用商品名搜索】；点了带过去的是 [word]，空的就是搜索框留空。看完回到本页。 */
    private fun assertOnlySearchByName(word: String) {
        val texts = clipTexts()
        assertTrue("$texts", texts.says(BY_NAME) && !texts.says(SIMILAR))
        if (word.isEmpty()) assertFalse("$texts", texts.says(THIRD_TITLE) || texts.says(KETTLE))
        clickText(BY_NAME)
        assertEquals("Search", topRoute())
        assertEquals("搜索框里的词", word, topParams().string("q").orEmpty())
        composeRule.runOnUiThread { nav.popBackStack() }
        settle()
    }

    private fun assertOffline(lookups: Int) {
        val texts = clipTexts()
        assertEquals(lookups, api.parses.size)
        assertEquals(1, clips())
        assertTrue("$texts", texts.says(THREE) && texts.says("网络不可用") && RETRY in texts)
    }

    private fun assertOneOfThree(lookups: Int) {
        val texts = clipTexts()
        assertEquals(lookups, api.parses.size)
        assertEquals(1, clips())
        assertTrue("$texts", texts.says(THREE) && texts.says(TITLE) && texts.says("2.69"))
    }

    /** 查的过程中 [stop] 让对话不能再显示结果：加载拿掉，迟到的结果不出。 */
    private fun assertPasteDropped(stop: () -> Unit) {
        val reply = api.hold()
        paste()
        assertEquals(1, api.parses.size)
        assertTrue("${clipTexts()}", clipTexts().says("加载中"))
        composeRule.runOnUiThread(stop)
        settle()
        assertNothingShown()
        assertFalse("取消后不再算在途", clipboard.busy.value)
        finish(reply, card())
        assertNothingShown()
        assertEquals("对话恢复后也不会冒出来", 0, blocks().size)
        assertEquals(1, api.parses.size)
    }

    private fun assertRetryDropped(stop: () -> Unit) {
        api.reply = OFFLINE
        paste()
        val reply = api.hold()
        clickText(RETRY)
        assertEquals("重试在途", 2, api.parses.size)
        composeRule.runOnUiThread(stop)
        settle()
        assertOnlyTheOfflineLine()
        assertFalse("取消后不再算在途", clipboard.busy.value)
        finish(reply, card())
        assertOnlyTheOfflineLine()
    }

    /** 重试没成：还是重试前的那一句。 */
    private fun assertOnlyTheOfflineLine() {
        val block = blocks().single()
        assertFalse("没有残留的加载", block.loading)
        assertEquals("网络不可用", block.items.single().text)
    }

    /** 两件里第一件出卡、第二件没查成；点第一件购买，在 [purchase] 回来之前重试：同一位置换上新查到的卡，购买结果不改它。 */
    private fun assertRetriedCardUntouched(purchase: ApiResult) {
        showTwoOfWhichOneFailed()
        val open = buyFirst()
        assertEquals(1, opens().size)
        api.reply = rows(cardRow(price = "3190"), cardRow(price = "4190").replace(LINK_ID, OTHER_LINK_ID).replace(TITLE, OTHER_TITLE))
        clickText(RETRY)
        val shown = clipTexts()
        assertTrue("$shown", shown.says("31.9") && shown.says("41.9") && shown.says(OTHER_TITLE))
        finish(open, purchase)
        assertEquals(shown, clipTexts())
        assertEquals("两张卡都还能买", 2, composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY).fetchSemanticsNodes().size)
        assertNoPurchaseLeft()
        assertEquals("不去登录", null, topRoute())
        assertEquals(1, opens().size)
    }

    /** 没有外跳，也没有购买留下的加载、确认框、授权半屏、超时条或轻提示。 */
    private fun assertNoPurchaseLeft() {
        assertEquals("不外跳", null, started())
        assertEquals("没有弹层", 0, composeRule.onAllNodes(isDialog()).fetchSemanticsNodes().size)
        for (tag in listOf(TradeTags.TIMEOUT, TradeTags.TOAST)) assertEquals(tag, 0, tagged(tag))
    }

    private fun assertNoRebate() {
        val texts = clipTexts()
        assertTrue("$texts", texts.says(NO_REBATE) && texts.says(SIMILAR))
        assertFalse("不出商品卡：$texts", texts.any { "29.9" in it || ZERO.containsMatchIn(it) })
    }

    private fun assertPlatformUnsupported() {
        val texts = clipTexts()
        assertTrue("$texts", texts.says("淘宝暂不支持返利"))
        assertFalse("$texts", texts.says("2.69"))
        assertEquals("这一句不带按钮", 0, composeRule.onAllNodes(hasClickAction() and IN_CLIP).fetchSemanticsNodes().size)
    }

    private fun assertNothingShown() {
        assertEquals("没有结果块，也没有残留的加载", 0, clips())
        val texts = allTexts()
        assertFalse("$texts", texts.says(TITLE))
        assertNoSheet()
    }

    /** 对话页里的结果不另弹半屏。 */
    private fun assertNoSheet() {
        assertEquals(0, composeRule.onAllNodesWithTag(ClipboardScreens.CARD_LIST, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    // ---------------------------------------------------------------- 操作

    private fun pasteNode(): SemanticsNode = composeRule.onNodeWithTag(AgentTags.PASTE).fetchSemanticsNode()

    private fun paste() {
        composeRule.onNodeWithTag(AgentTags.PASTE).performClick()
        settle()
    }

    /** 界面还没来得及更新时连点两下。 */
    private fun tapTwice(node: SemanticsNode) {
        val action = checkNotNull(node.config[SemanticsActions.OnClick].action)
        composeRule.runOnUiThread {
            action()
            action()
        }
        settle()
    }

    private fun clickable(text: String) = composeRule.onNode(hasClickAction() and textMatcher(text) and IN_CLIP)

    private fun clickText(
        text: String,
        substring: Boolean = false,
    ) {
        val node = composeRule.onAllNodes(textMatcher(text, substring = substring) and IN_CLIP, useUnmergedTree = true)[0]
        runCatching { node.performScrollTo() }
        node.performClick()
        settle()
    }

    /** 一次粘贴两件：第一件出卡，第二件没查成，带【重试】。 */
    private fun showTwoOfWhichOneFailed() {
        launch()
        system.content = ClipRead.Text("$LINK\n$OTHER_LINK")
        api.reply = rows(cardRow(), """{"hit":{"platform":"taobao","kind":"url","raw":"$OTHER_LINK"},"error_code":59999}""")
        paste()
        assertTrue("${clipTexts()}", clipTexts().says("29.9") && RETRY in clipTexts())
        val buys = composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY).fetchSemanticsNodes()
        assertEquals("只有出卡的那件能买", 1, buys.size)
    }

    /** 点结果块里第一张卡的购买；应答由测试给。 */
    private fun buyFirst(): CompletableDeferred<ApiResult> {
        val open = api.hold()
        composeRule.onAllNodes(hasClickAction() and IN_CLIP and BUY)[0].performClick()
        settle()
        return open
    }

    private fun send(text: String) {
        composeRule.runOnUiThread {
            val c = checkNotNull(agent.controller.value)
            check(c.send(c.snapshot.value.page, text)) { "没有受理：${c.currentPhase}" }
        }
        settle()
    }

    private fun newChat() {
        composeRule.onNodeWithTag(AgentTags.NEW_CHAT).performClick()
        settle()
    }

    private fun finishAnswer(fixture: String = "normal-page-guide") {
        composeRule.runOnUiThread {
            val sink = port.streams.last()
            sink.onHeaders(HTTP_OK, mapOf("Content-Type" to "text/event-stream"))
            fixtureLines(fixture).forEach { sink.onData(AgentSse.sseTextOfNdjsonLine(it)) }
            sink.onEnd()
        }
        settle()
    }

    private fun useUpQuota() {
        composeRule.runOnUiThread {
            val sink = port.streams.last()
            sink.onHeaders(HTTP_LIMITED, mapOf("Content-Type" to "application/json"))
            sink.onData("""{"code":30502,"msg":"","data":{},"trace_id":"trace-quota"}""")
            sink.onEnd()
        }
        settle()
    }

    private fun finish(
        reply: CompletableDeferred<ApiResult>,
        result: ApiResult,
    ) {
        composeRule.runOnUiThread { reply.complete(result) }
        settle()
    }

    private fun switchAccount() {
        composeRule.runOnUiThread {
            tokens.clear()
            routing.updateSession(SessionState.GUEST, resumePending = false)
            tokens.save("access-b", "refresh-b", "full", "user-b")
            routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
            clipboard.onSessionStored()
        }
        settle()
    }

    private fun signOut() {
        composeRule.runOnUiThread {
            tokens.clear()
            routing.updateSession(SessionState.GUEST, resumePending = false)
        }
        settle()
    }

    private fun signIn(account: String) {
        composeRule.runOnUiThread {
            tokens.save("access-2", "refresh-2", "full", account)
            routing.updateSession(SessionState.PHONE_BOUND, resumePending = false)
            clipboard.onSessionStored()
        }
        settle()
    }

    /** 取更早的消息（[Port.history] 的下一页）。 */
    private fun loadEarlier() {
        val c = checkNotNull(agent.controller.value)
        check(c.snapshot.value.hasEarlier) { "没有更早的消息可取" }
        c.loadEarlier(c.snapshot.value.page)
    }

    private fun foreground() {
        composeRule.runOnUiThread {
            agent.onForeground(true)
            clipboard.onForeground(cold = false, hasFocus = false)
            clipboard.onWindowFocus(true)
        }
        settle()
    }

    /** 去别的 App 复制了 [content] 再回来。 */
    private fun returnWith(content: ClipRead) {
        composeRule.runOnUiThread {
            clipboard.onWindowFocus(false)
            clipboard.onBackground()
            agent.onForeground(false)
        }
        settle()
        system.content = content
        now += RETURN_MS
        foreground()
    }

    private fun open(route: String) {
        composeRule.runOnUiThread { routing.router.open(RouteRequest(route, JsonObject(emptyMap()), RouteSource.IN_APP)) }
        settle()
    }

    private fun settle() {
        repeat(ROUNDS) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()
        }
    }

    // ---------------------------------------------------------------- 读页面

    private fun opens(): List<ApiCall> = api.calls.filter { it.operationId == TradeOperations.OPEN_LINK }

    /** 交给系统打开的地址；没有外跳为 null。 */
    private fun started(): String? = shadowOf(context as Application).nextStartedActivity?.dataString

    private fun tagged(tag: String): Int = composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun clips(): Int = composeRule.onAllNodesWithTag(AgentTags.CLIP, useUnmergedTree = true).fetchSemanticsNodes().size

    /** 此刻这段对话里的结果块（对话暂时不显示时也在）。 */
    private fun blocks(): List<AgentClipView> =
        checkNotNull(agent.controller.value)
            .snapshot.value.clips

    /** 好友邀请确认条的个数。 */
    private fun invites(): Int =
        composeRule.onAllNodesWithTag(ClipboardScreens.INVITE_CONFIRM, useUnmergedTree = true).fetchSemanticsNodes().size

    /** 首页的邀请提示条个数（与本页的确认条同一句话、不同位置）。 */
    private fun homeInvites(): Int = if (clipboard.prompt.value?.inviteCode == null) 0 else 1

    private fun inviteButton(label: String) =
        composeRule.onNode(
            hasClickAction() and hasAnyAncestor(hasTestTag(ClipboardScreens.INVITE_CONFIRM)) and
                (textMatcher(label, substring = true) or hasContentDescription(label, substring = true)),
        )

    private fun closeInvite() {
        inviteButton("关闭").performClick()
        settle()
    }

    private fun goneTexts(): List<String> = texts(hasAnyAncestor(hasTestTag(AgentTags.GONE)))

    /** 粘贴出卡、点购买、答已下架。 */
    private fun refusePasted() {
        launch()
        paste()
        finish(buyFirst(), failure(30141))
        assertEquals(1, tagged(AgentTags.GONE))
    }

    private fun clipTexts(): List<String> = texts(hasTestTag(AgentTags.CLIP) or IN_CLIP)

    private fun allTexts(): List<String> = texts(SemanticsMatcher("任意节点") { true })

    private fun texts(matcher: SemanticsMatcher): List<String> =
        composeRule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
            val config = node.config
            config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
                listOfNotNull(
                    config.getOrNull(SemanticsProperties.EditableText)?.text,
                    config.getOrNull(SemanticsProperties.StateDescription),
                )
        }

    private fun topOf(text: String): Float =
        composeRule
            .onAllNodes(textMatcher(text, substring = true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .first()
            .boundsInRoot.top

    private fun inputText(): String =
        composeRule
            .onNodeWithTag(AgentTags.INPUT)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.EditableText)
            ?.text
            .orEmpty()

    private fun top(): RouteDestination? =
        nav.currentBackStackEntry?.takeIf { it.destination.hasRoute(RouteDestination::class) }?.toRoute<RouteDestination>()

    private fun topRoute(): String? = top()?.name

    private fun topParams(): JsonObject = json(checkNotNull(top()).paramsJson)

    // ---------------------------------------------------------------- 装配

    /** [guest]：未登录；[auto]：用户的「自动识别」开关；[flags]：远程 features.flags 的内容；[platformStatus]：淘宝的平台状态。 */
    @Suppress("LongMethod") // 与 AppModule 同一套接线逐项组装
    private fun launch(
        auto: Boolean = false,
        flags: String = "",
        platformStatus: String = "on",
        guest: Boolean = false,
    ) {
        flagsNow = flags

        fun configNow() =
            """{"clipboard":{"consent_version":"1"},"features":{"flags":{$flagsNow},"platform_status":""" +
                """{"taobao":"$platformStatus","jd":"on","pdd":"on"},"search_status":{"taobao":"on"}}}"""
        val config = configNow()
        val store =
            ConfigStore(
                readFile = { null },
                writeFile = {},
                fetcher = { _, done -> done(ConfigReply(ConfigReply.OK, config, null)) },
                clock = { now },
                bundled = config,
            )
        val gate = PrivacyGate(Consented(), clock = { now }, bundledPolicyVersion = "3")
        gate.retryScheduler = RetryScheduler { _, _ -> }
        privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { now }).also { it.coldStart() }
        tokens = if (guest) MemorySessionTokens() else MemorySessionTokens("access-a", "refresh-a", "full", "user-a")
        routing =
            AppRouting(
                context,
                EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
                clock = { now },
                initialPrivacy = privacy.conclusion,
                privacyHooks =
                    RoutingPrivacyHooks(
                        promptShowing = { privacy.promptShowing },
                        credentialsReadable = { privacy.credentialAccess.readable() },
                    ),
                initialUpdate = UpdateCheck.OK,
            )
        privacy.onConclusionChanged { routing.privacy.value = it }
        client = client()
        val importPreferences = regressionImportPreferences(context, { now }, auto)
        composeRule.runOnUiThread {
            routing.updateSession(if (guest) SessionState.GUEST else SessionState.PHONE_BOUND, resumePending = false)
            clipboard =
                AppClipboard(
                    system = system,
                    api = api,
                    routing = routing,
                    privacy = { privacy.conclusion },
                    promptShowing = { privacy.promptShowing },
                    configData = { json(configNow()) },
                    prefs = ClipboardPreferences(disk, SampleCipher),
                    importPreferences = importPreferences,
                    sessionEpoch = { tokens.loginEpoch },
                    sessionAccount = { client.activeUserId() },
                    clock = { now },
                    randomSalt = { SAMPLE_SALT.copyOf() },
                    pendingInvite = pendingInvite,
                )
            clipboard.connect(privacy, routing, cleaners = null)
            val trade = trade(store)
            clipboard.connectPurchaseStatus(trade, store)
            agent = agent(trade, config)
            agent.connectClipboard(clipboard)
            gate.withdrawalCleanup = { cleaners().cleanAll() }
        }
        composeRule.setContent {
            nav = rememberNavController()
            CompositionLocalProvider(LocalCouliAnnouncer provides CouliAnnouncer { announced += it }) {
                CouliTheme {
                    AppShell(
                        routing = routing,
                        privacy = privacy,
                        homeContent = {},
                        navController = nav,
                        clipboard = clipboard,
                        agent = agent,
                    )
                }
            }
        }
        settle()
        // 冷启动那一轮在首页、剪贴板为空；之后的次数都从本页算起
        foreground()
        open(AGENT)
        system.content = ClipRead.Text(LINK)
        system.reads = 0
        api.calls.clear()
    }

    private fun client(): ApiClient =
        ApiClient(
            identity = ClientIdentity(appId = "couli", platform = "android", appVersion = "1.0.0", build = "1", channel = "official"),
            baseUrl = { "http://127.0.0.1:9/" },
            context = {
                NetworkContext(
                    if (privacy.conclusion == PrivacyState.CONSENTED) PrivacyRaw.FULL else PrivacyRaw.BASIC,
                    environmentSettled = true,
                    credentialsReadable = !privacy.credentialAccess.cleanupPending,
                    UpdateRaw.SUPPORTED,
                )
            },
            device = Device,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { now },
            inFlight = inFlight,
            sleeper = {},
        )

    private fun trade(store: ConfigStore): AppTrade =
        AppTrade(
            api = api,
            store = store,
            routing = routing,
            tracker = Provider { tracker },
            baichuan = UnavailableBaichuan(),
            webCode = UnavailableWebCodeAuthorizer,
            ports = AndroidJumpPorts(context, writer = clipboard.writer),
            sessionAccount = { client.activeUserId() },
        ).also { it.onSensitiveOverlay = clipboard::onSensitiveOverlay }

    /** 事件只记在内存里，不上传。 */
    private val tracker =
        TrackerQueue(
            readFile = { null },
            writeFile = {},
            sink = { _: List<String> -> false },
            privacy = PrivacyStateRaw.CONSENTED,
            userId = { null },
            deviceId = Device.deviceId,
            platform = ClientPlatformRaw.ANDROID,
            appVersion = "1.0.0",
            sessionId = "session-test",
            clock = { now },
            canUpload = { false },
        )

    private fun agent(
        trade: AppTrade,
        config: String,
    ): AppAgent =
        AppAgent(
            client = client,
            tokens = tokens,
            routing = routing,
            privacy = privacy,
            port = { port },
            envKey = { "test" },
            configData = { json(config) },
            mask = MutableStateFlow(false),
            track = {},
            serverForced = {},
            trade = trade,
            clock = { now },
            timer = AgentTimer { _, _ -> {} },
        ).also { it.connect() }

    private fun cleaners(): CredentialCleanerRegistry =
        CredentialCleanerRegistry().apply {
            register("in_flight_calls") { inFlight.onPrivacyRevoked() }
            register(AppAgent.AGENT_CONTROLLER_CLEANER) { agent.onConsentWithdrawing() }
            register(CredentialCleanerRegistry.TOKENS) { tokens.clear() }
            register(CredentialCleanerRegistry.DEVICE_ID) {}
            register(CredentialCleanerRegistry.INSTALL_SECRET) {}
        }

    // ---------------------------------------------------------------- 替身

    private class Consented : PrivacyStore {
        override var decisionRaw: String = "consented"
        override var consentedVersion: String? = "3"
        override var consentedAtMillis: Long? = 0L
        override var basicMode: Boolean = false
        override var withdrawalCleanupPending: Boolean = false
    }

    private object Device : DeviceCredentials {
        override val deviceId: String = "device-fixture-ABC123"
        override val installSecret: String = "install-fixture"
    }

    /** 剪贴板记录的本机存储；[full] 时写不进去。 */
    private class Disk(
        private val real: SharedPreferences,
    ) : SharedPreferences by real {
        var full = false

        override fun edit(): SharedPreferences.Editor {
            val editor = real.edit()
            return object : SharedPreferences.Editor by editor {
                override fun putString(
                    key: String?,
                    value: String?,
                ): SharedPreferences.Editor = apply { editor.putString(key, value) }

                override fun remove(key: String?): SharedPreferences.Editor = apply { editor.remove(key) }

                override fun commit(): Boolean = !full && editor.commit()
            }
        }
    }

    private class Board : SystemClipboard {
        var content: ClipRead = ClipRead.Unavailable
        var reads = 0
        var writes = 0

        /** 读的这一刻发生的事。 */
        var onRead: () -> Unit = {}

        override fun read(): ClipRead {
            reads += 1
            onRead()
            return content
        }

        override fun write(
            text: String,
            label: String,
        ): Boolean {
            writes += 1
            return true
        }
    }

    /** 接口端口：记下每次请求；[hold] 之后的那一次等测试给结果，其余立即回 [reply]。已取消的请求不替产品丢结果。 */
    private inner class Api : PageApi {
        val calls = mutableListOf<ApiCall>()
        val parses get() = calls.filter { it.operationId == "parseInput" }
        var reply: ApiResult = card()
        private val held = ArrayDeque<CompletableDeferred<ApiResult>>()

        fun hold(): CompletableDeferred<ApiResult> = CompletableDeferred<ApiResult>().also { held += it }

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            // 下单须知都看过了
            if (call.operationId == TradeOperations.GET_TIPS) return TIPS_READ
            return held.removeFirstOrNull()?.await() ?: reply
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = inFlight.epochs()
    }

    private class Port : AgentContractPort {
        val streams = mutableListOf<AgentStreamSink>()
        val bodies = mutableListOf<String>()

        /** 已有会话的历史，一页一页给；空的时候是还没有会话的新对话。 */
        val history = ArrayDeque<JsonObject>()

        override suspend fun createSession(call: AgentCall): AgentHttpResult =
            ok("session" to JsonObject(mapOf("id" to JsonPrimitive("s-1"))))

        override suspend fun currentSession(call: AgentCall): AgentHttpResult =
            ok("session" to if (history.isEmpty()) JsonNull else JsonObject(mapOf("id" to JsonPrimitive("s-1"))))

        override fun sendMessage(
            sessionId: String,
            body: String,
            call: AgentCall,
            sink: AgentStreamSink,
        ): AgentStreamHandle {
            streams += sink
            bodies += body
            return object : AgentStreamHandle {
                override fun cancel() = Unit
            }
        }

        override suspend fun cancelRun(
            runId: String,
            call: AgentCall,
        ): AgentHttpResult = ok()

        override fun cancelOwned(identityKey: Any) = Unit

        override suspend fun listMessages(
            sessionId: String,
            cursor: String?,
            limit: Int,
            call: AgentCall,
            autoRetry: Boolean,
        ): AgentHttpResult = ok(*(history.removeFirstOrNull() ?: historyPage()).toList().toTypedArray())

        override suspend fun setFeedback(
            messageId: String,
            value: String,
            call: AgentCall,
        ): AgentHttpResult = AgentHttpResult.notSentResult()

        override suspend fun report(
            messageId: String,
            reason: String,
            call: AgentCall,
        ): AgentHttpResult = AgentHttpResult.notSentResult()

        private fun ok(vararg data: Pair<String, kotlinx.serialization.json.JsonElement>) =
            AgentHttpResult(true, HTTP_OK, 0, "ok", JsonObject(data.toMap()), "trace", null)
    }

    private companion object {
        const val AGENT = "AgentChat"
        const val ROUNDS = 4
        const val RETURN_MS = 60_000L
        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 24 * HOUR_MS
        const val HTTP_OK = 200
        const val HTTP_LIMITED = 429
        const val HTTP_FORBIDDEN = 403

        const val LINK = "https://e.tb.cn/h.AbCdEf?tk=Xy12"
        const val OTHER_LINK = "https://e.tb.cn/h.GhIjKl?tk=Zw34"
        const val PDD = "https://p.pinduoduo.com/AbC123"
        const val OTHER_PDD = "https://p.pinduoduo.com/AbC124"
        const val LINK_ID = "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a70"
        const val OTHER_LINK_ID = "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a71"
        const val NEW_LINK_ID = "0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a72"
        const val JUMP = "demo-app://item"
        const val TITLE = "儿童保温杯"
        const val OTHER_TITLE = "降噪耳机"
        const val THIRD_LINK = "https://e.tb.cn/h.MnOpQr?tk=Uv56"
        const val THIRD_TITLE = "折叠雨伞"
        const val JD = "https://u.jd.com/AbC123"
        const val OTHER_JD = "https://u.jd.com/AbC124"
        const val JD_OFF = """"clipboard.enabled.jd":false"""
        const val UNSUPPORTED_LINK = "https://shop.example.com/item/1"
        const val KETTLE = "电热水壶"

        /** 同一个链接占满一次能发的三条，第四条是另一件、写着名字。 */
        const val ONE_LINK_AND_ONE_NOT_SENT = "$LINK\n$LINK\n$LINK\n$THIRD_LINK 「$THIRD_TITLE」"
        const val NOT_FOUND = """{"error_code":30132}"""
        const val HIT_NOT_FOUND = """{"hit":{"platform":"taobao","kind":"url","raw":"$LINK"},"error_code":30132}"""
        const val THREE_LINKS = "$LINK\n$OTHER_LINK\n$THIRD_LINK"
        const val REPEATED_LINKS = "$LINK 「$TITLE」\n$LINK 「$TITLE」\n$OTHER_LINK 「$OTHER_TITLE」\n$THIRD_LINK 「$THIRD_TITLE」"
        const val THREE = "你复制的 3 件商品"
        const val PRIVATE = "今天下午三点在楼下见面"
        const val READ_AT = "2026-12-01T10:00:00+08:00"
        const val INVITE = "邀请码 K7M2QX"
        const val OTHER_INVITE = "邀请码 P8N4RW"
        const val FIRST = "帮我找纯牛奶"
        const val SECOND = "再便宜一点的"

        const val UNRECOGNIZED = "这个链接或口令暂时识别不了"
        const val NOT_SUPPORTED = "暂不支持这个链接或平台"
        const val NO_REBATE = "这件商品暂无返利"
        const val BY_NAME = "用商品名搜索"
        const val SIMILAR = "搜相似商品"
        const val RETRY = "重试"
        const val ENDED = "这个对话已结束"

        /** 写成 0 元的金额（¥0、¥0.00；不含 ¥0.5）。 */
        val ZERO = Regex("¥\\s*0(\\.0+)?(?![.0-9])")
        val IN_CLIP = hasAnyAncestor(hasTestTag(AgentTags.CLIP))
        val BUY = textMatcher("购买", substring = true) or hasContentDescription("购买", substring = true)
        val OFFLINE = ApiResult.TransportFailure("disconnect", null, null, false)
        val TIPS_READ =
            ApiResult.Success(
                json("""{"jump_tip":{"taobao":"$READ_AT","jd":"$READ_AT","pdd":"$READ_AT"}}"""),
                "trace-tips",
                null,
            )

        fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

        fun List<String>.says(words: String): Boolean = any { words in it }

        fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.content

        fun rows(vararg rows: String): ApiResult =
            ApiResult.Success(json("""{"results":[${rows.joinToString(",")}]}"""), "trace-paste", null)

        /** 一页没有消息的历史；[next]：还有更早的；[expired]：会话已过期，只能看。 */
        fun historyPage(
            next: String? = null,
            expired: Boolean = false,
        ): JsonObject =
            JsonObject(
                mapOf(
                    "items" to JsonArray(emptyList()),
                    "next_cursor" to (next?.let(::JsonPrimitive) ?: JsonNull),
                    "expired" to JsonPrimitive(expired),
                ),
            )

        /** 购买接口的回答：价格和返利都变了，换了新链接，可以去平台 App 了。[priceChanged]：变得多，要用户先确认。 */
        fun opened(priceChanged: Boolean = true): ApiResult =
            ApiResult.Success(
                json(
                    """{"attempt_id":"0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5b01","price_changed":$priceChanged,"new_final_price_fen":1990,""" +
                        """"jump":{"primary":{"type":"scheme","value":"$JUMP"},"fallbacks":[],"expire_at":"2099-01-01T00:00:00+08:00"},""" +
                        """"new_link_id":"0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5b02","requote_failed":false,"new_rebate_min_fen":123,""" +
                        """"new_rebate_max_fen":123,"no_rebate_cause":null,"quoted_at":"2026-12-31T10:00:30+08:00"}""",
                ),
                "trace-open",
                null,
            )

        fun failure(
            code: Int,
            disableMillis: Long? = null,
        ): ApiResult {
            val kind = if (disableMillis == null) ErrorEffectKind.GENERIC_ERROR else ErrorEffectKind.DISABLE_WITH_TOAST
            val effect = ErrorEffect(code, kind, ReplayMode.NONE, false, disableMillis = disableMillis)
            return ApiResult.Failure(code, "", JsonObject(emptyMap()), "trace-abc123", effect, null)
        }

        fun card(
            basis: String = "normal",
            rebate: String? = "269",
            price: String = "2990",
            availability: String = "ok",
        ): ApiResult = rows(cardRow(basis, rebate, price, availability))

        /** [rebate] 为 null 表示响应里没有返利金额字段。 */
        fun cardRow(
            basis: String = "normal",
            rebate: String? = "269",
            price: String = "2990",
            availability: String = "ok",
        ): String {
            val cta = if (rebate == "269") "btn.buy.rebate" else "btn.buy"
            val amount = rebate?.let { """"rebate_min_fen":$it,"rebate_max_fen":$it,""" }.orEmpty()
            return """{"hit":{"platform":"taobao","kind":"url","raw":"$LINK"},"card":{"product_key":"tb:1","item_ref":"v1.ref.sig",""" +
                """"platform":"taobao","title":"$TITLE","price_fen":$price,"coupon_fen":0,"final_price_fen":$price,$amount""" +
                """"rebate_basis":"$basis","link_id":"$LINK_ID","availability":"$availability","cta":{"text_key":"$cta"}}}"""
        }

        private val root: File =
            generateSequence(
                File("").absoluteFile,
            ) { it.parentFile }.first { File(it, "contracts/snapshot/contracts/fixtures").isDirectory }

        fun fixtureLines(name: String): List<String> =
            File(root, "contracts/snapshot/contracts/fixtures/agent-streams/$name.ndjson").readLines().filter { it.isNotBlank() }
    }
}
