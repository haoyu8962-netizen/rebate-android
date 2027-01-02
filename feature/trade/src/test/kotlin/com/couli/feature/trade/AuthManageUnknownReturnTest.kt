package com.couli.feature.trade

import com.couli.core.network.CallEpochs
import com.couli.core.tradejump.BaichuanAuthResult
import com.couli.feature.trade.AuthManageRig.Companion.ACTIVE
import com.couli.feature.trade.AuthManageRig.Companion.BOUND
import com.couli.feature.trade.AuthManageRig.Companion.RETRY_AFTER
import com.couli.feature.trade.AuthManageRig.Companion.SDK_CONTEXT
import com.couli.feature.trade.AuthManageRig.Companion.UNBOUND
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权管理页有一阵不知道是谁，之后知道了（08 BR-ID-17 细则「授权管理页」、BR-ID-18；app-auth-manage §2）：
 * - r：离开期间到的授权结局，回来时还不知道是谁就先不说；知道仍是那次登录、那个环境才说，只一次，并且只查一次；
 * - q：不知道是谁时发出的列表查询被限流：仍是那次登录就照样拦到到期，换了登录不拦；
 * - w：不知道是谁时说的「稍后再试」：知道仍是那次登录，不因为刷新提前收掉。
 */
class AuthManageUnknownReturnTest {
    private class Ending(
        val what: String,
        val told: String?,
        val announce: Boolean = false,
        val arrive: AuthManageRig.(AuthManageRig.Page) -> Unit,
    )

    private val endings =
        listOf(
            Ending("SDK 失败", AuthManageController.AUTH_FAILED_KEY) {
                it.launchSdk()
                it.hide()
                it.answerSdk(BaichuanAuthResult.Failed)
            },
            Ending("SDK 取消", told = null) {
                it.launchSdk()
                it.hide()
                it.answerSdk(BaichuanAuthResult.Cancelled)
            },
            Ending("30104 之后不再自动拉起", told = null) {
                val address = it.renewCredential()
                it.hide()
                succeed(address, SDK_CONTEXT)
            },
            Ending("绑定超时", AuthManageController.NETWORK_KEY) {
                it.launchSdk()
                it.hide()
                timeOut(it.giveCredential())
            },
            Ending("绑定成功", told = null, announce = true) {
                it.launchSdk()
                it.hide()
                succeed(it.giveCredential(), BOUND)
            },
        )

    private val recoveries =
        listOf<Pair<String, (AuthManageRig.Page) -> Unit>>(
            "再回到前台" to {
                it.hide()
                it.show()
            },
            "点【重试】" to { it.load() },
        )

    /** 结局到了，回来时还不知道是谁。 */
    private fun AuthManageRig.backWhileUnknown(ending: Ending): AuthManageRig.Page {
        val page = page()
        ending.arrive(this, page)
        identity = unknown()
        page.show()
        page.assertNothingTold("${ending.what}：不知道是谁")
        assertEquals("${ending.what}：停在能重试的错误态", AuthManageState.PHASE_ERROR, page.state.phase)
        assertEquals("${ending.what}：不知道是谁时不查", 1, lists().size)
        return page
    }

    @Test
    fun r01_theSameSignInIsToldOnceWhenItIsKnown() =
        runTest {
            for (ending in endings) {
                for ((how, recover) in recoveries) {
                    val what = "${ending.what}，$how"
                    val rig = AuthManageRig(this)
                    val page = rig.backWhileUnknown(ending)
                    rig.identity = rig.login(1)
                    recover(page)
                    assertEquals("$what：提示", ending.told, page.state.toast?.key)
                    assertEquals("$what：焦点回那一行", "taobao" to ending.announce, page.state.returned?.let { it.platform to it.announce })
                    assertEquals("$what：查一次", 2, rig.lists().size)
                    page.c.consumeToast()
                    page.c.consumeReturn()
                    rig.succeed(rig.lists().last(), ACTIVE)
                    page.hide()
                    page.show()
                    page.assertNothingTold("$what：再离开一次回来")
                    assertEquals("$what：只查一次", 2, rig.lists().size)
                }
            }
        }

