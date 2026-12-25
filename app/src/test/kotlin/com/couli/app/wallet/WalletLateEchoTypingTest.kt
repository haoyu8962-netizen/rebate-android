package com.couli.app.wallet

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PendingKeyRecord
import com.couli.core.network.PendingTarget
import com.couli.core.network.ReplayMode
import com.couli.core.network.SessionIdentity
import com.couli.core.wallet.PayoutAccountForm
import com.couli.core.wallet.StepUpTokenCache
import com.couli.core.wallet.WalletDraftTexts
import com.couli.core.wallet.WalletGates
import com.couli.core.wallet.WithdrawAmountInput
import com.couli.feature.wallet.PageHooks
import com.couli.feature.wallet.PayoutAccountController
import com.couli.feature.wallet.PayoutAccountScreen
import com.couli.feature.wallet.RealNameBackend
import com.couli.feature.wallet.RealNameScreen
import com.couli.feature.wallet.WalletApi
import com.couli.feature.wallet.WalletDeps
import com.couli.feature.wallet.WalletEnv
import com.couli.feature.wallet.WalletPageConfig
import com.couli.feature.wallet.WalletTags
import com.couli.feature.wallet.WithdrawController
import com.couli.feature.wallet.WithdrawScreen
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * 钱包 7 个输入框（提现金额、收款账号、实名）的快速输入：真实页面接真实控制器。[hold] 期间时钟停着、页面生命周期降到 CREATED，跟着生命周期
 * 收状态的写法收不到新值（用来重现回写晚到；真机上晚到的原因不止这一种）。每次重画后，屏幕上的内容都必须是控制器收下的内容。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("TooManyFunctions") // 每个输入框与每种过滤一个场景
