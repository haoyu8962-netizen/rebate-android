package com.couli.app.me

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.couli.app.wallet.walletRenderedText
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiResult
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import com.couli.feature.me.MeTabScreen
import com.couli.feature.me.MeTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** 「我的」余额卡的页面环境（文案用正式接线的那一份），以及只看用户看得见、听得到的结果的读法。 */
@Suppress("TooManyFunctions") // 每种读法、操作一个入口
internal class MeBalanceHost(
    private val rule: ComposeContentTestRule,
) : AutoCloseable {
    private val service = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val visible = mutableStateOf(true)
    val api = MeBalanceApi()
    val env = MeBalanceEnv()
    lateinit var deps: MeDeps
    lateinit var mask: AmountMaskStore
    val controller get() = checkNotNull(deps.tab.bound)
    val opened: List<String> get() = env.ledger.opened.map { it.first }

    fun launch(hidden: Boolean = false) {
        context
            .getSharedPreferences("couli_amount_mask", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        mask = AmountMaskStore(context)
        if (hidden) mask.toggle()
        deps =
            MeDeps(
                api = api,
                env = env,
                gates = MeGates(service, clock = { MeVisualFixtures.now }),
                texts = AppMeTexts,
                clock = { MeVisualFixtures.now },
                service = service,
            )
        rule.setContent {
            CouliTheme {
                Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
                    if (visible.value) MeTabScreen(deps, mask)
                }
            }
        }
        rule.waitForIdle()
    }

    /** 下拉：页面主动读取，受限会话也会读资料。 */
    fun refresh() {
        rule.runOnIdle { controller.refresh(pull = true) }
        rule.waitForIdle()
    }

    fun answer(
        operation: String,
        index: Int,
        result: ApiResult,
    ) {
        rule.runOnIdle { api.answer(operation, index, result) }
        rule.waitForIdle()
    }

    fun signIn(
        account: String,
        epoch: Long,
    ) {
        rule.runOnIdle {
            env.ledger.identityFlow.value = env.identity().copy(account = account, epoch = epoch)
        }
        rule.waitForIdle()
    }

    fun leave() {
        rule.runOnIdle {
            deps.tab.leave()
            visible.value = false
        }
        rule.waitForIdle()
    }

    fun comeBack() {
        rule.runOnIdle { visible.value = true }
        rule.waitForIdle()
    }

    fun toggleMask() {
        rule.runOnIdle { mask.toggle() }
        rule.waitForIdle()
    }

    // ---------------------------------------------------------------- 看到的

    private fun nodes(
        unmerged: Boolean,
        match: (SemanticsNode) -> Boolean,
    ): List<SemanticsNode> = rule.onAllNodes(SemanticsMatcher("页面节点", match), useUnmergedTree = unmerged).fetchSemanticsNodes()

    /** 画出来的字，按页面上的先后。 */
    fun drawn(): List<String> = nodes(unmerged = true) { it.walletRenderedText() != null }.mapNotNull { it.walletRenderedText() }

    /** 画出来的字连成一串、去掉空白：标签与金额分成几段画都一样比。 */
    fun flat(): String = drawn().joinToString("").filterNot(Char::isWhitespace)

    /** 金额位上的内容（金额、占位、遮罩），按页面上的先后。 */
    fun amounts(): List<String> = drawn().flatMap { text -> AMOUNT.findAll(text).map { it.value } }

    fun drawnCount(text: String): Int = drawn().count { it == text }

    /** 读屏逐项读出来的话：有名称的读名称，没有的读字。 */
    fun spoken(): List<String> =
        nodes(unmerged = false) { true }.flatMap { node ->
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
                .ifEmpty {
                    node.config
                        .getOrNull(SemanticsProperties.Text)
                        .orEmpty()
                        .map { it.text }
                }
        }

    fun assertAmounts(vararg expected: String) = assertEquals("金额位：${drawn()}", expected.toList(), amounts())

    fun assertShows(text: String) = assertTrue("应写「$text」：${drawn()}", text in flat())

    fun assertDoesNotShow(vararg texts: String) = texts.forEach { assertTrue("不该写「$it」：${drawn()}", it !in flat()) }

    fun assertSpokenMissing(label: String) {
        val said = spoken()
        assertEquals("「$label」读作暂时取不到：$said", 1, said.count { it.startsWith(label) && it.endsWith(MISSING) })
        assertTrue("不读占位符号：$said", said.none { DASH in it })
    }

    fun assertFailedBlocks(count: Int) {
        assertEquals("加载失败的块：${drawn()}", count, drawnCount(FAILED))
        assertEquals("【重试】：${drawn()}", count, drawnCount(RETRY))
    }

    fun assertNoNotice() = assertEquals("不弹提示", 0, nodes(unmerged = true, hasTestTag(MeTags.TOAST)::matches).size)

    // ---------------------------------------------------------------- 操作

    fun tapWithdraw() {
        rule.meTag(MeTags.ME_WITHDRAW).performClick()
        rule.waitForIdle()
    }

    /** 同一帧里点两次（第二次还是重组之前的那个回调）。 */
    fun tapWithdrawTwiceInOneFrame() {
        rule.runOnIdle { repeat(2) { controller.withdraw(deps.repo.state.value.version) } }
        rule.waitForIdle()
    }

    private fun clickOf(
        label: String,
        index: Int,
    ): () -> Boolean {
        val button = rule.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes()[index]
        return checkNotNull(button.config[SemanticsActions.OnClick].action)
    }

    /** 点第 [index] 个【重试】；[times] 大于 1 时在同一帧里连点。 */
    fun tapRetry(
        index: Int = 0,
        times: Int = 1,
    ) {
        val click = clickOf(RETRY, index)
        rule.runOnIdle { repeat(times) { click() } }
        rule.waitForIdle()
    }

    fun withdrawDisabled(): Boolean =
        nodes(unmerged = true, hasTestTag(MeTags.ME_WITHDRAW)::matches).all { SemanticsProperties.Disabled in it.config }

    /** 【提现】点不动：按钮不在或置灰，直接触发回调（含读取限流期间）也不问资格、不打开。 */
    fun assertWithdrawBlocked() {
        assertTrue("【提现】置灰", withdrawDisabled())
        val asked = api.count(MeBalanceApi.RULES)
        val before = opened
        tapWithdrawTwiceInOneFrame()
        rule.runOnIdle { deps.gates.read.start(60_000) }
        tapWithdrawTwiceInOneFrame()
        rule.runOnIdle { deps.gates.read.reset() }
        rule.waitForIdle()
        assertEquals("不打开", before, opened)
        assertEquals("不问资格", asked, api.count(MeBalanceApi.RULES))
    }

    fun assertWithdrawEnabled() {
        rule.meTag(MeTags.ME_WITHDRAW).assertExists()
        assertTrue("【提现】可点", !withdrawDisabled())
    }

    override fun close() {
        rule.runOnUiThread {
            if (::deps.isInitialized) deps.tab.leave()
            service.cancel()
        }
    }

    companion object {
        const val DASH = "—"
        const val MASK = "****"
        const val MISSING = "暂时取不到"
        const val HIDDEN = "金额已隐藏"
        const val FAILED = "加载失败"
        const val RETRY = "重试"
        const val LOADING = "加载中"
        private val AMOUNT = Regex("-?¥[0-9.,]+|—|\\*{4}")
    }
}
