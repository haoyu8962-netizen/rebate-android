package com.couli.feature.trade

import com.couli.core.network.CallEpochs
import com.couli.feature.trade.AuthManageRig.Companion.ACTIVE
import com.couli.feature.trade.AuthManageRig.Companion.BOUND
import com.couli.feature.trade.AuthManageRig.Companion.RETRY_AFTER
import com.couli.feature.trade.AuthManageRig.Companion.UNBOUND
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权的结果归点【去授权】的那次登录、那个环境（08 BR-ID-17 细则；会话身份的判定见 SessionIdentity）：
 * - u：暂时不知道是谁时，限流（42901）与停用（30153）照样记在点的那次登录名下；已确认换了登录就不记；
 * - d：拼多多授权回来时不知道是谁：不查，知道了再查，仍说「正在确认授权结果」；
 * - e：撤回隐私同意、切换环境之后才到的结果：不提示、不播报、不记，只让出占用。
 */
class AuthManageUnknownIdentityTest {
    /** 一次授权里会被拒绝的两个请求：发到等结果为止，返回这个请求。 */
    private val requests =
        listOf<Pair<String, AuthManageRig.(AuthManageRig.Page) -> FakeTradeApi.Pending>>(
            "提交绑定" to { it.submit() },
            "取授权地址" to {
                it.tap()
                urls().last()
            },
        )

    // ---------------------------------------------------------------- u：限流、停用

    @Test
    fun u01_aRateLimitLearnedWhileTheIdentityIsUnknownStillHolds() =
        runTest {
            for ((what, send) in requests) {
                val rig = AuthManageRig(this)
                val page = rig.page()
                val request = rig.send(page)
                rig.identity = rig.unknown()
                rig.fail(request, 42901)
                assertTrue("$what：不知道是谁也置灰", page.state.rateLimited)
                rig.identity = rig.login(1)
                page.assertCannotStart("$what：知道是原来那次登录")
                rig.advance(RETRY_AFTER - 1)
                assertTrue("$what：没到期仍置灰", page.state.rateLimited)
                page.assertCannotStart("$what：没到期")
                rig.advance(1)
                assertFalse("$what：到期恢复", page.state.rateLimited)
                page.assertCanStart("$what：到期")
            }
        }

    /** 更早发出的列表查询盖不掉停用；之后发出的说了算。 */
    @Test
    fun u02_aStopLearnedWhileTheIdentityIsUnknownOutlivesAnEarlierList() =
        runTest {
            for ((what, send) in requests) {
                val rig = AuthManageRig(this)
                val page = rig.page()
                val request = rig.send(page)
                page.load()
                val earlier = rig.lists().last()
                rig.identity = rig.unknown()
                rig.fail(request, 30153)
                rig.identity = rig.login(1)
                rig.succeed(earlier, UNBOUND)
                assertTrue("$what：显示停用", page.taobao.blocked)
                assertFalse("$what：拼多多不受影响", page.pdd.blocked)
                page.assertCannotStart("$what：已停用")
                page.load()
                rig.succeed(rig.lists().last(), UNBOUND)
                page.assertCanStart("$what：之后查到未授权")
            }
        }

    @Test
    fun u03_theNextSignInInheritsNeitherTheLimitNorTheStop() =
        runTest {
            for ((what, send) in requests) {
                for (code in listOf(42901, 30153)) {
                    val rig = AuthManageRig(this)
                    val page = rig.page()
                    val request = rig.send(page)
                    rig.identity = rig.login(2)
                    page.load()
                    rig.fail(request, code)
                    rig.succeed(rig.lists().last(), UNBOUND)
                    assertFalse("$what $code：不置灰", page.state.rateLimited)
                    assertFalse("$what $code：不停用", page.taobao.blocked)
                    page.assertSilent("$what $code")
                    page.assertCanStart("$what $code：新登录")
                }
            }
        }

    /** 记的时候不知道是谁，后来知道是另一次登录：也不算到它头上。 */
    @Test
    fun u04_aLimitLearnedWhileUnknownIsNotGivenToTheNextSignIn() =
        runTest {
            for ((what, send) in requests) {
                val rig = AuthManageRig(this)
                val before = rig.page()
                val request = rig.send(before)
                rig.identity = rig.unknown()
                rig.fail(request, 42901)
                before.leave()
                rig.identity = rig.login(2)
                val page = rig.page()
                assertFalse("$what：不置灰", page.state.rateLimited)
                page.assertCanStart("$what：新登录")
            }
        }

