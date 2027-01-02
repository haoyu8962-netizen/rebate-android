package com.couli.feature.trade

import com.couli.core.network.CallEpochs
import com.couli.feature.trade.AuthManageRig.Companion.ACTIVE
import com.couli.feature.trade.AuthManageRig.Companion.BOUND
import com.couli.feature.trade.AuthManageRig.Companion.RETRY_AFTER
import com.couli.feature.trade.AuthManageRig.Companion.UNBOUND
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回到授权管理页（08 BR-ID-17 细则「授权结果只以服务端响应为准」、BR-ID-18；页面规格 app-auth-manage §2「授权回来的结果」）：
 * - r：为授权离开凑狸，结果在回到前台之前就到了：回来说一次；用户自己离开的不补；
 * - g：限流期间欠下的刷新：到期之前不查，到期在前台就补查一次，不在前台等下次回来。
 */
class AuthManageComeBackTest {
    // ---------------------------------------------------------------- r：结果早于回到前台

    /** 授权页打开（凑狸进后台）→ 凭证回来、绑定提交 → 结果到 → 回到前台。 */
    private fun AuthManageRig.submittedFromTheAuthorizationPage(page: AuthManageRig.Page): FakeTradeApi.Pending {
        page.launchSdk()
        page.hide()
        return page.giveCredential()
    }

    @Test
    fun r01_aFailureThatBeatsTheReturnIsToldOnce() =
        runTest {
            val failures =
                listOf<Pair<String, AuthManageRig.(FakeTradeApi.Pending) -> Unit>>(
                    "error.30151" to { fail(it, 30151) },
                    "error.30104" to { fail(it, 30104) },
                    "error.50001" to { fail(it, 50001) },
                    "error.42901" to { fail(it, 42901) },
                    "state.timeout" to { timeOut(it) },
                )
            for ((key, give) in failures) {
                val rig = AuthManageRig(this)
                val page = rig.page()
                rig.give(rig.submittedFromTheAuthorizationPage(page))
                page.show()
                val told = page.state.toast?.key
                assertEquals("$key：回来提示", key, told?.removeSuffix(".auth_manage"))
                assertFalse("$key：没有变成已授权", page.taobao.authorized)
                page.c.consumeToast()
                page.c.consumeReturn()
                page.hide()
                page.show()
                page.assertSilent("$key：再离开一次回来")
                assertEquals("$key：不自动重新授权", 1, page.sdk.size)
            }
        }

