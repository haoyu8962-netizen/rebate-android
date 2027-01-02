package com.couli.core.designsystem

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import com.couli.core.designsystem.CouliTextStyles.tabular
import com.couli.generated.DefaultTexts

/** 优惠标签（有券、预售、规格待确认、规格以下单页为准……，文字由调用方给）。 */
@Immutable
data class BenefitTag(
    val text: String,
    val tone: CouliTagTone = CouliTagTone.OUTLINE,
    val withInfoIcon: Boolean = false,
)

/** 已填同卡单一返利金额的购买动词：[text] 与映射给出的 [ProductCardData.buyBase] 同一句，[spoken] 是它的读屏读法（金额读作「2.69 元」）。 */
@Immutable
data class BuyVerbAmount(
    val text: String,
    val spoken: String,
)

/**
 * 商品卡的数据（全部是已格式化的文字或模型结果；文案由调用方从字典取）。
 * [imageLabel]：图片占位里的字（商品图未接入前）。
 * [price] 为 null 表示这张卡不显示任何价格：rebate_basis = amount_unknown（拼多多直链）时价格字段为空，
 * 不显示主价、副行与规格说明（BR-PRICE-08），由调用方传 null。
 * [disclaimerKeys]：服务端下发的 disclaimer_keys（列表底部那一句按它选，见 [DisclaimerKeys.listFooterPriceKey]）；
 * [disclaimer]：这些键对应的文案（卡内 i 展开的全文），为空时不显示 i 按钮。
 */
@Immutable
data class ProductCardData(
    val platformName: String,
    val title: String,
    val price: PriceTagContent?,
    val rebate: RebateTagContent,
    val buyBase: String,
    val imageLabel: String,
    val benefitTags: List<BenefitTag> = emptyList(),
    val specNote: String? = null,
    val disclaimer: List<String> = emptyList(),
    val disclaimerKeys: List<String> = emptyList(),
    val infoLabel: String = "",
    val shopName: String? = null,
    val quotedAt: String? = null,
    /**
     * 金额隐藏（BR-TEXT-10；三端统一裁定）：隐藏时返利标签显示「预估返 ****」（读屏「预估返，金额已隐藏」），
     * 购买按钮只显示动词；价格、口径 i 照常。遮罩与读屏文案由调用方从字典给。
     */
    val amountMask: AmountMask? = null,
    /**
     * 价格不可用的提示（BR-PRICE-01、AC-S1-09「暂时查不到该商品价格」，APP-06a 共性第 1 条）：不为 null 时卡上不显示任何金额
     * （主价、副行、返利、取价），只显示这句；价格保持未知，不补 0。购买按钮由调用方置为「稍后再试」。
     */
    val priceUnavailableText: String? = null,
    /** 列表卡的价格变化提示（APP-06a 共性第 3 条）；没有为 null。 */
    val staleNote: String? = null,
    /** 商品图地址（契约 image，https；没有为 null → 占位，APP-06a 共性第 22 条）。 */
    val imageUrl: String? = null,
    /**
     * 契约平台编码（ProductCard.platform）：给了就按它取来源徽标的官方图（F-X-05a）；null 的旧数据按 [platformName] 中文名兼容取图。
     * [ProductCardMapper] 原样带入。
     */
    val platformCode: String? = null,
    /** 推广标识（契约 ad_label，BR-TEXT-17）：非 null 时原样显示为角标（详情头图左上、列表卡商品图右上）；不 trim、不换字。 */
    val adLabel: String? = null,
    /**
     * 映射已把同卡单一返利金额填进购买动词（btn.buy.rebate「购买预估返 ¥2.69」，FU-X-CTA-KEY-DRIFT R1）时由 [ProductCardMapper] 给出，
     * 其余为 null。按钮据此不再拼「 · 预估返」后缀、读屏不再追加金额（显式带出，不从文字推断，iOS 评审 S2-2）。
     */
    val buyVerbAmount: BuyVerbAmount? = null,
    /** 详情报价降级时的取价提示（BR-PRICE-11）。 */
    val staleQuoteNotice: String? = null,
) {
    /** 价格不可用：不显示任何金额（[priceUnavailableText]）。 */
    val priceUnavailable: Boolean get() = priceUnavailableText != null

    /**
     * 按钮动词 [base] 已含同卡返利金额时的读屏句（给 [BuyButton] 的 amountVerbSpoken）；[base] 不是映射填好的那句（购买流程换了文字等）为 null。
     */
    fun amountVerbSpoken(base: String = buyBase): String? = buyVerbAmount?.takeIf { it.text == base }?.spoken

    val amountHidden: Boolean get() = amountMask?.hidden == true

    /** 卡上实际显示的返利标签（金额隐藏时已遮罩）。 */
    val displayedRebate: RebateTagContent get() = amountMask?.takeIf { it.hidden }?.let { rebate.masked(it) } ?: rebate

    /**
     * 整张卡的金额隐藏状态统一成一份（R1-08）：[hidden] 与卡上现有的 [amountMask] 不一致时，换成同一个遮罩来源——
     * 要隐藏但没给遮罩用 [AmountMask.DEFAULT_HIDDEN]，要显示就把遮罩设为不隐藏。返利标签、读屏、购买按钮都读这份结果。
     */
    fun withAmountHidden(hidden: Boolean): ProductCardData =
        when {
            hidden == amountHidden -> this
            hidden -> copy(amountMask = (amountMask ?: AmountMask.DEFAULT_HIDDEN).copy(hidden = true))
            else -> copy(amountMask = amountMask?.copy(hidden = false))
        }

    /** 价格口径 i 跟着价格走：卡上有价格、有说明全文就显示，与返利区是否显示（暂无返利、隐藏）无关（F-AND-06）。 */
    val showsDisclaimerButton: Boolean get() = price != null && disclaimer.isNotEmpty() && !priceUnavailable
}

/** 排名和销量由榜单给出，缺少销量时不留空行。 */
@Immutable
data class ProductRank(
    val number: Int,
    val spoken: String,
    val sales: String?,
)

/** 列表卡的两种用处：搜索卡（主价 22）与 AI 卡（主价 17）。 */
enum class ProductCardVariant {
    SEARCH,
    AI,
}