    /** 页面没关，回来时已是另一次登录：限流只记在上一次登录名下，新列表能查、按钮能点。 */
    @Test
    fun u06_thePageThatLearnedTheLimitLetsTheNextSignInStart() =
        runTest {
            for ((what, send) in requests) {
                val rig = AuthManageRig(this)
                val page = rig.page()
                val request = rig.send(page)
                rig.identity = rig.unknown()
                rig.fail(request, 42901)
                page.hide()
                rig.identity = rig.login(2)
                page.show()
                assertEquals("$what：为新登录查一次", 2, rig.lists().size)
                rig.succeed(rig.lists().last(), UNBOUND)
                assertFalse("$what：不置灰", page.state.rateLimited)
                page.assertCanStart("$what：新登录")
            }
        }

    /** 页面在眼前、不知道是谁时收到绑定变化：眼前的列表已经过时，撤下、不查；知道之后【重试】或回来查一次。 */
    @Test
    fun u07_aChangeWhileUnknownWithdrawsTheRowsWithoutAQuery() =
        runTest {
            for ((what, recover) in recoveries) {
                val rig = AuthManageRig(this)
                val page = rig.page()
                rig.identity = rig.unknown()
                rig.bindingChanged()
                assertErrorWithRetry(page, what)
                assertEquals("$what：不知道是谁时不查", 1, rig.lists().size)
                rig.identity = rig.login(1)
                page.recover()
                assertEquals("$what：查一次", 2, rig.lists().size)
                rig.succeed(rig.lists().last(), ACTIVE)
                assertTrue("$what：显示新的结果", page.taobao.authorized)
            }
        }

    /** 列表上次没查成或还在查，离开期间绑定变了，回来时不知道是谁：不查；知道之后查一次。 */
    @Test
    fun u08_aChangeWhileAwayWaitsUntilTheIdentityIsKnown() =
        runTest {
            val before =
                listOf<Pair<String, AuthManageRig.() -> Unit>>(
                    "上次没查成" to { fail(lists().last(), 50001) },
                    "还在查" to { },
                )
            for ((case, prepare) in before) {
                for ((how, recover) in recoveries) {
                    val what = "$case，$how"
                    val rig = AuthManageRig(this)
                    val page = rig.open()
                    rig.prepare()
                    page.hide()
                    rig.bindingChanged()
                    rig.identity = rig.unknown()
                    page.show()
                    assertErrorWithRetry(page, what)
                    assertEquals("$what：不知道是谁时不查", 1, rig.lists().size)
                    rig.identity = rig.login(1)
                    page.recover()
                    assertEquals("$what：查一次", 2, rig.lists().size)
                    rig.succeed(rig.lists().last(), ACTIVE)
                    assertTrue("$what：显示新的结果", page.taobao.authorized)
                }
            }
        }

