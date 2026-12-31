package com.couli.feature.product

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDialogScrim
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliLoading
import com.couli.core.designsystem.CouliRadio
import com.couli.core.designsystem.CouliRadioGroup
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliToast
import com.couli.core.designsystem.CouliTypography
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

private const val NOTICE_MILLIS = 2_000L

@Composable
internal fun ProductFeedbackEntry(
    controller: ProductFeedbackController,
    texts: ProductTexts,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (!state.available) return
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .testTag("product_feedback")
                .clickable(role = Role.Button, onClick = controller::open),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text =
                buildAnnotatedString {
                    append(texts.text("feedback.entry.question"))
                    withStyle(SpanStyle(color = CouliColors.textLink, textDecoration = TextDecoration.Underline)) {
                        append(texts.text("feedback.entry.action"))
                    }
                },
            color = CouliColors.textSecondary,
            style = CouliTypography.footnote,
        )
    }
}

@Composable
internal fun ProductFeedbackOverlay(
    controller: ProductFeedbackController,
    texts: ProductTexts,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    if (state.open && controller.showable) ProductFeedbackSheet(state, controller, texts)
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(controller) {
        controller.notices.collectLatest {
            message = it
            delay(NOTICE_MILLIS)
            message = null
        }
    }
    val notice = message ?: return
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        CouliToast(
            message = texts.text(notice),
            icon = CouliIcons.check.takeIf { notice == "feedback.sent" },
            modifier = Modifier.padding(top = CouliSpacing.space12, start = CouliSpacing.space4, end = CouliSpacing.space4),
        )
    }
}

@Composable
private fun ProductFeedbackSheet(
    state: FeedbackState,
    controller: ProductFeedbackController,
    texts: ProductTexts,
) {
    CouliSheet(
        onDismissRequest = controller::dismiss,
        dismissOnSwipe = !state.sending,
        dismissOnClickOutside = !state.sending,
        title = texts.text("feedback.title"),
        modifier = Modifier.testTag("product_feedback_sheet"),
        closeLabel = if (state.sending) null else texts.text("external_page.close"),
        actions = {
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                state.error?.let {
                    Text(
                        text = texts.text(it),
                        style = CouliTypography.footnote,
                        color = CouliColors.statusErrorText,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                CouliButton(
                    text = texts.text("feedback.submit"),
                    enabled = state.canSubmit,
                    loading = state.refreshing,
                    loadingDescription = texts.text("state.loading"),
                    onClick = controller::submit,
                    modifier = Modifier.fillMaxWidth().testTag("product_feedback_submit"),
                )
            }
        },
    ) {
        CouliRadioGroup {
            FeedbackReason.entries.forEach { reason ->
                CouliRadio(
                    selected = state.reason == reason,
                    onClick = { controller.edit(reason = reason) },
                    label = texts.text("feedback.reason.${reason.raw}"),
                    enabled = !state.sending,
                    modifier = Modifier.fillMaxWidth().testTag("product_feedback_${reason.raw}"),
                )
            }
        }
        val label = texts.text("feedback.note.label")
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(text = label, style = CouliTypography.body, color = CouliColors.textPrimary)
            CouliTextField(
                value = state.note,
                onValueChange = { controller.edit(it) },
                placeholder = texts.text("feedback.note.placeholder"),
                accessibilityLabel = label,
                enabled = !state.sending,
                singleLine = false,
                multilineMinLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = texts.format("feedback.note.count", mapOf("count" to state.note.noteLength().toString())),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
                modifier = Modifier.align(Alignment.End),
            )
        }
    }
    // CouliSheet 默认允许系统返回。提交期间沿用购买流程的阻断层，让返回键也不能收起半屏。
    if (state.sending) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            CouliDialogScrim(CouliColors.overlayScrim)
            Box(Modifier.background(CouliColors.backgroundSurface, RoundedCornerShape(CouliRadius.panel)).padding(CouliSpacing.space5)) {
                CouliLoading(description = texts.text("state.loading"))
            }
        }
    }
}