/** 「稍后再试」点了真的再查一次的卡（识别半屏里查不到价格的商品，BR-PRICE-01）：描边次按钮，[busy] 时按钮里转圈。 */
@Immutable
data class RetryLaterAction(
    val enabled: Boolean,
    val busy: Boolean,
    val onClick: () -> Unit,
)

/**
 * 列表商品卡（全 App 一套写法，GUIDE §7.2.1、design/ui-rules README §2「商品 Cell」）：左图右文；标题前平台文字标签；优惠标签一行；
 * 价格行 = 口径词 + 主价 + 券标签；副行只留规格限定语与预售说明；动作行左口径 ⓘ、右购买按钮（放不下按钮整块换到下一行靠右）。
 * 返利只写一次：按钮上有金额就不再画返利标签，按钮上没有金额（未知、隐藏、停用、稍后再试）时标签在价格行。无返利不画标签（BR-TEXT-10）。
 * 不缩字号、不截断金额；只有标题两行截断。
 * 主价、返利任一金额段或副行金额在右栏整块放不下（窄屏 + 大字号）时，价格与动作移到图片下方占整卡宽度；金额本身从不拆开（R2-01）。
 * [ProductCardData.price] 为 null（金额未知）时不显示任何价格。
 */
@Suppress("CyclomaticComplexMethod") // 卡片各区按数据逐项组合
@Composable
fun ProductCardList(
    data: ProductCardData,
    onBuy: () -> Unit,
    modifier: Modifier = Modifier,
    variant: ProductCardVariant = ProductCardVariant.SEARCH,
    buyState: BuyButtonState = BuyButtonState.NORMAL,
    amountHidden: Boolean = data.amountHidden,
    context: String = if (variant == ProductCardVariant.AI) BuyButtonModel.CONTEXT_AGENT else BuyButtonModel.CONTEXT_LIST,
    retryLaterText: String = data.buyBase,
    /**
     * 口径 i 的去向（APP-06a 共性第 5 条，SearchDisclaimerNote）：给了就由调用方弹出说明弹层（[DisclaimerNoteDialog]），不在卡内展开；
     * [infoFocus] 挂在 i 上，弹层关闭后焦点回到这里。
     */
    onInfo: (() -> Unit)? = null,
    infoFocus: FocusRequester? = null,
    /** 「稍后再试」画成描边次按钮（剪贴板识别结果④，APP-11v A18）；默认 false 保持原外观。 */
    retryLaterOutlined: Boolean = false,
    /** false：不画卡框（白底、阴影与 12 内边距），内容直接贴容器边排（半屏里的单张识别卡 HomeClipboardCard-v3）；默认 true 保持原外观。 */
    framed: Boolean = true,
    /**
     * 卡顶状态胶囊（搜索卡点购买得知下架：「商品已下架」）；给了就画灰胶囊，文字是 polite 状态区，出现即由读屏播报（代替轻提示，G-D07）。
     * 默认 null 不画，旧调用外观不变。
     */
    statusLabel: String? = null,
    /** 按钮只写金额「预估返 ¥x」（搜索、AI 按调用方启用）；默认用字典给的整句「购买预估返 ¥x」。版式相同。 */
    searchRebateOnly: Boolean = false,
    /** 搜索双列卡共用同一个操作区，缩略图改到标题上方。 */
    grid: Boolean = false,
    /** 收藏、榜单等整卡打开详情的列表：金额写在同一处，没有下单按钮。 */
    detailOnly: Boolean = false,
    rank: ProductRank? = null,
    /** 购买按钮样式：列表里重复出现的用浅色次级；整个半屏只有这一张卡、它就是主按钮时传 [CouliButtonVariant.PRIMARY]（D-15）。 */
    buyVariant: CouliButtonVariant = CouliButtonVariant.TONAL,
    /**
     * 卡下画一条分割线：平铺列表（[framed] = false，条目间距 space3）里除最后一条外都传 true。线到内容留 space3，与下一条的间距相同。
     */
    divider: Boolean = false,
    /** 整个半屏只有这一张卡：标题右侧有进详情的箭头，口径 ⓘ 与通宽的购买按钮排在商品图下面。 */
    hero: Boolean = false,
    /** 给了就把「稍后再试」做成点得动的描边按钮；默认 null 保持置灰。 */
    retryLater: RetryLaterAction? = null,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val toggleInfo: () -> Unit = onInfo ?: { expanded = !expanded }
    // 整卡同一份隐藏状态：只传 amountHidden=true（没给遮罩）时返利标签、读屏与按钮一起隐藏（R1-08）
    val shown = data.withAmountHidden(amountHidden)
    val action = if (detailOnly) shown.detailAction(buyState) else shown.listAction(searchRebateOnly, context, buyState, retryLaterText)
    val priceSize = if (variant == ProductCardVariant.AI || grid) PriceTagSize.AI else PriceTagSize.LIST
    val metrics = rememberAmountMetrics()
    val density = LocalDensity.current
    // 版式只看这张卡的报价，不看按钮状态：点购买进入加载时只换按钮里的字，整卡不跳动。
    val tagInPrice = action?.tagInPrice != false
    val priceBlockMinWidth =
        remember(shown, priceSize, metrics, tagInPrice) { shown.listPriceBlockMinWidth(metrics, priceSize, tagInPrice) }
    val inset =
        when {
            !framed -> CouliSpacing.space0
            grid -> CouliSpacing.space2
            else -> CouliSpacing.space3
        }
    val actionRow: @Composable () -> Unit = {
        ListActionRow(
            shown,
            action,
            buyState,
            grid,
            expanded,
            toggleInfo,
            infoFocus,
            onBuy,
            buyVariant,
            retryLaterOutlined,
            hero,
            retryLater,
        )
    }
    val chevron = hero && !shown.priceUnavailable
    BoxWithConstraints(modifier = modifier.fillMaxWidth().then(if (framed) Modifier.couliCard() else Modifier)) {
        // 右栏宽 = 卡宽 − 两侧内边距 − 左图 − 间距；任一金额段放不下右栏时价格区移到整卡宽度
        val rightColumn =
            maxWidth - inset * 2 - CouliSizes.listThumbnail - CouliSpacing.space3 -
                if (chevron) CouliSizes.iconSmall + CouliSpacing.space2 else CouliSpacing.space0
        val priceFullWidth = grid || priceBlockMinWidth > with(density) { rightColumn.roundToPx() }
        Column {
            if (grid) SearchGridImage(shown, statusLabel, inset)
            Column(Modifier.padding(inset), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                if (!grid && statusLabel != null) StatusCapsule(text = statusLabel, politeStatus = true)
                Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3), verticalAlignment = Alignment.Top) {
                    if (!grid) ListThumbnail(shown, rank)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                        BadgedTitle(
                            platformName = shown.platformName,
                            title = shown.title,
                            style = CouliTextStyles.footnoteSemibold,
                            platformCode = shown.platformCode,
                        )
                        rank?.sales?.takeIf(String::isNotBlank)?.let {
                            Text(it, style = CouliTextStyles.footnoteMedium, color = CouliColors.textSecondary)
                        }
                        BenefitTagRow(tags = shown.benefitTagsBesideCoupon())
                        if (!priceFullWidth) {
                            ListPriceBlock(data = shown, size = priceSize, tagInPrice = tagInPrice)
                            if (!hero) actionRow()
                        }
                    }
                    if (chevron) {
                        Icon(
                            CouliIcons.chevron,
                            contentDescription = null,
                            tint = CouliColors.textSecondary,
                            modifier = Modifier.align(Alignment.CenterVertically).size(CouliSizes.iconSmall),
                        )
                    }
                }
                if (priceFullWidth) ListPriceBlock(data = shown, size = priceSize, tagInPrice = tagInPrice)
                shown.staleNote?.takeIf { !shown.priceUnavailable && shown.price != null }?.let {
                    Text(text = it, style = CouliTypography.caption, color = CouliColors.textSecondary)
                }
                if (priceFullWidth || hero) actionRow()
                if (expanded && onInfo == null) DisclaimerFooter(lines = shown.disclaimer.map { DisclaimerLine(it, icon = null) })
            }
            if (divider) {
                HorizontalDivider(
                    modifier = Modifier.padding(top = CouliSpacing.space3),
                    thickness = CouliSizes.hairline,
                    color = CouliColors.borderSubtle,
                )
            }
        }
    }
}

