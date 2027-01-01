package com.couli.app.account

import android.app.Application
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText as textMatcher
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.me.AccountTags
import com.couli.feature.me.MeReader
import com.couli.feature.wallet.WalletTags
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 二次验证面板的脱敏号码（BR-TEXT-14 表 C step_up.sms.sent_to；BR-ID-07、BR-ID-08、BR-ID-33），收款账号、换手机号、注销三处各经真实页面与
 * 真实 10003 打开；号码只来自假服务 GET /v1/me 的 masked_phone。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 场景逐条一个用例
class StepUpMaskedPhoneHostsTest : AccountHarness() {
    // ---------------------------------------------------------------- 三处都写脱敏号码

    @Test fun payoutPanelShowsTheMaskedPhone() {
        start("\"$MASKED_A\"")
        openPayoutPanel()
        assertPhone(MASKED_A)
        assertTrue("发码请求不带号码", all("POST", SMS).none { "phone" in it.json().keys })
    }

    @Test fun phoneChangePanelShowsTheMaskedPhone() {
        start("\"$MASKED_A\"")
        openPhoneChangePanel()
        assertPhone(MASKED_A)
    }

    @Test fun deletionPanelShowsTheMaskedPhone() {
        start("\"$MASKED_A\"")
        openDeletionPanel()
        assertPhone(MASKED_A)
    }

    // ---------------------------------------------------------------- 没有或格式不对就不出这一行

    @Test fun payoutPanelHasNoPhoneLineWhenTheFieldIsMissing() {
        start(null)
        openPayoutPanel()
        assertNoPhoneLine()
    }

    @Test fun payoutPanelNeverShowsAnUnmaskedNumber() {
        start("\"$PHONE_OLD\"")
        openPayoutPanel()
        assertNoPhoneLine()
    }

    @Test fun phoneChangePanelHasNoPhoneLineWhenTheFieldIsNull() {
        start("null")
        openPhoneChangePanel()
        assertNoPhoneLine()
    }

    @Test fun deletionPanelHasNoPhoneLineWhenTheFieldIsMalformed() {
        start("\"138***5678\"")
        openDeletionPanel()
        assertNoPhoneLine()
    }

    // ---------------------------------------------------------------- 换账号、换号码

    @Test fun switchingAccountShowsTheNewAccountsPhone() {
        serverState.maskedPhones[USER_B] = "\"$MASKED_B\""
        start("\"$MASKED_A\"")
        openPayoutPanel()
        assertPhone(MASKED_A)
        switchSession(USER_B)
        assertEquals("换账号后不留上一个人的号码", 0, onScreen(MASKED_A))
        ready()
        openPayoutPanel()
        assertPhone(MASKED_B)
        assertEquals("不显示上一个人的号码", 0, inSheet(MASKED_A))
    }

    @Test fun newAccountWithoutPhoneFieldShowsNoLine() {
        start("\"$MASKED_A\"")
        switchSession(USER_B)
        ready()
        openPayoutPanel()
        assertNoPhoneLine()
        assertEquals("不显示上一个人的号码", 0, inSheet(MASKED_A))
    }

    /** 上一个账号的 GET /v1/me 在换账号之后才到：不进新会话的面板。 */
    @Test fun lateMeOfThePreviousAccountIsNotShown() {
        start("\"$MASKED_A\"")
        val hold = CountDownLatch(1)
        meHold = hold
        val before = all("GET", ME).size
        composeRule.runOnUiThread {
            // 「我的」与钱包各发一次 GET /v1/me：不论号码取自哪一次，都不许迟到后带进新会话
            me.deps.repo.refresh(me.identity.value, MeReader { true })
            wallet?.env?.realnameChanged()
        }
        idleUntil("前提：上一个账号的两次读取在途") { all("GET", ME).size >= before + 2 }
        composeRule.runOnUiThread {
            tokens.save("access-$USER_B", "refresh-$USER_B", "full", USER_B)
            login.syncSession()
            me.syncIdentity()
            wallet?.onSessionChanged()
        }
        meHold = null
        hold.countDown()
        settle()
        ready()
        openPayoutPanel()
        assertNoPhoneLine()
        assertEquals("不显示上一个人的号码", 0, inSheet(MASKED_A))
    }

