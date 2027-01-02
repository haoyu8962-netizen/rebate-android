package com.couli.app.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.clipboard.AnnounceResult
import com.couli.app.clipboard.AppClipboard
import com.couli.app.clipboard.ClipboardDraftTexts
import com.couli.app.clipboard.ClipboardResult
import com.couli.app.clipboard.ClipboardScreens
import com.couli.app.clipboard.LookupItem
import com.couli.app.search.SearchDraftTexts
import com.couli.core.clipboard.ParseNoticeAction
import com.couli.core.designsystem.BuyButtonState
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliDivider
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DisclaimerFooter
import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.DisclaimerLine
import com.couli.core.designsystem.DisclaimerNoteDialog
import com.couli.core.designsystem.EndWrapRow
import com.couli.core.designsystem.MappedProductCard
import com.couli.core.designsystem.ProductCardData
import com.couli.core.designsystem.ProductCardList
import com.couli.core.designsystem.RetryLaterAction
import com.couli.core.designsystem.SkeletonProductCard
import com.couli.core.designsystem.rememberSkeletonVisible
import com.couli.generated.DefaultTexts

/**
 * 识别半屏（app-home §2「剪贴板识别」，BR-ID-16）：慢了先出骨架、出了结果在原处换上；识别中关掉，这一次就作废。半屏上再开一层（ⓘ 说明、
 * [behind] 外壳的弹窗）时它先让到后面，关掉再回来；外壳的弹窗来时说明也让开，同一时间只有一个。什么时候读剪贴板、读到什么不归这里管。
 */
@Composable
@Suppress("CyclomaticComplexMethod") // 骨架、结果、让开三种样子逐项判断
internal fun ClipboardSheet(
    clipboard: AppClipboard,
    behind: Boolean,
) {
    val latest by clipboard.result.collectAsStateWithLifecycle()
    val recognizing by clipboard.recognizing.collectAsStateWithLifecycle()
    val result = latest as? ClipboardResult.CardList
    val fresh = recognizing?.takeIf { it.over == null }
    // 已经有一份结果在看时不换成骨架，等新的到了再换
    val loading = fresh != null && result == null
    val waiting = rememberSkeletonVisible(loading)
    val skeleton = waiting && (loading || result != null)
    // 平台购买状态变了（配置、50301 覆盖）、又知道了哪件买不了，都按当前结果重新画
    val version by clipboard.purchaseStatusVersion.collectAsStateWithLifecycle()
    var explained by remember(result?.id) { mutableStateOf<List<String>?>(null) }
    explained?.takeUnless { behind }?.let { lines ->
        DisclaimerNoteDialog(
            title = SearchDraftTexts.text("card.disclaimer_title"),
            lines = lines,
            closeText = SearchDraftTexts.text("card.disclaimer_close"),
            onDismiss = { explained = null },
        )
    }
    val shown = skeleton || result != null
    if (behind || explained != null || !shown) return
    val title = sheetTitle(result?.copied ?: fresh?.copied ?: true, result?.count ?: fresh?.count ?: 1)
    // 打开时焦点进标题（读出）；骨架换成结果、换成新的一份结果时标题没变，按编号再读一次
    AnnounceResult(if (skeleton || result == null) LOADING_ID else result.id, title, surfaceAnnouncesChanges = true)
    CouliSheet(
        title = title,
        onDismissRequest = { clipboard.closeSheet(result) },
        closeLabel = ClipboardDraftTexts.text("clipboard.card_list.close"),
    ) {
        if (skeleton || result == null) {
            SkeletonProductCard(DefaultTexts.text("state.loading").orEmpty(), Modifier.testTag(ClipboardScreens.LOADING))
        } else {
            // 内容按结果编号独立节点：换成新的一份时旧卡片、旧按钮整体丢弃（FU-CLIP 共性第 3 条）
            key(result.id) {
                SheetResult(clipboard, result, version.let { clipboard.silentRows(result) }) { explained = it }
            }
        }
    }
}