/** 推广角标（契约 ad_label，BR-TEXT-17）：原样写在商品图右上角，左上留给榜单名次；随整卡一起被读到。 */
@Composable
private fun BoxScope.AdCorner(label: String?) {
    if (label != null) AdTag(label, Modifier.align(Alignment.TopEnd))
}

@Composable
private fun AdTag(
    label: String,
    modifier: Modifier = Modifier,
) {
    CouliTag(text = label, tone = CouliTagTone.OUTLINE, modifier = modifier.padding(CouliSpacing.space1))
}

private const val TOP_RANKS = 3

@Composable
private fun ListThumbnail(
    data: ProductCardData,
    rank: ProductRank?,
) {
    Box(Modifier.width(CouliSizes.listThumbnail)) {
        ProductThumbnail(label = data.imageLabel, size = CouliSizes.listThumbnail, imageUrl = data.imageUrl)
        when {
            rank == null -> {
                AdCorner(data.adLabel)
            }

            data.adLabel == null -> {
                RankBadge(rank)
            }

            // 一行放不下（大字号、两位数名次）时角标换到名次下面，不叠在一起
            else -> {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    RankBadge(rank)
                    AdTag(data.adLabel)
                }
            }
        }
    }
}

@Composable
private fun RankBadge(rank: ProductRank) {
    val top = rank.number in 1..TOP_RANKS
    Text(
        text = rank.number.toString(),
        style = CouliTextStyles.footnoteSemibold,
        color = if (top) CouliColors.textInverse else CouliColors.textPrimary,
        modifier =
            Modifier
                .background(
                    if (top) CouliColors.brandPrimary else CouliColors.backgroundMuted,
                    RoundedCornerShape(topStart = CouliRadius.small, bottomEnd = CouliRadius.small),
                ).padding(horizontal = CouliSpacing.space2, vertical = CouliSpacing.space1)
                .semantics { contentDescription = rank.spoken },
    )
}

/** 网格图片铺满卡片宽度，失效状态在图上方单独占行，避免覆盖商品信息。 */
@Composable
private fun SearchGridImage(
    data: ProductCardData,
    status: String?,
    inset: Dp,
) {
    if (status != null) {
        Box(Modifier.padding(inset)) { StatusCapsule(text = status, politeStatus = true) }
    }
    val shape =
        if (status == null) {
            RoundedCornerShape(topStart = CouliRadius.card, topEnd = CouliRadius.card)
        } else {
            RoundedCornerShape(CouliRadius.small)
        }
    Box {
        ProductThumbnail(
            label = data.imageLabel,
            modifier = Modifier.fillMaxWidth().aspectRatio(SQUARE_IMAGE_RATIO),
            imageUrl = data.imageUrl,
            shape = shape,
        )
        AdCorner(data.adLabel)
    }
}

/**
 * 服务端给的是金额动词（btn.buy.rebate）的卡才可能用金额按钮（BR-TEXT-12 细则「第 4 批商品卡金额按钮」）；搜索卡与 AI 卡共用这一处判断，
 * 其他动作键沿用默认文案。加载、限流等临时状态由 [ProductCardList] 按按钮状态处理。
 */
val MappedProductCard.offersQuoteButton: Boolean get() = ctaKey == "btn.buy.rebate"

/** 购买按钮上的字与读屏；[tagInPrice]：按钮上没有这笔返利，返利标签画在价格行（金额整卡只写一次）。 */
private data class ListAction(
    val text: String,
    val spoken: String?,
    val tagInPrice: Boolean = true,
)

/** 整卡打开详情的列表：单值金额写成按钮，点它同样打开详情；区间、遮罩、不可用时金额标签在价格行，没有按钮（null）。 */
private fun ProductCardData.detailAction(state: BuyButtonState): ListAction? {
    val amountShown = state == BuyButtonState.NORMAL && !priceUnavailable && displayedRebate.singleAmount != null
    return if (amountShown) ListAction(displayedRebate.text, displayedRebate.spoken, tagInPrice = false) else null
}