    /** 换手机号成功后，之后的面板写新号码（masked_phone 取当前绑定的手机号）。 */
    @Test fun afterChangingThePhoneThePanelShowsTheNewNumber() {
        start("\"$MASKED_A\"")
        openPhoneChangePanel()
        assertPhone(MASKED_A)
        serverState.maskedPhones[USER_A] = "\"$MASKED_NEW\""
        passStepUpSheet()
        idleUntil("换号完成") { has(AccountTags.PHONE_DONE) }
        settle()
        openPayoutPanel()
        assertPhone(MASKED_NEW)
        assertEquals("不显示换号前的号码", 0, inSheet(MASKED_A))
    }

    /** 换号前后的脱敏写法一样（前 3 后 4 相同）：换号之后取到的 Me 照常显示。 */
    @Test fun newNumberWithTheSameMaskIsShown() {
        start("\"$MASKED_A\"")
        openPhoneChangePanel(PHONE_SAME_MASK)
        val version = repoVersion()
        passStepUpSheet()
        idleUntil("换号完成") { has(AccountTags.PHONE_DONE) }
        idleUntil("换号后的 Me 已取到") { repoVersion() > version }
        openPayoutPanel()
        assertPhone(MASKED_A)
    }

    /** 换号成功、随后的 GET /v1/me 失败：手上只有换号前的号码，不出这一行。 */
    @Test fun failedMeAfterTheChangeShowsNoLine() {
        start("\"$MASKED_A\"")
        openPhoneChangePanel()
        serverState.maskedPhones[USER_A] = "\"$MASKED_NEW\""
        val version = repoVersion()
        failMe()
        passStepUpSheet()
        idleUntil("换号完成") { has(AccountTags.PHONE_DONE) }
        idleUntil("换号后的 Me 已失败") { repoVersion() > version }
        openPayoutPanel()
        assertNoPhoneLine()
        assertEquals("不显示换号前的号码", 0, inSheet(MASKED_A))
    }

    /** 换号成功、随后的 GET /v1/me 一直没有回答：同样不出这一行。 */
    @Test fun hangingMeAfterTheChangeShowsNoLine() {
        start("\"$MASKED_A\"")
        openPhoneChangePanel()
        serverState.maskedPhones[USER_A] = "\"$MASKED_NEW\""
        val hold = CountDownLatch(1)
        val before = all("GET", ME).size
        meHold = hold
        try {
            passStepUpSheet()
            idleUntil("换号完成") { has(AccountTags.PHONE_DONE) }
            idleUntil("换号后的 Me 在途") { all("GET", ME).size > before }
            openPayoutPanel()
            assertNoPhoneLine()
            assertEquals("不显示换号前的号码", 0, inSheet(MASKED_A))
        } finally {
            meHold = null
            hold.countDown()
        }
    }

    // ---------------------------------------------------------------- 「我的」还没取过 Me、只有钱包自己取的号码

    /** 换号之前发出的钱包查询，在换号成功之后才回来：不显示它带回的旧号码。 */
    @Test fun walletReadSentBeforeTheChangeIsNotShown() {
        startWithoutMe(null)
        val hold = CountDownLatch(1)
        val before = all("GET", ME).size
        val jobs = walletJobs()
        enqueue("GET", ME) {
            hold.await(HOLD_S, TimeUnit.SECONDS)
            envelope(meOf(MASKED_A))
        }
        composeRule.runOnUiThread { checkNotNull(wallet).env.realnameChanged() }
        idleUntil("前提：钱包的查询在途") { all("GET", ME).size == before + 1 }
        phoneChangedAndMeFailed()
        hold.countDown()
        idleUntil("钱包的查询已结束") { walletJobs().none { it !in jobs } }
        openPayoutPanel()
        assertNoPhoneLine()
        assertEquals("不显示换号前的号码", 0, inSheet(MASKED_A))
    }

    /** 换号之前钱包已经取到的号码：换号成功后不再显示。 */
    @Test fun walletNumberFromBeforeTheChangeIsDropped() {
        startWithoutMe("\"$MASKED_A\"")
        phoneChangedAndMeFailed()
        openPayoutPanel()
        assertNoPhoneLine()
        assertEquals("不显示换号前的号码", 0, inSheet(MASKED_A))
    }