    @Test
    fun r02_anotherSignInOrEnvironmentIsNotToldWhenItIsKnown() =
        runTest {
            val switches =
                listOf<Pair<String, AuthManageRig.() -> Unit>>(
                    "换了登录" to { identity = login(2) },
                    "切了环境" to {
                        identity = login(1)
                        epochs = CallEpochs(privacy = 0, environment = 1)
                    },
                )
            for (ending in endings) {
                for ((who, switch) in switches) {
                    for ((how, recover) in recoveries) {
                        val what = "${ending.what}，$who，$how"
                        val rig = AuthManageRig(this)
                        val page = rig.backWhileUnknown(ending)
                        rig.switch()
                        recover(page)
                        page.assertNothingTold(what)
                        assertEquals("$what：查一次", 2, rig.lists().size)
                        rig.succeed(rig.lists().last(), UNBOUND)
                        page.assertCanStart(what)
                    }
                }
            }
        }

    @Test
    fun q01_aLimitOnAListAskedForWhileUnknownHoldsOnlyThatSignIn() =
        runTest {
            for (signedInAgain in listOf(false, true)) {
                val rig = AuthManageRig(this)
                rig.identity = rig.unknown()
                val page = rig.open()
                rig.fail(rig.lists().single(), 42901)
                assertTrue("前提：置灰", page.state.rateLimited)
                rig.identity = rig.login(if (signedInAgain) 2 else 1)
                page.hide()
                page.show()
                page.load()
                if (!signedInAgain) {
                    rig.advance(RETRY_AFTER - 1)
                    assertEquals("仍是那次登录：没到期不查", 1, rig.lists().size)
                    assertTrue("仍是那次登录：没到期置灰", page.state.rateLimited)
                    rig.advance(1)
                    page.load()
                }
                rig.succeed(rig.lists().last(), UNBOUND)
                assertFalse("换了登录=$signedInAgain：不置灰", page.state.rateLimited)
                page.assertCanStart("换了登录=$signedInAgain")
            }
        }

    @Test
    fun w01_tryAgainLaterStaysWhenItTurnsOutToBeTheSameSignIn() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            rig.identity = rig.unknown()
            page.tap()
            assertEquals("稍后再试", AuthManageController.GENERIC_KEY, page.state.toast?.key)
            rig.identity = rig.login(1)
            rig.bindingChanged()
            page.hide()
            page.show()
            assertEquals("刷新之后还在", AuthManageController.GENERIC_KEY, page.state.toast?.key)
            page.c.consumeToast()
            rig.succeed(rig.lists().last(), UNBOUND)
            assertNull("不说第二次", page.state.toast)
        }

    /** 没说出口的结局不挡后来的：新登录自己再授权一次，离开期间的失败回来照样提示。 */
    @Test
    fun r03_anUntoldEndingDoesNotSilenceTheNextAuthorization() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            page.launchSdk()
            page.hide()
            page.answerSdk(BaichuanAuthResult.NotLaunched)
            rig.identity = rig.unknown()
            page.show()
            rig.identity = rig.login(2)
            rig.clear()
            rig.succeed(rig.lists().last(), UNBOUND)
            page.launchSdk()
            page.hide()
            page.answerSdk(BaichuanAuthResult.Failed)
            page.show()
            assertEquals(AuthManageController.AUTH_FAILED_KEY, page.state.toast?.key)
        }

    /** 不知道是谁、列表撤下时，正显示着的提示一起撤。 */
    @Test
    fun w02_shownWordsGoTogetherWithTheWithdrawnList() =
        runTest {
            val rig = AuthManageRig(this)
            val page = rig.page()
            page.launchSdk()
            page.answerSdk(BaichuanAuthResult.Failed)
            assertEquals("前提：提示着", AuthManageController.AUTH_FAILED_KEY, page.state.toast?.key)
            rig.identity = rig.unknown()
            page.hide()
            page.show()
            assertEquals("列表撤下", emptyList<AuthManageRow>(), page.state.rows)
            assertNull("提示一起撤", page.state.toast)
        }
}
