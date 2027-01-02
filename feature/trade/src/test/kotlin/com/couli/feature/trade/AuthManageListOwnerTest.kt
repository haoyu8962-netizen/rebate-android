package com.couli.feature.trade

import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.PageApi
import com.couli.core.network.SessionIdentity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权管理页的列表只给查它的那一次登录、那个环境看（08 BR-ID-17 细则；会话身份的判定见 SessionIdentity）：
 * - 换了登录或环境：旧的成功、失败都不上屏，为此刻的会话重新查一次；限流期内不查，已有新查询在途不重复查；
 * - 暂时不知道是谁：不用这份结果，停在能重试的「稍后再试」，知道了再查；
 * - 回到前台、刷新、退出登录或切换环境时，眼前的列表是上一次登录的就撤下重新查；回到前台时不知道是谁，也先撤下。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthManageListOwnerTest {
    private val api = FakeTradeApi()
    private var identity = login(1)
    private var epochs = CallEpochs(privacy = 0, environment = 0)
    private val pageApi =
        object : PageApi by api {
            override fun epochs(): CallEpochs = this@AuthManageListOwnerTest.epochs
        }

    private fun login(epoch: Long) = SessionIdentity(known = true, account = MEMBER, loginEpoch = epoch, partition = null)

    private fun unknown() = SessionIdentity.unknown(loginEpoch = 1)

    private val ports = FakePorts()

    /** 最近打开的那一页用的全局占用：退出登录、切换环境时清理的就是它。 */
    private lateinit var shared: AuthConfirmations

    /** 打开一页，列表查询在途。 */
    private fun TestScope.page(): AuthManageController {
        shared = AuthConfirmations(backgroundScope, { identity }, { testScheduler.currentTime })
        val page =
            AuthManageController(
                pageApi,
                TradeJumpExecutor(ports, FakeBaichuan(), { }, { 0L }, { TradeFixtures.NOW }),
                ports,
                FakeWebCode(),
                FakeBaichuan(),
                backgroundScope,
                clock = { testScheduler.currentTime },
                identity = { identity },
                confirmations = shared,
            )
        page.load()
        runCurrent()
        return page
    }

    /** 打开一页，列表已经查到。 */
    private fun TestScope.loaded(list: String = ACTIVE): AuthManageController = page().also { answer(list) }

    private fun lists() = api.calls.filter { it.call.operationId == TradeOperations.LIST_UNION_BINDINGS }

    private fun TestScope.answer(
        list: String,
        query: FakeTradeApi.Pending = lists().last(),
    ) {
        api.succeed(query, list)
        runCurrent()
    }

    private fun TestScope.foreground(page: AuthManageController) {
        page.onForeground()
        runCurrent()
    }

    private fun AuthManageController.taobao() = state.value.rows.firstOrNull { it.platform == "taobao" }

    private fun AuthManageController.assertLoading(what: String) {
        assertEquals("$what：在加载", AuthManageState.PHASE_LOADING, state.value.phase)
        assertEquals("$what：没有旧的行", emptyList<AuthManageRow>(), state.value.rows)
    }

    private fun AuthManageController.assertError(
        key: String,
        what: String,
    ) {
        assertEquals("$what：错误态，能重试", AuthManageState.PHASE_ERROR, state.value.phase)
        assertEquals("$what：说明", key, state.value.errorKey)
    }

    /** 此刻的会话查到「未授权」：上屏，一共查过 [queries] 次。 */
    private fun TestScope.assertCurrentAnswerShown(
        page: AuthManageController,
        queries: Int,
        what: String,
    ) {
        assertEquals("$what：查询次数", queries, lists().size)
        answer(UNBOUND)
        assertEquals("$what：显示此刻会话的结果", AuthManageRow("taobao", authorized = false, blocked = false), page.taobao())
        assertEquals("$what：不再多查", queries, lists().size)
    }

    // ---------------------------------------------------------------- 换了登录、换了环境

    @Test
    fun l01_whateverTheEarlierSignInGetsIsNotShownAndTheListIsQueriedAgain() =
        runTest {
            val answers =
                listOf<Pair<String, FakeTradeApi.Pending.() -> Unit>>(
                    "已授权" to { api.succeed(this, ACTIVE) },
                    "已停用" to { api.succeed(this, BLOCKED) },
                    "服务端错误" to { api.fail(this, 50001) },
                    "没有网络" to { result.complete(ApiResult.TransportFailure("disconnect", null, null, false)) },
                )
            for ((what, answer) in answers) {
                identity = login(1)
                val page = page()
                val before = lists().size
                identity = login(2)
                lists().last().answer()
                runCurrent()
                page.assertLoading(what)
                assertCurrentAnswerShown(page, before + 1, what)
            }
        }

    @Test
    fun l02_aListFromBeforeTheEnvironmentSwitchIsNotShown() =
        runTest {
            val page = page()
            epochs = CallEpochs(privacy = 0, environment = 1)
            answer(ACTIVE)
            page.assertLoading("切了环境")
            assertCurrentAnswerShown(page, 2, "切了环境")
        }

    @Test
    fun l03_aQueryAlreadyOnItsWayIsNotRepeated() =
        runTest {
            val page = page()
            val old = lists().single()
            identity = login(2)
            page.load()
            runCurrent()
            answer(ACTIVE, old)
            page.assertLoading("新查询在途")
            assertCurrentAnswerShown(page, 2, "新查询在途")
        }

    /** 上一次登录的查询被限流：只算那次登录的，换了登录马上查一次、不置灰。 */
    @Test
    fun l04_aRateLimitedEarlierListDoesNotHoldTheNextSignInsQuery() =
        runTest {
            val page = page()
            identity = login(2)
            api.fail(lists().single(), 42901, disableMillis = RETRY_AFTER)
            runCurrent()
            page.assertLoading("上一次登录被限流")
            assertFalse("不置灰", page.state.value.rateLimited)
            assertCurrentAnswerShown(page, 2, "上一次登录被限流")
        }

    /** 上一次登录取授权地址被限流、还没到期：同上。 */
    @Test
    fun l05_aRunningRateLimitDoesNotHoldTheNextSignInsQuery() =
        runTest {
            val page = loaded(UNBOUND)
            page.load()
            page.authorize("taobao")
            runCurrent()
            api.fail(api.last(TradeOperations.GET_UNION_AUTH_URL), 42901, disableMillis = RETRY_AFTER)
            runCurrent()
            identity = login(2)
            answer(ACTIVE)
            page.assertLoading("限流没到期")
            assertFalse("不置灰", page.state.value.rateLimited)
            assertCurrentAnswerShown(page, 3, "限流没到期")
        }

    private fun TestScope.assertHeldUntilRetryAfterEnds(
        page: AuthManageController,
        sent: Int,
    ) {
        page.assertError("error.42901", "限流没到期")
        assertTrue("【重试】置灰", page.state.value.rateLimited)
        page.load()
        advanceTimeBy(RETRY_AFTER - 1)
        runCurrent()
        assertEquals("没到期不查", sent, lists().size)
        advanceTimeBy(2)
        runCurrent()
        assertFalse("到期恢复", page.state.value.rateLimited)
        page.load()
        runCurrent()
        assertCurrentAnswerShown(page, sent + 1, "到期后重试")
    }

    /** 结果到的时候页面不在眼前：先不查，回到前台查一次。 */
    @Test
    fun l06_aHiddenPageQueriesAgainWhenItComesBack() =
        runTest {
            val page = page()
            page.onBackground()
            identity = login(2)
            answer(ACTIVE)
            assertEquals("不在眼前不查", 1, lists().size)
            foreground(page)
            page.assertLoading("回到前台")
            assertCurrentAnswerShown(page, 2, "回到前台")
        }

    // ---------------------------------------------------------------- 暂时不知道是谁

    @Test
    fun l07_aListThatArrivesWhileTheIdentityIsUnknownIsHeld() =
        runTest {
            val page = page()
            identity = unknown()
            answer(ACTIVE)
            page.assertError("error.50001", "不知道是谁")
            assertEquals("不自动再查", 1, lists().size)
            page.load()
            runCurrent()
            answer(ACTIVE)
            page.assertError("error.50001", "重试时仍不知道是谁")
            foreground(page)
            page.assertError("error.50001", "回到前台仍不知道是谁")
            assertEquals("仍不知道：不查", 2, lists().size)
            identity = login(1)
            foreground(page)
            page.assertLoading("知道了")
            assertCurrentAnswerShown(page, 3, "知道了")
        }

    /** 页面不在眼前时换了登录，回来又暂时不知道是谁：不能一直停在加载中。 */
    @Test
    fun l08_comingBackWithAnUnknownIdentityDoesNotLoadForever() =
        runTest {
            val page = page()
            page.onBackground()
            identity = login(2)
            answer(ACTIVE)
            identity = unknown()
            foreground(page)
            page.assertError("error.50001", "回来时不知道是谁")
            identity = login(2)
            page.load()
            runCurrent()
            assertCurrentAnswerShown(page, 2, "重试")
        }

    /** 查的时候不知道是谁、结果到时知道了：这份结果核对不了，重新查。 */
    @Test
    fun l13_aListAskedForWithAnUnknownIdentityIsQueriedAgain() =
        runTest {
            identity = unknown()
            val page = page()
            identity = login(1)
            answer(ACTIVE)
            page.assertLoading("查的时候不知道是谁")
            assertCurrentAnswerShown(page, 2, "查的时候不知道是谁")
        }

    /** 绑定有了结果、但暂时不知道是谁：只请用户稍后再试；知道之后回到前台，查一次。 */
    @Test
    fun l09_aBindingAnsweredWhileTheIdentityIsUnknownIsQueriedLater() =
        runTest {
            val page = loaded(UNBOUND)
            page.authorize("taobao")
            runCurrent()
            api.succeed(api.last(TradeOperations.GET_UNION_AUTH_URL), WEB_CONTEXT)
            runCurrent()
            identity = unknown()
            api.fail(api.last(TradeOperations.BIND_UNION), 30153)
            runCurrent()
            assertEquals(
                "请用户稍后再试",
                "error.50001",
                page.state.value.toast
                    ?.key,
            )
            page.onBackground()
            identity = login(1)
            foreground(page)
            assertEquals("查一次", 2, lists().size)
            answer(BLOCKED)
            assertTrue("显示停用", page.taobao()?.blocked == true)
        }

    // ---------------------------------------------------------------- 眼前的列表是上一次登录的

    @Test
    fun l10_comingBackAfterSigningInAgainReplacesTheOldRows() =
        runTest {
            val page = loaded()
            page.onBackground()
            foreground(page)
            assertEquals("同一次登录回来：不查", 1, lists().size)
            page.onBackground()
            identity = login(2)
            foreground(page)
            page.assertLoading("重新登录回来")
            assertCurrentAnswerShown(page, 2, "重新登录回来")
        }

    @Test
    fun l11_refreshingAfterSigningInAgainReplacesTheOldRows() =
        runTest {
            val page = loaded()
            page.load()
            runCurrent()
            assertTrue("同一次登录刷新：原来的行还在", page.taobao()?.authorized == true)
            answer(ACTIVE)
            identity = login(2)
            page.load()
            runCurrent()
            page.assertLoading("重新登录后刷新")
            assertCurrentAnswerShown(page, 3, "重新登录后刷新")
        }

    /** 拼多多授权是上一次登录发起的：回来不替现在的人说「正在确认授权结果」。 */
    @Test
    fun l12_returningFromPddAfterSigningInAgainDoesNotConfirm() =
        runTest {
            for (signedInAgainWhileQuerying in listOf(false, true)) {
                identity = login(1)
                val page = loaded(UNBOUND)
                val before = lists().size
                page.authorize("pdd")
                runCurrent()
                api.succeed(
                    api.last(TradeOperations.GET_UNION_AUTH_URL),
                    """{"auth_jump":${TradeFixtures.plan("h5" to "https://auth.example.test/p")}}""",
                )
                runCurrent()
                page.onBackground()
                if (signedInAgainWhileQuerying) {
                    foreground(page)
                    assertEquals("同一次登录回来：在确认", setOf("pdd"), page.state.value.confirming)
                    page.onBackground()
                }
                identity = login(2)
                foreground(page)
                assertEquals("重新登录后：不在确认", emptySet<String>(), page.state.value.confirming)
                page.assertLoading("重新登录后")
                assertCurrentAnswerShown(page, before + if (signedInAgainWhileQuerying) 2 else 1, "重新登录后")
            }
        }

    // ---------------------------------------------------------------- 回到前台时不知道是谁

    private fun AuthManageController.assertWithdrawn(what: String) {
        assertEquals("$what：没有旧的行", emptyList<AuthManageRow>(), state.value.rows)
        assertError("error.50001", what)
    }

    /** 分不清眼前的列表是不是此刻这个人的：马上撤下、不查；知道之后只显示新查到的。 */
    @Test
    fun l14_comingBackWithAnUnknownIdentityWithdrawsTheRowsAtOnce() =
        runTest {
            val next = listOf("换了登录" to login(2), "还是原来那次登录" to login(1))
            val recoveries =
                listOf<Pair<String, (AuthManageController) -> Unit>>(
                    "回到前台" to { it.onForeground() },
                    "点【重试】" to { it.load() },
                )
            for ((who, then) in next) {
                for ((how, recover) in recoveries) {
                    val what = "$who，$how"
                    identity = login(1)
                    val page = loaded()
                    val before = lists().size
                    page.onBackground()
                    identity = unknown()
                    foreground(page)
                    page.assertWithdrawn(what)
                    assertEquals("$what：不知道是谁时不查", before, lists().size)
                    identity = then
                    recover(page)
                    runCurrent()
                    page.assertLoading(what)
                    assertCurrentAnswerShown(page, before + 1, what)
                }
            }
        }

    /** 离开之前发出的查询晚到，不管那时知不知道是谁，都不把上一次登录的列表带回来。 */
    @Test
    fun l15_anEarlierQueryDoesNotBringTheWithdrawnRowsBack() =
        runTest {
            for (knownByThen in listOf(false, true)) {
                val what = if (knownByThen) "知道之后才到" else "不知道时就到"
                identity = login(1)
                val page = loaded()
                page.load()
                runCurrent()
                val earlier = lists().last()
                val before = lists().size
                page.onBackground()
                identity = unknown()
                foreground(page)
                page.assertWithdrawn(what)
                if (knownByThen) identity = login(2)
                answer(ACTIVE, earlier)
                assertEquals("$what：旧的行没有回来", emptyList<AuthManageRow>(), page.state.value.rows)
                identity = login(2)
                foreground(page)
                page.assertLoading(what)
                assertCurrentAnswerShown(page, before + 1, what)
            }
        }

    // ---------------------------------------------------------------- 眼前有列表，刷新的结果不能用

    /** 结果不能用时，原来的行当场撤下：页面不在眼前、或不知道是谁而不能马上再查，也一样。 */
    @Test
    fun l16_anUnusableRefreshWithdrawsTheRowsEvenWhenNothingIsQueried() =
        runTest {
            val hidden = loaded()
            hidden.load()
            runCurrent()
            hidden.onBackground()
            identity = login(2)
            answer(ACTIVE)
            hidden.assertLoading("页面不在眼前")
            assertEquals("不在眼前不查", 2, lists().size)

            identity = login(1)
            val unsure = loaded()
            unsure.load()
            runCurrent()
            identity = unknown()
            answer(ACTIVE)
            unsure.assertWithdrawn("不知道是谁")
        }

    /** 查的时候不知道是谁、后来确认没有登录：那份列表不是给他的。 */
    @Test
    fun l17_aListAskedForWithAnUnknownIdentityIsNotAGuestsList() =
        runTest {
            identity = unknown()
            val page = page()
            identity = SessionIdentity(known = true, account = null, loginEpoch = 1, partition = null)
            answer(ACTIVE)
            page.assertLoading("确认没有登录")
            assertEquals("重新查一次", 2, lists().size)
        }

    /** 同一次登录里刷新了两次：只用后发出的那次，先发出的晚到也不上屏。 */
    @Test
    fun l18_onlyTheLatestQueryOfTheSameSignInIsShown() =
        runTest {
            val page = page()
            val earlier = lists().single()
            page.load()
            runCurrent()
            answer(ACTIVE, earlier)
            page.assertLoading("先发出的晚到")
            assertCurrentAnswerShown(page, 2, "先发出的晚到")
            val last = loaded(UNBOUND)
            last.load()
            runCurrent()
            val older = lists().last()
            last.load()
            runCurrent()
            answer(UNBOUND)
            answer(ACTIVE, older)
            assertFalse("后到的旧结果盖不掉新的", last.taobao()?.authorized == true)
        }

    // ---------------------------------------------------------------- 退出登录、切换环境的清理

    @Test
    fun l19_clearingWithdrawsRowsThatAreNoLongerThisSessions() =
        runTest {
            val switches =
                listOf<Pair<String, () -> Unit>>(
                    "重新登录" to { identity = login(2) },
                    "切了环境" to { epochs = CallEpochs(privacy = 0, environment = epochs.environment + 1) },
                )
            for ((what, switch) in switches) {
                for (visible in listOf(true, false)) {
                    val case = "$what，${if (visible) "页面在眼前" else "页面不在眼前"}"
                    identity = login(1)
                    val page = loaded()
                    val before = lists().size
                    if (!visible) page.onBackground()
                    switch()
                    shared.clear()
                    runCurrent()
                    page.assertLoading(case)
                    if (!visible) {
                        assertEquals("$case：先不查", before, lists().size)
                        foreground(page)
                    }
                    assertCurrentAnswerShown(page, before + 1, case)
                }
            }
        }

    /** 列表仍是此刻这次登录、这个环境的：清理不动它，也不多查。 */
    @Test
    fun l20_clearingKeepsRowsThatStillBelongToThisSession() =
        runTest {
            val page = loaded()
            shared.clear()
            runCurrent()
            assertTrue("列表还在", page.taobao()?.authorized == true)
            assertEquals("不多查", 1, lists().size)
        }

    /** 清理时暂时不知道是谁：分不清眼前的列表是不是他的，也先撤下、不查。 */
    @Test
    fun l21_clearingWithAnUnknownIdentityWithdrawsTheRows() =
        runTest {
            val page = loaded()
            identity = unknown()
            shared.clear()
            runCurrent()
            page.assertWithdrawn("清理时不知道是谁")
            assertEquals("不查", 1, lists().size)
        }

    /** 撤下之后，离开前发出的那次查询才收到 42901：结果不用，限流照样算。 */
    @Test
    fun l22_aRateLimitOnAWithdrawnQueryStillHolds() =
        runTest {
            val page = loaded()
            page.load()
            runCurrent()
            page.onBackground()
            identity = unknown()
            foreground(page)
            api.fail(lists().last(), 42901, disableMillis = RETRY_AFTER)
            runCurrent()
            identity = login(1)
            page.onBackground()
            foreground(page)
            assertHeldUntilRetryAfterEnds(page, 2)
        }

    private companion object {
        const val MEMBER = "fixture-member-a"
        const val RETRY_AFTER = 60_000L
        const val ACTIVE = """{"items":[{"platform":"taobao","status":"active"},{"platform":"pdd","status":"active"}]}"""
        const val BLOCKED = """{"items":[{"platform":"taobao","status":"blocked"},{"platform":"pdd","status":"unbound"}]}"""
        const val UNBOUND = """{"items":[{"platform":"taobao","status":"unbound"},{"platform":"pdd","status":"unbound"}]}"""
        const val WEB_CONTEXT = """{"state":"st_01","auth_url":"https://auth.example.test/t","auth_methods":["web_code"]}"""
    }
}
