package com.couli.app.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
    val rows =
        remember(document) {
            document?.let { parseConsentArticle(it.body) }?.let(::consentArticleRows)
        }
    val invalidBody = document != null && rows == null
    val title =
        when {
            declining -> renewalText("privacy.second_notice.title")
            document != null -> document.title
            else -> renewalText("app_update.privacy_policy")
        }
    val version = document?.let { ShellDraftTexts.RENEWAL_VERSION.replace("{version}", it.version.toString()) }
    val status = renewalStatus(state, invalidBody, version)

    PrivacyModal(onBack = { if (declining) actions.backFromDecline() }) {
        BoxWithConstraints {
            // In short landscape windows reserve room for the footer and keep the document scrollable.
            val short = maxHeight < CouliSpacing.space16 * SHORT_LAYOUT_SPACING_MULTIPLIER
            PrivacyCard(
                title = title,
                tag = CONSENT_RENEWAL_TAG,
                focusKey = declining,
                titleMaxLines = if (short) 1 else 2,
                padding = if (short) CouliSpacing.space3 else CouliSpacing.space5,
                spacing = if (short) CouliSpacing.space2 else CouliSpacing.space4,
                body = { modifier ->
                    RenewalBody(modifier, document, rows, declining, status, version, actions.openLink)
                },
                buttons = {
                    RenewalButtons(state, declining, invalidBody, short, actions)
                },
            )
        }
    }
}

@Composable
private fun RenewalBody(
    modifier: Modifier,
    document: ConsentRenewalDocument?,
    rows: List<ConsentArticleRow>?,
    declining: Boolean,
    status: String,
    version: String?,
    onOpenLink: ((String) -> Unit)?,
) {
    val articleScroll = key(document) { rememberLazyListState() }
    val noticeScroll = rememberLazyListState()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        RenewalStatusText(status)
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false).fillMaxWidth().testTag(CONSENT_RENEWAL_BODY_TAG),
            state = if (declining) noticeScroll else articleScroll,
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
        ) {
            when {
                declining -> {
                    item { PrivacyBodyText(renewalText("privacy.second_notice.body")) }
                }

                rows != null -> {
                    if (version != null && status != version) item { RenewalStatusText(version) }
                    consentArticleBody(rows, onOpenLink)
                }
            }
        }
    }
}

@Composable
private fun RenewalButtons(
    state: ConsentRenewalState,
    declining: Boolean,
    invalidBody: Boolean,
    short: Boolean,
    actions: ConsentRenewalActions,
) {
    val failure = state as? ConsentRenewalState.Failed
    val retryEnabled = retryAvailable(failure)
    val submitting = state is ConsentRenewalState.Submitting
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        if (!declining && (failure != null || invalidBody)) {
            CouliButton(
                text = renewalText("state.retry"),
                onClick = actions.retry,
                enabled = retryEnabled && !invalidBody,
                variant = CouliButtonVariant.TEXT,
                modifier = Modifier.fillMaxWidth().testTag(CONSENT_RENEWAL_RETRY_TAG),
            )
        }
        PromptButtons(
            primaryText = renewalText("privacy.btn.agree"),
            onPrimary = actions.agree,
            primaryTag = PRIVACY_AGREE_TAG,
            secondaryText = renewalText(if (declining) "privacy.btn.still_disagree" else "privacy.btn.disagree"),
            onSecondary = if (declining) actions.confirmDecline else actions.decline,
            secondaryTag = if (declining) PRIVACY_STILL_DISAGREE_TAG else PRIVACY_DISAGREE_TAG,
            primaryEnabled = state is ConsentRenewalState.Ready && !invalidBody,
            secondaryEnabled = !submitting,
            primaryLoadingDescription = ShellDraftTexts.RENEWAL_SUBMITTING.takeIf { submitting },
            size = if (short) CouliButtonSize.COMPACT else CouliButtonSize.STANDARD,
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
    var ready by remember(failure) { mutableStateOf(wait <= 0) }
    LaunchedEffect(failure) {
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
