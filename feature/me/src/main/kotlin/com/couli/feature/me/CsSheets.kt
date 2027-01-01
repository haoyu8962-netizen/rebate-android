package com.couli.feature.me

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.me.CsEntryDecision
import com.couli.core.me.CsSheet
import com.couli.core.me.CsToast
import com.couli.core.me.CustomerServiceEntry
import com.couli.core.me.MeTexts
import kotlinx.coroutines.delay

/**
 * 统一客服出口的半屏（设计稿 CsOpenFailed-v2、CsWechatMissing-v2；AdaptSheetRules；APP-12w-b P20–P26）：只在没装微信、打不开、没有客服链接时出现。
 * 图标块 56 → 标题居中 → 关闭（右上，读屏在标题之后）→ 说明 14 次文字居中 → 安全提示（盾牌对勾）→ 按钮；正文在半屏内滚动、按钮固定可见（短视口）。
 * 打不开时【去帮助中心】画成居中文字链接（G-P06），其余情形按钮「首个主、其余次」；一个按钮都没有时不留按钮区。说明提不提链接看有没有链接
 * （BR-TEXT-14 表 C）。复制失败在正文里留下链接原文，可长按选中。关闭后焦点回到触发控件由 CouliSheet 处理；按钮回调捕获半屏编号，过期的点击不生效。
 */
@Composable
fun CsSheetHost(
    entry: CustomerServiceEntry,
    texts: MeTexts,
) {
    val sheet by entry.sheet.collectAsStateWithLifecycle()
    val toast by entry.toast.collectAsStateWithLifecycle()
    val current = sheet
    if (current == null) {
        MeToastHost(toast?.let { texts.text(it.key) }, toast?.serial) { toast?.serial?.let(entry::consumeToast) }
        return
    }
    val (titleKey, descKey) = headerKeys(current)
    val actions: @Composable () -> Unit = { CsActions(entry, current, toast, texts) }
    CouliSheet(
        title = texts.text(titleKey),
        onDismissRequest = { entry.dismiss(current.serial) },
        closeLabel = texts.text("me.close"),
        titleLeading = { CsBadge(warning = !current.wechatMissing) },
        headerCentered = true,
        actions = actions.takeIf { current.decision.buttons.isNotEmpty() },
    ) {
        Column(modifier = Modifier.testTag(MeTags.CS_SHEET), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4)) {
            Text(
                text = texts.text(descKey),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            NoteStrip(text = texts.text("cs.safety"), icon = CouliIcons.shieldCheck)
            val link = current.decision.copyText
            if (current.copyFailures > 0 && link != null) {
                CsManualLink(texts.text("cs.copy_link.failed"), link, current.copyFailures)
            }
        }
    }
}

/** 标题键、说明键。没有客服链接时说明不提链接。 */
private fun headerKeys(sheet: CsSheet): Pair<String, String> {
    val linked = sheet.decision.copyText != null
    return if (sheet.wechatMissing) {
        "cs.title" to if (linked) "cs.wechat_unavailable" else "cs.wechat_unavailable.no_link"
    } else {
        "cs.open_failed.title" to if (linked) "cs.open_failed.desc" else "cs.open_failed.desc_no_link"
    }
}

/** 固定在半屏底部的按钮；复制成功的提示在按钮上方（半屏盖住了页面上的轻提示），polite 播报一次。 */
@Composable
private fun CsActions(
    entry: CustomerServiceEntry,
    sheet: CsSheet,
    toast: CsToast?,
    texts: MeTexts,
) {
    val serial = sheet.serial
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3), modifier = Modifier.fillMaxWidth()) {
        toast?.let { t ->
            Text(
                text = texts.text(t.key),
                style = CouliTypography.footnote,
                color = CouliColors.statusSuccessText,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(MeTags.TOAST),
            )
            LaunchedEffect(t.serial) {
                delay(TOAST_MS)
                entry.consumeToast(t.serial)
            }
        }
        sheet.decision.buttons.forEachIndexed { index, raw ->
            val (key, tag, action) =
                when (raw) {
                    CsEntryDecision.RETRY -> Triple("cs.retry", MeTags.CS_RETRY) { entry.openWechat(serial) }
                    CsEntryDecision.COPY_LINK -> Triple("cs.copy_link", MeTags.CS_COPY) { entry.copyLink(serial) }
                    else -> Triple("cs.go_help", MeTags.CS_HELP) { entry.goHelp(serial) }
                }
            if (tag == MeTags.CS_HELP && sheet.decision.sheetRaw == CsEntryDecision.OPEN_FAILED) {
                CsHelpLink(
                    text = texts.text(key),
                    tag = tag,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    onClick = action,
                )
            } else {
                CouliButton(
                    text = texts.text(key),
                    onClick = action,
                    variant = if (index == 0) CouliButtonVariant.PRIMARY else CouliButtonVariant.SECONDARY,
                    modifier = Modifier.fillMaxWidth().testTag(tag),
                )
            }
        }
    }
}

private const val TOAST_MS = 2_000L