/**
 * 购买按钮写什么（BR-TEXT-12）。只有正常状态、单一金额、没隐藏时按钮才带返利金额：
 * - [rebateOnly]（搜索、AI）写「预估返 ¥x」，读屏沿用映射给的整句（保留「购买」）；购买流程换过的字不拼金额；
 * - 默认写映射填好的整句「购买预估返 ¥x」，其他动词按 [BuyButtonModel] 拼「 · 预估返 ¥x」。
 * 其余状态只有动词或状态字，动词里原本填了金额的换成 btn.buy，免得隐藏、停用时把金额漏出来。加载只是片刻，不补标签，免得卡片跳动。
 */
private fun ProductCardData.listAction(
    rebateOnly: Boolean,
    context: String,
    state: BuyButtonState,
    retryLaterText: String,
): ListAction {
    val mapped = amountVerbSpoken()
    val verb = if (mapped == null) buyBase else DefaultTexts.text(ProductCardKeys.BUY_FALLBACK).orEmpty()
    val amount = displayedRebate.singleAmount.takeIf { !priceUnavailable && context in BuyButtonModel.contextsShowingAmount }
    val onButton = amount != null && (mapped != null || !rebateOnly)
    return when {
        state == BuyButtonState.RETRY_LATER -> {
            ListAction(if (retryLaterText == buyBase) verb else retryLaterText, null)
        }

        state != BuyButtonState.NORMAL -> {
            ListAction(verb, null, tagInPrice = state != BuyButtonState.LOADING || !onButton)
        }

        !onButton -> {
            ListAction(verb, null)
        }

        mapped != null -> {
            ListAction(if (rebateOnly) displayedRebate.text else buyBase, mapped, tagInPrice = false)
        }

        else -> {
            ListAction(
                text = BuyButtonModel.text(buyBase, displayedRebate, amountHidden = false, context = context),
                spoken = buyBase + PriceTerms.SPOKEN_PAUSE + displayedRebate.spoken,
                tagInPrice = false,
            )
        }
    }
}

/** 动作行：口径 i 在左、购买按钮在右。沿用标准触控、焦点、加载与停用行为。没有说明也没有按钮时不占地方。 */
@Suppress("LongParameterList") // 卡片内部的一行：数据、动作与状态、说明开关与焦点、点击、按钮样式
@Composable
private fun ListActionRow(
    data: ProductCardData,
    action: ListAction?,
    state: BuyButtonState,
    grid: Boolean,
    expanded: Boolean,
    toggleInfo: () -> Unit,
    infoFocus: FocusRequester?,
    onBuy: () -> Unit,
    variant: CouliButtonVariant,
    retryLaterOutlined: Boolean,
    hero: Boolean,
    retryLater: RetryLaterAction?,
) {
    if (action == null && !data.showsDisclaimerButton) return
    val again = retryLater?.takeIf { state == BuyButtonState.RETRY_LATER }
    val size = if (hero) CouliButtonSize.STANDARD else CouliButtonSize.COMPACT
    val style = if (grid) CouliTextStyles.captionSemibold else CouliTextStyles.footnoteSemibold
    val button: @Composable (ListAction, Modifier) -> Unit = { shown, modifier ->
        ListButton(shown, again, state, size, style.takeIf { !hero }, variant, modifier, onBuy)
    }
    if (hero) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DisclaimerInfo(data, expanded, toggleInfo, infoFocus)
            if (action != null) button(action, Modifier.weight(1f))
        }
        return
    }
    EndWrapRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalGap = if (grid) CouliSpacing.space0 else CouliSpacing.space2,
        start = { DisclaimerInfo(data, expanded, toggleInfo, infoFocus) },
        end = {
            if (action == null) return@EndWrapRow
            if (again == null && retryLaterOutlined && state == BuyButtonState.RETRY_LATER) {
                OutlinedDisabledButton(text = action.text, size = CouliButtonSize.COMPACT)
                return@EndWrapRow
            }
            button(action, Modifier)
        },
    )
}

/** 动作行上的那个按钮：购买，或能点的【稍后再试】（[again]）。 */
@Suppress("LongParameterList") // 一个按钮的文字、状态与样式逐项
@Composable
private fun ListButton(
    shown: ListAction,
    again: RetryLaterAction?,
    state: BuyButtonState,
    size: CouliButtonSize,
    style: TextStyle?,
    variant: CouliButtonVariant,
    modifier: Modifier,
    onBuy: () -> Unit,
) = CouliButton(
    text = shown.text,
    onClick = again?.onClick ?: onBuy,
    modifier = modifier,
    variant = if (again == null) variant else CouliButtonVariant.SECONDARY,
    size = size,
    enabled = again?.enabled ?: (state == BuyButtonState.NORMAL || state == BuyButtonState.LOADING),
    loading = again?.busy ?: (state == BuyButtonState.LOADING),
    textStyle = style,
    accessibilityLabel = shown.spoken,
)

/** 列表卡价格行：主价 + 券标签；返利金额没写在按钮上时，返利标签也在这一行。 */
@Composable
private fun ListPriceBlock(
    data: ProductCardData,
    size: PriceTagSize,
    tagInPrice: Boolean,
) {
    if (data.priceUnavailableText != null) {
        Text(text = data.priceUnavailableText, style = CouliTypography.body, color = CouliColors.textSecondary)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (data.price != null) PriceTagMain(content = data.price, size = size)
            data.price?.couponAmount?.let { CouliTag("$it ${PriceTerms.COUPON}", tone = CouliTagTone.SELECTED, wholeNumber = true) }
            if (tagInPrice && data.rebate.kind != RebateKind.NONE) RebateTag(content = data.displayedRebate)
        }
        PriceSubLines(lines = data.listSubLines())
    }
}

/** 列表卡价格区最窄宽度（px）：主价、券额标签、返利金额（标签按破折号分段，或按钮上那一段）、副行金额中最宽的不可拆分块。 */
private fun ProductCardData.listPriceBlockMinWidth(
    metrics: AmountMetrics,
    size: PriceTagSize,
    tagInPrice: Boolean,
): Int =
    maxOf(
        metrics.priceMain(price, size),
        metrics.couponTag(price?.couponAmount),
        when {
            rebate.kind == RebateKind.NONE -> 0
            tagInPrice -> metrics.rebateTag(displayedRebate)
            else -> metrics.buttonAmount(displayedRebate)
        },
        metrics.subLineAmounts(listSubLines()),
    )

/** 列表卡副行：规格限定语与预售说明。券只留券标签，不写「券前 · 券」「无券」（D-10）。 */
private fun ProductCardData.listSubLines(): List<String> =
    price?.copy(subLine = null)?.subLines(specNote = specNote, includeNoCoupon = false).orEmpty()

