package com.couli.app.wallet.labor

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.wallet.StepUpTokenCache
import com.couli.core.wallet.WalletGates
import com.couli.feature.wallet.LaborAgreementScreen
import com.couli.feature.wallet.LaborAgreementViewModel
import com.couli.feature.wallet.LocalWalletCallbackTap
import com.couli.feature.wallet.PageHooks
import com.couli.feature.wallet.RemoteLaborBackend
import com.couli.feature.wallet.WalletApi
import com.couli.feature.wallet.WalletCallbackTap
import com.couli.feature.wallet.WalletDeps
import com.couli.feature.wallet.WalletPageConfig
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 劳务协议改版重签、签署时版本已变、签署后的复查（BR-WDR-31、BR-TEXT-14 表 C labor_agreement.resign_hint；design/specs/app-labor-agreement.md
 * 第 1、2、4 节）：真实页面 → 控制器 → [RemoteLaborBackend]，只替换 [WalletApi] 与取全文的函数；响应形状取契约样例。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 场景逐条一个用例
class LaborResignPageTest {
    @get:Rule val rule = createComposeRule()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val env = LaborRemoteEnv()
    private val inner = LaborRemoteApi()
    private val api = HeldApi(inner)
    private val tap = Tap()
    private var backs = 0
    private var keys = 0
    private var leave: () -> Unit = {}
    private lateinit var model: LaborAgreementViewModel

    /** 第 n 次（从 0 起）读取、签署的回答。 */
    private var getReply: (Int) -> ApiResult = { LaborResults.ok(agreement(OLD, signed = JsonPrimitive(1))) }
    private var signReply: (Int) -> ApiResult = { LaborResults.ok("{}") }

    @After fun close() = scope.cancel()

    // ---------------------------------------------------------------- 改版提示

    @Test fun signedAnOlderVersionShowsTheResignHintInsteadOfTheIntro() {
        launch()
        assertEquals("签过旧版本：显示改版提示", 1, texts(RESIGN_HINT))
        assertEquals("改版提示代替首次签署的说明句", 0, texts(INTRO))
        assertEquals("不沿用旧版本的勾选", ToggleableState.Off, checkState())
        tag(WalletTags.LABOR_SIGN).assertIsNotEnabled()
        assertTrue("进页不签署", signs().isEmpty())
    }

    @Test fun neverSignedShowsTheIntroOnly() {
        getReply = { LaborResults.ok(agreement(OLD, signed = JsonNull)) }
        launch()
        assertEquals("signed_version 为 null：首次签署", 1, texts(INTRO))
        assertEquals("没签过不说「已更新」", 0, texts(RESIGN_HINT))
    }

    @Test fun missingSignedVersionIsTreatedAsNeverSigned() {
        getReply = { LaborResults.ok(agreement(OLD, signed = null)) }
        launch()
        assertEquals("缺 signed_version：不推断签过旧版本", 0, texts(RESIGN_HINT))
        assertEquals(1, texts(INTRO))
    }

    @Test fun currentVersionAlreadySignedShowsNoResignHint() {
        getReply = { LaborResults.ok(agreement(OLD, signed = JsonPrimitive(OLD), needSign = false)) }
        launch()
        assertEquals("need_sign=false：不提示重签", 0, texts(RESIGN_HINT))
    }

    /** 新版本没有标记需重签：签过的旧版本仍然有效（need_sign=false），不说「需要重新阅读并签署」。 */
    @Test fun olderSignatureThatIsStillValidShowsNoResignHint() {
        getReply = { LaborResults.ok(agreement(OLD, signed = JsonPrimitive(1), needSign = false)) }
        launch()
        assertEquals("need_sign=false：不提示重签", 0, texts(RESIGN_HINT))
        assertTrue("进页不签署", signs().isEmpty())
    }

    // ---------------------------------------------------------------- 当前版本已经签过

    @Test fun currentVersionAlreadySignedCannotBeTickedOrSigned() {
        getReply = { LaborResults.ok(agreement(OLD, signed = JsonPrimitive(OLD), needSign = false)) }
        launch()
        assertCannotTickOrSign()
        assertTrue("零签署请求", signs().isEmpty())
    }

