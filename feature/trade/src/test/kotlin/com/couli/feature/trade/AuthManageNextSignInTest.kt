package com.couli.feature.trade

import com.couli.core.network.CallEpochs
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.feature.trade.AuthManageRig.Companion.ACTIVE
import com.couli.feature.trade.AuthManageRig.Companion.BOUND
import com.couli.feature.trade.AuthManageRig.Companion.RETRY_AFTER
import com.couli.feature.trade.AuthManageRig.Companion.SDK_CONTEXT
import com.couli.feature.trade.AuthManageRig.Companion.TOKEN
import com.couli.feature.trade.AuthManageRig.Companion.UNBOUND
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权管理页没关、换了一次登录（08 BR-ID-17 细则「授权管理页」、BR-ID-18；页面规格 app-auth-manage §2「授权回来的结果」、§6 焦点）：
 * 页面上记着的每一样都只算它那一次登录、那个环境的。
 * - a：限流（42901）：换了登录就不再拦；同一次登录照旧到期恢复、补查一次；
 * - b：离开期间到的授权结局：回来仍是那次登录、那个环境才说一次，焦点也才动；
 * - c：已经显示着的轻提示、「读出结果」：换掉列表时一并收掉；同一次登录的不丢；
 * - d：停用（30153）：每次登录各算各的。
 */
class AuthManageNextSignInTest {
    /** 逐个跑完所有情形，最后一起说哪些不对。 */
    private class Cases {
        private val wrong = mutableListOf<String>()

        fun case(check: () -> Unit) {
            runCatching(check).onFailure { if (it is AssertionError) wrong += it.message.orEmpty() else throw it }
        }

        fun assertAllRight() = assertEquals("这些情形不对", "", wrong.joinToString("\n"))
    }

    private fun each(check: Cases.() -> Unit) = Cases().apply(check).assertAllRight()

    /** 一次授权里会被拒绝的两个请求：发到等结果为止，返回这个请求。 */
    private val requests =
        listOf<Pair<String, AuthManageRig.(AuthManageRig.Page) -> FakeTradeApi.Pending>>(
            "提交绑定" to { it.submit() },
            "取授权地址" to {
                it.tap()
                urls().last()
            },
        )

    private val listQuery: Pair<String, AuthManageRig.(AuthManageRig.Page) -> FakeTradeApi.Pending> =
        "查列表" to {
            it.load()
            lists().last()
        }

    private val switches =
        listOf<Pair<String, AuthManageRig.() -> Unit>>(
            "重新登录" to { identity = login(2) },
            "切换环境" to { epochs = CallEpochs(privacy = 0, environment = 1) },
            "撤回隐私同意" to { epochs = CallEpochs(privacy = 1, environment = 0) },
        )

    /** 换了登录或环境、页面知道了的几种时机。 */
    private val handovers =
        listOf<Pair<String, AuthManageRig.(AuthManageRig.Page) -> Unit>>(
            "重新登录，回到前台" to {
                it.hide()
                identity = login(2)
                it.show()
            },
            "重新登录，页面在眼前" to {
                identity = login(2)
                clear()
            },
            "切换环境，页面在眼前" to {
                epochs = CallEpochs(privacy = 0, environment = 1)
                clear()
            },
            "重新登录，点【重试】" to {
                identity = login(2)
                it.load()
            },
        )

    /** 此刻的会话只查了一次（一共 [queries] 次），列表回来之后能发起授权。 */
    private fun AuthManageRig.assertStartsFresh(
        page: AuthManageRig.Page,
        queries: Int,
        what: String,
    ) {
        assertEquals("$what：为此刻的会话查一次", queries, lists().size)
        succeed(lists().last(), UNBOUND)
        assertEquals("$what：显示列表", AuthManageState.PHASE_CONTENT, page.state.phase)
        assertFalse("$what：不置灰", page.state.rateLimited)
        page.assertCanStart(what)
    }

    // ---------------------------------------------------------------- a：限流

