package com.couli.feature.product

import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonPair
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFilterChip
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTagTone
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.PriceSubLines
import com.couli.core.designsystem.PriceTagMain
import com.couli.core.designsystem.PriceTagSize
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.designsystem.ProductThumbnail
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusRing
import com.couli.core.designsystem.focusRingVisible
import com.couli.core.designsystem.subLines

/** 收益只给本人看：没有收益、取不到或为 0 时不写金额与结算提示，只留规则入口。[modifier] 给【分享规则】。 */
@Composable
internal fun EstPromoBanner(
    promo: ShareEstPromo?,
    texts: ProductTexts,
    modifier: Modifier = Modifier,
    onRules: () -> Unit,
) {
    val amount = promo?.takeIf { it.basis in PROMO_BASES }?.let { CouliFormat.rebateRange(it.minFen, it.maxFen) }
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(bottomStart = CouliRadius.card, bottomEnd = CouliRadius.card))
                .background(CouliColors.brandSubtle)
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space2),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (amount != null) {
            val message = texts.format(ShareKeys.EST_PROMO, mapOf("amount" to amount))
            val emphasized =
                buildAnnotatedString {
                    append(message)
                    val start = message.indexOf(amount)
                    if (start >= 0) addStyle(CouliTextStyles.amountListAi.toSpanStyle(), start, start + amount.length)
                }
            Column(Modifier.testTag(ShareTags.EST_PROMO), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
                WholeNumberText(emphasized, style = CouliTextStyles.footnoteMedium, color = CouliColors.rebateText)
                Text(text = texts.text(ShareKeys.EST_PROMO_NOTE), style = CouliTypography.caption, color = CouliColors.textSecondary)
            }
        }
        CouliButton(
            texts.text(ShareKeys.RULES),
            onRules,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            leadingIcon = CouliIcons.info,
            leadingIconSize = CouliSizes.iconSmall,
            textStyle = CouliTextStyles.captionSemibold,
            modifier = modifier.testTag(ShareTags.RULES),
        )
    }
}

/**
 * 商品摘要（ProductShare-v2：商品图 + 平台标识 + 标题 + 价格）：有详情带来的卡时复用商品卡映射（图、标题、价格标签）；进程被回收后没有卡，
 * 改用本次文案段里的标题与价格行（同一份物料）。起价和商品详情一样带「起」（BR-PROD-04）；预售、规格不确定的说明行和商品卡
 * 同一处（BR-PRICE-22、BR-PROD-04），只在这里写，不进文案。
 * [materials] 为 null：还没有物料（生成失败），只用详情带来的卡。
 */
@Composable
internal fun ShareSummary(
    materials: ShareMaterialsModel?,
    config: ProductShareConfig,
    texts: ProductTexts,
) {
    val card = config.product?.let { ProductCardMapper.map(it, texts, config.clock()).data }
    val platform = config.request.platform
    val placeholder = card?.imageLabel ?: texts.text(ShareKeys.IMAGE_PLACEHOLDER)
    Row(
        modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProductThumbnail(
            label = placeholder,
            size = thumbnailSize(placeholder),
            imageUrl = card?.imageUrl ?: materials?.images?.firstOrNull(),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            BadgedTitle(
                // 有商品卡时用卡上的字（天猫店铺写「天猫」，和详情一样）；没有卡就不知道店铺类型，写平台名
                platformName = card?.platformName?.takeIf(String::isNotEmpty) ?: texts.text(ProductCardKeys.platform(platform)),
                title = card?.title ?: materials?.parts?.get(SharePart.TITLE).orEmpty(),
                platformCode = platform,
                style = CouliTextStyles.footnoteSemibold,
            )
            val price = card?.price
            if (price != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    price.presaleLabel?.let { CouliTag(text = it) }
                    PriceTagMain(content = price.withStartingPrice(config.product, texts), size = PriceTagSize.AI)
                    price.couponAmount?.let { CouliTag("$it ${PriceTerms.COUPON}", tone = CouliTagTone.SELECTED) }
                }
                val spec = texts.text(ShareKeys.SPEC_NOTE).takeIf { config.product.textOf(SPEC_HINT) == SPEC_UNCERTAIN && it.isNotEmpty() }
                PriceSubLines(price.copy(subLine = null).subLines(specNote = spec, includeNoCoupon = false))
            } else {
                materials?.parts?.get(SharePart.PRICE_LINE)?.let {
                    Text(text = it, style = CouliTypography.footnote, color = CouliColors.textSecondary)
                }
            }
        }
    }
}

