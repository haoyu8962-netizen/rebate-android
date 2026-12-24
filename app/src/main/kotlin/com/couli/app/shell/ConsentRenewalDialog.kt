package com.couli.app.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.couli.app.privacy.ConsentRenewalDocument
import com.couli.app.privacy.ConsentRenewalFailure
import com.couli.app.privacy.ConsentRenewalState
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.generated.DefaultTexts
import kotlinx.coroutines.delay

internal const val CONSENT_RENEWAL_TAG = "consent_renewal_dialog"
internal const val CONSENT_RENEWAL_BODY_TAG = "consent_renewal_body"
internal const val CONSENT_RENEWAL_RETRY_TAG = "consent_renewal_retry"

internal class ConsentRenewalActions(
    val agree: () -> Unit,
    val decline: () -> Unit,
    val retry: () -> Unit,
    val backFromDecline: () -> Unit,
    val confirmDecline: () -> Unit,
    val openLink: ((String) -> Unit)? = null,
)

@Composable
internal fun ConsentRenewalDialog(
    state: ConsentRenewalState,
    declining: Boolean,
    actions: ConsentRenewalActions,
) {
    if (state == ConsentRenewalState.Hidden) return

    val document = state.document()
    val article =
        // 正文可能有很深的嵌套，组合键只用版本和引用。
        key(document?.version, document?.let(::ReferenceKey)) {
            val rows = remember { document?.let { parseConsentArticle(it.body) }?.let(::consentArticleRows) }
            val scroll = rememberLazyListState()
            remember { RenewalArticle(rows, scroll) }
        }
    val invalidBody = document != null && article.rows == null
    val retryEnabled = retryAvailable(state as? ConsentRenewalState.Failed)
    val canConfirmDecline = canConfirmDecline(declining)
    val title = renewalTitle(document, declining)
    val version = document?.let { ShellDraftTexts.RENEWAL_VERSION.replace("{version}", it.version.toString()) }
    val status = renewalStatus(state, invalidBody, version)

    PrivacyModal(onBack = { if (declining) actions.backFromDecline() }) {
        BoxWithConstraints {
            // 字号越大，同一高度越早需要把标题放进滚动区。
            val short = maxHeight < CouliSpacing.space16 * SHORT_LAYOUT_SPACING_MULTIPLIER * LocalDensity.current.fontScale
            PrivacyCardFrame(
                title = title,
                tag = CONSENT_RENEWAL_TAG,
                padding = if (short) CouliSpacing.space3 else CouliSpacing.space5,
                spacing = if (short) CouliSpacing.space2 else CouliSpacing.space4,
            ) {
                if (!short) PrivacyCardTitle(title, focusKey = declining, maxLines = 2)
                RenewalBody(
                    modifier = Modifier.weight(1f, fill = false),
                    scrollingTitle = title.takeIf { short },
                    article = article,
                    declining = declining,
                    status = status,
                    version = version,
                    onOpenLink = actions.openLink,
                )
                RenewalButtons(
                    state = state,
                    declining = declining,
                    canAgree = state is ConsentRenewalState.Ready && article.displayed,
                    retryEnabled = retryEnabled,
                    short = short,
                    onConfirmDecline = { if (canConfirmDecline.value) actions.confirmDecline() },
                    actions = actions,
                )
            }
        }
    }
}

/** 二次说明刚出现的一小段时间里不接受【仍不同意】：连点两下【不同意】不能跳过它。 */
@Composable
private fun canConfirmDecline(declining: Boolean): State<Boolean> {
    val allowed = remember(declining) { mutableStateOf(false) }
    LaunchedEffect(declining) {
        if (declining) {
            delay(SECOND_NOTICE_GUARD_MILLIS)
            allowed.value = true
        }
    }
    return allowed
}

private fun renewalTitle(
    document: ConsentRenewalDocument?,
    declining: Boolean,
): String =
    when {
        declining -> renewalText("privacy.second_notice.title")
        document != null -> document.title
        else -> renewalText("app_update.privacy_policy")
    }

private class ReferenceKey<T : Any>(
    private val value: T,
) {
    override fun equals(other: Any?): Boolean = other is ReferenceKey<*> && value === other.value

    override fun hashCode(): Int = System.identityHashCode(value)
}

private class RenewalArticle(
    val rows: List<ConsentArticleRow>?,
    val scroll: LazyListState,
) {
    var displayed by mutableStateOf(false)
}