    @Test
    fun a01_aLimitLearnedWithAKnownIdentityIsNotGivenToTheNextSignIn() =
        runTest {
            each {
                for ((request, send) in requests + listQuery) {
                    for ((how, handover) in handovers) {
                        case {
                            val what = "$request，$how"
                            val rig = AuthManageRig(this@runTest)
                            val page = rig.page()
                            rig.fail(rig.send(page), 42901)
                            assertTrue("$what：前提，这次登录置灰", page.state.rateLimited)
                            val before = rig.lists().size
                            rig.handover(page)
                            rig.assertStartsFresh(page, before + 1, what)
                            rig.advance(RETRY_AFTER * 2)
                            assertEquals("$what：上一次的到期不多查", before + 1, rig.lists().size)
                        }
                    }
                }
            }
        }

    /** 限流到的时候页面不在眼前，回来前换了登录。 */
    @Test
    fun a02_aLimitLearnedWhileHiddenIsNotGivenToTheNextSignIn() =
        runTest {
            each {
                for ((what, send) in requests + listQuery) {
                    case {
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        val request = rig.send(page)
                        page.hide()
                        rig.fail(request, 42901)
                        val before = rig.lists().size
                        rig.identity = rig.login(2)
                        page.show()
                        rig.assertStartsFresh(page, before + 1, what)
                    }
                }
            }
        }

    /** 结果说给盖在上面的那一页：它和下面发起的那一页都不把限流带给下一次登录。 */
    @Test
    fun a03_neitherOfTwoPagesGivesTheLimitToTheNextSignIn() =
        runTest {
            val rig = AuthManageRig(this)
            val below = rig.page()
            below.launchSdk()
            below.hide()
            val front = rig.page()
            rig.fail(below.giveCredential(), 42901)
            assertTrue("前提：上面那一页置灰", front.state.rateLimited)
            front.hide()
            rig.identity = rig.login(2)
            front.show()
            rig.assertStartsFresh(front, 3, "上面那一页")
            front.leave()
            below.show()
            rig.assertStartsFresh(below, 4, "下面那一页")
        }

    /** 新登录自己也被限流：按它自己收到的 Retry-After 算，不随上一次的到期提前放开。 */
    @Test
    fun a04_theNextSignInsOwnLimitRunsItsOwnCourse() =
        runTest {
            each {
                for ((what, send) in requests) {
                    case {
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        rig.fail(rig.send(page), 42901)
                        rig.advance(RETRY_AFTER / 2)
                        page.hide()
                        rig.identity = rig.login(2)
                        page.show()
                        rig.assertStartsFresh(page, 2, what)
                        rig.fail(rig.urls().last(), 42901)
                        rig.advance(RETRY_AFTER - 1)
                        assertTrue("$what：没到期仍置灰", page.state.rateLimited)
                        page.assertCannotStart("$what：没到期")
                        rig.advance(1)
                        assertFalse("$what：到期恢复", page.state.rateLimited)
                        page.assertCanStart("$what：到期")
                    }
                }
            }
        }

    /** 同一次登录：查列表、授权请求的限流都照旧——进出前后台、有一阵不知道是谁都不放开，到期恢复并补查一次。 */
    @Test
    fun a05_theSameSignInIsStillHeldAndRefreshesOnceWhenTheLimitEnds() =
        runTest {
            each {
                for ((what, send) in requests + listQuery) {
                    case {
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        rig.fail(rig.send(page), 42901)
                        val before = rig.lists().size
                        rig.bindingChanged()
                        page.hide()
                        rig.identity = rig.unknown()
                        page.show()
                        page.hide()
                        rig.identity = rig.login(1)
                        page.show()
                        page.load()
                        rig.advance(RETRY_AFTER - 1)
                        assertTrue("$what：没到期仍置灰", page.state.rateLimited)
                        page.assertCannotStart("$what：没到期")
                        assertEquals("$what：没到期不查", before, rig.lists().size)
                        rig.advance(1)
                        assertFalse("$what：到期恢复", page.state.rateLimited)
                        rig.assertStartsFresh(page, before + 1, "$what：到期")
                    }
                }
            }
        }

    // ---------------------------------------------------------------- b：离开期间到的结局