    /** 取授权地址期间不知道是谁：那次授权停下，知道之后回到前台查一次最新状态。 */
    @Test
    fun u09_anAuthorizationStoppedWhileUnknownRefreshesOnTheWayBack() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            page.tap()
            rig.identity = rig.unknown()
            rig.fail(rig.urls().last(), 50001)
            rig.identity = rig.login(1)
            page.hide()
            page.show()
            assertEquals("查一次", 2, rig.lists().size)
            page.hide()
            page.show()
            assertEquals("只补这一次", 2, rig.lists().size)
        }

    /** 不知道是谁时凭证过期：不重新取授权地址、不再拉起授权，知道了也不接着走，由用户再点。 */
    @Test
    fun u05_anExpiredCredentialWhileUnknownGoesNoFurther() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            val request = page.submit()
            rig.identity = rig.unknown()
            rig.fail(request, 30104)
            rig.identity = rig.login(1)
            rig.advance(RETRY_AFTER)
            assertEquals("不重新取授权地址", 1, rig.urls().size)
            assertEquals("不再拉起授权", 1, page.sdk.size)
            assertEquals("不再提交", 1, rig.binds().size)
            page.assertCanStart("用户再点")
        }

    // ---------------------------------------------------------------- d：拼多多授权回来

    private fun assertErrorWithRetry(
        page: AuthManageRig.Page,
        what: String,
    ) {
        assertEquals("$what：能重试的错误态", AuthManageState.PHASE_ERROR, page.state.phase)
        assertEquals("$what：稍后再试", "error.50001", page.state.errorKey)
        assertEquals("$what：没有旧的行", emptyList<AuthManageRow>(), page.state.rows)
    }

    /** 拼多多授权回来的查询在途：两页都发不出第二次；查到之后这一页显示结果、播报一次。 */
    private fun assertConfirmsPddAndThenShowsIt(
        rig: AuthManageRig,
        page: AuthManageRig.Page,
        queries: Int,
        what: String,
    ) {
        assertEquals("$what：查一次", queries, rig.lists().size)
        assertEquals("$what：在确认拼多多", setOf("pdd"), page.state.confirming)
        val query = rig.lists().last()
        val other = rig.page()
        other.assertCannotStart("$what：另一页")
        other.leave()
        rig.succeed(query, ACTIVE)
        assertTrue("$what：拼多多已授权", page.pdd.authorized)
        assertEquals("$what：不再确认", emptySet<String>(), page.state.confirming)
        assertEquals("$what：播报拼多多的结果", "pdd" to true, page.state.returned?.let { it.platform to it.announce })
    }

    private val recoveries =
        listOf<Pair<String, AuthManageRig.Page.() -> Unit>>(
            "再回到前台" to {
                hide()
                show()
            },
            "点【重试】" to { load() },
        )

    @Test
    fun d01_returningFromPddWhileUnknownConfirmsOnceTheIdentityIsKnown() =
        runTest {
            for ((what, recover) in recoveries) {
                val rig = AuthManageRig(this)
                val page = rig.page()
                page.jumpToPdd()
                rig.identity = rig.unknown()
                page.show()
                assertEquals("$what：不知道是谁时不查", 1, rig.lists().size)
                assertErrorWithRetry(page, what)
                rig.identity = rig.login(1)
                page.recover()
                assertConfirmsPddAndThenShowsIt(rig, page, 2, what)
            }
        }

    /** 查询途中才变得不知道是谁，或不知道时点过【重试】：那份结果不用，知道了再查，仍是刚从拼多多回来。 */
    @Test
    fun d02_anUnusableAnswerDoesNotForgetWhereTheUserCameFrom() =
        runTest {
            val cases =
                listOf<Pair<String, AuthManageRig.(AuthManageRig.Page) -> Unit>>(
                    "查询途中不知道是谁" to {
                        it.show()
                        identity = unknown()
                        succeed(lists().last(), ACTIVE)
                    },
                    "不知道时点过【重试】" to {
                        identity = unknown()
                        it.show()
                        it.load()
                        if (!lists().last().result.isCompleted) succeed(lists().last(), ACTIVE)
                    },
                )
            for ((what, answerWhileUnknown) in cases) {
                val rig = AuthManageRig(this)
                val page = rig.page()
                page.jumpToPdd()
                rig.answerWhileUnknown(page)
                assertErrorWithRetry(page, what)
                val before = rig.lists().size
                rig.identity = rig.login(1)
                page.hide()
                page.show()
                assertConfirmsPddAndThenShowsIt(rig, page, before + 1, what)
            }
        }

    /** 换了登录、撤回同意、切了环境：都不是刚才那次授权了，只为此刻的会话查一次，不说在确认。 */
    @Test
    fun d03_anotherSignInOrEnvironmentDoesNotConfirmTheOldPddJump() =
        runTest {
            val switches =
                listOf<Pair<String, AuthManageRig.() -> Unit>>(
                    "重新登录" to { identity = login(2) },
                    "切换环境" to { epochs = CallEpochs(privacy = 0, environment = 1) },
                    "撤回隐私同意" to { epochs = CallEpochs(privacy = 1, environment = 0) },
                )
            for ((what, switch) in switches) {
                for (unknownFirst in listOf(false, true)) {
                    val rig = AuthManageRig(this)
                    val page = rig.page()
                    page.jumpToPdd()
                    if (unknownFirst) {
                        rig.identity = rig.unknown()
                        page.show()
                        page.hide()
                        rig.identity = rig.login(1)
                    }
                    rig.switch()
                    page.show()
                    val case = "$what，${if (unknownFirst) "先有一阵不知道是谁" else "直接回来"}"
                    assertEquals("$case：不在确认", emptySet<String>(), page.state.confirming)
                    assertEquals("$case：查一次", 2, rig.lists().size)
                    rig.succeed(rig.lists().last(), UNBOUND)
                    page.assertSilent(case)
                    page.assertCanStart(case)
                }
            }
        }

    /** 一直读不出是谁：停在能重试的错误态，不反复查；这一页放着不管，也不占住别的页。 */
    @Test
    fun d04_anIdentityThatStaysUnknownHoldsNothingForever() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            page.jumpToPdd()
            rig.identity = rig.unknown()
            repeat(3) {
                page.show()
                assertErrorWithRetry(page, "第 ${it + 1} 次回来")
                page.hide()
            }
            assertEquals("不反复查", 1, rig.lists().size)
            rig.identity = rig.login(1)
            rig.page().assertCanStart("另一页")
        }

    /** 还没回来时的查询不算确认；查到结果之后就不再是「刚从拼多多回来」，之后的刷新不再说在确认。 */
    @Test
    fun d05_onlyTheFirstAnswerAfterComingBackIsAConfirmation() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            page.jumpToPdd()
            page.load()
            assertEquals("还没回来", emptySet<String>(), page.state.confirming)
            rig.succeed(rig.lists().last(), UNBOUND)
            page.show()
            assertConfirmsPddAndThenShowsIt(rig, page, 3, "回来")
            page.load()
            assertEquals("之后的刷新", emptySet<String>(), page.state.confirming)
            rig.page().assertCanStart("另一页")
        }

    // ---------------------------------------------------------------- e：撤回隐私同意、切换环境之后

    @Test
    fun e01_aResultFromBeforeTheConsentOrEnvironmentChangedOnlyLetsGo() =
        runTest {
            val answers =
                listOf<Pair<String, AuthManageRig.(FakeTradeApi.Pending) -> Unit>>(
                    "成功" to { succeed(it, BOUND) },
                    "30151" to { fail(it, 30151) },
                    "30153" to { fail(it, 30153) },
                    "42901" to { fail(it, 42901) },
                    "超时" to { timeOut(it) },
                )
            val later = listOf(CallEpochs(privacy = 1, environment = 0), CallEpochs(privacy = 0, environment = 1))
            for (epochs in later) {
                for (known in listOf(false, true)) {
                    for ((answer, give) in answers) {
                        val what = "$epochs，${if (known) "知道" else "不知道"}是谁，$answer"
                        val rig = AuthManageRig(this)
                        val page = rig.page()
                        val request = page.submit()
                        rig.epochs = epochs
                        if (!known) rig.identity = rig.unknown()
                        rig.give(request)
                        page.assertSilent(what)
                        assertFalse("$what：不置灰", page.state.rateLimited)
                        assertFalse("$what：不显示停用", page.state.rows.any { it.blocked })
                        assertFalse("$what：不显示已授权", page.state.rows.any { it.authorized })
                        rig.identity = rig.login(1)
                        val next = rig.page()
                        assertFalse("$what：另一页不置灰", next.state.rateLimited)
                        next.assertCanStart(what)
                    }
                }
            }
        }

    /** 凭证还没提交也一样：取授权地址期间撤回同意、切了环境，拒绝不提示、不记。 */
    @Test
    fun e02_aRefusedAddressFromBeforeTheChangeOnlyLetsGo() =
        runTest {
            for (known in listOf(false, true)) {
                for (code in listOf(50001, 42901, 30153)) {
                    val what = "${if (known) "知道" else "不知道"}是谁，$code"
                    val rig = AuthManageRig(this)
                    val page = rig.page()
                    page.tap()
                    rig.epochs = CallEpochs(privacy = 1, environment = 0)
                    if (!known) rig.identity = rig.unknown()
                    rig.fail(rig.urls().last(), code)
                    page.assertSilent(what)
                    assertNull("$what：按钮复原", page.state.busyPlatform)
                    assertFalse("$what：不置灰", page.state.rateLimited)
                    assertFalse("$what：不显示停用", page.taobao.blocked)
                }
            }
        }
}
