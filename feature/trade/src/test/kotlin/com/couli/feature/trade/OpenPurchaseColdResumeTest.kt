package com.couli.feature.trade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FU-AND-TB-WEBCODE-B 测试：购买执行器的「确认中」与冷启动恢复槽认领（设计稿 §3.2 OpenPurchaseController ① ②、§6.1「确认中」、§6.4 第 6 步）。
 * - 拿到授权码后 AuthSheet 进入 confirming（文案键 auth.confirming 由界面按 confirming 取；不可关闭）；30104 恢复后再次拉起授权页时回到等待授权
 *   （busy、不是 confirming；D10-3690 口径 (6)）；
 * - [OpenPurchaseController.claimColdAuthResume]：前台、没有在途请求或弹窗、卡片 link_id 或 product_key 与槽位一致才认领；用**待办里的 link_id**
 *   和新幂等键发一次 open，然后照常外跳；同一个槽只能认领一次；认领时删掉购买待办。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenPurchaseColdResumeTest {
    private val api = FakeTradeApi()
    private val ports = FakePorts()
    private val baichuan = FakeBaichuan()
    private val web = FakeWebCode()
    private val env = FakeEnv().also { it.signIn(MEMBER, LOGIN) }

    /** 每生成一个幂等键时调一次（认领之后、发送之前的那一刻）。 */
    private var onKey: () -> Unit = {}
    private val counter = AuthSheetCounter()
    private var keySeq = 0
    private lateinit var pending: MemoryPurchasePending
    private lateinit var resume: ColdAuthResume

    private fun TestScope.controller(
        webCode: WebCodeAuthorizer = web,
        port: PurchasePending? = null,
    ): OpenPurchaseController {
        if (!::pending.isInitialized) pending = MemoryPurchasePending { testScheduler.currentTime }
        if (!::resume.isInitialized) resume = ColdAuthResume { testScheduler.currentTime }
        val executor = TradeJumpExecutor(ports, baichuan, { }, { testScheduler.currentTime }, { TradeFixtures.NOW })
        return OpenPurchaseController(
            api = api,
            executor = executor,
            ports = ports,
            env = env,
            pending = port ?: pending,
            counter = counter,
            tips = JumpTipService(api) { "session" },
            webCode = webCode,
            baichuan = baichuan,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            keyGenerator = {
                onKey()
                keySeq += 1
                "key-$keySeq"
            },
            coldResume = resume,
        )
    }

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun opens() = api.calls.filter { it.call.operationId == TradeOperations.OPEN_LINK }

    private fun binds() = api.calls.filter { it.call.operationId == TradeOperations.BIND_UNION }

    private fun TestScope.answerTips() {
        runCurrent()
        val tips = api.calls.lastOrNull { it.call.operationId == TradeOperations.GET_TIPS && !it.result.isCompleted } ?: return
        api.succeed(tips, """{"jump_tip":{"taobao":"2026-10-01T00:00:00+08:00"},"inviter_before_buy":null}""")
        runCurrent()
    }

    /** 冷启动恢复出来的状态：进程里只有恢复槽与（Router 持久化的）购买待办，页面执行器还没有任何尝试。 */
    private fun TestScope.coldResumeWaiting() {
        pending = MemoryPurchasePending { testScheduler.currentTime }
        resume = ColdAuthResume { testScheduler.currentTime }
        pending.register(authPending("link-old", "tb:c1", "page-dead#1"))
        offer(testScheduler.currentTime + 600_000L)
    }

    /** 为此刻等着的那条授权待办登记一张票。 */
    private fun offer(deadline: Long) = resume.offer(ticket(deadline), checkNotNull(pending.peek()))

    /** 此刻这次登录登记的淘宝授权待办。 */
    private fun authPending(
        link: String,
        product: String,
        owner: String,
    ): JsonObject {
        val params = """{"kind":"auth","link_id":"$link","platform":"taobao","client_owner":"$owner","product_key":"$product"}"""
        return PurchasePendingOwner.stamp(obj(params), env.identity())
    }

    /** 缺省会员的这一次登录登记的票。 */
    private fun ticket(deadline: Long) = ColdAuthResume.Ticket("link-old", "tb:c1", "taobao", deadline, account = MEMBER, login = LOGIN)

    private fun FakeEnv.signIn(
        account: String?,
        login: Long,
    ) {
        member = account
        loggedIn = account != null
        loginEpoch = login
    }

    // ---------------------------------------------------------------- 确认中

    @Test
    fun c01_afterTheCodeArrivesTheAuthSheetIsConfirmingAndCannotBeDismissed() =
        runTest {
            val c = controller()
            env.card = TradeFixtures.card()
            c.buy(env.card!!, null)
            runCurrent()
            api.fail(opens().single(), 30101, """{"auth_url":"https://oauth.taobao.com/a","state":"st_01","auth_methods":["web_code"]}""")
            runCurrent()
            c.authorize()
            runCurrent()
            assertEquals("bindings 已发出、还没结果", 1, binds().size)
            assertEquals(
                "拿到授权码后进入确认中（界面取 auth.confirming）",
                PurchaseDialog.AuthSheet("taobao", busy = true, confirming = true),
                c.state.value.dialog,
            )
            c.dismissDialog()
            assertEquals("确认中不可关闭", PurchaseDialog.AuthSheet("taobao", busy = true, confirming = true), c.state.value.dialog)
            api.succeed(binds().single(), """{"platform":"taobao","status":"active"}""")
            runCurrent()
            assertNull("确认完成：弹层关掉", c.state.value.dialog)
            assertEquals("Bound 后新键 open 一次", 2, opens().size)
        }

    @Test
    fun c02_aCancelledAuthorizationNeverShowsConfirming() =
        runTest {
            web.result = AuthStepResult.Cancelled
            val c = controller()
            env.card = TradeFixtures.card()
            c.buy(env.card!!, null)
            runCurrent()
            api.fail(opens().single(), 30101, """{"auth_url":"https://oauth.taobao.com/a","state":"st_01","auth_methods":["web_code"]}""")
            runCurrent()
            val seen = mutableListOf<PurchaseDialog?>()
            c.authorize()
            seen += c.state.value.dialog
            runCurrent()
            seen += c.state.value.dialog
            assertFalse("取消不进确认中：$seen", seen.any { it is PurchaseDialog.AuthSheet && it.confirming })
            assertEquals(PurchaseDialog.AuthDeclined("taobao", failed = false), c.state.value.dialog)
        }

    /** D10-3690 口径 (6)：30104 恢复后再次拉起授权页时，半屏回到「等待授权」（busy、不是 confirming）；confirming 只在拿到凭证、等 bindings 结果时。 */
    @Test
    fun c10_after30104TheRelaunchedAuthorizationShowsWaitingNotConfirming() =
        runTest {
            lateinit var c: OpenPurchaseController
            val atLaunch = mutableListOf<PurchaseDialog?>()
            val recording =
                object : WebCodeAuthorizer {
                    override val available: Boolean = true

                    override suspend fun authorize(
                        authUrl: String,
                        state: String,
                    ): AuthStepResult {
                        atLaunch += c.state.value.dialog
                        return AuthStepResult.Credential(AuthCredential.WebCode("fixture-web-code"))
                    }
                }
            c = controller(recording)
            env.card = TradeFixtures.card()
            c.buy(env.card!!, null)
            runCurrent()
            api.fail(opens().single(), 30101, """{"auth_url":"https://oauth.taobao.com/a","state":"st_01","auth_methods":["web_code"]}""")
            runCurrent()
            c.authorize()
            runCurrent()
            assertEquals("第一个凭证：确认中", PurchaseDialog.AuthSheet("taobao", busy = true, confirming = true), c.state.value.dialog)
            api.fail(binds().single(), 30104, """{"reason":"method_not_allowed"}""")
            runCurrent()
            assertEquals(
                "30104 已有结果、重新取授权上下文期间：回到等待授权",
                PurchaseDialog.AuthSheet("taobao", busy = true, confirming = false),
                c.state.value.dialog,
            )
            api.succeed(
                api.last(TradeOperations.GET_UNION_AUTH_URL),
                """{"auth_url":"https://oauth.taobao.com/b","state":"st_02","auth_methods":["web_code"]}""",
            )
            runCurrent()
            assertEquals("拉起了两次授权页：$atLaunch", 2, atLaunch.size)
            assertEquals(
                "再次拉起时半屏是等待授权，不是确认中",
                PurchaseDialog.AuthSheet("taobao", busy = true, confirming = false),
                atLaunch[1],
            )
            assertEquals("第二个凭证到了：再进确认中", PurchaseDialog.AuthSheet("taobao", busy = true, confirming = true), c.state.value.dialog)
            api.succeed(binds().last(), """{"platform":"taobao","status":"active"}""")
            runCurrent()
            assertNull("确认完成：弹层关掉", c.state.value.dialog)
            assertEquals("Bound 后新键 open 一次", 2, opens().size)
        }

    // ---------------------------------------------------------------- 认领恢复槽

    @Test
    fun c03_claimOpensThePendingLinkIdWithAFreshKeyClearsThePendingThenJumps() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            // 详情页重取后卡片的 link_id 换新了，product_key 不变
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            env.card = card
            assertTrue("product_key 对上：认领", c.claimColdAuthResume(card))
            runCurrent()
            val open = opens().singleOrNull()
            assertNotNull("发一次 open：${api.ops()}", open)
            assertEquals("open 的是待办里的 link_id（BR-ID-17 同一 link_id）", mapOf("link_id" to "link-old"), open!!.call.pathParams)
            assertEquals("新的幂等键", "key-1", open.call.idempotencyKey)
            assertNull("认领时删掉购买待办", pending.peek())
            assertNull("槽位取走", resume.peek())
            api.succeed(open, TradeFixtures.openResult())
            answerTips()
            assertEquals("然后按 jump 外跳", listOf("scheme:demo-app://item"), ports.launched)
            assertEquals("只 open 一次", 1, opens().size)
        }

    @Test
    fun c04_claimAlsoMatchesByLinkId() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val card = TradeFixtures.card(linkId = "link-old", id = "c9")
            assertTrue("link_id 对上：认领", c.claimColdAuthResume(card))
            runCurrent()
            assertEquals(mapOf("link_id" to "link-old"), opens().single().call.pathParams)
        }

    @Test
    fun c05_aDifferentCardDoesNotClaim() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            assertFalse("link_id、product_key 都不对", c.claimColdAuthResume(TradeFixtures.card(linkId = "link-x", id = "c9")))
            runCurrent()
            assertTrue("不发 open", opens().isEmpty())
            assertNotNull("待办不动", pending.peek())
            assertNotNull("槽位留着", resume.peek())
        }

    @Test
    fun c06_aBackgroundPageDoesNotClaimUntilItIsBackInTheForeground() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            c.onBackground()
            assertFalse("不在前台不认领", c.claimColdAuthResume(card))
            runCurrent()
            assertTrue(opens().isEmpty())
            assertNotNull(resume.peek())
            c.onForeground()
            assertTrue("回到前台再认领", c.claimColdAuthResume(card))
            runCurrent()
            assertEquals(1, opens().size)
        }

    @Test
    fun c07_aBusyPageDoesNotClaim() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val other = TradeFixtures.card(platform = "pdd", linkId = "link-p", id = "p1")
            env.card = other
            c.buy(other, null)
            runCurrent()
            assertFalse("open 在途：不认领", c.claimColdAuthResume(TradeFixtures.card(linkId = "link-new", id = "c1")))
            api.fail(opens().single(), 30103)
            runCurrent()
            assertNotNull("弹窗在：前提", c.state.value.dialog)
            assertFalse("有弹窗：不认领", c.claimColdAuthResume(TradeFixtures.card(linkId = "link-new", id = "c1")))
            assertEquals("只有那次购买的 open", 1, opens().size)
            assertNotNull("槽位留着", resume.peek())
        }

    @Test
    fun c08_aTicketCanBeClaimedOnlyOnceAcrossPages() =
        runTest {
            coldResumeWaiting()
            val first = controller()
            val second = controller()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            assertTrue("第一个页面认领", first.claimColdAuthResume(card))
            assertFalse("第二个页面认领不到", second.claimColdAuthResume(card))
            assertFalse("同一页面也不能再认领", first.claimColdAuthResume(card))
            runCurrent()
            assertEquals("只 open 一次", 1, opens().size)
        }

    @Test
    fun c09_anExpiredTicketIsNotClaimed() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            advanceTimeBy(600_001L)
            assertFalse("过了 deadline 不认领", c.claimColdAuthResume(TradeFixtures.card(linkId = "link-new", id = "c1")))
            runCurrent()
            assertTrue(opens().isEmpty())
        }

    // ---------------------------------------------------------------- 修改 2（评审 r1 F4）：不认领的出口与 spm

    /** 不认领时的共同结果：返回 false 之后不发 open、待办与票都留着。 */
    private fun TestScope.assertNotClaimed(name: String) {
        runCurrent()
        assertTrue("$name：不发 open：${api.ops()}", opens().isEmpty())
        assertNotNull("$name：待办不动", pending.peek())
        assertEquals("$name：票留着", ticket(600_000L), resume.peek())
    }

    @Test
    fun c11_noClaimWhileRateLimitedBy42901() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val other = TradeFixtures.card(platform = "pdd", linkId = "link-p", id = "p1")
            env.card = other
            c.buy(other, null)
            runCurrent()
            api.fail(opens().single(), 42901, disableMillis = 30_000L)
            runCurrent()
            assertTrue("前提：42901 禁用中", c.state.value.rateLimited)
            assertNull("前提：没有弹窗", c.state.value.dialog)
            assertEquals("前提：没有在途请求", PurchasePhase.IDLE, c.state.value.phase)
            api.calls.clear()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            assertFalse("42901 禁用期间不认领", c.claimColdAuthResume(card))
            assertNotClaimed("42901 禁用中")
            advanceTimeBy(30_001L)
            runCurrent()
            assertTrue("禁用结束后照常认领（不认领只因为 42901）", c.claimColdAuthResume(card))
            runCurrent()
            assertEquals(1, opens().size)
        }

    @Test
    fun c12_noClaimWhileThePendingIsHeld() =
        runTest {
            coldResumeWaiting()
            val held = HoldablePending(pending)
            val c = controller(port = held)
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            assertFalse("待办被暂缓（FU-AND-0716 ①）时不认领", c.claimColdAuthResume(card))
            assertEquals("暂缓的待办不删", 0, held.clears)
            assertNotClaimed("待办暂缓")
            held.held = false
            assertTrue("暂缓释放后照常认领（不认领只因为暂缓）", c.claimColdAuthResume(card))
            runCurrent()
            assertEquals(1, opens().size)
        }

    @Test
    fun c13_noClaimForACardThatCannotBeBoughtNow() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            val offShelf = card.with("availability", JsonPrimitive(BuyBlock.OFF_SHELF))
            assertFalse("下架的卡不认领", c.claimColdAuthResume(offShelf))
            assertNotClaimed("下架")
            listOf(BuyBlock.MAINTENANCE, BuyBlock.NOT_LAUNCHED).forEach { status ->
                env.status = status
                assertFalse("平台 $status 不认领", c.claimColdAuthResume(card))
                assertNotClaimed("平台 $status")
                assertNull("平台 $status：认领检查不出提示", c.state.value.toast)
            }
            env.status = "on"
            assertTrue("能买了照常认领（不认领只因为不可购）", c.claimColdAuthResume(card))
            runCurrent()
            assertEquals(1, opens().size)
        }

    @Test
    fun c14_theClaimedOpenCarriesNoSpm() =
        runTest {
            // 自定口径 (5)：认领时去掉 spm，open 请求体里没有 spm
            coldResumeWaiting()
            val c = controller()
            val other = TradeFixtures.card(platform = "pdd", linkId = "link-p", id = "p1")
            env.card = other
            c.buy(other, "detail.buy.1")
            runCurrent()
            val first = opens().single()
            assertEquals("前提：页面点购买时 open 带 spm", JsonPrimitive("detail.buy.1"), obj(first.call.body!!)["spm"])
            api.fail(first, 50001)
            runCurrent()
            assertNull("前提：没有弹窗", c.state.value.dialog)
            assertTrue("认领", c.claimColdAuthResume(TradeFixtures.card(linkId = "link-new", id = "c1")))
            runCurrent()
            val claimed = opens().last()
            assertEquals("认领的 open 打票里的 link_id", mapOf("link_id" to "link-old"), claimed.call.pathParams)
            assertFalse("认领的 open 请求体不带 spm：${claimed.call.body}", obj(claimed.call.body!!).containsKey("spm"))
        }

    // ---------------------------------------------------------------- 票只属于登记它的那一次登录（BR-ID-10、BR-ID-17）

    /** 没有经过游客、直接变成另一次登录（含退出）。 */
    private val otherLogins =
        listOf<Pair<String, FakeEnv.() -> Unit>>(
            "换成别的会员" to { signIn(OTHER, LOGIN + 1) },
            "换成别的会员、世代读成一样" to { signIn(OTHER, LOGIN) },
            "同一个人重新登录" to { signIn(MEMBER, LOGIN + 1) },
            "退出登录" to { signIn(null, LOGIN + 1) },
        )

    private fun TestScope.ticketOfAFormerLoginIsDropped(dropPending: Boolean) {
        for ((name, change) in otherLogins) {
            api.calls.clear()
            env.signIn(MEMBER, LOGIN)
            coldResumeWaiting()
            val c = controller()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            env.card = card
            env.change()
            if (dropPending) pending.clear()
            assertFalse("$name：不认领", c.claimColdAuthResume(card))
            runCurrent()
            assertTrue("$name：没有本人点击就不发 open：${api.ops()}", opens().isEmpty())
            assertNull("$name：票作废", resume.peek())
            env.signIn(MEMBER, LOGIN)
            assertFalse("$name：换回来也不再认领", c.claimColdAuthResume(card))
            runCurrent()
            assertTrue(opens().isEmpty())
            assertTrue("$name：没有外跳：${ports.launched}", ports.launched.isEmpty())
        }
    }

    @Test
    fun c15_aTicketOfAFormerLoginIsDroppedInsteadOfClaimed() = runTest { ticketOfAFormerLoginIsDropped(dropPending = false) }

    /** 换登录时待办已经删掉、票还在：一样不认领。 */
    @Test
    fun c16_aTicketOfAFormerLoginIsDroppedEvenWithoutThePending() = runTest { ticketOfAFormerLoginIsDropped(dropPending = true) }

    /** 现在的人自己点购买照常：用他自己的身份，打他看到的那个 link。 */
    @Test
    fun c17_theNewAccountCanStillBuyByTapping() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            env.card = card
            env.signIn(OTHER, LOGIN + 1)
            c.claimColdAuthResume(card)
            runCurrent()
            assertTrue("自己没点之前不发：${api.ops()}", opens().isEmpty())
            c.buy(card, null)
            runCurrent()
            val call = opens().single().call
            assertEquals(mapOf("link_id" to "link-new"), call.pathParams)
            assertEquals(OTHER, call.expectedAccount)
        }

    /** 身份一时读不出：不认领也不作废；读得出、还是那次登录，照常接着买一次。 */
    @Test
    fun c18_anUnknownIdentityNeitherClaimsNorDropsTheTicket() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            env.card = card
            env.identityKnown = false
            assertFalse("读不出是谁：不认领", c.claimColdAuthResume(card))
            assertNotClaimed("身份读不出")
            env.identityKnown = true
            assertTrue("还是那次登录：认领", c.claimColdAuthResume(card))
            assertFalse("只认领一次", c.claimColdAuthResume(card))
            runCurrent()
            assertEquals("以登记时的会员发", MEMBER, opens().single().call.expectedAccount)
            assertEquals(mapOf("link_id" to "link-old"), opens().single().call.pathParams)
        }

    /** 身份读不出之后再读到的是别人：作废。 */
    @Test
    fun c19_anUnknownIdentityThatTurnsOutToBeSomeoneElseDropsTheTicket() =
        runTest {
            coldResumeWaiting()
            val c = controller()
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            env.card = card
            env.identityKnown = false
            assertFalse(c.claimColdAuthResume(card))
            env.signIn(OTHER, LOGIN + 1)
            env.identityKnown = true
            assertFalse("不认领", c.claimColdAuthResume(card))
            runCurrent()
            assertTrue("不发 open：${api.ops()}", opens().isEmpty())
            assertNull("票作废", resume.peek())
        }

    /** 认领之后、发送之前换了登录：不拿现在这个人的身份去发旧 link（停下，或仍固定为登记时的会员、由网络层核对后拒绝），也不外跳。 */
    @Test
    fun c20_aLoginChangeBetweenClaimingAndSendingNeverSendsAsTheNewAccount() =
        runTest {
            for ((name, change) in otherLogins) {
                api.calls.clear()
                onKey = {}
                env.signIn(MEMBER, LOGIN)
                coldResumeWaiting()
                val c = controller()
                val card = TradeFixtures.card(linkId = "link-new", id = "c1")
                env.card = card
                onKey = { env.change() }
                c.claimColdAuthResume(card)
                runCurrent()
                assertEquals("$name：不以别人或游客的身份发", emptyList<String?>(), opens().map { it.call.expectedAccount } - MEMBER)
                opens().forEach { api.succeed(it, TradeFixtures.openResult()) }
                answerTips()
                assertTrue("$name：不外跳：${ports.launched}", ports.launched.isEmpty())
                assertNull("$name：不留弹层", c.state.value.dialog)
                assertNull("票不再留着", resume.peek())
            }
        }

    // ---------------------------------------------------------------- 同一件商品不重复买（BR-ID-10、BR-ID-17）

    /** 票在、第一次认领时读不出是谁；读得出之后页面上是 [card]。 */
    private fun TestScope.keptTicket(card: JsonObject): OpenPurchaseController {
        api.calls.clear()
        ports.launched.clear()
        coldResumeWaiting()
        val c = controller()
        env.card = card
        env.identityKnown = false
        assertFalse("前提：读不出是谁，不认领", c.claimColdAuthResume(card))
        assertNotNull("前提：票留着", resume.peek())
        env.identityKnown = true
        return c
    }

    private fun TestScope.leaveAndReturn(
        c: OpenPurchaseController,
        card: JsonObject,
    ) {
        c.onBackground()
        c.onForeground()
        c.claimColdAuthResume(card)
        runCurrent()
    }

    /** 票留着的时候用户自己买了同一件商品（link_id 换没换都算）：旧票和它的授权待办作废，回来不再买第二次。 */
    @Test
    fun c21_buyingTheSameProductTakesOverTheTicket() =
        runTest {
            ports.appLaunches = true
            for (card in listOf(TradeFixtures.card(linkId = "link-new", id = "c1"), TradeFixtures.card(linkId = "link-old", id = "c9"))) {
                val c = keptTicket(card)
                c.buy(card, null)
                runCurrent()
                assertNull("旧票作废", resume.peek())
                assertNull("旧的授权待办作废", pending.peek())
                api.succeed(opens().single(), TradeFixtures.openResult())
                answerTips()
                assertEquals("前提：外跳一次", 1, ports.launched.size)
                leaveAndReturn(c, card)
                assertEquals("只有用户点的那一次 open", 1, opens().size)
                answerTips()
                assertEquals("只外跳一次", 1, ports.launched.size)
            }
        }

    /** 用户自己买的那一次没成：也不拿旧票自动再买，等他再点。 */
    @Test
    fun c22_aFailedPurchaseIsNotRetriedWithTheTicket() =
        runTest {
            val failures =
                listOf<Pair<String, TestScope.(OpenPurchaseController) -> Unit>>(
                    "服务端故障" to { api.fail(opens().single(), 50001) },
                    "限流" to {
                        api.fail(opens().single(), 42901, disableMillis = 30_000L)
                        advanceTimeBy(30_001L)
                    },
                    "用户取消加载" to { it.cancelLoading() },
                    "8 秒没有响应" to { advanceTimeBy(8_001L) },
                    "要授权、用户不授权" to {
                        api.fail(opens().single(), 30101, AUTH_CONTEXT)
                        runCurrent()
                        it.dismissDialog()
                        it.dismissDialog()
                    },
                )
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            for ((name, fail) in failures) {
                val c = keptTicket(card)
                c.buy(card, null)
                runCurrent()
                fail(c)
                runCurrent()
                assertNull("$name：前提：没有弹窗", c.state.value.dialog)
                leaveAndReturn(c, card)
                assertEquals("$name：不自动再买", 1, opens().size)
                assertEquals("$name：没有外跳", emptyList<String>(), ports.launched)
            }
        }

    /** 在另一页（如搜索列表）买了同一件商品：停在后面的详情页回到前台也不再买。 */
    @Test
    fun c23_buyingTheSameProductOnAnotherPageTakesOverTheTicket() =
        runTest {
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            val detail = keptTicket(card)
            val list = controller()
            detail.onBackground()
            list.buy(card, null)
            runCurrent()
            api.succeed(opens().single(), TradeFixtures.openResult())
            answerTips()
            leaveAndReturn(detail, card)
            assertEquals("只有用户点的那一次 open", 1, opens().size)
        }

    /** 买的是别的商品：旧票和它的待办都不动，回到原来那件照常接着买一次。 */
    @Test
    fun c24_buyingAnotherProductLeavesTheTicketAlone() =
        runTest {
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            val c = keptTicket(card)
            val waiting = pending.peek()
            val other = TradeFixtures.card(linkId = "link-2", id = "c2")
            env.card = other
            c.buy(other, null)
            runCurrent()
            api.succeed(opens().single(), TradeFixtures.openResult())
            answerTips()
            assertEquals("票不动", ticket(600_000L), resume.peek())
            assertEquals("待办不动", waiting, pending.peek())
            env.card = card
            leaveAndReturn(c, card)
            assertEquals("原来那件接着买", mapOf("link_id" to "link-old"), opens().last().call.pathParams)
            assertEquals(2, opens().size)
        }

    /** 认领时那条授权待办已经没有了、过期了，或换成了别的购买：不认领，换上来的那条也不动。 */
    @Test
    fun c25_aTicketWithoutItsPurchaseIsNotClaimed() =
        runTest {
            val consent = JsonObject(authPending("link-old", "tb:c1", "page-9#consent") + ("kind" to JsonPrimitive("consent")))
            val cases =
                listOf<Pair<String, TestScope.() -> Unit>>(
                    "待办删掉了" to { pending.clear() },
                    "待办过期了、票还没到期" to {
                        offer(testScheduler.currentTime + 900_000L)
                        advanceTimeBy(600_001L)
                    },
                    "换成另一件商品的授权" to { pending.register(authPending("link-2", "tb:c2", "page-9#1")) },
                    "换成等补同意的购买" to { pending.register(consent) },
                )
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            for ((name, change) in cases) {
                api.calls.clear()
                coldResumeWaiting()
                val c = controller()
                env.card = card
                change()
                assertNotNull("$name：前提：票还在", resume.peek())
                val left = pending.peek()
                assertFalse("$name：不认领", c.claimColdAuthResume(card))
                runCurrent()
                assertEquals("$name：不发 open", 0, opens().size)
                assertEquals("$name：现有的待办不动", left, pending.peek())
            }
        }

    /** 用户点的 open 还在途时授权才回来：这一次成功外跳之后，回来不再买第二次。 */
    @Test
    fun c26_aTicketThatArrivesWhileBuyingTheSameProductIsNotUsed() =
        runTest {
            ports.appLaunches = true
            val card = TradeFixtures.card(linkId = "link-new", id = "c1")
            val c = controller()
            env.card = card
            pending.register(authPending("link-old", "tb:c1", "page-dead#1"))
            c.buy(card, null)
            runCurrent()
            offer(600_000L)
            api.succeed(opens().single(), TradeFixtures.openResult())
            answerTips()
            leaveAndReturn(c, card)
            assertEquals("只有用户点的那一次 open", 1, opens().size)
            assertEquals("只外跳一次", 1, ports.launched.size)
        }

    private companion object {
        const val AUTH_CONTEXT = """{"auth_url":"https://oauth.example.test/a","state":"st_01","auth_methods":["web_code"]}"""
        const val MEMBER = "fixture-member-a"
        const val OTHER = "fixture-member-b"
        const val LOGIN = 3L
    }
}