    /** 10004 之后重读，当前版本已经在别的设备签过：按已签处理。 */
    @Test fun versionSignedOnAnotherDeviceCannotBeSignedAgain() {
        getReply = { n ->
            LaborResults.ok(
                if (n == 0) agreement(OLD, signed = JsonPrimitive(1)) else agreement(NEW, signed = JsonPrimitive(NEW), needSign = false),
            )
        }
        signReply = { n -> if (n == 0) stale() else LaborResults.ok("{}") }
        launch()
        checkAndSign()
        assertEquals("收到 10004：重新拉一次", 2, gets())
        assertEquals("已签当前版本：不说需要重新签署", 0, texts(RESIGN_HINT))
        assertFalse("没有要签的：不留签署错误", shown(WalletTags.LABOR_ERROR))
        assertCannotTickOrSign()
        assertEquals("重读之后零签署请求", 1, signs().size)
    }

    // ---------------------------------------------------------------- 签署时版本已变（10004 labor_agreement）

    @Test fun staleVersionReloadsTheTextClearsTheCheckAndNeverSignsByItself() {
        getReply = ::upgradedThenSigned
        signReply = { n -> if (n == 0) stale() else LaborResults.ok("{}") }
        launch()
        checkAndSign()
        assertEquals("收到 10004：重新拉一次全文", 2, gets())
        assertEquals("显示新版本的全文", 1, texts(body(NEW)))
        assertEquals("旧全文不再显示", 0, texts(body(OLD)))
        assertEquals("不沿用旧版本的勾选", ToggleableState.Off, checkState())
        tag(WalletTags.LABOR_SIGN).assertIsNotEnabled()
        assertEquals("签过旧版本：显示改版提示", 1, texts(RESIGN_HINT))
        assertEquals("不自动重签", 1, signs().size)
        assertEquals("停在本页", 0, backs)
        // 没有重新勾选，点【同意并签署】不发
        tag(WalletTags.LABOR_SIGN).performClick()
        rule.waitForIdle()
        assertEquals(1, signs().size)
        checkAndSign()
        assertEquals("用户重新勾选后才签第 2 次", 2, signs().size)
        val (first, second) = signs().map(::json)
        assertEquals(OLD.toString(), first.text("version"))
        assertEquals("签的是新版本", NEW.toString(), second.text("version"))
        assertEquals("摘要是新全文的", sha(NEW), second.text("text_sha256"))
        assertNotEquals("新版本用新键", signs()[0].idempotencyKey, signs()[1].idempotencyKey)
        assertEquals("签成后回上一页一次", 1, backs)
    }

    @Test fun staleVersionForAFirstTimeSignerReloadsWithoutTheResignHint() {
        getReply = { n -> LaborResults.ok(agreement(if (n == 0) OLD else NEW, signed = JsonNull)) }
        signReply = { stale() }
        launch()
        checkAndSign()
        assertEquals("重新拉一次全文", 2, gets())
        assertEquals("显示新版本的全文", 1, texts(body(NEW)))
        assertEquals(ToggleableState.Off, checkState())
        assertEquals("从未签过：不显示改版提示", 0, texts(RESIGN_HINT))
        assertEquals("不自动重签", 1, signs().size)
    }