    /** 一次授权的结局在页面不在眼前时到，那时仍是点【去授权】的那次登录。 */
    private class Ending(
        val what: String,
        /** 同一次登录回来提示的那句；null 是不提示。 */
        val told: String?,
        /** 同一次登录回来焦点回哪一行；null 是不动。 */
        val focus: String? = "taobao",
        /** 同一次登录回来刷新几次。 */
        val refreshes: Int = 0,
        val arrive: AuthManageRig.(AuthManageRig.Page) -> Unit,
    )

    private val endings =
        listOf(
            Ending("SDK 失败", AUTH_FAILED) { it.sdkAnswersWhileAway(BaichuanAuthResult.Failed) },
            Ending("SDK 没拉起", AUTH_FAILED) { it.sdkAnswersWhileAway(BaichuanAuthResult.NotLaunched) },
            Ending("SDK 取消", told = null) { it.sdkAnswersWhileAway(BaichuanAuthResult.Cancelled) },
            Ending("SDK 拉起前许可作废", told = null) { it.sdkAnswersWhileAway(BaichuanAuthResult.NotPermitted) },
            Ending("授权地址到了、没有拉起", told = null) {
                it.tap()
                it.hide()
                succeed(urls().last(), SDK_CONTEXT)
            },
            Ending("30104 之后第二次 SDK 失败", AUTH_FAILED) {
                succeed(it.renewCredential(), SDK_CONTEXT)
                it.hide()
                it.answerSdk(BaichuanAuthResult.Failed)
            },
            Ending("30104 之后没有能用的方式", AUTH_FAILED) {
                val address = it.renewCredential()
                it.hide()
                succeed(address, """{"state":"st_02","auth_methods":[]}""")
            },
            Ending("30104 之后不再自动拉起", told = null, refreshes = 1) {
                val address = it.renewCredential()
                it.hide()
                succeed(address, SDK_CONTEXT)
            },
            Ending("拼多多拉不起来", AUTH_FAILED, focus = "pdd") {
                it.browser = {
                    it.hide()
                    false
                }
                it.startPdd()
            },
        )

    /** 请求失败只说给眼前的页面：谁回来都不补。 */
    private val unsaidEndings =
        listOf<Pair<String, AuthManageRig.(FakeTradeApi.Pending) -> Unit>>(
            "50001" to { fail(it, 50001) },
            "30153" to { fail(it, 30153) },
            "超时" to { timeOut(it) },
        ).flatMap { (answer, give) ->
            listOf(
                Ending("取授权地址 $answer", told = null, focus = null) {
                    it.tap()
                    it.hide()
                    give(urls().last())
                },
                Ending("30104 之后取授权地址 $answer", told = null, focus = null) {
                    val address = it.renewCredential()
                    it.hide()
                    give(address)
                },
            )
        }

    private fun AuthManageRig.Page.sdkAnswersWhileAway(result: BaichuanAuthResult) {
        launchSdk()
        hide()
        answerSdk(result)
    }

    @Test
    fun b01_anEndingThatBeatsTheReturnIsNotToldToAnotherSignInOrEnvironment() =
        runTest {
            each {
                for (ending in endings + unsaidEndings) {
                    for ((how, switch) in switches) {
                        case {
                            val what = "${ending.what}，$how"
                            val rig = AuthManageRig(this@runTest)
                            val page = rig.page()
                            ending.arrive(rig, page)
                            rig.switch()
                            page.show()
                            page.assertNothingTold("$what：回来")
                            assertNull("$what：按钮复原", page.state.busyPlatform)
                            rig.assertStartsFresh(page, 2, what)
                            page.assertNothingTold("$what：列表回来")
                        }
                    }
                }
            }
        }

    @Test
    fun b02_anEndingThatBeatsTheReturnIsToldOnceToTheSameSignIn() =
        runTest {
            each {
                for (ending in endings + unsaidEndings) {
                    case {
                        val what = ending.what
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        ending.arrive(rig, page)
                        page.show()
                        assertEquals("$what：提示", ending.told, page.state.toast?.key)
                        assertEquals("$what：焦点回那一行", ending.focus, page.state.returned?.platform)
                        assertNotEquals("$what：不读成有了结果", true, page.state.returned?.announce)
                        assertEquals("$what：刷新", 1 + ending.refreshes, rig.lists().size)
                        page.c.consumeToast()
                        page.c.consumeReturn()
                        page.hide()
                        page.show()
                        page.assertNothingTold("$what：再离开一次回来")
                        assertEquals("$what：不再刷新", 1 + ending.refreshes, rig.lists().size)
                    }
                }
            }
        }