@Composable
private fun RenewalBody(
    modifier: Modifier,
    scrollingTitle: String?,
    article: RenewalArticle,
    declining: Boolean,
    status: String,
    version: String?,
    onOpenLink: ((String) -> Unit)?,
) {
    val noticeScroll = if (declining) rememberLazyListState() else null
    LazyColumn(
        modifier = modifier.fillMaxWidth().testTag(CONSENT_RENEWAL_BODY_TAG),
        state = noticeScroll ?: article.scroll,
    ) {
        if (scrollingTitle != null) {
            item("title") {
                Column(Modifier.padding(bottom = CouliSpacing.space2)) {
                    PrivacyCardTitle(scrollingTitle, focusKey = declining)
                }
            }
        }
        if (declining) {
            item("notice") { PrivacyBodyText(renewalText("privacy.second_notice.body")) }
        } else {
            item("status") { RenewalStatusText(status) }
            article.rows?.let { rows ->
                if (version != null && status != version) {
                    item("version") {
                        Text(text = version, color = CouliColors.textSecondary, style = CouliTypography.footnote)
                    }
                }
                consentArticleBody(rows, onOpenLink) { article.displayed = true }
            }
        }
    }
}

@Composable
private fun RenewalButtons(
    state: ConsentRenewalState,
    declining: Boolean,
    canAgree: Boolean,
    retryEnabled: Boolean,
    short: Boolean,
    onConfirmDecline: () -> Unit,
    actions: ConsentRenewalActions,
) {
    val submitting = state is ConsentRenewalState.Submitting
    val size = if (short) CouliButtonSize.COMPACT else CouliButtonSize.STANDARD
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        if (!declining && state is ConsentRenewalState.Failed) {
            CouliButton(
                text = renewalText("state.retry"),
                onClick = actions.retry,
                enabled = retryEnabled,
                size = size,
                variant = CouliButtonVariant.TEXT,
                modifier = Modifier.fillMaxWidth().testTag(CONSENT_RENEWAL_RETRY_TAG),
            )
        }
        PromptButtons(
            primaryText = renewalText("privacy.btn.agree"),
            onPrimary = if (declining && !canAgree) actions.backFromDecline else actions.agree,
            primaryTag = PRIVACY_AGREE_TAG,
            secondaryText = renewalText(if (declining) "privacy.btn.still_disagree" else "privacy.btn.disagree"),
            onSecondary = if (declining) onConfirmDecline else actions.decline,
            secondaryTag = if (declining) PRIVACY_STILL_DISAGREE_TAG else PRIVACY_DISAGREE_TAG,
            primaryEnabled = !submitting && (declining || canAgree),
            secondaryEnabled = !submitting,
            primaryLoadingDescription = ShellDraftTexts.RENEWAL_SUBMITTING.takeIf { submitting && !declining },
            size = size,
        )
    }
}

@Composable
private fun RenewalStatusText(status: String) {
    Text(
        text = status,
        color = CouliColors.textSecondary,
        style = CouliTypography.footnote,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun retryAvailable(failure: ConsentRenewalState.Failed?): Boolean {
    val wait = failure?.retryAfterMillis ?: 0L
    val failureKey = failure?.let(::ReferenceKey)
    var ready by remember(failureKey) { mutableStateOf(wait <= 0) }
    LaunchedEffect(failureKey) {
        if (wait > 0) delay(wait)
        ready = true
    }
    return ready
}

private fun ConsentRenewalState.document(): ConsentRenewalDocument? =
    when (this) {
        is ConsentRenewalState.Ready -> document
        is ConsentRenewalState.Submitting -> document
        is ConsentRenewalState.Failed -> document
        else -> null
    }

private fun renewalStatus(
    state: ConsentRenewalState,
    invalidBody: Boolean,
    version: String?,
): String =
    when {
        invalidBody -> {
            renewalText("state.load_failed.title")
        }

        state is ConsentRenewalState.Loading -> {
            renewalText("state.loading")
        }

        state is ConsentRenewalState.Submitting -> {
            ShellDraftTexts.RENEWAL_SUBMITTING
        }

        state is ConsentRenewalState.Failed -> {
            when (state.reason) {
                ConsentRenewalFailure.LOAD -> renewalText("state.load_failed.desc")
                ConsentRenewalFailure.SUBMIT -> ShellDraftTexts.RENEWAL_SUBMIT_FAILED
                ConsentRenewalFailure.VERSION_CHANGED -> ShellDraftTexts.RENEWAL_VERSION_CHANGED
            }
        }

        else -> {
            version.orEmpty()
        }
    }

private fun renewalText(key: String): String = DefaultTexts.text(key).orEmpty()

private const val SHORT_LAYOUT_SPACING_MULTIPLIER = 4
private const val SECOND_NOTICE_GUARD_MILLIS = 500L