private fun sheetTitle(
    copied: Boolean,
    count: Int,
): String =
    when {
        !copied -> ClipboardDraftTexts.text("clipboard.card_list.title")
        count > 1 -> ClipboardDraftTexts.format("clipboard.sheet.title_multi", mapOf("count" to count.toString()))
        else -> ClipboardDraftTexts.text("clipboard.sheet.title")
    }

/** 出卡的按复制的顺序排在前面，没出卡的每件一行排在后面，最后是卡上价格与返利的说明。 */
@Composable
private fun SheetResult(
    clipboard: AppClipboard,
    result: ClipboardResult.CardList,
    silent: Map<Int, LookupItem>,
    explain: (List<String>) -> Unit,
) {
    val only = silent[0]?.takeIf { result.rows.size == 1 }
    if (only != null) {
        OnlyNotice(clipboard, result, only)
        return
    }
    val cards = result.rows.mapIndexedNotNull { index, row -> row.card?.takeIf { index !in silent }?.let { index to clipboard.mapped(it) } }
    Column(
        Modifier.fillMaxWidth().testTag(ClipboardScreens.CARD_LIST),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        cards.forEachIndexed { at, (index, mapped) ->
            SheetCard(clipboard, result, index, mapped, divider = at < cards.lastIndex || silent.isNotEmpty(), explain)
        }
        silent.toSortedMap().entries.forEachIndexed { at, (index, item) ->
            if (at > 0) CouliDivider()
            NoticeLine(clipboard, result, index, item)
        }
    }
    SheetBasis(cards.map { it.second.data })
}

/** 一张卡：整卡进详情；查不到价格的不进详情，只有【稍后再试】（BR-PRICE-01）。限流与在途时置灰（执行层另拦，APP-07 共性第 16 条）。 */
@Composable
@Suppress("LongParameterList") // 一行的内容与位置逐项
private fun SheetCard(
    clipboard: AppClipboard,
    result: ClipboardResult.CardList,
    index: Int,
    mapped: MappedProductCard,
    divider: Boolean,
    explain: (List<String>) -> Unit,
) {
    val enabled = clipboard.rowEnabled()
    val single = result.rows.size == 1
    val again = clipboard.retrying(result, index)
    val open = { result.rows[index].card?.let { clipboard.openCard(result, it) } ?: Unit }
    val click =
        if (mapped.priceUnavailable) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = open)
    Box(Modifier.fillMaxWidth().then(click).testTag(ClipboardScreens.CARD_PREFIX + index)) {
        ProductCardList(
            data = mapped.data,
            onBuy = open,
            buyState = if (enabled || mapped.priceUnavailable) mapped.buyState else BuyButtonState.DISABLED,
            retryLaterText = mapped.retryLaterText,
            retryLaterOutlined = true,
            onInfo = { explain(mapped.data.disclaimer) },
            // 半屏本身就是一块白底，卡不再套卡框；只有一张时它的按钮就是主按钮（D-15）
            framed = false,
            hero = single,
            buyVariant = if (single) CouliButtonVariant.PRIMARY else CouliButtonVariant.TONAL,
            divider = divider,
            retryLater =
                RetryLaterAction(enabled || again, again) { clipboard.retry(result, index) }
                    .takeIf { clipboard.canRetry(result, index) },
        )
    }
}

