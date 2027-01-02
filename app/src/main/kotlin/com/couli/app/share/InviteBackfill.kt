package com.couli.app.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.couli.app.login.AfterLoginFill
import com.couli.app.share.ShareDraftTexts.text
import com.couli.core.clipboard.ClipboardText
import com.couli.core.clipboard.InviteCodeExtractor
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSnackbar
import com.couli.core.designsystem.CouliSnackbarHost
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.ErrorAnnouncement
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.NoticeTone
import com.couli.core.designsystem.SnackbarAnchor
import com.couli.core.designsystem.snackbarAnchor
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

internal fun normalizedInvite(value: String): String? {
    val code =
        ClipboardText
            .nfkc(value)
            .filterNot { it.isWhitespace() || it in '\u200B'..'\u200D' || it == '\uFEFF' }
            .uppercase()
    return code.takeIf { InviteCodeExtractor.extract(it) == it }
}

/**
 * 只在已登记的补填页使用。用户点【确认绑定】之前不发请求，重试同一次提交保留幂等键。
 * 页面重建后是新的一份：输入从空的开始，不替用户再提交；重建前那次提交晚到的结果只属于旧的那一份，不写到新页面上。
 * [onBound] 在绑定成功结算的那一刻调，返回本页要不要自己离开；不离开的，重新取到资料后由页面说明已绑定。
 */
internal class InviteBackfill(
    private val access: PromotionAccess,
    private val onBound: () -> Boolean = { true },
) {
    /** 一次轻提示；同一句再出现时也是新的一次。 */
    class Toast(
        val key: String,
    )

    /** 输入框下的一次拒绝；同一句再出现时也是新的一次，读屏再读一遍。[traceId] 只有服务端错误（5xxxx）才带。 */
    class Problem(
        private val key: String,
        private val traceId: String? = null,
    ) {
        /** 通用句后面带排查码，有自己那句话的错误码不带（BR-TEXT-14 表 A）。 */
        fun message(): String {
            val generic = text(GENERIC)
            val own = text(key).ifBlank { generic }
            return if (own == generic) ResultSignals.withTrace6(own, traceId) else own
        }
    }

    private val deps = access.deps
    private val gate = deps.gates.invite

    var input by mutableStateOf("")
        private set

    /** 输入框下一行红字，改动输入后清除。 */
    var problem by mutableStateOf<Problem?>(null)
        private set

    /** 只轻提示、输入和按钮照旧的：断网或超时（不知道绑没绑上），以及【粘贴】没识别到邀请码。 */
    var toast by mutableStateOf<Toast?>(null)
        private set
    var submitting by mutableStateOf(false)
        private set

    /** 已绑定成功：页面轻提示后回来源页，不出结果页。 */
    var bound by mutableStateOf(false)
        private set
    private var pendingKey: String? = null

    fun edit(value: String) {
        if (submitting || bound) return
        if (normalizedInvite(input) != normalizedInvite(value)) pendingKey = null
        input = value
        problem = null
    }

    /** 用户点【粘贴】：只填入识别到的 6 位码，认不出来时轻提示并保留已有输入（BR-INV-04）。 */
    fun paste(raw: String?) {
        if (submitting || bound) return
        val code = raw?.let(InviteCodeExtractor::extract)
        toast = if (code == null) Toast("invite.paste_not_found") else null
        if (code != null) edit(code)
    }

    /** 随登录带上的码刚被限流：【确认绑定】先停一会儿。登录的回包不带等多久，用网络层的缺省值。 */
    fun holdAfterLogin() = gate.start(ErrorActionMapper.DEFAULT_RETRY_AFTER_MILLIS)

    fun dismiss(shown: Toast) {
        if (toast === shown) toast = null
    }

    /** 补填期限不在本机判：能不能进这一页看服务端给的资格，过没过期由提交时服务端的时钟说了算（BR-INV-07，过期回 30404）。 */
    private fun blocker(): String? =
        when {
            access.current()?.phoneBound != true -> "error.10005"
            gate.active -> "error.$LIMITED"
            else -> null
        }

    private fun usable(): Boolean = !submitting && !bound && access.allows(BACKFILL)

    /** 点【确认绑定】：此刻页面仍可用、码认得出、也没有阻断原因（有就写在输入框下面）才发，点一次发一次。 */
    fun submit() {
        if (!usable()) return
        val code = normalizedInvite(input)
        toast = null
        problem = (if (code == null) "error.30401" else blocker())?.let { Problem(it) }
        if (code != null && problem == null) send(code)
    }

    private fun send(code: String) {
        submitting = true
        val owner = CallOwnership(access.user.epochs, sendAllowed = { !gate.active }) { access.user.current(deps.env) }
        val request =
            ApiCall(
                "bindInviter",
                expectedAccount = access.user.account,
                ownership = owner,
                body = JsonObject(mapOf("invite_code" to JsonPrimitive(code))).toString(),
                idempotencyKey = pendingKey ?: deps.newKey().also { pendingKey = it },
            )
        deps.service.launch {
            val result = deps.api.send(request)
            if (owner.stillOwned()) finish(result)
        }
    }

    private fun finish(result: ApiResult) {
        submitting = false
        val failure = result as? ApiResult.Failure
        val error = failure?.code
        if (error == PROMOTION_RESTRICTED) deps.repo.hidePromotionForSession(access.user)
        if (error == LIMITED) gate.start(ResultSignals.disableMillis(result))
        if (error != null) pendingKey = null
        bound = result is ApiResult.Success
        if (bound) {
            access.bound = onBound()
            deps.repo.rereadInviter(access.user)
        }
        val lost = (result as? ApiResult.TransportFailure)?.kind in LOST
        if (lost) toast = Toast("login.network_retry")
        problem =
            when {
                bound || lost -> null
                error != null -> Problem("error.$error", failure.traceId.takeIf { error / CODE_GROUP == SERVER_GROUP })
                else -> Problem(GENERIC)
            }
    }

    private companion object {
        const val LIMITED = 42901
        const val GENERIC = "error.50001"

        /** 错误码按万位分组，5xxxx 是服务端错误。 */
        const val CODE_GROUP = 10_000
        const val SERVER_GROUP = 5

        /** 没收到回包：断网、超时。 */
        val LOST = setOf("disconnect", "timeout")
    }
}