/** 网格卡内容最窄宽度（px）：卡内边距 + max(主价、返利块最宽的一段金额、副行金额)。 */
internal fun ProductCardData.gridMinWidth(
    metrics: AmountMetrics,
    density: Density,
): Int {
    val cardPadding = with(density) { ((CouliSpacing.space2 + CouliSpacing.space1) * 2).roundToPx() }
    val rebatePadding = with(density) { (CouliSpacing.space2 * 2).roundToPx() }
    val rebate =
        if (rebate.kind ==
            RebateKind.NONE
        ) {
            0
        } else {
            rebatePadding + metrics.rebateSegments(displayedRebate, CouliTextStyles.amountBody)
        }
    return cardPadding + maxOf(metrics.priceMain(price, PriceTagSize.AI), rebate, metrics.subLineAmounts(priceSubLines()))
}

/**
 * 首页商品卡（[HomeGridCard]）内容最窄宽度（px，不含卡内边距）：主价、券标签、副行金额、返利那一行里最宽的不可拆分块；
 * 大字号时标题一行至少放得下 [HOME_TITLE_MIN_CHARS] 个字。返利那一行 = 钟表 + max(「预估返」, 最宽的一段金额) + 说明图标。
 */
private fun ProductCardData.homeMinWidth(
    metrics: AmountMetrics,
    density: Density,
): Int {
    val shown = displayedRebate.takeIf { rebate.kind != RebateKind.NONE }
    val rebateText =
        if (shown == null) 0 else maxOf(metrics.textWidth(shown.label, HOME_REBATE), metrics.rebateSegments(shown, HOME_REBATE))
    val sides =
        with(density) {
            val icon = if (shown?.usesRebateAccent == true) CouliSizes.iconTiny + CouliSpacing.space1 else CouliSpacing.space0
            val info = if (showsDisclaimerButton) CouliSizes.iconSmall + CouliSpacing.space1 else CouliSpacing.space0
            (icon + info).roundToPx()
        }
    val coupon =
        price?.couponAmount?.let {
            metrics.textWidth(it, CouliTypography.caption) +
                with(density) { (CouliSpacing.space1 * 2).roundToPx() }
        }
    val title = with(density) { CouliTextStyles.footnoteSemibold.fontSize.roundToPx() } * HOME_TITLE_MIN_CHARS
    return maxOf(metrics.priceMain(price, PriceTagSize.AI), coupon ?: 0, metrics.subLineAmounts(listSubLines()), sides + rebateText, title)
}

/** 首页横滑一排里最窄要多宽：任一张卡的金额都整块放得下。 */
@Composable
fun rememberHomeCardMinWidth(items: List<ProductCardData>): Dp {
    val metrics = rememberAmountMetrics()
    val density = LocalDensity.current
    return remember(items, metrics, density) { with(density) { (items.maxOfOrNull { it.homeMinWidth(metrics, density) } ?: 0).toDp() } }
}

/** 副行：没有价格（金额未知）时一行都没有——规格说明也是价格信息（BR-PRICE-08）。不含「预估返后」（BR-PRICE-09：界面不展示）。 */
private fun ProductCardData.priceSubLines(): List<String> = price?.subLines(specNote = specNote).orEmpty()

/** 口径 i；价格不可用或没有说明时不画。 */
@Composable
private fun DisclaimerInfo(
    data: ProductCardData,
    expanded: Boolean,
    onToggle: () -> Unit,
    infoFocus: FocusRequester?,
) {
    if (!data.showsDisclaimerButton) return
    // 48 命中区比 16 图标大，向左收 12 让图标贴近文字 / 卡片内边距（设计稿用负外边距达到同样效果，GUIDE §7.2.1）
    DisclaimerInfoButton(
        label = data.infoLabel,
        expanded = expanded,
        onToggle = onToggle,
        modifier = Modifier.offset(x = -CouliSpacing.space3).then(infoFocus?.let { Modifier.couliFocusTarget(it) } ?: Modifier),
    )
}

@Composable
private fun BenefitTagRow(tags: List<BenefitTag>) {
    if (tags.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        tags.forEach { tag ->
            CouliTag(text = tag.text, tone = tag.tone, icon = if (tag.withInfoIcon) CouliIcons.info else null)
        }
    }
}

/**
 * 商品图（契约 ProductCard.image，APP-06a 共性第 22 条）：有 [imageUrl] 且 App 给了 [LocalProductImageLoader] 时加载显示；加载中、字段为空
 * 或加载失败时显示占位（GUIDE §7.1：占位底 #E9E2D9 + 1 描边，圆角 8）。列表里是装饰，读屏跳过。
 * 详情头图（APP-06v D2 / D6）传 [contentScale] = Fit（整图可见，空白处露出占位底色）与 [grayscale] = true（下架去色）；
 * 默认值保持列表 / 网格的旧行为（居中裁切、圆角 8、不去色）。
 */