    /** 回来时还不知道是谁：不说那次的结局；之后知道是另一次登录，也不说。 */
    @Test
    fun b03_anEndingIsNotToldWhileTheIdentityIsUnknownNorToTheNextSignIn() =
        runTest {
            each {
                for (ending in endings) {
                    case {
                        val what = ending.what
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        ending.arrive(rig, page)
                        rig.identity = rig.unknown()
                        page.show()
                        assertNotEquals("$what：不知道是谁，不说授权失败", AUTH_FAILED, page.state.toast?.key)
                        assertNotEquals("$what：不知道是谁，不播报", true, page.state.returned?.announce)
                        page.hide()
                        rig.identity = rig.login(2)
                        page.show()
                        page.assertNothingTold("$what：知道是另一次登录")
                        rig.assertStartsFresh(page, 2, what)
                    }
                }
            }
        }

    /** 结局到的时候页面不在眼前、也不知道是谁。 */
    private val endingsWhileUnknown =
        listOf<Pair<String, AuthManageRig.(AuthManageRig.Page) -> Unit>>(
            "SDK 失败" to {
                it.launchSdk()
                it.hide()
                identity = unknown()
                it.answerSdk(BaichuanAuthResult.Failed)
            },
            "SDK 给了凭证" to {
                it.launchSdk()
                it.hide()
                identity = unknown()
                it.answerSdk(TOKEN)
            },
            "拼多多拉不起来" to {
                it.browser = {
                    it.hide()
                    identity = unknown()
                    false
                }
                it.startPdd()
            },
        )

    @Test
    fun b04_anEndingLearnedWhileAwayAndUnknownIsNotToldToTheNextSignIn() =
        runTest {
            each {
                for ((what, arrive) in endingsWhileUnknown) {
                    case {
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        rig.arrive(page)
                        rig.identity = rig.login(2)
                        page.show()
                        page.assertNothingTold("$what：回来")
                        assertEquals("$what：凭证不提交", 0, rig.binds().size)
                        rig.assertStartsFresh(page, 2, what)
                    }
                }
            }
        }

    /** 回来知道仍是那次登录：要有一句提示，只一次；凭证不再提交，由用户再点。 */
    @Test
    fun b05_anEndingLearnedWhileAwayAndUnknownIsToldOnceToTheSameSignIn() =
        runTest {
            each {
                for ((what, arrive) in endingsWhileUnknown) {
                    case {
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        rig.arrive(page)
                        rig.identity = rig.login(1)
                        page.show()
                        assertNotNull("$what：回来有提示", page.state.toast)
                        page.c.consumeToast()
                        page.c.consumeReturn()
                        page.hide()
                        page.show()
                        page.assertNothingTold("$what：再离开一次回来")
                        assertEquals("$what：凭证不提交", 0, rig.binds().size)
                    }
                }
            }
        }

    // ---------------------------------------------------------------- c：已经显示着的

    /** 页面在眼前时已经说了、还没收掉的。 */
    private val shown =
        listOf<Pair<String, AuthManageRig.(AuthManageRig.Page) -> Unit>>(
            "授权失败的提示" to {
                it.launchSdk()
                it.answerSdk(BaichuanAuthResult.Failed)
            },
            "服务端错误的提示" to {
                it.tap()
                fail(urls().last(), 50001)
            },
            "读出已授权" to { succeed(it.submit(), BOUND) },
            "读出停用" to {
                it.tap()
                fail(urls().last(), 30153)
            },
            "不知道是谁时的稍后再试" to {
                identity = unknown()
                it.tap()
            },
        )

    private fun assertShown(
        page: AuthManageRig.Page,
        what: String,
    ) = assertTrue("$what：前提，正显示着", page.state.toast != null || page.state.returned?.announce == true)