/** 页面标题，写在内容里、顶栏不再写一遍；资料还没取到时的占位页也用它。 */
@Composable
internal fun BackfillTitle(modifier: Modifier = Modifier) {
    Text(
        text("invite.post_login.title"),
        modifier.semantics { heading() },
        style = CouliTextStyles.titleSemibold,
        color = CouliColors.textPrimary,
    )
}

/**
 * 绑定成功后要离开的页面：成功轻提示还在时被别的页盖住、或界面重建过，回到这一页就直接离开，不再给填。返回的回调在绑定成功的那一刻调，给出本页要不要
 * 自己离开：此刻是最上面那一页（[onTop]）才离开。提交后、成功之前就被盖住或重建的不算，那次成功晚到时不替用户离开。
 */
@Composable
internal fun leaveOnReturn(
    onTop: () -> Boolean,
    leave: () -> Unit,
): () -> Boolean {
    var bound by rememberSaveable { mutableStateOf(false) }
    val returned = remember { bound }
    val page = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(leave)
    LaunchedEffect(page) { if (returned) page.withResumed { latest() } }
    return { onTop().also { if (it) bound = true } }
}

/** [afterLogin]：新号登录成功后打开的才有，多一行选填说明和【跳过】；从「我的」、邀请链接进来时为 null（BR-INV-03 细则）。 */
@Composable
internal fun InviteBackfillRoute(
    access: PromotionAccess,
    paste: () -> String?,
    prefill: () -> String? = { null },
    afterLogin: () -> AfterLoginFill? = { null },
    onBound: () -> Boolean = { true },
    back: () -> Unit,
) {
    val settled by rememberUpdatedState(onBound)
    // 邀请链接带来的码只填进输入框，仍由用户点【确认绑定】（BR-INV-04 细则）
    val form = remember(access) { InviteBackfill(access) { settled() }.apply { prefill()?.let(::edit) } }
    val login = remember(access) { afterLogin() }
    val leave by rememberUpdatedState(back)
    val page = LocalLifecycleOwner.current
    LaunchedEffect(form) { if (login?.takeLimit() == true) form.holdAfterLogin() }
    LaunchedEffect(access.bound) {
        if (access.bound) {
            delay(BOUND_TOAST_MS)
            // 上面还有别的页时等回到这一页
            page.withResumed { leave() }
        }
    }
    val anchor = remember { SnackbarAnchor() }
    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            // 登录后的那一步用【跳过】离开，左上不再放返回（系统返回照常）
            if (login == null) NavBar("", text("share.page.back"), back) else Spacer(Modifier.height(CouliSizes.touchTarget))
            BackfillForm(form, login?.rejected, if (login == null) null else optionalHint(access), paste, Modifier.weight(1f))
            BackfillActions(form, access, skip = back.takeIf { login != null }, Modifier.snackbarAnchor(anchor))
        }
        BackfillToast(form, anchor)
    }
}