@Composable
fun ProductThumbnail(
    label: String,
    modifier: Modifier = Modifier,
    size: Dp? = null,
    description: String? = null,
    imageUrl: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    shape: Shape = RoundedCornerShape(CouliRadius.small),
    grayscale: Boolean = false,
) {
    val loader = LocalProductImageLoader.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, imageUrl, loader) {
        value = if (imageUrl.isNullOrEmpty() || loader == null) null else runCatching { loader.load(imageUrl) }.getOrNull()
    }
    Box(
        modifier =
            modifier
                .then(if (size != null) Modifier.size(size) else Modifier)
                .clip(shape)
                .background(CouliColors.backgroundPlaceholder)
                .border(CouliSizes.hairline, CouliColors.borderSubtle, shape)
                .then(
                    if (description != null) {
                        Modifier.clearAndSetSemantics { contentDescription = description }
                    } else {
                        Modifier.clearAndSetSemantics { }
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = contentScale,
                colorFilter = if (grayscale) GRAYSCALE else null,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Text(text = label, style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
    }
}

/** 去色滤镜（饱和度 0；下架商品图，ProductOffShelf-v3）。 */
private val GRAYSCALE = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/** 商品图加载（App 给：经 App 的 HTTP 客户端取 https 图片并解码；没给时一律占位）。 */
fun interface ProductImageLoader {
    suspend fun load(url: String): ImageBitmap?
}

/** 当前的商品图加载器（App 在根部提供；目录页、快照测试不提供 → 占位）。 */
val LocalProductImageLoader = staticCompositionLocalOf<ProductImageLoader?> { null }

/**
 * 首页网格卡（窄卡）：上图下文；返利标签两行结构——第一行「钟表 + 预估返 + 信息按钮」，第二行完整金额，只在破折号处折行（GUIDE §6）。
 * 多张卡请用 [ProductCardGridLayout]：列宽放不下整块金额时它改单列。
 * [home] = true：首页今日精选、商品网格、物料流共用的版式，见 [HomeGridCard]。
 */
@Composable
fun ProductCardGrid(
    data: ProductCardData,
    modifier: Modifier = Modifier,
    onInfo: (() -> Unit)? = null,
    framed: Boolean = true,
    home: Boolean = false,
) {
    if (home) {
        HomeGridCard(data, modifier, onInfo, framed)
        return
    }
    Column(
        // [framed] = false：放进已有白卡（首页「超市百货」段卡）里时不再自带卡底与内边距（APP-11v Main-v3）
        modifier = if (framed) modifier.couliCard().padding(CouliSpacing.space2) else modifier,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        ProductThumbnail(
            label = data.imageLabel,
            modifier = Modifier.fillMaxWidth().aspectRatio(GRID_IMAGE_RATIO),
            imageUrl = data.imageUrl,
        )
        Column(
            modifier = Modifier.padding(horizontal = CouliSpacing.space1),
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            BadgedTitle(platformName = data.platformName, title = data.title, platformCode = data.platformCode)
            BenefitTagRow(tags = data.benefitTags)
            val info = onInfo.takeIf { data.showsDisclaimerButton }
            val rebateShown = data.rebate.kind != RebateKind.NONE
            if (data.price != null) {
                // 返利区不显示（暂无返利）时口径 i 放在价格行右侧，不随返利区一起消失（F-AND-06）。
                // 判据 1：主价在「整行 − 按钮」里放不下时按钮先让到下一行（靠右），主价独占整行；整行也放不下才由 AmountText 框内横滑
                NumberLine(
                    trailing =
                        if (!rebateShown && info != null) {
                            { DisclaimerInfoButton(label = data.infoLabel, expanded = false, onToggle = info) }
                        } else {
                            null
                        },
                ) {
                    PriceTagMain(content = data.price, size = PriceTagSize.AI)
                }
            }
            PriceSubLines(lines = data.priceSubLines())
            if (rebateShown) GridRebateBlock(data = data, onInfo = info)
        }
    }
}

/**
 * 首页商品卡：方图 → 价格与券标签 → 平台标签与两行标题 → 返利一行（第 4 批稿「今日精选」）。返利不做色块，一行写完「预估返 ¥x」，
 * 有说明时整行点开说明。外层给了高度（同一排等高）时返利那一行贴着卡底。
 * 卡内文字对读屏隐藏：整卡由外层用 [homeSpoken] 读一句，这里只留说明那一行可以单独聚焦。
 */
@Composable
private fun HomeGridCard(
    data: ProductCardData,
    modifier: Modifier,
    onInfo: (() -> Unit)?,
    framed: Boolean,
) {
    Column(modifier = if (framed) modifier.couliCard().padding(CouliSpacing.space2) else modifier) {
        ProductThumbnail(
            label = data.imageLabel,
            modifier = Modifier.fillMaxWidth().aspectRatio(SQUARE_IMAGE_RATIO),
            imageUrl = data.imageUrl,
            shape = RoundedCornerShape(if (framed) CouliRadius.small else CouliRadius.card),
        )
        Column(
            modifier = Modifier.padding(top = CouliSpacing.space2).clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            if (data.priceUnavailableText != null) {
                Text(text = data.priceUnavailableText, style = CouliTypography.caption, color = CouliColors.textSecondary)
            } else {
                HomePriceRow(data)
                PriceSubLines(lines = data.listSubLines())
            }
            BadgedTitle(
                platformName = data.platformName,
                title = data.title,
                style = CouliTextStyles.footnoteSemibold,
                platformCode = data.platformCode,
            )
            BenefitTagRow(tags = data.benefitTagsBesideCoupon())
        }
        Spacer(Modifier.weight(1f))
        if (!data.priceUnavailable) HomeRebateRow(data, onInfo.takeIf { data.showsDisclaimerButton })
    }
}

/** 主价和紧跟着的券标签；放不下时券标签整块换行。 */
@Composable
private fun HomePriceRow(data: ProductCardData) {
    val price = data.price ?: return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PriceTagMain(content = price, size = PriceTagSize.AI)
        price.couponAmount?.let {
            WholeNumberText(
                text = "$it ${PriceTerms.COUPON}",
                style = CouliTypography.caption,
                color = CouliColors.brandEmphasis,
                modifier =
                    Modifier
                        .background(CouliColors.brandSubtle, RoundedCornerShape(CouliRadius.tag))
                        .padding(horizontal = CouliSpacing.space1),
            )
        }
    }
}

/** 返利一行：钟表 + 「预估返 ¥x」+ 说明图标；有说明时整行是一个按钮。暂无返利时只剩说明图标。 */
@Composable
private fun HomeRebateRow(
    data: ProductCardData,
    onInfo: (() -> Unit)?,
) {
    val rebate = data.displayedRebate.takeIf { data.rebate.kind != RebateKind.NONE }
    if (rebate == null && onInfo == null) return
    val accent = rebate?.usesRebateAccent == true
    val color = if (accent) CouliColors.rebateText else CouliColors.textSecondary
    val silent = Modifier.clearAndSetSemantics {}
    NumberLine(
        gap = CouliSpacing.space1,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = CouliSizes.touchTarget)
                .clip(RoundedCornerShape(CouliRadius.small))
                .then(
                    if (onInfo != null) {
                        Modifier
                            .clickable(role = Role.Button, onClick = onInfo)
                            .semantics { contentDescription = data.infoLabel }
                    } else {
                        Modifier
                    },
                ),
        leading =
            if (accent) {
                { Icon(CouliIcons.clock, contentDescription = null, tint = color, modifier = Modifier.size(CouliSizes.iconTiny)) }
            } else {
                null
            },
        trailing =
            if (onInfo != null) {
                {
                    Icon(
                        CouliIcons.info,
                        contentDescription = null,
                        tint = CouliColors.textSecondary,
                        modifier = Modifier.size(CouliSizes.iconSmall),
                    )
                }
            } else {
                null
            },
    ) {
        if (rebate != null) {
            FlowRow(modifier = silent, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                Text(text = rebate.label, style = HOME_REBATE, color = color, modifier = Modifier.alignByBaseline())
                if (rebate.amountSegments.isNotEmpty()) RebateAmountSegments(rebate, Modifier.alignByBaseline(), HOME_REBATE, color)
            }
        }
    }
}