    @Test
    fun c01_whatIsShownGoesAwayWithTheEarlierSignInsList() =
        runTest {
            val changes: List<Pair<String, AuthManageRig.(AuthManageRig.Page) -> Unit>> =
                handovers +
                    listOf(
                        "重新登录，绑定变化" to {
                            identity = login(2)
                            bindingChanged()
                        },
                        "重新登录，上一次的列表才到" to {
                            if (lists().last().result.isCompleted) it.load()
                            identity = login(2)
                            succeed(lists().last(), ACTIVE)
                        },
                    )
            each {
                for ((said, show) in shown) {
                    for ((how, change) in changes) {
                        case {
                            val what = "$said，$how"
                            val rig = AuthManageRig(this@runTest)
                            val page = rig.page()
                            rig.show(page)
                            assertShown(page, what)
                            rig.change(page)
                            assertEquals("$what：换掉列表", emptyList<AuthManageRow>(), page.state.rows)
                            page.assertNothingTold(what)
                            rig.succeed(rig.lists().last(), UNBOUND)
                            page.assertNothingTold("$what：新列表回来")
                        }
                    }
                }
            }
        }

    /** 同一次登录刷新列表：正显示着的不收，焦点与播报照旧。 */
    @Test
    fun c02_refreshingForTheSameSignInKeepsWhatIsShown() =
        runTest {
            val refreshes =
                listOf<Pair<String, AuthManageRig.(AuthManageRig.Page) -> Unit>>(
                    "刷新" to { it.load() },
                    "绑定变化" to { bindingChanged() },
                )
            each {
                for ((said, show) in shown.filterNot { it.first == "不知道是谁时的稍后再试" }) {
                    for ((how, refresh) in refreshes) {
                        case {
                            val what = "$said，$how"
                            val rig = AuthManageRig(this@runTest)
                            val page = rig.page()
                            rig.show(page)
                            assertShown(page, what)
                            val before = page.state.toast to page.state.returned
                            rig.refresh(page)
                            rig.succeed(rig.lists().last(), UNBOUND)
                            assertEquals("$what：还在，没有说第二次", before, page.state.toast to page.state.returned)
                        }
                    }
                }
            }
        }

    // ---------------------------------------------------------------- d：停用

    /** 不知道是谁时，上一次登录的停用才到：新登录已经知道的停用还在，它更早发出的列表盖不掉。 */
    @Test
    fun d01_anEarlierSignInsLateStopDoesNotReplaceTheNextSignInsStop() =
        runTest {
            each {
                for ((what, send) in requests) {
                    case {
                        val rig = AuthManageRig(this@runTest)
                        val page = rig.page()
                        val late = rig.send(page)
                        page.hide()
                        rig.identity = rig.login(2)
                        page.show()
                        rig.assertStartsFresh(page, 2, what)
                        page.load()
                        val earlier = rig.lists().last()
                        rig.fail(rig.urls().last(), 30153)
                        assertTrue("$what：前提，新登录知道停用了", page.taobao.blocked)
                        rig.identity = rig.unknown()
                        rig.fail(late, 30153)
                        rig.identity = rig.login(2)
                        rig.succeed(earlier, UNBOUND)
                        assertTrue("$what：仍显示停用", page.taobao.blocked)
                        page.assertCannotStart("$what：已停用")
                    }
                }
            }
        }

    /** 上一次登录的停用不算到新登录头上：先知道停用再换登录，或新登录的列表在途时才到，都一样。 */
    @Test
    fun d02_theEarlierSignInsStopIsNotGivenToTheNextSignIn() =
        runTest {
            each {
                for ((request, send) in requests) {
                    for (late in listOf(false, true)) {
                        case {
                            val what = "$request，${if (late) "新列表在途时才到" else "先知道停用"}"
                            val rig = AuthManageRig(this@runTest)
                            val page = rig.page()
                            val stopped = rig.send(page)
                            if (!late) rig.fail(stopped, 30153)
                            page.hide()
                            rig.identity = rig.login(2)
                            page.show()
                            if (late) {
                                rig.identity = rig.unknown()
                                rig.fail(stopped, 30153)
                                rig.identity = rig.login(2)
                            }
                            rig.assertStartsFresh(page, 2, what)
                            assertFalse("$what：不显示停用", page.taobao.blocked)
                        }
                    }
                }
            }
        }

    private companion object {
        const val AUTH_FAILED = AuthManageController.AUTH_FAILED_KEY
    }
}