    @Test fun reloadFailureAfterStaleVersionCannotSignTheOldTextAndCanRetry() {
        getReply = { n ->
            when (n) {
                0 -> LaborResults.ok(agreement(OLD, signed = JsonPrimitive(1)))
                1 -> LaborResults.fail(50001)
                else -> LaborResults.ok(agreement(NEW, signed = JsonPrimitive(1)))
            }
        }
        signReply = { stale() }
        launch()
        checkAndSign()
        assertEquals("重新拉过一次", 2, gets())
        assertEquals("旧全文不再给人签", 0, texts(body(OLD)))
        tag(WalletTags.LABOR_SIGN).assertIsNotEnabled()
        rule.onNodeWithText("重试", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("【重试】拉到新全文", 1, texts(body(NEW)))
        assertEquals(ToggleableState.Off, checkState())
        assertEquals("一直没有自动重签", 1, signs().size)
    }

    /** 结果未知不是版本已变：保留勾选与全文，不重新拉取，用户可直接再点。 */
    @Test fun disconnectKeepsTheCheckAndDoesNotReload() {
        signReply = { LaborResults.disconnect(null) }
        launch()
        checkAndSign()
        assertEquals("不重新拉取", 1, gets())
        assertEquals("保留勾选", ToggleableState.On, checkState())
        assertEquals("全文还在", 1, texts(body(OLD)))
        tag(WalletTags.LABOR_SIGN).assertIsEnabled()
        assertEquals(0, backs)
    }

    // ---------------------------------------------------------------- 旧协议页面上的回调

    /** 按旧全文画出的勾选回调，在新全文显示之后才执行：不替用户勾选新版，也不取消用户对新版的勾选。 */
    @Test fun lateTickOfTheOldTextDoesNotChangeTheNewOne() {
        getReply = ::upgradedThenSigned
        signReply = { stale() }
        launch()
        val oldTick = tap.click(WalletTags.LABOR_CHECK)
        checkAndSign()
        assertEquals("前提：新全文已显示", 1, texts(body(NEW)))
        fire(oldTick)
        assertEquals("不勾选新版", ToggleableState.Off, checkState())
        tag(WalletTags.LABOR_SIGN).assertIsNotEnabled()
        tag(WalletTags.LABOR_CHECK).performClick()
        rule.waitForIdle()
        fire(oldTick)
        assertEquals("用户自己的勾选不变", ToggleableState.On, checkState())
        assertEquals("零新增签署", 1, signs().size)
    }

    /** 按旧全文画出的【同意并签署】，在用户勾选新版之后才执行：不提交新版。 */
    @Test fun lateSignOfTheOldTextDoesNotSubmitTheNewOne() {
        getReply = ::upgradedThenSigned
        signReply = { n -> if (n == 0) stale() else LaborResults.ok("{}") }
        launch()
        tag(WalletTags.LABOR_CHECK).performClick()
        rule.waitForIdle()
        val oldSign = tap.click(WalletTags.LABOR_SIGN)
        tag(WalletTags.LABOR_SIGN).performClick()
        rule.waitForIdle()
        assertEquals("前提：新全文已显示", 1, texts(body(NEW)))
        tag(WalletTags.LABOR_CHECK).performClick()
        rule.waitForIdle()
        fire(oldSign)
        assertEquals("零新增签署", 1, signs().size)
        assertEquals("停在本页", 0, backs)
        assertEquals("勾选不变", ToggleableState.On, checkState())
        tag(WalletTags.LABOR_SIGN).performClick()
        rule.waitForIdle()
        assertEquals("用户自己点才签", listOf(OLD, NEW).map(Int::toString), signs().map { json(it).text("version") })
    }

    /** 新全文还在读取时旧回调到达：读完仍是未勾选、没有新的签署。 */
    @Test fun oldCallbacksDuringTheReloadDoNothing() {
        val hold = CompletableDeferred<Unit>()
        api.getHolds[1] = hold
        getReply = ::upgradedThenSigned
        signReply = { stale() }
        launch()
        val oldTick = tap.click(WalletTags.LABOR_CHECK)
        tag(WalletTags.LABOR_CHECK).performClick()
        rule.waitForIdle()
        val oldSign = tap.click(WalletTags.LABOR_SIGN)
        tag(WalletTags.LABOR_SIGN).performClick()
        rule.waitForIdle()
        assertEquals("前提：重读在途", 2, gets())
        fire(oldTick)
        fire(oldSign)
        hold.complete(Unit)
        rule.waitForIdle()
        assertEquals(1, texts(body(NEW)))
        assertEquals(ToggleableState.Off, checkState())
        assertEquals("零新增签署", 1, signs().size)
    }

    // ---------------------------------------------------------------- 签署成功后的复查

    @Test fun signingReadsTheServerRecordOnceMoreAndLeavesOnce() {
        val hold = CompletableDeferred<Unit>()
        api.getHolds[1] = hold
        getReply = { n -> LaborResults.ok(if (n == 0) agreement(OLD, signed = JsonNull) else signedNow(OLD)) }
        launch()
        checkAndSign()
        assertEquals("签署成功后再取一次", 2, gets())
        tag(WalletTags.LABOR_SIGN).performClick()
        rule.waitForIdle()
        assertEquals("复查期间不重复签署", 1, signs().size)
        hold.complete(Unit)
        rule.waitForIdle()
        assertEquals("回上一页一次", 1, backs)
        assertOnlySignedOnce()
    }

    @Test fun failedCheckAfterSigningStillLeavesOnce() = leavesWhenTheCheckAnswers(LaborResults.fail(50001))

    @Test fun disconnectedCheckAfterSigningStillLeavesOnce() = leavesWhenTheCheckAnswers(LaborResults.disconnect(null))

    /** 复查时又发布了需重签的新版本：以服务端记录为准，重新展示全文、由用户再勾选、再签。 */
    @Test fun checkFindingANewerVersionShowsItInsteadOfLeaving() {
        getReply = { n ->
            LaborResults.ok(
                when (n) {
                    0 -> agreement(OLD, signed = JsonPrimitive(1))
                    1 -> agreement(NEW, signed = JsonPrimitive(OLD))
                    else -> signedNow(NEW)
                },
            )
        }
        launch()
        checkAndSign()
        assertEquals("显示新版本的全文", 1, texts(body(NEW)))
        assertEquals("改版提示", 1, texts(RESIGN_HINT))
        assertEquals("不沿用旧版本的勾选", ToggleableState.Off, checkState())
        assertEquals("不自动重签", 1, signs().size)
        assertEquals("新版本还没签：停在本页", 0, backs)
        checkAndSign()
        assertEquals(listOf(OLD, NEW).map(Int::toString), signs().map { json(it).text("version") })
        assertEquals("签完新版本才回上一页", 1, backs)
    }

    @Test fun lateCheckOfThePreviousAccountDoesNotLeaveTheNewSessionsPage() {
        val hold = CompletableDeferred<Unit>()
        api.getHolds[1] = hold
        getReply = { n -> LaborResults.ok(if (n == 1) signedNow(OLD) else agreement(OLD, signed = JsonNull)) }
        launch()
        checkAndSign()
        rule.runOnIdle {
            env.user = "user-b"
            env.epoch += 1
            model.controller.onSessionChanged()
        }
        rule.waitForIdle()
        hold.complete(Unit)
        rule.waitForIdle()
        assertEquals("不替新会话关页面", 0, backs)
        assertEquals("新会话读自己的协议", 1, texts(body(OLD)))
        assertEquals(ToggleableState.Off, checkState())
        assertEquals(1, signs().size)
    }

    @Test fun lateCheckAfterLeavingDoesNotLeaveAgain() {
        val hold = CompletableDeferred<Unit>()
        api.getHolds[1] = hold
        getReply = { n -> LaborResults.ok(if (n == 0) agreement(OLD, signed = JsonNull) else signedNow(OLD)) }
        launch()
        checkAndSign()
        rule.runOnIdle { leave() }
        hold.complete(Unit)
        rule.waitForIdle()
        assertEquals("已离页：不再多退一页", 0, backs)
    }

    /** 后台里签成，回来之前登录世代已经变了、清空通知还没到：不替新账号执行返回。 */
    @Test fun signedInTheBackgroundDoesNotLeaveForAnotherLogin() {
        val hold = CompletableDeferred<Unit>()
        api.signHold = hold
        getReply = { n -> LaborResults.ok(if (n == 0) agreement(OLD, signed = JsonNull) else signedNow(OLD)) }
        launch()
        checkAndSign()
        rule.runOnIdle { model.controller.onVisibility(false) }
        hold.complete(Unit)
        rule.waitForIdle()
        assertEquals("前提：不可见时不返回", 0, backs)
        rule.runOnIdle {
            env.user = "user-b"
            env.epoch += 1
            model.controller.onVisibility(true)
        }
        rule.waitForIdle()
        assertEquals("不替新账号返回", 0, backs)
    }

    // ---------------------------------------------------------------- 迟到的结果

    @Test fun lateStaleResultOfThePreviousAccountDoesNotTouchTheNewSession() {
        val hold = CompletableDeferred<Unit>()
        api.signHold = hold
        signReply = { stale() }
        launch()
        checkAndSign()
        assertEquals("前提：签署在途", 1, signs().size)
        rule.runOnIdle {
            env.user = "user-b"
            env.epoch += 1
            model.controller.onSessionChanged()
        }
        rule.waitForIdle()
        assertEquals("前提：新会话自己读了一次", 2, gets())
        tag(WalletTags.LABOR_CHECK).performClick()
        rule.waitForIdle()
        hold.complete(Unit)
        rule.waitForIdle()
        assertEquals("上一个账号的 10004 不触发新会话重读", 2, gets())
        assertEquals("也不清新会话的勾选", ToggleableState.On, checkState())
        assertEquals("新会话没有签署过", 1, signs().size)
    }

    @Test fun lateStaleResultAfterLeavingDoesNotReload() {
        val hold = CompletableDeferred<Unit>()
        api.signHold = hold
        signReply = { stale() }
        launch()
        checkAndSign()
        rule.runOnIdle { leave() }
        hold.complete(Unit)
        rule.waitForIdle()
        assertEquals("已离页不再读取", 1, gets())
    }

    // ---------------------------------------------------------------- 搭建

    /** 第一次读到旧版（签过第 1 版），之后读到需重签的新版；签完新版后读到已签。 */
    private fun upgradedThenSigned(n: Int): ApiResult =
        LaborResults.ok(
            when (n) {
                0 -> agreement(OLD, signed = JsonPrimitive(1))
                1 -> agreement(NEW, signed = JsonPrimitive(1))
                else -> signedNow(NEW)
            },
        )

    private fun signedNow(version: Int): JsonObject = agreement(version, signed = JsonPrimitive(version), needSign = false)

    private fun leavesWhenTheCheckAnswers(answer: ApiResult) {
        getReply = { n -> if (n == 0) LaborResults.ok(agreement(OLD, signed = JsonNull)) else answer }
        launch()
        checkAndSign()
        assertEquals("签署已成功：回上一页一次", 1, backs)
        assertOnlySignedOnce()
    }

    /** 整个过程只读协议、签一次、再读一次；没有别的写请求（提现不自动重放）。 */
    private fun assertOnlySignedOnce() =
        assertEquals(
            listOf(LaborContract.GET_OPERATION, LaborContract.SIGN_OPERATION, LaborContract.GET_OPERATION),
            inner.calls.map { it.operationId },
        )

    /** 勾选、签署控件在不在都行；在的话点了也勾不上、签不了。 */
    private fun assertCannotTickOrSign() {
        pressIfShown(WalletTags.LABOR_CHECK)
        if (shown(WalletTags.LABOR_CHECK)) assertNotEquals("已签当前版本：不能再勾选", ToggleableState.On, checkState())
        if (shown(WalletTags.LABOR_SIGN)) tag(WalletTags.LABOR_SIGN).assertIsNotEnabled()
        pressIfShown(WalletTags.LABOR_SIGN)
    }

    private fun shown(tag: String): Boolean = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun pressIfShown(tag: String) {
        if (shown(tag)) tag(tag).performClick()
        rule.waitForIdle()
    }

    private fun fire(callback: () -> Unit) {
        rule.runOnUiThread(callback)
        rule.waitForIdle()
    }

    private fun launch() {
        inner.answer = { call ->
            when (call.operationId) {
                LaborContract.GET_OPERATION -> getReply(gets() - 1)
                LaborContract.SIGN_OPERATION -> signReply(signs().size - 1)
                else -> ApiResult.LocalReject("unexpected_${call.operationId}")
            }
        }
        val backend =
            RemoteLaborBackend(
                api = api,
                fetchText = { _, expected -> listOf(OLD, NEW).firstOrNull { sha(it) == expected }?.let(::body) },
                account = { env.user },
                newKey = { "labor-key-%04d".format(++keys) },
            )
        val deps =
            WalletDeps(
                api = api,
                env = env,
                gates = WalletGates(scope) { NOW },
                tokens = StepUpTokenCache(),
                cache = null,
                mask = null,
                realname = null,
                labor = backend,
                clock = { NOW },
                service = scope,
            )
        val config = WalletPageConfig(deps, onBack = { backs += 1 }, hooks = PageHooks(bindLeave = { leave = it }))
        rule.setContent {
            CouliTheme(darkTheme = false) {
                // 与页面内 viewModel {} 同键，取到的就是页面使用的那一个
                model = viewModel { LaborAgreementViewModel(config) }
                CompositionLocalProvider(LocalWalletCallbackTap provides tap) { LaborAgreementScreen(config) }
            }
        }
        rule.waitForIdle()
        assertEquals("前提：读到全文", 1, rule.onAllNodesWithTag(WalletTags.LABOR_TEXT).fetchSemanticsNodes().size)
    }

    private fun checkAndSign() {
        assertEquals("前提：未勾选", ToggleableState.Off, checkState())
        tag(WalletTags.LABOR_CHECK).performClick()
        rule.waitForIdle()
        tag(WalletTags.LABOR_SIGN).performClick()
        rule.waitForIdle()
    }

    private fun gets(): Int = inner.of(LaborContract.GET_OPERATION).size

    private fun signs(): List<ApiCall> = inner.of(LaborContract.SIGN_OPERATION)

    private fun tag(tag: String): SemanticsNodeInteraction = rule.onNodeWithTag(tag)

    private fun checkState(): ToggleableState? =
        tag(WalletTags.LABOR_CHECK).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)