/** 首页商品卡整卡读的一句：[adLabel]（推广标识）、平台、标题、价格与券、规格说明、返利，和卡上看得见的一致。 */
fun ProductCardData.homeSpoken(adLabel: String?): String {
    val shownPrice = price?.takeIf { !priceUnavailable }
    return buildList {
        adLabel?.let { add(it) }
        add(platformName)
        add(title)
        priceUnavailableText?.let { add(it) }
        shownPrice?.let { add(it.mainSpoken) }
        shownPrice?.couponAmount?.let { add("$it ${PriceTerms.COUPON}") }
        if (shownPrice != null) addAll(listSubLines())
        addAll(benefitTagsBesideCoupon().map { it.text })
        if (!priceUnavailable && rebate.kind != RebateKind.NONE) add(displayedRebate.spoken)
    }.filter { it.isNotEmpty() }.joinToString(PriceTerms.SPOKEN_PAUSE)
}

/** 有券额标签时，服务端的通用「有券」不再重复一枚。 */
private fun ProductCardData.benefitTagsBesideCoupon(): List<BenefitTag> =
    benefitTags.filterNot { price?.couponAmount != null && it.text == PriceTerms.HAS_COUPON }

private const val HOME_TITLE_MIN_CHARS = 6

/** 首页商品卡返利那一行的字（金额等宽）。 */
private val HOME_REBATE = CouliTextStyles.footnoteSemibold.tabular()

/**
 * 首页网格（默认两列）：任一张卡的不可拆分金额段（主价、返利区间按破折号分开后的每段、副行金额）在当前列宽下整块放不下
 * （窄屏 + 大字号）时，整组改为单列、每张卡占整行宽，而不是拆开数字（R2-01）。
 */
@Composable
fun ProductCardGridLayout(
    items: List<ProductCardData>,
    modifier: Modifier = Modifier,
    columns: Int = 2,
    onInfo: ((ProductCardData) -> Unit)? = null,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val gap = CouliSpacing.space3
        val effective = rememberProductGridColumns(items, maxWidth, columns)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            items.chunked(effective).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { item ->
                        ProductCardGrid(
                            data = item,
                            modifier = Modifier.weight(1f),
                            onInfo = onInfo?.let { { it(item) } },
                        )
                    }
                    repeat(effective - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** 双列时整句返利、按钮内边距与说明触控区应同排放下。 */
private fun ProductCardData.searchActionMinWidth(
    metrics: AmountMetrics,
    density: Density,
): Int {
    if (amountVerbSpoken() == null || amountHidden || priceUnavailable) return 0
    val text = metrics.textWidth(displayedRebate.text, CouliTextStyles.captionSemibold)
    val info = if (showsDisclaimerButton) CouliSizes.touchTarget else CouliSpacing.space0
    val cardInsets = CouliSpacing.space2 * 2
    val buttonInsets = CouliSpacing.space2 * 2
    return with(density) { text + (info + cardInsets + buttonInsets).roundToPx() }
}

/**
 * 网格列数判定（与 [ProductCardGridLayout] 同一口径，R2-01）：在 [width] 宽、列距 space3 下，任一张卡的不可拆分金额段放不下时返回 1（整组单列），
 * 否则返回 [columns]。给需要自定义每格外层（点击、角标、测试标记）的调用方（首页网格 / 信息流）用，保证同一套回退规则。
 * [home]：按首页商品卡的版式量（[ProductCardGrid] 的 home）。
 */
@Composable
fun rememberProductGridColumns(
    items: List<ProductCardData>,
    width: Dp,
    columns: Int = 2,
    home: Boolean = false,
    includeSearchAction: Boolean = false,
): Int {
    val metrics = rememberAmountMetrics()
    val density = LocalDensity.current
    val required =
        remember(items, metrics, density, home, includeSearchAction) {
            val cardPadding = with(density) { (CouliSpacing.space2 * 2).roundToPx() }
            items.maxOfOrNull {
                val action = if (includeSearchAction) it.searchActionMinWidth(metrics, density) else 0
                maxOf(if (home) it.homeMinWidth(metrics, density) + cardPadding else it.gridMinWidth(metrics, density), action)
            } ?: 0
        }
    val gap = CouliSpacing.space3
    val columnWidth = (width - gap * (columns - 1)) / columns
    return if (columns > 1 && required > with(density) { columnWidth.roundToPx() }) 1 else columns
}

/**
 * 网格卡的返利块（GUIDE §6 窄卡两行结构）：第一行「钟表 + 预估返 + 口径 i」，第二行完整金额（只在破折号处折行）。
 * 读屏读完整一句；[onInfo] 为 null 时不显示 i。
 */
@Composable
fun GridRebateBlock(
    data: ProductCardData,
    onInfo: (() -> Unit)?,
) {
    val rebate = data.displayedRebate
    val accent = rebate.usesRebateAccent
    val color = if (accent) CouliColors.rebateText else CouliColors.textSecondary
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CouliRadius.small))
                .background(if (accent) CouliColors.rebateBackground else CouliColors.backgroundMuted)
                .padding(horizontal = CouliSpacing.space2, vertical = CouliSpacing.space1)
                .semantics(mergeDescendants = true) { contentDescription = rebate.spoken },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (accent) {
                Icon(CouliIcons.clock, contentDescription = null, tint = color, modifier = Modifier.size(CouliSizes.iconTiny))
                Spacer(Modifier.width(CouliSpacing.space1))
            }
            Text(text = rebate.label, style = CouliTypography.caption, color = color, modifier = Modifier.weight(1f))
            if (onInfo != null) {
                DisclaimerInfoButton(
                    label = data.infoLabel,
                    expanded = false,
                    onToggle = onInfo,
                    modifier = Modifier.height(CouliSizes.touchTarget),
                )
            }
        }
        RebateAmountSegments(content = rebate, style = CouliTextStyles.amountBody, color = color)
    }
}