    @Test
    fun r02_aSuccessThatBeatsTheReturnIsReadOnce() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            rig.succeed(rig.submittedFromTheAuthorizationPage(page), BOUND)
            page.show()
            assertEquals("回来刷新一次", 2, rig.lists().size)
            rig.succeed(rig.lists().last(), ACTIVE)
            assertTrue("已授权", page.taobao.authorized)
            assertEquals("播报淘宝的结果", "taobao" to true, page.state.returned?.let { it.platform to it.announce })
            assertNull("成功没有轻提示", page.state.toast)
            page.c.consumeReturn()
            page.hide()
            page.show()
            page.assertSilent("再离开一次回来")
            assertEquals("不再多查", 2, rig.lists().size)
        }

    /** 回来之后、结果没到，用户自己又离开：不补。 */
    @Test
    fun r03_leavingAgainAfterComingBackIsTheUsersOwnChoice() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            val request = rig.submittedFromTheAuthorizationPage(page)
            page.show()
            assertEquals("回来、没有结果：在确认", setOf("taobao"), page.state.confirming)
            page.hide()
            rig.fail(request, 30151)
            page.show()
            page.assertSilent("自己离开之后到的结果")
        }

    /** 结果已经说给盖在上面的那一页：下面发起的那一页回来不再说。 */
    @Test
    fun r04_aResultToldOnThePageInFrontIsNotToldAgainBelow() =
        runTest {
            val rig = AuthManageRig(this)
            val below = rig.page()
            below.launchSdk()
            below.hide()
            val front = rig.page()
            rig.fail(below.giveCredential(), 30151)
            assertNotNull("最上面那一页提示", front.state.toast)
            front.leave()
            below.show()
            below.assertSilent("下面那一页")
        }

    /** 回来之前换了登录、撤回同意或切了环境：不说给现在的人。 */
    @Test
    fun r05_aResultFromAnotherSignInOrEnvironmentIsNotTold() =
        runTest {
            val switches =
                listOf<Pair<String, AuthManageRig.() -> Unit>>(
                    "重新登录" to { identity = login(2) },
                    "切换环境" to { epochs = CallEpochs(privacy = 0, environment = 1) },
                    "撤回隐私同意" to { epochs = CallEpochs(privacy = 1, environment = 0) },
                )
            for ((what, switch) in switches) {
                for (bound in listOf(false, true)) {
                    val rig = AuthManageRig(this)
                    val page = rig.page()
                    val request = rig.submittedFromTheAuthorizationPage(page)
                    if (bound) rig.succeed(request, BOUND) else rig.fail(request, 30151)
                    rig.switch()
                    page.show()
                    page.assertSilent("$what，${if (bound) "成功" else "失败"}")
                    assertFalse("$what：不显示已授权", page.state.rows.any { it.authorized })
                }
            }
        }

    /** Retry-After 从收到那一刻算，不因为晚回来就往后延。 */
    @Test
    fun r06_aRateLimitThatBeatsTheReturnEndsOnTime() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            rig.fail(rig.submittedFromTheAuthorizationPage(page), 42901)
            rig.advance(RETRY_AFTER / 2)
            page.show()
            assertTrue("回来仍置灰", page.state.rateLimited)
            page.assertCannotStart("没到期")
            rig.advance(RETRY_AFTER / 2)
            assertFalse("按原来的时间恢复", page.state.rateLimited)
            page.assertCanStart("到期")
        }

    // ---------------------------------------------------------------- g：限流期间欠下的刷新

    /** 本页取授权地址被限流。 */
    private fun AuthManageRig.limitedPage(): AuthManageRig.Page =
        page().also {
            it.tap()
            fail(urls().last(), 42901)
            assertTrue("前提：置灰", it.state.rateLimited)
        }

    /** 到期补查一次：之后不轮询，再进出前后台也不再查。 */
    private fun assertRefreshedOnceWhenTheLimitEnds(
        rig: AuthManageRig,
        page: AuthManageRig.Page,
        what: String,
    ) {
        val before = rig.lists().size
        rig.advance(RETRY_AFTER - 1)
        assertEquals("$what：没到期不查", before, rig.lists().size)
        rig.advance(1)
        assertEquals("$what：到期补查一次", before + 1, rig.lists().size)
        rig.succeed(rig.lists().last(), ACTIVE)
        assertTrue("$what：显示新的结果", page.taobao.authorized)
        rig.advance(RETRY_AFTER * 2)
        page.hide()
        page.show()
        assertEquals("$what：只一次", before + 1, rig.lists().size)
    }

    @Test
    fun g01_aChangeWhileHiddenAndLimitedIsQueriedOnceWhenTheLimitEnds() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.limitedPage()
            page.hide()
            repeat(2) { rig.bindingChanged() }
            page.show()
            page.hide()
            page.show()
            assertEquals("限流期内回来不查", 1, rig.lists().size)
            assertRefreshedOnceWhenTheLimitEnds(rig, page, "不可见时变化")
        }

    @Test
    fun g02_aChangeInFrontWhileLimitedIsQueriedOnceWhenTheLimitEnds() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.limitedPage()
            repeat(2) { rig.bindingChanged() }
            assertEquals("限流期内不查", 1, rig.lists().size)
            assertRefreshedOnceWhenTheLimitEnds(rig, page, "在眼前时变化")
        }

    @Test
    fun g03_aLimitThatEndsInTheBackgroundWaitsForTheNextReturn() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.limitedPage()
            rig.bindingChanged()
            page.hide()
            rig.advance(RETRY_AFTER * 2)
            assertEquals("不在前台不查", 1, rig.lists().size)
            page.show()
            assertEquals("回来查一次", 2, rig.lists().size)
            page.hide()
            page.show()
            assertEquals("只一次", 2, rig.lists().size)
        }

    @Test
    fun g04_returningFromPddWhileLimitedConfirmsWhenTheLimitEnds() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            page.jumpToPdd()
            rig.limitedPage().leave()
            val before = rig.lists().size
            page.show()
            assertEquals("限流期内回来不查", before, rig.lists().size)
            rig.advance(RETRY_AFTER)
            assertEquals("到期查一次", before + 1, rig.lists().size)
            assertEquals("仍是刚从拼多多回来", setOf("pdd"), page.state.confirming)
            rig.succeed(rig.lists().last(), ACTIVE)
            assertEquals("播报拼多多的结果", "pdd" to true, page.state.returned?.let { it.platform to it.announce })
            assertEquals("不再确认", emptySet<String>(), page.state.confirming)
        }

    /** 别的页上授权请求被限流：这一页刷新也不发；没有欠着的刷新，到期不自动查。 */
    @Test
    fun g05_aLimitFromAnotherPageHoldsRefreshingToo() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            rig.limitedPage().leave()
            val before = rig.lists().size
            page.load()
            assertEquals("限流期内不查", before, rig.lists().size)
            assertEquals("原来的列表还在", AuthManageState.PHASE_CONTENT, page.state.phase)
            rig.advance(RETRY_AFTER)
            page.load()
            assertEquals("到期可以刷新", before + 1, rig.lists().size)
        }

    /** 限流期间才打开页面：不查，也不一直转圈，说明原因；到期之后能看到列表。 */
    @Test
    fun g06_aPageOpenedWhileLimitedSaysWhyInsteadOfLoadingForever() =
        runTest {
            val rig = AuthManageRig(this)
            rig.limitedPage().leave()
            val before = rig.lists().size
            val page = rig.open()
            assertEquals("限流期内不查", before, rig.lists().size)
            assertEquals("不停在加载中", AuthManageState.PHASE_ERROR, page.state.phase)
            assertEquals("说明", "error.42901", page.state.errorKey)
            assertTrue("【重试】置灰", page.state.rateLimited)
            rig.advance(RETRY_AFTER)
            assertFalse("到期恢复", page.state.rateLimited)
            if (rig.lists().size == before) page.load()
            assertEquals("到期之后查一次", before + 1, rig.lists().size)
            rig.succeed(rig.lists().last(), UNBOUND)
            page.assertCanStart("列表回来")
        }

    @Test
    fun g07_nobodyToShowMeansNoQueryWhenTheLimitEnds() =
        runTest {
            val rig = AuthManageRig(this)
            val gone = rig.limitedPage()
            rig.bindingChanged()
            gone.leave()
            rig.advance(RETRY_AFTER)
            assertEquals("页面已离开：不查", 1, rig.lists().size)

            val page = rig.limitedPage()
            val before = rig.lists().size
            rig.bindingChanged()
            rig.identity = rig.unknown()
            rig.advance(RETRY_AFTER)
            assertEquals("到期时不知道是谁：不查", before, rig.lists().size)
            rig.identity = rig.login(1)
            page.hide()
            page.show()
            assertEquals("知道之后回来查一次", before + 1, rig.lists().size)
        }
}