    private fun texts(text: String): Int = rule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun json(call: ApiCall): JsonObject = Json.parseToJsonElement(checkNotNull(call.body)).jsonObject

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    /** 契约样例 needSign 换版本与摘要；[signed] 为 null 时不带 signed_version。 */
    private fun agreement(
        version: Int,
        signed: JsonElement?,
        needSign: Boolean = true,
    ): JsonObject {
        val base = LaborContract.needSign - "signed_version" - "signed_at"
        val patch =
            mapOf(
                "version" to JsonPrimitive(version),
                "text_sha256" to JsonPrimitive(sha(version)),
                "need_sign" to JsonPrimitive(needSign),
            )
        return JsonObject(base + patch + signed?.let { mapOf("signed_version" to it) }.orEmpty())
    }

    private fun stale(): ApiResult = LaborResults.fail(STALE, """{"consent_type":"labor_agreement"}""")

    private fun sha(version: Int): String = version.toString().repeat(SHA_LENGTH)

    private fun body(version: Int): String = "劳务协议测试正文第 $version 版（测试替身）"

    /** 页面交给控件的最新回调（按 testTag）。 */
    private class Tap : WalletCallbackTap {
        private val callbacks = mutableMapOf<String, Function<*>>()

        override fun record(
            tag: String,
            callback: Function<*>,
        ) {
            callbacks[tag] = callback
        }

        @Suppress("UNCHECKED_CAST")
        fun click(tag: String): () -> Unit = checkNotNull(callbacks[tag]) { "页面没有登记 $tag 的回调" } as () -> Unit
    }

    /** 签署的回答、第 n 次（从 0 起）读取的回答可以挂住（先记账再等）。 */
    private class HeldApi(
        private val inner: LaborRemoteApi,
    ) : WalletApi by inner {
        var signHold: CompletableDeferred<Unit>? = null
        val getHolds = mutableMapOf<Int, CompletableDeferred<Unit>>()

        override suspend fun send(call: ApiCall): ApiResult {
            val result = inner.send(call)
            if (call.operationId == LaborContract.GET_OPERATION) getHolds[inner.of(call.operationId).size - 1]?.await()
            if (call.operationId == LaborContract.SIGN_OPERATION) signHold?.await()
            return result
        }
    }

    private companion object {
        const val OLD = 2
        const val NEW = 3
        const val STALE = 10004
        const val SHA_LENGTH = 64
        const val NOW = 1_000_000L
        const val RESIGN_HINT = "劳务协议已更新，需要重新阅读并签署后才能提现"
        val INTRO =
            com.couli.core.wallet.WalletDraftTexts
                .text("labor.intro")
    }
}
