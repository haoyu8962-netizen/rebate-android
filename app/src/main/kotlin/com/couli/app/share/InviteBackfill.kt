package com.couli.app.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.share.ShareDraftTexts.text
import com.couli.core.clipboard.ClipboardText
import com.couli.core.clipboard.InviteCodeExtractor
import com.couli.core.designsystem.CouliAlertDialog
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliToast
import com.couli.core.designsystem.NavBar
import com.couli.core.designsystem.couliCard
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun normalizedInvite(value: String): String? {
    val code =
        ClipboardText
            .nfkc(value)
            .filterNot { it.isWhitespace() || it in '\u200B'..'\u200D' || it == '\uFEFF' }
            .uppercase()
    return code.takeIf { InviteCodeExtractor.extract(it) == it }
}

/** 只在已登记的补填页使用。确认前不发请求，重试同一次提交保留幂等键。 */
internal class InviteBackfill(
    private val access: PromotionAccess,
) {
    private val deps = access.deps
    private val gate = deps.gates.invite

    var input by mutableStateOf("")
        private set

    /** 输入框下一行红字的文案键，改动输入后清除。 */
    var problem by mutableStateOf<String?>(null)
        private set
    var confirming by mutableStateOf<String?>(null)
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
        confirming = null
        problem = null
    }

    /** 用户点【粘贴】：只填入识别到的 6 位码，认不出来时提示并保留已有输入（BR-INV-04）。 */
    fun paste(raw: String?) {
        if (submitting || bound) return
        val code = raw?.let(InviteCodeExtractor::extract)
        if (code == null) problem = "invite.paste_not_found" else edit(code)
    }

    /** 补填期限不在本机判：能不能进这一页看服务端给的资格，过没过期由提交时服务端的时钟说了算（BR-INV-07，过期回 30404）。 */
    private fun blocker(): String? =
        when {
            access.current()?.phoneBound != true -> "error.10005"
            gate.active -> "error.$LIMITED"
            else -> null
        }

    private fun usable(): Boolean = !submitting && !bound && access.allows(BACKFILL)

    fun review() {
        if (!usable()) return
        val code = normalizedInvite(input)
        problem = if (code == null) "error.30401" else blocker()
        confirming = code.takeIf { problem == null }
    }

    fun cancel() {
        confirming = null
    }

    fun confirm(code: String) {
        if (confirming != code) return
        confirming = null
        if (!readyToSend()) return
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

    /** 二次确认之后、发送之前再核一遍：页面仍可用，且没有新的阻断原因（有就显示在输入框下面）。 */
    private fun readyToSend(): Boolean {
        if (!usable()) return false
        problem = blocker()
        return problem == null
    }

    private fun finish(result: ApiResult) {
        submitting = false
        val error = (result as? ApiResult.Failure)?.code
        if (error == PROMOTION_RESTRICTED) deps.repo.hidePromotionForSession(access.user)
        if (error == LIMITED) gate.start(ResultSignals.disableMillis(result))
        if (error != null) pendingKey = null
        bound = result is ApiResult.Success
        problem =
            when {
                bound -> null
                error != null -> "error.$error"
                else -> "hub.error"
            }
    }

    private companion object {
        const val LIMITED = 42901
    }
}

@Composable
internal fun InviteBackfillRoute(
    access: PromotionAccess,
    paste: () -> String?,
    prefill: () -> String? = { null },
    back: () -> Unit,
) {
    // 邀请链接带来的码只填进输入框，仍由用户点【确认绑定】（BR-INV-04 细则）
    val form = remember(access) { InviteBackfill(access).apply { prefill()?.let(::edit) } }
    val blocked by access.deps.gates.invite.blocked
        .collectAsStateWithLifecycle()
    val leave by rememberUpdatedState(back)
    LaunchedEffect(form.bound) {
        if (form.bound) {
            delay(BOUND_TOAST_MS)
            leave()
        }
    }
    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            NavBar(text("backfill.title"), text("share.page.back"), back)
            BackfillForm(form, blocked, paste)
        }
        if (form.bound) {
            CouliToast(
                message = text("invite.bound_toast"),
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .safeDrawingPadding()
                        .padding(top = CouliSpacing.space12)
                        .testTag("backfill.bound"),
            )
        }
    }
    form.confirming?.let { code ->
        CouliAlertDialog(
            title = text("backfill.confirm_title"),
            message = text("invite.poster.code_label") + " " + code + "\n" + text("backfill.note"),
            confirmText = text("backfill.confirm"),
            onConfirm = { form.confirm(code) },
            dismissText = text("backfill.cancel"),
            onDismissRequest = form::cancel,
        )
    }
}

@Composable
private fun BackfillForm(
    form: InviteBackfill,
    blocked: Boolean,
    paste: () -> String?,
) {
    val editable = !form.submitting && !form.bound
    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(CouliSpacing.space4)
            .fillMaxWidth()
            .couliCard()
            .padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Text(
            text("backfill.heading"),
            Modifier.semantics { heading() },
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
        )
        CouliTextField(
            value = form.input,
            onValueChange = form::edit,
            enabled = editable,
            error = form.problem?.let { text(it).ifBlank { text("hub.error") } },
            placeholder = text("invite.backfill.placeholder"),
            accessibilityLabel = text("backfill.heading"),
            clearLabel = text("hub.clear"),
            modifier = Modifier.fillMaxWidth().testTag("backfill.input"),
            trailing = {
                CouliButton(
                    text("share_hub.paste"),
                    { form.paste(paste()) },
                    Modifier.testTag("backfill.paste"),
                    enabled = editable,
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                )
            },
        )
        CouliButton(
            text("backfill.confirm"),
            form::review,
            Modifier.fillMaxWidth().testTag("backfill.submit"),
            enabled = form.input.isNotBlank() && !blocked && !form.bound,
            loading = form.submitting,
            loadingDescription = text("hub.loading"),
        )
    }
}

private const val BOUND_TOAST_MS = 1_500L