class WalletLateEchoTypingTest {
    @get:Rule val rule = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val env = Env()
    private val api = FakeApi()
    private var session: (() -> Unit)? = null
    private val lifecycle =
        object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }

    @Before
    fun start() {
        lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED
    }

    @After
    fun tearDown() = scope.cancel()

    private class Env : WalletEnv {
        var epoch = 1L
        var user = "user-a"

        /** 身份此刻读不出：控制器不收输入，也不放行提交。 */
        var unknown = false

        override fun loggedIn() = true

        override fun identitySnapshot(): SessionIdentity = if (unknown) SessionIdentity.unknown(epoch) else super.identitySnapshot()

        override fun sessionEpoch() = epoch

        override fun account() = user

        override fun configData(): JsonObject? = null

        override fun appVersion() = "1.0.0"

        override fun earningsSince(): String? = null

        override fun open(
            route: String,
            params: JsonObject,
        ) = Unit

        override fun replaceTop(
            route: String,
            params: JsonObject,
            entryId: String?,
        ) = Unit

        override fun copy(text: String) = true

        override fun forceUpdate() = Unit

        override fun stepUpPhone(account: String) = "13800005678"
    }

    private class FakeApi : WalletApi {
        val calls = mutableListOf<ApiCall>()

        /** 非空时带金额的估算停在网络上不回来（真实网络总有这一段；秒回会让页头版本先变，旧按钮靠版本核对就拦下了）。 */
        var slowEstimate: CompletableDeferred<Unit>? = null

        /** 提现提交依次得到的结果；用完之后是本地拒绝（没有发出）。 */
        val withdrawAnswers = ArrayDeque<ApiResult>()

        override fun pendingFor(operationId: String): PendingKeyRecord? = null

        override fun restorePending() = true

        override suspend fun confirmPending(
            operationId: String,
            stepUpToken: String?,
            target: PendingTarget,
        ): ApiResult = error("not used")

        override suspend fun abandonPending(
            operationId: String,
            target: PendingTarget,
        ): ApiResult = error("not used")

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            if (call.operationId == WithdrawController.RULES_OPERATION && call.query != null) slowEstimate?.await()
            return when (call.operationId) {
                WithdrawController.RULES_OPERATION -> ok(RULES_OK)
                PayoutAccountController.GET_OPERATION -> ok("{}")
                WithdrawController.OPERATION -> withdrawAnswers.removeFirstOrNull() ?: ApiResult.LocalReject("not_used")
                else -> ApiResult.LocalReject("not_used")
            }
        }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)

        private fun ok(data: String) = ApiResult.Success(Json.parseToJsonElement(data), "trace-000123", null)

        /** 某个写操作发出去的请求体。 */
        fun bodies(operationId: String): List<JsonObject> =
            calls.filter { it.operationId == operationId }.map { Json.parseToJsonElement(requireNotNull(it.body)).jsonObject }

        /** 带金额取 rules 的那些请求（估算）。 */
        fun estimates(): List<String> = calls.filter { it.operationId == WithdrawController.RULES_OPERATION }.mapNotNull { it.query }
    }

    private var keys = 0

    /** 实名提交时发出去的姓名与证件号。 */
    private val identities = mutableListOf<Pair<String, String>>()

    private fun show(page: @Composable (WalletPageConfig) -> Unit) {
        val deps =
            WalletDeps(
                api = api,
                env = env,
                gates = WalletGates(scope),
                tokens = StepUpTokenCache(),
                cache = null,
                mask = null,
                realname =
                    object : RealNameBackend {
                        override suspend fun submit(
                            name: String,
                            idNo: String,
                            idempotencyKey: String,
                        ): ApiResult {
                            identities += name to idNo
                            return ApiResult.LocalReject("not_used")
                        }
                    },
                labor = null,
                newKey = { "key-${++keys}" },
                service = scope,
            )
        val config = WalletPageConfig(deps, onBack = {}, hooks = PageHooks(bindSession = { session = it }))
        rule.setContent { CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) { page(config) } }
        rule.waitForIdle()
    }

    private fun hold() {
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.CREATED }
    }

    private fun release() {
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    /** 推进一帧；前后各等一次主线程排空（时钟停着，不会多走帧），状态变更才进得了这一帧。 */
    private fun frame() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    private fun key(
        tag: String,
        text: String,
    ) {
        rule.onNodeWithTag(tag, useUnmergedTree = true).performTextInput(text)
        frame()
    }

    /** 逐键输入，每键一帧，期间界面收不到业务回写。 */
    private fun typeFast(
        tag: String,
        text: String,
    ) {
        rule.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
        hold()
        text.forEach { key(tag, it.toString()) }
        release()
    }

    private fun shown(tag: String): String =
        rule
            .onNodeWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    private fun chooseBank() {
        rule.onNodeWithTag(WalletTags.PAYOUT_METHOD_BANK, useUnmergedTree = true).performClick()
        rule.waitForIdle()
    }

    private fun click(tag: String) {
        val node = rule.onNodeWithTag(tag, useUnmergedTree = true)
        // 底部按钮不在滚动区里，滚不了就直接点
        runCatching { node.performScrollTo() }
        node.performClick()
        rule.waitForIdle()
    }

    /** 时钟停着点一下，只走一帧。 */
    private fun clickHeld(tag: String) {
        rule.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        frame()
    }

    /** 把整段内容换成 [text]，只走一帧。 */
    private fun replaceHeld(
        tag: String,
        text: String,
    ) {
        rule.onNodeWithTag(tag, useUnmergedTree = true).performTextReplacement(text)
        frame()
    }

    private fun amounts() = api.bodies(WithdrawController.OPERATION).map { it.getValue("amount_fen").jsonPrimitive.long }

    private fun payout(field: String) = api.bodies(PayoutAccountController.OPERATION).map { it.getValue(field).jsonPrimitive.content }

    // ---------------------------------------------------------------- 按键次序

    @Test
    fun withdrawAmountKeepsTheTypedOrderAndIsWhatGetsSubmitted() {
        show { WithdrawScreen(it) }
        typeFast(WalletTags.WITHDRAW_INPUT, "10.25")
        assertEquals("10.25", shown(WalletTags.WITHDRAW_INPUT))
        click(WalletTags.WITHDRAW_SUBMIT)
        assertEquals(listOf(1025L), amounts())
    }

    @Test
    fun realNameFieldsKeepTheTypedOrderAndAreWhatGetsSubmitted() {
        show { RealNameScreen(it) }
        typeFast(WalletTags.REALNAME_NAME, "张三丰")
        typeFast(WalletTags.REALNAME_ID, "11010119900307123x")
        assertEquals("张三丰", shown(WalletTags.REALNAME_NAME))
        assertEquals("11010119900307123X", shown(WalletTags.REALNAME_ID))
        click(WalletTags.REALNAME_SUBMIT)
        click(WalletTags.CONSENT_CHECK)
        click(WalletTags.CONSENT_OK)
        assertEquals(listOf("张三丰" to "11010119900307123X"), identities)
    }

    @Test
    fun alipayFieldsKeepTheTypedOrderAndAreWhatGetsSaved() {
        show { PayoutAccountScreen(it) }
        typeFast(WalletTags.PAYOUT_LOGON, "ab12@example.com")
        typeFast(WalletTags.PAYOUT_PAYEE, "李小明")
        assertEquals("ab12@example.com", shown(WalletTags.PAYOUT_LOGON))
        assertEquals("李小明", shown(WalletTags.PAYOUT_PAYEE))
        click(WalletTags.PAYOUT_SAVE)
        assertEquals(listOf("ab12@example.com"), payout(PayoutAccountForm.ALIPAY_LOGON_ID))
        assertEquals(listOf("李小明"), payout(PayoutAccountForm.PAYEE_NAME))
    }

    @Test
    fun bankFieldsKeepTheTypedOrderAndAreWhatGetsSaved() {
        show { PayoutAccountScreen(it) }
        chooseBank()
        typeFast(WalletTags.PAYOUT_CARD, "6222 0212-3456")
        typeFast(WalletTags.PAYOUT_BANK_NAME, "测试银行")
        assertEquals("6222 0212-3456", shown(WalletTags.PAYOUT_CARD))
        assertEquals("测试银行", shown(WalletTags.PAYOUT_BANK_NAME))
        typeFast(WalletTags.PAYOUT_PAYEE, "李小明")
        click(WalletTags.PAYOUT_SAVE)
        assertEquals(listOf("6222 0212-3456"), payout(PayoutAccountForm.CARD_NO))
        assertEquals(listOf("测试银行"), payout(PayoutAccountForm.BANK_NAME))
        assertEquals(listOf("李小明"), payout(PayoutAccountForm.PAYEE_NAME))
    }

    // ---------------------------------------------------------------- 控制器不收的输入

    /** 误按一个不收的字符、紧接着又按对的：不收的那个不出现，后面的不跟着丢。 */
    @Test
    fun aRefusedKeyDoesNotTakeTheFollowingKeysWithIt() {
        show { WithdrawScreen(it) }
        typeFast(WalletTags.WITHDRAW_INPUT, "1a2.3.45")
        assertEquals("12.34", shown(WalletTags.WITHDRAW_INPUT))
    }

    @Test
    fun aRefusedKeyIsGoneByTheNextFrame() {
        show { PayoutAccountScreen(it) }
        chooseBank()
        rule.onNodeWithTag(WalletTags.PAYOUT_CARD, useUnmergedTree = true).performScrollTo()
        hold()
        key(WalletTags.PAYOUT_CARD, "62")
        key(WalletTags.PAYOUT_CARD, "a")
        assertEquals("62", shown(WalletTags.PAYOUT_CARD))
        key(WalletTags.PAYOUT_CARD, "2")
        assertEquals("622", shown(WalletTags.PAYOUT_CARD))
    }

    @Test
    fun keysBeyondTheLengthLimitAreGoneByTheNextFrame() {
        show { RealNameScreen(it) }
        hold()
        key(WalletTags.REALNAME_NAME, "名".repeat(NAME_MAX))
        key(WalletTags.REALNAME_NAME, "多")
        assertEquals("名".repeat(NAME_MAX), shown(WalletTags.REALNAME_NAME))
    }

    /** 身份一时读不出时改金额，控制器没收下：屏幕不能停在没收下的金额上，否则身份恢复后点提交，发出的与看到的不同。 */
    @Test
    fun anAmountRefusedWhileTheIdentityIsUnknownIsNeverShownAsIfAccepted() {
        show { WithdrawScreen(it) }
        typeFast(WalletTags.WITHDRAW_INPUT, "10")
        hold()
        env.unknown = true
        replaceHeld(WalletTags.WITHDRAW_INPUT, "1")
        env.unknown = false
        val seen = shown(WalletTags.WITHDRAW_INPUT)
        clickHeld(WalletTags.WITHDRAW_SUBMIT)
        release()
        assertEquals("10", seen)
        assertEquals(listOf(1000L), amounts())
    }

    @Test
    fun aPayoutAccountRefusedWhileTheIdentityIsUnknownIsNeverShownAsIfAccepted() {
        show { PayoutAccountScreen(it) }
        typeFast(WalletTags.PAYOUT_LOGON, "a@example.com")
        typeFast(WalletTags.PAYOUT_PAYEE, "李小明")
        hold()
        env.unknown = true
        replaceHeld(WalletTags.PAYOUT_LOGON, "b@example.com")
        env.unknown = false
        val seen = shown(WalletTags.PAYOUT_LOGON)
        clickHeld(WalletTags.PAYOUT_SAVE)
        release()
        assertEquals("a@example.com", seen)
        assertEquals(listOf("a@example.com"), payout(PayoutAccountForm.ALIPAY_LOGON_ID))
    }

    // ---------------------------------------------------------------- 业务主动改值

    /** 【全部提现】的金额恰好等于刚才输入过的中间值：下一帧就换上，之后误按不改回去，还能接着改，提交的就是屏幕上的。 */
    @Test
    fun fillAllWinsAtOnceEvenWhenItEqualsAnEarlierKeystroke() {
        show { WithdrawScreen(it) }
        hold()
        "12.3".forEach { key(WalletTags.WITHDRAW_INPUT, it.toString()) }
        clickHeld(WalletTags.WITHDRAW_ALL)
        assertEquals("12", shown(WalletTags.WITHDRAW_INPUT))
        key(WalletTags.WITHDRAW_INPUT, "a")
        assertEquals("12", shown(WalletTags.WITHDRAW_INPUT))
        release()
        assertEquals("12", shown(WalletTags.WITHDRAW_INPUT))
        replaceHeld(WalletTags.WITHDRAW_INPUT, "11")
        rule.waitForIdle()
        assertEquals("11", shown(WalletTags.WITHDRAW_INPUT))
        click(WalletTags.WITHDRAW_SUBMIT)
        assertEquals(listOf(1100L), amounts())
    }

    @Test
    fun aQuickAmountWinsAtOnceEvenWhenItEqualsAnEarlierKeystroke() {
        show { WithdrawScreen(it) }
        hold()
        "50".forEach { key(WalletTags.WITHDRAW_INPUT, it.toString()) }
        clickHeld(WalletTags.WITHDRAW_QUICK_PREFIX + QUICK_FEN)
        assertEquals("5", shown(WalletTags.WITHDRAW_INPUT))
    }

    /** 会话换代清空表单：上一份身份证号下一帧就不在屏幕上，接着输入的内容里也没有它。 */
    @Test
    fun theOldIdNumberIsGoneAtOnceWhenTheSessionChanges() {
        show { RealNameScreen(it) }
        rule.onNodeWithTag(WalletTags.REALNAME_ID, useUnmergedTree = true).performScrollTo()
        hold()
        "1101".forEach { key(WalletTags.REALNAME_ID, it.toString()) }
        rule.runOnUiThread {
            env.user = "user-b"
            env.epoch += 1
            requireNotNull(session).invoke()
            lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        frame()
        assertEquals("", shown(WalletTags.REALNAME_ID))
        release()
        key(WalletTags.REALNAME_ID, "2")
        assertEquals("2", shown(WalletTags.REALNAME_ID))
    }

    /** 占位文字与刚输入的字不同时出现。 */
    @Test
    fun thePlaceholderLeavesWithTheFirstKey() {
        show { RealNameScreen(it) }
        val placeholder = WalletDraftTexts.text("realname.name_placeholder")
        assertEquals(1, rule.onAllNodesWithText(placeholder, useUnmergedTree = true).fetchSemanticsNodes().size)
        hold()
        key(WalletTags.REALNAME_NAME, "张")
        assertEquals("张", shown(WalletTags.REALNAME_NAME))
        assertEquals(0, rule.onAllNodesWithText(placeholder, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    // ---------------------------------------------------------------- 同一帧里的连续输入（真机键盘走的 InputConnection）

    /** 一次主线程执行里连续按键，中间没有重组：次序不乱，估算和提交都是屏幕上的金额。 */
    @Test
    fun keysWithinOneFrameKeepTheirOrder() {
        show { WithdrawScreen(it) }
        val keyboard = keyboard(WalletTags.WITHDRAW_INPUT)
        rule.runOnUiThread { "10.25".forEach { keyboard.commitText(it.toString(), 1) } }
        rule.waitForIdle()
        assertEquals("10.25", shown(WalletTags.WITHDRAW_INPUT))
        rule.runOnUiThread {
            ShadowLooper.idleMainLooper(WithdrawController.ESTIMATE_DEBOUNCE_MILLIS * 2, TimeUnit.MILLISECONDS)
        }
        rule.waitForIdle()
        assertEquals(listOf("amount_fen=1025"), api.estimates())
        click(WalletTags.WITHDRAW_SUBMIT)
        assertEquals(listOf(1025L), amounts())
    }

    /**
     * 点【全部提现】后同一帧又来一次按键：系统输入框的缓冲要到重组才对回新值，这一键仍接在旧金额后面（字符串版 `BasicTextField` 一直如此）。
     * 不保证是 12；画面刷新之后，屏幕上是多少就提交多少。
     */
    @Test
    fun aKeyInTheSameFrameAsFillAllSubmitsWhatIsShownAfterTheRedraw() {
        show { WithdrawScreen(it) }
        val keyboard = keyboard(WalletTags.WITHDRAW_INPUT)
        rule.runOnUiThread { keyboard.commitText("12.3", 1) }
        rule.waitForIdle()
        val fillAll =
            rule
                .onNodeWithTag(WalletTags.WITHDRAW_ALL, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
        rule.runOnUiThread {
            requireNotNull(fillAll.action).invoke()
            keyboard.commitText("4", 1)
        }
        submitsWhatIsShown()
    }

    /** 同一帧里不收的字符后面又按了对的：后一键可能一起丢（原因同上）；画面刷新之后，屏幕上是多少就提交多少。 */
    @Test
    fun aRefusedKeyWithinOneFrameSubmitsWhatIsShownAfterTheRedraw() {
        show { WithdrawScreen(it) }
        val keyboard = keyboard(WalletTags.WITHDRAW_INPUT)
        rule.runOnUiThread { "1.2.3".forEach { keyboard.commitText(it.toString(), 1) } }
        submitsWhatIsShown()
    }

    // ---------------------------------------------------------------- 屏幕还没画出最后一次改动就点【提交】

    /** 屏幕上还是 10.2，同一帧里又按了 4、紧接着点【提交】：不发；画出 10.24 之后再点才发，发的就是 10.24。 */
    @Test
    fun submitBeforeTheLastKeyIsDrawnSendsNothing() {
        show { WithdrawScreen(it) }
        val keyboard = keyboard(WalletTags.WITHDRAW_INPUT)
        rule.runOnUiThread { keyboard.commitText("10.2", 1) }
        rule.waitForIdle()
        assertEquals("10.2", shown(WalletTags.WITHDRAW_INPUT))
        val submit = tap(WalletTags.WITHDRAW_SUBMIT)
        rule.runOnUiThread {
            keyboard.commitText("4", 1)
            submit()
        }
        rule.waitForIdle()
        assertEquals(emptyList<Long>(), amounts())
        assertEquals("10.24", shown(WalletTags.WITHDRAW_INPUT))
        click(WalletTags.WITHDRAW_SUBMIT)
        assertEquals(listOf(1024L), amounts())
    }

    /** 【全部提现】、快捷档位改了金额而屏幕还没画出来：同样不发，画出来之后再点才发。 */
    @Test
    fun submitBeforeAFilledAmountIsDrawnSendsNothing() {
        show { WithdrawScreen(it) }
        typeFast(WalletTags.WITHDRAW_INPUT, "11")
        api.slowEstimate = CompletableDeferred()
        listOf(WalletTags.WITHDRAW_ALL, WalletTags.WITHDRAW_QUICK_PREFIX + QUICK_FEN).forEach { fill ->
            val change = tap(fill)
            val submit = tap(WalletTags.WITHDRAW_SUBMIT)
            rule.runOnUiThread {
                change()
                submit()
            }
            rule.waitForIdle()
            assertEquals(fill, emptyList<Long>(), amounts())
        }
        assertEquals("5", shown(WalletTags.WITHDRAW_INPUT))
        click(WalletTags.WITHDRAW_SUBMIT)
        assertEquals(listOf(QUICK_FEN), amounts())
    }

    /** 比的是金额不是文字：10.2 后面补个 0 还是同一笔钱，照常提交。 */
    @Test
    fun aTrailingZeroThatKeepsTheAmountDoesNotBlockSubmit() {
        show { WithdrawScreen(it) }
        val keyboard = keyboard(WalletTags.WITHDRAW_INPUT)
        rule.runOnUiThread { keyboard.commitText("10.2", 1) }
        rule.waitForIdle()
        val submit = tap(WalletTags.WITHDRAW_SUBMIT)
        rule.runOnUiThread {
            keyboard.commitText("0", 1)
            submit()
        }
        rule.waitForIdle()
        assertEquals(listOf(1020L), amounts())
    }

    // ---------------------------------------------------------------- 上一次没提成，改了金额再点【提交】

    /**
     * 令牌刷新（10002）、设备重新注册（10402）后的自动重发也用完了：每次都有明确答复，这个键没有结果未知。屏幕上已是 11 元，再点【提交】就用新键发
     * 11 元，不能按上一次的 10 元发；金额没改才沿用原键原体（BR-ID-10、BR-WDR-07）。
     */
    @Test
    fun aChangedAmountAfterTheAutomaticResendRanOutIsWhatGetsSubmitted() {
        api.withdrawAnswers += listOf(10002, 10402, 10002).map(::failure)
        show { WithdrawScreen(it) }
        listOf("10", "11", "12", "12").forEach { amount ->
            replaceHeld(WalletTags.WITHDRAW_INPUT, amount)
            rule.waitForIdle()
            assertEquals(amount, shown(WalletTags.WITHDRAW_INPUT))
            click(WalletTags.WITHDRAW_SUBMIT)
        }
        assertEquals(listOf(1000L, 1100L, 1200L, 1200L), amounts())
        val keys = api.calls.filter { it.operationId == WithdrawController.OPERATION }.map { it.idempotencyKey }
        assertEquals(listOf("key-1", "key-2", "key-3", "key-3"), keys)
    }

    private fun failure(code: Int): ApiResult =
        ApiResult.Failure(
            code,
            "",
            JsonObject(emptyMap()),
            "trace-000123",
            ErrorEffect(code, ErrorEffectKind.TOAST, ReplayMode.NONE, false),
            null,
        )

    /** 取屏幕上此刻这个按钮的点击动作：之后同一帧里调用它，等于用户点在还没重画的按钮上。 */
    private fun tap(tag: String): () -> Unit {
        val action =
            rule
                .onNodeWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action
        return { requireNotNull(action).invoke() }
    }

    private fun submitsWhatIsShown() {
        rule.waitForIdle()
        val seen = requireNotNull(WithdrawAmountInput.parse(shown(WalletTags.WITHDRAW_INPUT)))
        click(WalletTags.WITHDRAW_SUBMIT)
        assertEquals(listOf(seen), amounts())
    }

    /** 聚焦 [tag] 并取得系统给键盘的输入通道。 */
    private fun keyboard(tag: String): InputConnection {
        rule.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus)
        return rule.runOnIdle {
            val activity =
                ActivityLifecycleMonitorRegistry
                    .getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .single()
            requireNotNull(requireNotNull(textEditor(activity.window.decorView)).onCreateInputConnection(EditorInfo()))
        }
    }

    private fun textEditor(view: View): View? =
        when {
            view.onCheckIsTextEditor() && view.hasFocus() -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { textEditor(view.getChildAt(it)) }
            else -> null
        }

    private companion object {
        const val NAME_MAX = 64
        const val QUICK_FEN = 500L
        const val RULES_OK =
            """{"can_withdraw":true,"block_code":null,"block_reason":null,"max_withdrawable_fen":1200,"withdrawable_fen":1234,""" +
                """"daily_remaining":1,"monthly_remaining":10,"est_fee_fen":0,"est_tax_fen":0,"est_net_fen":1000,""" +
                """"quick_amounts_fen":[500,1000]}"""
    }
}