/** 半屏里只有一件、又没出卡：一句话，下面一个描边按钮。 */
@Composable
private fun OnlyNotice(
    clipboard: AppClipboard,
    result: ClipboardResult.CardList,
    item: LookupItem,
) {
    val notice = item.notice ?: return
    // 标题之后把那一句也读出来
    AnnounceResult(result.id, listOfNotNull(notice.text, notice.detail).joinToString("\n"), surfaceAnnouncesChanges = false)
    Column(
        Modifier.fillMaxWidth().padding(vertical = CouliSpacing.space4).testTag(ClipboardScreens.REFUSED + "_0"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space4),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(notice.text, style = CouliTypography.body, color = CouliColors.textPrimary, textAlign = TextAlign.Center)
            notice.detail?.let {
                Text(it, style = CouliTypography.footnote, color = CouliColors.textSecondary, textAlign = TextAlign.Center)
            }
        }
        NoticeButton(clipboard, result, 0, notice.action, CouliButtonSize.STANDARD)
    }
}

/** 几件里没出卡的那一件：取得到标题就写上，好分清是哪一件；那一句与按钮同单件。 */
@Composable
private fun NoticeLine(
    clipboard: AppClipboard,
    result: ClipboardResult.CardList,
    index: Int,
    item: LookupItem,
) {
    val notice = item.notice ?: return
    EndWrapRow(
        Modifier.fillMaxWidth().testTag("${ClipboardScreens.REFUSED}_$index"),
        horizontalGap = CouliSpacing.space3,
        verticalGap = CouliSpacing.space2,
        start = {
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                item.title?.let {
                    Text(
                        it,
                        style = CouliTypography.footnote,
                        color = CouliColors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    listOfNotNull(notice.text, notice.detail).joinToString("\n"),
                    style = CouliTypography.footnote,
                    color = CouliColors.textSecondary,
                )
            }
        },
        end = { NoticeButton(clipboard, result, index, notice.action, CouliButtonSize.COMPACT) },
    )
}

@Composable
private fun NoticeButton(
    clipboard: AppClipboard,
    result: ClipboardResult.CardList,
    index: Int,
    action: ParseNoticeAction?,
    size: CouliButtonSize,
) {
    // 没有可以重发的那一份时不给点不动的【重试】
    if (action == null || (action == ParseNoticeAction.RETRY && !clipboard.canRetry(result, index))) return
    val again = action == ParseNoticeAction.RETRY && clipboard.retrying(result, index)
    CouliButton(
        text = action.label(),
        onClick = { clipboard.followRefused(result, index) },
        modifier = Modifier.testTag("${ClipboardScreens.REFUSED_ACTION}_$index"),
        variant = CouliButtonVariant.SECONDARY,
        size = size,
        enabled = again || clipboard.rowEnabled(),
        loading = again,
        loadingDescription = DefaultTexts.text("state.loading"),
    )
}

/** 卡下口径：价格一句、返利一句，按各卡下发的 disclaimer_keys 选；只看显示了价格的卡。 */
@Composable
private fun SheetBasis(cards: List<ProductCardData>) {
    val keys = cards.filter { it.price != null && !it.priceUnavailable }.map { it.disclaimerKeys }
    val rebate = DisclaimerKeys.REBATE_ESTIMATE.takeIf { key -> keys.any { key in it } }
    val lines = listOfNotNull(DisclaimerKeys.listFooterPriceKey(keys), rebate).mapNotNull(DisclaimerKeys::text)
    if (lines.isEmpty()) return
    DisclaimerFooter(lines.mapIndexed { index, text -> DisclaimerLine(text, CouliIcons.info.takeIf { index == 0 }) })
}

/** 42901 共享禁用期、正在识别时，半屏里的按钮与卡片一并置灰。 */
@Composable
private fun AppClipboard.rowEnabled(): Boolean {
    val limited by blocked.collectAsStateWithLifecycle()
    val working by busy.collectAsStateWithLifecycle()
    return !limited && !working
}

/** 正在重发第 [index] 行。 */
@Composable
private fun AppClipboard.retrying(
    result: ClipboardResult.CardList,
    index: Int,
): Boolean {
    val waiting by recognizing.collectAsStateWithLifecycle()
    return waiting?.over == result.id && (waiting?.row == null || waiting?.row == index)
}

private const val LOADING_ID = 0L