/** 登录后的那一步此刻不能填（资料没取到、不能再补填）：说明 [message]，[retry] 有就能重试；随登录带上的码没生效的原因 [rejected] 和【跳过】照样在。 */
@Composable
internal fun BackfillUnavailable(
    rejected: String?,
    message: String,
    retry: (() -> Unit)?,
    skip: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(CouliColors.backgroundCanvas).safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(CouliSizes.touchTarget))
        Column(
            Modifier
                .weight(1f)
                .widthIn(max = HUB_MAX_WIDTH.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(CouliSpacing.space4),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space6),
        ) {
            if (rejected != null) NoticeBar(rejected, tone = NoticeTone.WARNING)
            BackfillTitle()
            Text(message, color = CouliColors.textSecondary)
            if (retry != null) CouliButton(text("hub.retry"), retry)
        }
        CouliButton(
            text("invite.post_login.skip"),
            skip,
            Modifier.widthIn(max = HUB_MAX_WIDTH.dp).fillMaxWidth().padding(CouliSpacing.space4),
            variant = CouliButtonVariant.SECONDARY,
        )
    }
}

@Composable
private fun BackfillForm(
    form: InviteBackfill,
    rejected: String?,
    hint: String?,
    paste: () -> String?,
    modifier: Modifier = Modifier,
) {
    val editable = !form.submitting && !form.bound
    val problem = form.problem?.message()
    if (problem != null) key(form.problem) { ErrorAnnouncement(problem, actionFocus = null) }
    Column(
        modifier
            .widthIn(max = HUB_MAX_WIDTH.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space6),
    ) {
        if (rejected != null) NoticeBar(rejected, tone = NoticeTone.WARNING)
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            BackfillTitle()
            if (hint != null) Text(hint, style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
        CouliTextField(
            value = form.input,
            onValueChange = form::edit,
            enabled = editable,
            error = problem,
            placeholder = text("invite.backfill.placeholder"),
            accessibilityLabel = text("invite.poster.code_label"),
            clearLabel = text("hub.clear"),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("backfill.input"),
            // 同一个位置：没填时是【粘贴】，填了换成清除
            trailing =
                if (form.input.isEmpty()) {
                    { PasteButton(editable) { form.paste(paste()) } }
                } else {
                    null
                },
        )
    }
}

@Composable
private fun PasteButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    CouliButton(
        text("share_hub.paste"),
        onClick,
        Modifier.testTag("backfill.paste"),
        enabled = enabled,
        variant = CouliButtonVariant.TEXT,
        size = CouliButtonSize.COMPACT,
    )
}

/** 底部按钮，键盘弹起时贴在键盘上方。[skip]：登录后的那一步才有【跳过】；两个并排，字放大后改成上下排。 */
@Composable
private fun BackfillActions(
    form: InviteBackfill,
    access: PromotionAccess,
    skip: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val blocked by access.deps.gates.invite.blocked
        .collectAsStateWithLifecycle()
    val confirm: @Composable (Modifier) -> Unit = {
        CouliButton(
            text("backfill.confirm"),
            form::submit,
            it.testTag("backfill.submit"),
            enabled = form.input.isNotBlank() && !blocked && !form.bound,
            loading = form.submitting,
            loadingDescription = text("hub.loading"),
        )
    }
    val leave: @Composable (Modifier) -> Unit = {
        if (skip != null) CouliButton(text("invite.post_login.skip"), skip, it, variant = CouliButtonVariant.SECONDARY)
    }
    val frame =
        modifier
            .widthIn(max = HUB_MAX_WIDTH.dp)
            .fillMaxWidth()
            .padding(CouliSpacing.space4)
    if (skip == null || stacked()) {
        Column(frame, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            confirm(Modifier.fillMaxWidth())
            leave(Modifier.fillMaxWidth())
        }
    } else {
        Row(frame, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            leave(Modifier.weight(1f))
            confirm(Modifier.weight(1f))
        }
    }
}

@Composable
private fun BackfillToast(
    form: InviteBackfill,
    anchor: SnackbarAnchor,
) {
    val toast = form.toast
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(RETRY_TOAST_MS)
            form.dismiss(toast)
        }
    }
    when {
        form.bound -> CouliSnackbarHost(anchor = anchor) { CouliSnackbar(text("invite.bound_toast"), Modifier.testTag("backfill.bound")) }
        toast != null -> CouliSnackbarHost(anchor = anchor) { CouliSnackbar(text(toast.key), icon = null, announcementId = toast) }
    }
}

/** 「选填，注册 {天数} 天内…」：天数由服务端配置的补填小时数向下取整，取不到或不足 1 天时整行不显示（BR-TEXT-14 表 C）。 */
private fun optionalHint(access: PromotionAccess): String? {
    val invite =
        access.deps.env
            .configData()
            ?.get("invite") as? JsonObject
    val hours = (invite?.get("backfill_hours") as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    val days = hours?.div(HOURS_PER_DAY)?.takeIf { it > 0 } ?: return null
    return ShareDraftTexts.format("invite.post_login.optional_hint", mapOf("backfill_days" to "$days"))
}

private const val BOUND_TOAST_MS = 1_500L
private const val RETRY_TOAST_MS = 2_000L
private const val HOURS_PER_DAY = 24