    /** 换号之后发出的钱包查询：照常显示，与旧号码的脱敏写法相同也一样。 */
    @Test fun walletReadSentAfterTheChangeIsShownEvenWithTheSameMask() {
        startWithoutMe("\"$MASKED_A\"")
        phoneChangedAndMeFailed(failures = 1)
        val jobs = walletJobs()
        composeRule.runOnUiThread { checkNotNull(wallet).env.realnameChanged() }
        idleUntil("换号之后的钱包查询已结束") { walletJobs().none { it !in jobs } }
        openPayoutPanel()
        assertPhone(MASKED_A)
    }

    // ---------------------------------------------------------------- 「我的」快照分得清换号前后

    /** 换号之后「我的」没取到新的 Me，改昵称、隐藏推广入口只改手上那一份：里面的号码仍是换号前的，不显示。 */
    @Test fun localEditsOfTheOldMeDoNotBringTheOldNumberBack() {
        start("\"$MASKED_A\"")
        phoneChangedAndMeFailed()
        composeRule.runOnUiThread {
            val identity = me.identity.value
            me.deps.repo.hidePromotionForSession(identity)
            assertNull("隐藏推广入口之后", account.maskedPhone(USER_A))
            me.deps.repo.nicknameSaved(identity, "新昵称", MeReader { true })
            assertEquals(
                "前提：快照里还是换号前的号码",
                MASKED_A,
                me.deps.repo
                    .meOf(identity)
                    ?.maskedPhone,
            )
            assertNull("改昵称之后", account.maskedPhone(USER_A))
        }
    }

    /** 换号那一刻「我的」正被限流、发不出新的读取：换号之前发出的读取随后带回的号码不显示。 */
    @Test fun meReadSentBeforeTheChangeIsNotShownWhenANewReadCouldNotBeSent() {
        startWithoutMe(null)
        val hold = CountDownLatch(1)
        val before = all("GET", ME).size
        enqueue("GET", ME) {
            hold.await(HOLD_S, TimeUnit.SECONDS)
            envelope(meOf(MASKED_A))
        }
        composeRule.runOnUiThread { me.deps.repo.refresh(me.identity.value, MeReader { true }) }
        idleUntil("前提：「我的」的读取在途") { all("GET", ME).size == before + 1 }
        composeRule.runOnUiThread {
            me.deps.gates.read
                .start(LIMITED_MS)
            assertTrue(account.shared.onBindPhoneSucceeded(USER_A, tokens.loginEpoch, key = null, summary = null))
        }
        hold.countDown()
        idleUntil("换号之前的读取已回来") {
            me.deps.repo
                .meOf(me.identity.value)
                ?.maskedPhone == MASKED_A
        }
        assertEquals("前提：换号之后没有新的读取", before + 1, all("GET", ME).size)
        composeRule.runOnUiThread { assertNull(account.maskedPhone(USER_A)) }
    }

    // ---------------------------------------------------------------- 搭建

    /** 不进「我的」：实名与 phone_bound 查清，「我的」的 Me 快照还没有。 */
    private fun startWithoutMe(masked: String?) {
        masked?.let { serverState.maskedPhones[USER_A] = it }
        launch(withWallet = true)
        idleUntil("会话就绪") { login.phoneChecksSettled() && wallet?.realnameVerified() == true }
        assertNull("前提：「我的」没取过 Me", me.deps.repo.meOf(me.identity.value))
    }

    /** 换号页与绑手机页成功后都走的共享结算；随后「我的」的刷新失败。 */
    private fun phoneChangedAndMeFailed(failures: Int = FAILURES) {
        val version = repoVersion()
        failMe(failures)
        composeRule.runOnUiThread {
            assertTrue("换号按当前会话结算", account.shared.onBindPhoneSucceeded(USER_A, tokens.loginEpoch, key = null, summary = null))
        }
        idleUntil("「我的」的刷新已有结论") { repoVersion() > version }
    }

    private fun failMe(times: Int = FAILURES) = repeat(times) { enqueueCode("GET", ME, 50001) }

    private fun repoVersion(): Long = me.deps.repo.state.value.version