/**
 * 详情页头部大卡（Product 画板）：价格大数字（34/700 墨棕）→ 券前副行 → 大号返利标签（+ 比价「以结算为准」）
 * → 优惠标签 →（报价降级时）取价时间与价格变化提示 → 分隔线 → 来源 + 标题（17/600 两行）→ 店铺。
 * 金额未知（[ProductCardData.price] 为 null）时不显示价格区与取价，只显示返利文案。
 * [rebateOverride]：给了就替代返利标签那一行（详情比价无返利的原因行 +【看看相似商品】，ProductPriceCompareCancelled-v2）。
 * [offShelfLabel]：给了就是原位置灰（ProductOffShelf-v3）：卡顶灰胶囊写这句，只留标题（次要色）与店铺，不显示任何金额、返利、
 * 优惠标签；读屏把它读在标题前。两者默认 null，与原来完全一样。
 */
@Composable
fun ProductCardLarge(
    data: ProductCardData,
    modifier: Modifier = Modifier,
    rebateOverride: (@Composable () -> Unit)? = null,
    offShelfLabel: String? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        if (offShelfLabel != null) {
            // 下架：只有状态胶囊、标题与店铺（BR-PRICE-14，不留旧价）。胶囊是 polite 状态区：点购买得知下架时卡片原位置灰，由它播报
            // 「商品已下架」，不再出轻提示（G-D07）
            StatusCapsule(text = offShelfLabel, politeStatus = true)
        } else {
            if (data.priceUnavailableText != null) {
                // 价格不可用：不显示任何金额（价格、返利、取价），只有提示（BR-PRICE-01）；替代行（不含金额）照常
                Text(text = data.priceUnavailableText, style = CouliTextStyles.bodySemibold, color = CouliColors.textSecondary)
                rebateOverride?.invoke()
            } else {
                LargePriceBlock(data, rebateOverride)
            }
            BenefitTagRow(tags = data.benefitTags)
            if (data.price != null && !data.priceUnavailable) {
                StaleQuoteNotice(data)
            }
            Box(modifier = Modifier.fillMaxWidth().height(CouliSizes.hairline).background(CouliColors.borderSubtle))
        }
        val muted = offShelfLabel != null
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            // 详情的「平台 + 商品名」合为一项、读屏标题角色（A11yFocusProduct 第 10 项，APP-06a 共性第 30 条）
            // 标题角色与测试标记放外层合并节点：标题 Text 本身留给「唯一允许省略的文字」标记（DS-02）
            Box(Modifier.semantics(mergeDescendants = true) { heading() }.testTag(DETAIL_TITLE_TAG)) {
                BadgedTitle(
                    platformName = data.platformName,
                    title = data.title,
                    style = CouliTextStyles.bodySemibold,
                    platformCode = data.platformCode,
                    color = if (muted) CouliColors.textSecondary else CouliColors.textPrimary,
                    description = offShelfLabel?.let { "$it${PriceTerms.SPOKEN_PAUSE}${data.platformName} ${data.title}" },
                )
            }
            if (data.shopName != null) {
                Text(text = data.shopName, style = CouliTypography.caption, color = CouliColors.textSecondary)
            }
        }
    }
}

/** 灰底状态胶囊（高 32、14 字次要色，ProductOffShelf-v3「商品已下架」、比价原因行同款）。 */
@Composable
fun StatusCapsule(
    text: String,
    modifier: Modifier = Modifier,
    /** true：文字是 polite 状态区，出现 / 变化时由读屏播报（下架原位置灰，G-D07）。默认 false。 */
    politeStatus: Boolean = false,
) {
    Box(
        modifier =
            modifier
                .heightIn(min = CouliSpacing.space8)
                .clip(RoundedCornerShape(CouliRadius.pill))
                .background(CouliColors.backgroundMuted)
                .padding(horizontal = CouliSpacing.space3, vertical = CouliSpacing.space1),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = text,
            style = CouliTypography.footnote,
            color = CouliColors.textSecondary,
            modifier = if (politeStatus) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        )
    }
}

/** 详情大卡的价格与返利区：价格（金额未知时没有）→ 大号返利标签（或 [rebateOverride]）。 */
@Composable
private fun LargePriceBlock(
    data: ProductCardData,
    rebateOverride: (@Composable () -> Unit)?,
) {
    if (data.price != null) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            PriceTagMain(content = data.price, size = PriceTagSize.LARGE)
            PriceSubLines(lines = data.priceSubLines())
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        if (rebateOverride != null) {
            rebateOverride()
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
                verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                RebateTag(content = data.displayedRebate, size = RebateTagSize.LARGE)
                if (data.rebate.kind == RebateKind.RANGE) {
                    Text(text = PriceTerms.SETTLE_BASIS, style = CouliTypography.caption, color = CouliColors.textSecondary)
                }
            }
        }
    }
}

/** BR-PRICE-11：降级提示是一整句，取价时间保留次要色，数字整体换行。 */
@Composable
private fun StaleQuoteNotice(data: ProductCardData) {
    val notice = data.staleQuoteNotice ?: data.staleNote?.let { listOfNotNull(data.quotedAt, it).joinToString(" · ") } ?: return
    val time = data.quotedAt
    val timeStyle = CouliTextStyles.captionAmount.toSpanStyle().copy(color = CouliColors.textSecondary)
    val styled =
        buildAnnotatedString {
            append(notice)
            if (time != null && notice.startsWith(time)) {
                addStyle(timeStyle, 0, time.length)
            }
        }
    WholeNumberText(text = styled, style = CouliTypography.caption, color = CouliColors.statusWarningText)
}

/** 网格卡图片宽高比（ProductCardStress 网格卡 157 × 132 的近似；GUIDE §6 未给令牌）。 */
private const val GRID_IMAGE_RATIO = 1.19f

/** 搜索双列卡与首页商品卡（home）的图片为正方形。 */
private const val SQUARE_IMAGE_RATIO = 1f

/** 详情大卡标题的测试标记（读屏标题角色断言用）。 */
const val DETAIL_TITLE_TAG = "product_detail_title"
