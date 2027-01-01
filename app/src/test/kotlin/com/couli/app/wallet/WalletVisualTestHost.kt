package com.couli.app.wallet

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import com.couli.core.clientcore.AmountMaskStore
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.LocalRejectReason
import com.couli.core.network.PendingKeyRecord
import com.couli.core.network.PendingTarget
import com.couli.core.wallet.AccountRisk
import com.couli.core.wallet.StepUpTokenCache
import com.couli.core.wallet.WalletDraftTexts
import com.couli.core.wallet.WalletGates
import com.couli.core.wallet.WalletJson
import com.couli.core.wallet.WalletStaleCache
import com.couli.core.wallet.WalletTexts
import com.couli.feature.wallet.FormOwner
import com.couli.feature.wallet.PageHooks
import com.couli.feature.wallet.WalletApi
import com.couli.feature.wallet.WalletController
import com.couli.feature.wallet.WalletDeps
import com.couli.feature.wallet.WalletEnv
import com.couli.feature.wallet.WalletPageConfig
import com.couli.feature.wallet.WalletScreen
import com.couli.feature.wallet.WalletViewModel
import java.nio.file.Files
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** 真实 Screen / ViewModel / Controller / 解析器 / 字典；仅网络和导航出口替身。 */
internal class WalletVisualTestHost(
    private val rule: ComposeContentTestRule,
) : AutoCloseable {
    private val oldZone = TimeZone.getDefault()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val directory = Files.createTempDirectory("wallet-visual-").toFile()
    private val context: Context = ApplicationProvider.getApplicationContext()
    val api = WalletVisualApi()
    val env = WalletVisualEnv()
    val spoken = mutableListOf<String>()
    val cache = WalletStaleCache.Store(directory.resolve("summary"))
    val gates = WalletGates(scope) { WalletVisualFixtures.now }
    lateinit var mask: AmountMaskStore
    lateinit var controller: WalletController
    var warning = Color.Unspecified
    var warningBackground = Color.Unspecified
    var rebate = Color.Unspecified
    var solid = Color.Unspecified
    var surface = Color.Unspecified
    var primary = Color.Unspecified
    var secondary = Color.Unspecified
    var muted = Color.Unspecified
    private var leave: () -> Unit = {}

    @Suppress("LongParameterList") // 画面条件逐项给，都有默认值
    fun launch(
        name: String = "normal",
        dark: Boolean = false,
        fontScale: Float = 1f,
        hidden: Boolean = false,
        statusBar: Boolean = false,
        texts: WalletTexts = WalletDraftTexts,
        lifecycle: LifecycleOwner? = null,
    ) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
        context
            .getSharedPreferences("couli_amount_mask", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        mask = AmountMaskStore(context)
        if (hidden) mask.toggle()
        if (api.answer == null) api.answer = WalletVisualFixtures.ok(WalletVisualFixtures.summary(name))
        val deps =
            WalletDeps(
                api,
                env,
                gates,
                StepUpTokenCache(),
                cache,
                mask,
                null,
                null,
                texts = texts,
                clock = { WalletVisualFixtures.now },
                service = scope,
            )
        val config = WalletPageConfig(deps, onBack = {}, hooks = PageHooks(bindLeave = { leave = it }))
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalCouliAnnouncer provides CouliAnnouncer { spoken += it },
                LocalLifecycleOwner provides (lifecycle ?: LocalLifecycleOwner.current),
            ) {
                CouliTheme(darkTheme = dark) {
                    warning = CouliColors.statusWarningText
                    warningBackground = CouliColors.statusWarningBackground
                    rebate = CouliColors.rebateText
                    solid = CouliColors.rebateSolidText
                    surface = CouliColors.backgroundSurface
                    primary = CouliColors.textPrimary
                    secondary = CouliColors.textSecondary
                    muted = CouliColors.backgroundMuted
                    val model: WalletViewModel = viewModel { WalletViewModel(config) }
                    controller = model.controller
                    Column(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
                        if (statusBar) Spacer(Modifier.height(54.dp))
                        WalletScreen(config)
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    fun seedCache(name: String = "normal") {
        cache.write(env.account(), checkNotNull(WalletJson.summary(WalletVisualFixtures.summary(name))), WalletVisualFixtures.cachedAt)
    }

    fun refresh(result: ApiResult) {
        api.answer = result
        rule.runOnIdle { controller.refresh() }
        rule.waitForIdle()
    }

    /** 换成另一个账号（登录世代变化），并让页面收到会话换代通知。 */
    fun switchAccount(user: String) {
        rule.runOnIdle {
            env.epoch += 1
            env.user = user
            controller.onSessionChanged()
        }
        rule.waitForIdle()
    }

    fun leavePage() {
        rule.runOnIdle { leave() }
        rule.waitForIdle()
    }

    override fun close() {
        rule.runOnIdle {
            leave()
            scope.cancel()
        }
        directory.deleteRecursively()
        TimeZone.setDefault(oldZone)
    }
}

internal class WalletVisualApi : WalletApi {
    var answer: ApiResult? = null
    var hold: CompletableDeferred<Unit>? = null

    /** getWithdrawRules 的回答；[heldRules] 非 null 时每次读取登记一个待回答，由测试按顺序放行。 */
    var rules: ApiResult = WalletVisualFixtures.rules()
    var heldRules: MutableList<CompletableDeferred<ApiResult>>? = null

    /** 真正写出的请求（发送前被限流拦下的不算）。 */
    val calls = mutableListOf<ApiCall>()
    val pendingWrites = mutableListOf<String>()

    @Suppress("ReturnCount") // 发送前被拦、rules、其余读取
    override suspend fun send(call: ApiCall): ApiResult {
        if (call.ownership?.sendAllowed?.invoke() == false) return ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
        calls += call
        if (call.operationId == RULES) return rulesAnswer()
        hold?.await()
        return checkNotNull(answer)
    }

    override fun pendingFor(operationId: String): PendingKeyRecord? = null

    override fun restorePending() = true

    override fun cancelOwned(owner: CallOwnership) = Unit

    override fun epochs() = CallEpochs(0, 0)

    override suspend fun confirmPending(
        operationId: String,
        stepUpToken: String?,
        target: PendingTarget,
    ): ApiResult {
        pendingWrites += "confirm:$operationId"
        return WalletVisualFixtures.failure()
    }

    override suspend fun abandonPending(
        operationId: String,
        target: PendingTarget,
    ): ApiResult {
        pendingWrites += "abandon:$operationId"
        return WalletVisualFixtures.failure()
    }

    private suspend fun rulesAnswer(): ApiResult =
        heldRules?.let { held -> CompletableDeferred<ApiResult>().also { held += it }.await() } ?: rules

    fun rulesReads(): Int = calls.count { it.operationId == RULES }

    companion object {
        const val RULES = "getWithdrawRules"
    }
}

internal class WalletVisualEnv : WalletEnv {
    val opened = mutableListOf<Pair<String, JsonObject>>()
    var earnings = false
    var since: String? = null

    /** help_links.withdraw_rules 的文章；null 为后台没配置。 */
    var rulesArticle: String? = null
    var epoch = 1L
    var user = "wallet-visual-user"

    /** 账号的风控状态（null 为没读到），以及每次读取带的归属。 */
    var risk: suspend (FormOwner) -> AccountRisk? = { null }
    val riskReads = mutableListOf<FormOwner>()

    override suspend fun accountRisk(owner: FormOwner): AccountRisk? {
        riskReads += owner
        return risk(owner)
    }

    override fun loggedIn() = true

    override fun sessionEpoch() = epoch

    override fun account() = user

    override fun appVersion() = "1.0.0"

    override fun earningsSince() = since

    override fun configData(): JsonObject =
        Json
            .parseToJsonElement(
                """{"features":{"flags":{"earnings.dashboard.visible":$earnings}},"help_links":{""" +
                    rulesArticle?.let { """"withdraw_rules":{"route":"Help","params":{"article_id":"$it"}}""" }.orEmpty() + "}}",
            ).jsonObject

    override fun open(
        route: String,
        params: JsonObject,
    ) {
        opened += route to params
    }

    override fun replaceTop(
        route: String,
        params: JsonObject,
        entryId: String?,
    ) {
        error("钱包不可替换栈顶")
    }

    override fun copy(text: String) = false

    var forceUpdates = 0

    override fun forceUpdate() {
        forceUpdates += 1
    }

    override fun stepUpPhone(account: String): String? = null
}