/** 摘要图的边长；大字号时放得下占位的图名。 */
@Composable
private fun thumbnailSize(label: String): Dp {
    val width = rememberTextMeasurer().measure(label, CouliTypography.caption, maxLines = 1).size.width
    return maxOf(SUMMARY_THUMBNAIL, with(LocalDensity.current) { width.toDp() } + CouliSpacing.space2)
}

/** 价格对不对得上规格（契约 price_spec_hint）：不确定的写「规格以下单页为准」。 */
private const val SPEC_HINT = "price_spec_hint"
private const val SPEC_UNCERTAIN = "spec_uncertain"

internal val SUMMARY_THUMBNAIL = CouliSpacing.space16 + CouliSpacing.space1

/** 商品图（ShareMaterialPicker 实图版）：标题 +「已选 n / N」+【全选】、网格、说明。点格子看大图，点圈勾选；没加载好的不能勾，失败的点一下重试。 */
@Suppress("LongParameterList") // 格子、选择、文案与三个出口
@Composable
internal fun ShareImagesCard(
    tiles: List<ShareTile>,
    selection: List<Int>,
    controller: ProductShareController,
    texts: ProductTexts,
    canSave: Boolean,
    onRetry: (Int) -> Unit,
    tileModifier: (Int) -> Modifier,
) {
    val ready = { index: Int -> tiles[index].state == ShareTileState.READY }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Text(
                text = texts.text(ShareKeys.IMAGES_TITLE),
                style = CouliTextStyles.bodySemibold,
                color = CouliColors.textPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = texts.format(ShareKeys.IMAGES_SELECTED, mapOf("n" to selection.size.toString(), "total" to tiles.size.toString())),
                style = CouliTypography.footnote,
                color = CouliColors.textSecondary,
                modifier = Modifier.weight(1f).testTag(ShareTags.SELECTED_COUNT),
            )
            if (tiles.isNotEmpty()) {
                val all = ShareSelection.allSelected(selection, tiles.size, ready)
                CouliButton(
                    text = texts.text(if (all) ShareKeys.SELECT_NONE else ShareKeys.SELECT_ALL),
                    onClick = controller::selectAll,
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    enabled = tiles.indices.any(ready),
                    modifier = Modifier.testTag(ShareTags.SELECT_ALL),
                )
            }
        }
        if (tiles.isNotEmpty()) {
            ShareImageGrid(
                tiles = tiles,
                order = selection,
                onToggle = controller::toggleImage,
                onOpen = controller::openPreview,
                texts = tileTexts(texts),
                onRetry = onRetry,
                tileModifier = tileModifier,
            )
            ImagesNote(texts.text(if (tiles.indices.all(ready)) ShareKeys.IMAGES_HINT else ShareKeys.IMAGES_HINT_NOT_READY))
        }
        if (selection.isEmpty()) {
            ImagesNote(texts.text(if (canSave && tiles.isNotEmpty()) ShareKeys.IMAGES_NONE_NOTE else ShareKeys.IMAGES_NONE_TEXT_ONLY))
        }
    }
}

@Composable
private fun ImagesNote(text: String) = Text(text = text, style = CouliTypography.caption, color = CouliColors.textSecondary)

/**
 * 分享文案（ShareCopyEditor；ProductShare-v2 / Edited）：拼好的整段文案，【编辑文案】在单独的窗口里改（[ShareCopyEditor]）；勾选项按返回的段出现，
 * 必选的那一段置灰；有没完成的草稿时勾选项不可改。
 */