    private fun walletJobs(): Set<Job> = activeJobs(checkNotNull(wallet).deps.service)

    private fun activeJobs(scope: CoroutineScope): Set<Job> =
        checkNotNull(scope.coroutineContext[Job]).children.filter { it.isActive }.toSet()

    /** GET /v1/me 的回答：已实名、已绑手机、带脱敏号码 [masked]（与底座缺省回答同一形状的必要字段）。 */
    private fun meOf(masked: String): String =
        """{"user_id":"$USER_A","nickname":"凑狸用户","avatar_url":"","invite_code":null,"inviter_bound":true,""" +
            """"invite_backfill":{"eligible":false,"deadline_at":null},"identity_level":"normal","phone_bound":true,""" +
            """"balance":{"available_fen":1234,"withdrawable_fen":1234,"estimated_total_fen":5678},"union_bindings":[],""" +
            """"realname_status":"verified","need_reconsent":false,"risk":{"state":"normal","reason_category":null,""" +
            """"frozen_until":null},"masked_phone":"$masked"}"""

    private fun start(masked: String?) {
        masked?.let { serverState.maskedPhones[USER_A] = it }
        launch(withWallet = true)
        ready()
    }

    /** 本会话的 phone_bound 与实名都查清，「我的」也取到了本账号的 Me（与 App 从「我的」进这几页一致）。 */
    private fun ready() {
        open("Me")
        idleUntil("会话就绪") {
            login.phoneChecksSettled() && wallet?.realnameVerified() == true && me.deps.repo.meOf(me.identity.value) != null
        }
    }

    private fun openPayoutPanel() {
        enqueueCode("PUT", PAYOUT, 10003)
        composeRule.runOnUiThread { checkNotNull(wallet).open("PayoutAccount", JsonObject(emptyMap())) }
        idleUntil("收款账号表单") { top() == "PayoutAccount" && has(WalletTags.PAYOUT_LOGON) }
        type(WalletTags.PAYOUT_LOGON, "fixture@example.com")
        type(WalletTags.PAYOUT_PAYEE, "测试三")
        click(WalletTags.PAYOUT_SAVE)
        idleUntil("二次验证面板（发码已有结论）") { stepUpReady() }
    }

    private fun openPhoneChangePanel(phone: String = PHONE_NEW) {
        openPhoneChange()
        passStep1()
        fillStep2(phone)
        serverState.validTokens.clear()
        tap(AccountTags.PHONE_SUBMIT)
        idleUntil("二次验证面板（发码已有结论）") { stepUpReady() }
    }

    private fun openDeletionPanel() {
        openDeleteFromSettings()
        checkWaiverAndSubmit()
        idleUntil("二次验证面板（发码已有结论）") { stepUpReady() }
    }

    private fun assertPhone(masked: String) {
        assertEquals("面板写「验证码将发送至 $masked」", 1, inSheet("验证码将发送至 $masked"))
        assertEquals("不显示完整号码", 0, inSheet(PHONE_OLD))
    }

    private fun assertNoPhoneLine() {
        assertTrue("先正：面板在", has(STEP_UP_CODE))
        listOf("发送至", "masked_phone", PHONE_OLD, "5678").forEach { assertEquals("没有可用的脱敏号码，不出「$it」", 0, inSheet(it)) }
    }

    private fun inSheet(text: String): Int =
        composeRule
            .onAllNodes(textMatcher(text, substring = true) and hasAnyAncestor(hasTestTag(STEP_UP_SHEET)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .size

    private fun onScreen(text: String): Int =
        composeRule.onAllNodes(textMatcher(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().size

    private companion object {
        const val PAYOUT = "/v1/me/payout-account"
        const val MASKED_A = "138****5678"
        const val MASKED_B = "137****0002"
        const val MASKED_NEW = "139****1234"

        /** 与 [PHONE_OLD] 前 3 后 4 相同的测试号。 */
        const val PHONE_SAME_MASK = "13800015678"
        const val HOLD_S = 60L
        const val LIMITED_MS = 60_000L

        /** 换号之后的几次 GET /v1/me 都失败（页面自己的重取也算）。 */
        const val FAILURES = 8
    }
}