@Composable
internal fun ShareCopyCard(
    materials: ShareMaterialsModel,
    copy: ShareCopyState,
    controller: ProductShareController,
    texts: ProductTexts,
    basis: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(horizontal = CouliSpacing.space4, vertical = CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        CopyHeader(copy, controller, texts, modifier)
        ShareCopyParts(materials, copy, controller, texts)
        // 与复制和系统分享保持同一文本，仅在展示时将固定尾注与可编辑正文区分开。
        val full = ShareCopy.fullText(materials, copy, basis)
        val body = ShareCopy.body(materials, copy)
        val secondary = CouliTypography.caption.copy(color = CouliColors.textSecondary).toSpanStyle()
        Text(
            text =
                buildAnnotatedString {
                    append(full)
                    if (body.length < full.length) addStyle(secondary, body.length, full.length)
                },
            style = CouliTypography.footnote,
            color = CouliColors.textPrimary,
            modifier = Modifier.copyBox().testTag(ShareTags.COPY_BOX),
        )
        if (copy.editing) {
            Text(text = texts.text(ShareKeys.LOCKED_NOTE), style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
    }
}

@Composable
private fun Modifier.copyBox(): Modifier =
    fillMaxWidth()
        .clip(RoundedCornerShape(CouliRadius.button))
        .background(CouliColors.backgroundMuted)
        .padding(CouliSpacing.space3)

/**
 * 【编辑文案】的窗口：只编辑正文，口令 / 链接行与价格口径句固定在下方、锁定不能改。点遮罩、【收起】、返回键都只收起，草稿还在；
 * 【完成】应用，【放弃修改】回到上一次完成的文案。关闭后焦点回到 [restoreFocusTo]。
 */
@Composable
internal fun ShareCopyEditor(
    materials: ShareMaterialsModel,
    copy: ShareCopyState,
    controller: ProductShareController,
    texts: ProductTexts,
    basis: String,
    restoreFocusTo: FocusRequester,
) {
    val draft = copy.draft ?: return
    CouliSheet(
        title = texts.text(ShareKeys.EDIT),
        onDismissRequest = controller::collapseEditor,
        restoreFocusTo = restoreFocusTo,
        closeLabel = texts.text(ShareKeys.EDIT_CLOSE),
        actions = {
            CouliButtonPair(
                primary = {
                    CouliButton(
                        text = texts.text(ShareKeys.EDIT_DONE),
                        onClick = controller::commitEdit,
                        modifier = Modifier.testTag(ShareTags.EDIT_DONE),
                    )
                },
                secondary = {
                    CouliButton(
                        text = texts.text(ShareKeys.EDIT_DISCARD),
                        onClick = controller::cancelEdit,
                        variant = CouliButtonVariant.SECONDARY,
                        modifier = Modifier.testTag(ShareTags.EDIT_CANCEL),
                    )
                },
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            CouliTextField(
                value = draft,
                onValueChange = controller::updateDraft,
                singleLine = false,
                accessibilityLabel = texts.text(ShareKeys.COPY_TITLE),
                modifier = Modifier.fillMaxWidth().testTag(ShareTags.EDIT_FIELD),
            )
            Row(modifier = Modifier.copyBox(), horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                Icon(
                    CouliIcons.lock,
                    contentDescription = null,
                    tint = CouliColors.textSecondary,
                    modifier = Modifier.size(CouliSizes.iconSmall),
                )
                Text(
                    text = ShareCopy.tail(materials, copy, basis).joinToString("\n"),
                    style = CouliTypography.footnote,
                    color = CouliColors.textSecondary,
                )
            }
            val code = texts.text(ShareKeys.codeName(materials.platform))
            Text(
                text = texts.format(ShareKeys.FIXED_NOTE, mapOf("code_name" to code)),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
            )
        }
    }
}

@Composable
private fun CopyHeader(
    copy: ShareCopyState,
    controller: ProductShareController,
    texts: ProductTexts,
    modifier: Modifier,
) {
    FlowRow(
        Modifier.fillMaxWidth(),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        Text(
            text = texts.text(ShareKeys.COPY_TITLE),
            style = CouliTextStyles.bodySemibold,
            color = CouliColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        when {
            copy.editing -> CouliTag(text = texts.text(ShareKeys.EDITING), tone = CouliTagTone.NEUTRAL)
            copy.edited != null -> CouliTag(text = texts.text(ShareKeys.EDITED), tone = CouliTagTone.NEUTRAL)
        }
        Box(Modifier.weight(1f))
        CouliButton(
            text = texts.text(ShareKeys.EDIT),
            onClick = controller::startEdit,
            leadingIcon = EDIT_ICON,
            leadingIconSize = CouliSizes.iconSmall,
            textStyle = CouliTextStyles.captionSemibold,
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            modifier = modifier.testTag(ShareTags.EDIT),
        )
    }
}

/** 按当前物料呈现可勾选片段，必选片段和编辑中状态沿用原控制器规则。 */
@Composable
private fun ShareCopyParts(
    materials: ShareMaterialsModel,
    copy: ShareCopyState,
    controller: ProductShareController,
    texts: ProductTexts,
) {
    FlowRow(
        Modifier.fillMaxWidth().semantics { contentDescription = texts.text(ShareKeys.INCLUDES) },
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        ShareCopy.visibleParts(materials).forEach { part ->
            val required = ShareCopy.required(materials, copy, part)
            val label =
                texts.text(ShareKeys.include(part, materials.hasCoupon)) +
                    if (required) texts.text(ShareKeys.REQUIRED_SUFFIX) else ""
            CouliFilterChip(
                label = label,
                selected = part in copy.ticked,
                onClick = { controller.toggleCopy(part) },
                enabled = !copy.editing && !required,
                modifier = Modifier.testTag(ShareTags.part(part)),
            )
        }
    }
}

/** 分享规则半屏：好友下单收益归谁；帮助中心配了「分享规则」才有最后一句（点了去看）。 */
@Composable
internal fun ShareRulesSheet(
    texts: ProductTexts,
    onMore: (() -> Unit)?,
    onClose: () -> Unit,
    restoreFocusTo: FocusRequester,
) {
    CouliSheet(
        title = texts.text(ShareKeys.RULES),
        onDismissRequest = onClose,
        restoreFocusTo = restoreFocusTo,
        closeLabel = texts.text(ShareKeys.RULES_CLOSE),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            Text(texts.text(ShareKeys.RULE_NOTE), style = CouliTypography.body, color = CouliColors.textPrimary)
            if (onMore != null) {
                CouliButton(
                    text = texts.text(ShareKeys.RULE_MORE),
                    onClick = {
                        onClose()
                        onMore()
                    },
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
                    modifier = Modifier.testTag(ShareTags.RULE_MORE),
                )
            }
        }
    }
}

/** 底栏的【保存图片】：[enabled] 为有勾选的图；[saving] 时显示「保存中」并置灰。 */
internal class ShareSaveAction(
    val saving: Boolean,
    val enabled: Boolean,
    val onClick: () -> Unit,
)

/**
 * 底栏（ProductShare-v2）：【只复制淘口令 / 只复制链接】【复制文案】【保存图片】+ 主按钮【分享】。有没完成的草稿时都暂停，
 * 主按钮换成【继续编辑文案】；口令与链接都没勾时不能复制文案与分享；一张图都没选时【保存图片】置灰；保存中四个按钮都不能点。[save] 为 null（本机存不了）时没有【保存图片】。
 */
@Composable
@Suppress("LongParameterList") // 一个按钮一个动作
internal fun ShareBottomBar(
    materials: ShareMaterialsModel,
    copy: ShareCopyState,
    texts: ProductTexts,
    save: ShareSaveAction?,
    onCopyOnly: () -> Unit,
    onCopyText: () -> Unit,
    onShare: () -> Unit,
    onContinueEdit: () -> Unit,
) {
    val idle = save?.saving != true
    val usable = ShareCopy.canUse(materials, copy) && idle
    val copyOnly =
        QuickAction(
            text = texts.text(if (materials.tpwd != null) ShareKeys.COPY_TPWD_ONLY else ShareKeys.COPY_LINK_ONLY),
            icon = CouliIcons.link,
            enabled = !copy.editing && idle,
            tag = ShareTags.COPY_ONLY,
            onClick = onCopyOnly,
        )
    val copyText = QuickAction(texts.text(ShareKeys.COPY_TEXT), CouliIcons.copy, usable, ShareTags.COPY_TEXT, onCopyText)
    val saveImages =
        save?.let {
            QuickAction(
                text = texts.text(if (it.saving) ShareKeys.SAVING else ShareKeys.SAVE_IMAGES),
                icon = SAVE_ICON,
                enabled = it.enabled && idle && !copy.editing,
                tag = ShareTags.SAVE_IMAGES,
                onClick = it.onClick,
                // 两种文字里宽的那个决定排法，点下去、存完都不跳行
                sizing = listOf(texts.text(ShareKeys.SAVING), texts.text(ShareKeys.SAVE_IMAGES)),
            )
        }
    BottomBarFrame { inner ->
        Column(modifier = inner, verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
            if (copy.editing) {
                Text(text = texts.text(ShareKeys.EDITING_BLOCKED), style = CouliTypography.caption, color = CouliColors.textSecondary)
            }
            if (saveImages == null) QuickActionPair(copyOnly, copyText) else QuickActions(copyOnly, copyText, saveImages)
            if (copy.editing) {
                CouliButton(
                    text = texts.text(ShareKeys.EDIT_CONTINUE),
                    onClick = onContinueEdit,
                    leadingIcon = EDIT_ICON,
                    modifier = Modifier.fillMaxWidth().testTag(ShareTags.EDIT_CONTINUE),
                )
            } else {
                CouliButton(
                    text = texts.text(ShareKeys.SYSTEM_SHARE),
                    onClick = onShare,
                    enabled = usable,
                    leadingIcon = CouliIcons.share,
                    modifier = Modifier.fillMaxWidth().testTag(ShareTags.SHARE),
                )
            }
        }
    }
}

/** 底栏上排的一个描边按钮。 */
private class QuickAction(
    val text: String,
    val icon: ImageVector,
    val enabled: Boolean,
    val tag: String,
    val onClick: () -> Unit,
    /** 这个按钮会显示的各种文字，按最宽的留位置。 */
    val sizing: List<String> = listOf(text),
)

/** 放得下并排，[first] 在左；放不下各占一行，[second]（【复制文案】）在上。 */
@Composable
private fun QuickActionPair(
    first: QuickAction,
    second: QuickAction,
) = CouliButtonPair(
    primary = { TightActionButton(second) },
    secondary = { TightActionButton(first) },
)

/**
 * 三个描边按钮排一行（都带 16 号图标，字不折行）；放不下（大字号、窄屏）时【保存图片】另起一行。
 * 各按钮按内容分宽：等宽时「只复制淘口令」会先折行。
 */
@Composable
private fun QuickActions(
    first: QuickAction,
    second: QuickAction,
    third: QuickAction,
) {
    val actions = listOf(first, second, third)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints {
        val widths =
            actions.map { action ->
                val text = action.sizing.maxOf { measurer.measure(it, CouliTextStyles.footnoteMedium, maxLines = 1).size.width }
                with(density) { text.toDp() } + CouliSizes.iconSmall + CouliSpacing.space1 + CouliSpacing.space2 * 2 + CouliSizes.hairline
            }
        if (widths.fold(CouliSpacing.space2 * (actions.size - 1)) { sum, width -> sum + width } <= maxWidth) {
            Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                actions.forEachIndexed { index, action -> TightActionButton(action, Modifier.weight(widths[index].value)) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
                QuickActionPair(first, second)
                TightActionButton(third, Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * 底栏上排的描边按钮：配色、圆角、高度与 [CouliButton] 的次要样式相同，左右内边距收到 8、图标间距 4（ProductShare-v2）：标准宽度放得下三个，
 * 320 宽放得下两个，字不折行。
 * 组件库的紧凑按钮左右各 16，又由资金守卫冻结，所以写在本页。
 */
@Composable
private fun TightActionButton(
    action: QuickAction,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(CouliRadius.button)
    val content = if (action.enabled) CouliColors.textPrimary else CouliColors.buttonPrimaryDisabledText
    val background =
        when {
            !action.enabled -> CouliColors.buttonPrimaryDisabledBackground
            pressed -> CouliColors.backgroundMuted
            else -> CouliColors.backgroundSurface
        }
    Row(
        modifier =
            modifier
                .testTag(action.tag)
                .heightIn(min = CouliSizes.touchTarget)
                .couliFocusRing(focusRingVisible(interaction), CouliRadius.button)
                .clip(shape)
                .background(background)
                .border(CouliSizes.hairline, if (action.enabled) CouliColors.borderControl else background, shape)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    enabled = action.enabled,
                    role = Role.Button,
                    onClick = action.onClick,
                ).padding(horizontal = CouliSpacing.space2, vertical = CouliSpacing.space2),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(action.icon, contentDescription = null, tint = content, modifier = Modifier.size(CouliSizes.iconSmall))
        Text(text = action.text, style = CouliTextStyles.footnoteMedium, color = content, maxLines = 1)
    }
}

/** 【保存图片】的下载图标（路径照抄 ProductShare-v2）。组件库由资金守卫冻结，和分享组件一起迁（见 ShareComponents.kt 页首）。 */
private val SAVE_ICON: ImageVector by lazy { lineIcon("SaveImage", "M12 4v11M7.5 10.5 12 15l4.5-4.5M5 19.5h14") }

/** 【编辑文案】的铅笔图标（同一组线性图标的画法）。 */
private val EDIT_ICON: ImageVector by lazy { lineIcon("EditCopy", "M4.5 19.5l1-4.5L16 4.5l3.5 3.5L9 18.5ZM13.5 7l3.5 3.5") }

private fun lineIcon(
    name: String,
    path: String,
): ImageVector =
    ImageVector
        .Builder(name = name, defaultWidth = ICON_VIEWPORT.dp, defaultHeight = ICON_VIEWPORT.dp, ICON_VIEWPORT, ICON_VIEWPORT)
        .addPath(
            pathData = PathParser().parsePathString(path).toNodes(),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = ICON_STROKE,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()

private const val ICON_VIEWPORT = 24f
private const val ICON_STROKE = 1.75f

/** 网格与预览的格子（同序同一份）：海报在前；状态取本页素材缓存。图名只用接口分得出的叫法：海报、主图、其余商品图。 */
internal fun shareTiles(
    materials: ShareMaterialsModel,
    entries: Map<String, ShareImageEntry<ImageBitmap>>,
    texts: ProductTexts,
): List<ShareTile> {
    var imageNo = 0
    return materials.tiles.map { source ->
        if (!source.poster) imageNo += 1
        val label =
            if (source.poster) {
                texts.text(ShareKeys.POSTER_LABEL)
            } else {
                texts.format(ShareKeys.IMAGE_LABEL, mapOf("index" to imageNo.toString()))
            }
        val name =
            when {
                source.poster -> ShareKeys.NAME_POSTER
                imageNo == 1 -> ShareKeys.NAME_MAIN
                else -> ShareKeys.NAME_OTHER
            }
        val entry = entries[source.url]
        val (state, image) =
            when (entry) {
                is ShareImageEntry.Ready -> ShareTileState.READY to entry.image
                ShareImageEntry.Failed -> ShareTileState.FAILED to null
                else -> ShareTileState.LOADING to null
            }
        ShareTile(label = label, state = state, image = image, name = texts.text(name))
    }
}

internal fun tileTexts(texts: ProductTexts): ShareTileTexts =
    ShareTileTexts(
        checkLabel = { tile, ordinal ->
            when {
                ordinal != null -> {
                    texts.format(ShareKeys.CHECK_SELECTED, mapOf("label" to tile.label, "n" to ordinal.toString()))
                }

                tile.state == ShareTileState.READY -> {
                    texts.format(ShareKeys.CHECK_UNSELECTED, mapOf("label" to tile.label))
                }

                else -> {
                    val reason = if (tile.state == ShareTileState.FAILED) ShareKeys.PREVIEW_NOT_LOADED else ShareKeys.LOADING
                    texts.format(ShareKeys.CHECK_NOT_READY, mapOf("label" to tile.label, "state" to texts.text(reason)))
                }
            }
        },
        openLabel = texts.text(ShareKeys.OPEN_IMAGE),
        failed = texts.text(ShareKeys.LOAD_FAILED),
        retry = texts.text(ShareKeys.TAP_RETRY),
    )

internal fun viewerTexts(texts: ProductTexts): ShareViewerTexts =
    ShareViewerTexts(
        close = texts.text(ShareKeys.PREVIEW_CLOSE),
        position = { current, total ->
            texts.format(ShareKeys.PREVIEW_POSITION, mapOf("current" to current.toString(), "total" to total.toString()))
        },
        failed = texts.text(ShareKeys.PREVIEW_FAILED),
        retry = texts.text(ShareKeys.STATE_RETRY),
        loading = texts.text(ShareKeys.LOADING),
        tiles = tileTexts(texts),
        caption = { index, tile, ordinal ->
            val state =
                when {
                    tile.state == ShareTileState.LOADING -> texts.text(ShareKeys.LOADING)
                    tile.state == ShareTileState.FAILED -> texts.text(ShareKeys.PREVIEW_NOT_LOADED)
                    ordinal != null -> texts.format(ShareKeys.PREVIEW_ORDER, mapOf("n" to ordinal.toString()))
                    else -> texts.text(ShareKeys.PREVIEW_UNSELECTED)
                }
            texts.format(ShareKeys.PREVIEW_CAPTION, mapOf("index" to (index + 1).toString(), "name" to tile.name, "state" to state))
        },
        selected = texts.text(ShareKeys.PREVIEW_SELECTED),
        select = texts.text(ShareKeys.PREVIEW_SELECT),
        save = texts.text(ShareKeys.PREVIEW_SAVE),
        saving = texts.text(ShareKeys.SAVING),
        done = texts.text(ShareKeys.PREVIEW_DONE),
        zoom = zoomTexts(texts),
    )

/** 有金额可提示的口径（normal、price_compare_risk）；无返利、金额未知、需登录都不出提示条。 */
private val PROMO_BASES = setOf("normal", "price_compare_risk")

/** 预览只读取真实交接计划，不拼接收益、用户资料或说明卡。 */
@Composable
internal fun RecipientPreview(
    tiles: List<ShareTile>,
    order: List<Int>,
    body: String,
    texts: ProductTexts,
    move: (Int, Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
    ) {
        CouliButton(
            texts.text(if (expanded) "hub.preview.hide" else "hub.preview"),
            { expanded = !expanded },
            Modifier.fillMaxWidth().testTag("share.recipient"),
            variant = CouliButtonVariant.SECONDARY,
        )
        if (expanded) {
            Text(texts.text(ShareKeys.COPY_DISCLAIMER), style = CouliTypography.caption, color = CouliColors.textSecondary)
            Text(body, style = CouliTypography.body, color = CouliColors.textPrimary)
            order.forEachIndexed { position, index ->
                val tile = tiles[index]
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
                ) {
                    tile.image?.let { Image(it, null, Modifier.size(CouliSizes.touchTarget)) }
                    Text(
                        "${position + 1} · ${tile.label}",
                        Modifier.weight(1f),
                        style = CouliTypography.footnote,
                        color = CouliColors.textSecondary,
                    )
                    if (position > 0) MoveButton(texts.text("hub.preview.up")) { move(index, -1) }
                    if (position < order.lastIndex) MoveButton(texts.text("hub.preview.down")) { move(index, 1) }
                }
            }
        }
    }
}

@Composable
private fun MoveButton(
    label: String,
    move: () -> Unit,
) {
    CouliButton(label, move, size = CouliButtonSize.COMPACT, variant = CouliButtonVariant.TEXT)
}
