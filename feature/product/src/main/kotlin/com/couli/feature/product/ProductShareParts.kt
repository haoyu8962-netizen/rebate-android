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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFilterChip
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliLoading
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTagTone
import com.couli.core.designsystem.CouliTextField
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.NoticeBar
import com.couli.core.designsystem.NoticeTone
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

/** 生成中的居中加载卡（ProductShareConverting-v2）：转圈 + 一句说明 +【取消】。 */
@Composable
internal fun ShareGeneratingCard(
    message: String,
    cancel: String,
    onCancel: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .widthIn(max = GENERATING_CARD_MAX_WIDTH.dp)
                .couliCard()
                .padding(horizontal = CouliSpacing.space6, vertical = CouliSpacing.space5),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        CouliLoading(description = message)
        Text(text = message, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        CouliButton(text = cancel, onClick = onCancel, variant = CouliButtonVariant.TEXT, modifier = Modifier.testTag(ShareTags.CANCEL))
    }
}

/** 收益只给本人看。只有规则链接时仍保留规则入口，没有收益时不渲染金额与结算提示。 */
@Composable
internal fun EstPromoBanner(
    promo: ShareEstPromo?,
    texts: ProductTexts,
    onRules: (() -> Unit)? = null,
) {
    val amount = promo?.takeIf { it.basis in PROMO_BASES }?.let { CouliFormat.rebateRange(it.minFen, it.maxFen) }
    if (amount == null && onRules == null) return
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
        if (onRules != null) {
            CouliButton(
                texts.text("hub.rules"),
                onRules,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                leadingIcon = CouliIcons.info,
                leadingIconSize = CouliSizes.iconSmall,
                textStyle = CouliTextStyles.captionSemibold,
            )
        }
    }
}

/**
 * 商品摘要（ProductShare-v2：商品图 + 平台标识 + 标题 + 价格）：有详情带来的卡时复用商品卡映射（图、标题、价格标签）；进程被回收后没有卡，
 * 改用本次文案段里的标题与价格行（同一份物料）。
 */
@Composable
internal fun ShareSummary(
    materials: ShareMaterialsModel,
    config: ProductShareConfig,
    texts: ProductTexts,
) {
    val card = config.product?.let { ProductCardMapper.map(it, texts, config.clock()).data }
    val platform = config.request.platform
    Row(
        modifier = Modifier.fillMaxWidth().padding(CouliSpacing.space4),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProductThumbnail(
            label = card?.imageLabel ?: texts.text(ShareKeys.IMAGE_PLACEHOLDER),
            size = CouliSpacing.space16 + CouliSpacing.space1,
            imageUrl = card?.imageUrl ?: materials.images.firstOrNull(),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            BadgedTitle(
                platformName = texts.text(ProductCardKeys.platform(platform)),
                title = card?.title ?: materials.parts[SharePart.TITLE].orEmpty(),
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
                    PriceTagMain(content = price, size = PriceTagSize.AI)
                    price.couponAmount?.let { CouliTag("$it ${PriceTerms.COUPON}", tone = CouliTagTone.SELECTED) }
                }
            } else {
                materials.parts[SharePart.PRICE_LINE]?.let {
                    Text(text = it, style = CouliTypography.footnote, color = CouliColors.textSecondary)
                }
            }
        }
    }
}

/** 商品图（ShareMaterialPicker 实图版）：标题 +「已选 n / N」+【全选】、网格、说明。点格子看大图，点圈勾选。 */
@Composable
internal fun ShareImagesCard(
    tiles: List<ShareTile>,
    selection: List<Int>,
    controller: ProductShareController,
    texts: ProductTexts,
    canSave: Boolean,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, bottom = CouliSpacing.space3),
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
                val all = ShareSelection.allSelected(selection, tiles.size)
                CouliButton(
                    text = texts.text(if (all) ShareKeys.SELECT_NONE else ShareKeys.SELECT_ALL),
                    onClick = controller::selectAll,
                    variant = CouliButtonVariant.TEXT,
                    size = CouliButtonSize.COMPACT,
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
            )
        }
        Text(
            text =
                texts.text(
                    when {
                        selection.isNotEmpty() -> ShareKeys.IMAGES_NOTE
                        canSave && tiles.isNotEmpty() -> ShareKeys.IMAGES_NONE_NOTE
                        else -> ShareKeys.IMAGES_NONE_TEXT_ONLY
                    },
                ),
            style = CouliTypography.caption,
            color = CouliColors.textSecondary,
        )
    }
}

/**
 * 分享文案（ShareCopyEditor；ProductShare-v2 / Edit / Edited）：查看态是拼好的整段文案；编辑态只编辑正文，口令 / 链接行与价格口径句固定在下方、
 * 锁定不能改；勾选项按返回的段出现，口令 / 链接里最后一个勾着的置灰为「必选」；编辑中勾选项不可改。
 */
@Composable
internal fun ShareCopyCard(
    materials: ShareMaterialsModel,
    copy: ShareCopyState,
    controller: ProductShareController,
    texts: ProductTexts,
    basis: String,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(start = CouliSpacing.space4, end = CouliSpacing.space4, bottom = CouliSpacing.space3),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
    ) {
        CopyHeader(copy, controller, texts)
        ShareCopyParts(materials, copy, controller, texts)
        val boxModifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CouliRadius.button))
                .background(CouliColors.backgroundMuted)
                .padding(CouliSpacing.space3)
        val draft = copy.draft
        if (draft != null) {
            CouliTextField(
                value = draft,
                onValueChange = controller::updateDraft,
                singleLine = false,
                accessibilityLabel = texts.text(ShareKeys.COPY_TITLE),
                modifier = Modifier.fillMaxWidth().testTag(ShareTags.EDIT_FIELD),
            )
            Row(modifier = boxModifier, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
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
            Text(text = texts.text(ShareKeys.FIXED_NOTE), style = CouliTypography.caption, color = CouliColors.textSecondary)
        } else {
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
                modifier = boxModifier.testTag(ShareTags.COPY_BOX),
            )
        }
        if (copy.editing) {
            Text(text = texts.text(ShareKeys.LOCKED_NOTE), style = CouliTypography.caption, color = CouliColors.textSecondary)
        }
    }
}

@Composable
private fun CopyHeader(
    copy: ShareCopyState,
    controller: ProductShareController,
    texts: ProductTexts,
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
        if (copy.editing) {
            CouliButton(
                text = texts.text(ShareKeys.EDIT_CANCEL),
                onClick = controller::cancelEdit,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                modifier = Modifier.testTag(ShareTags.EDIT_CANCEL),
            )
            CouliButton(
                text = texts.text(ShareKeys.EDIT_DONE),
                onClick = controller::commitEdit,
                size = CouliButtonSize.COMPACT,
                modifier = Modifier.testTag(ShareTags.EDIT_DONE),
            )
        } else {
            CouliButton(
                text = texts.text(ShareKeys.EDIT),
                onClick = controller::startEdit,
                leadingIcon = CouliIcons.document,
                leadingIconSize = CouliSizes.iconSmall,
                textStyle = CouliTextStyles.captionSemibold,
                variant = CouliButtonVariant.TEXT,
                size = CouliButtonSize.COMPACT,
                modifier = Modifier.testTag(ShareTags.EDIT),
            )
        }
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

/** 口令 / 链接卡：淘宝显示淘口令，其余显示短链接，右侧【复制】只复制它。 */
@Composable
internal fun ShareTokenCard(
    materials: ShareMaterialsModel,
    texts: ProductTexts,
    onCopy: () -> Unit,
) {
    val token = materials.tpwd ?: materials.shareUrl
    Row(
        modifier = Modifier.fillMaxWidth().couliCard().padding(CouliSpacing.space4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        Icon(
            CouliIcons.document,
            contentDescription = null,
            tint = CouliColors.textSecondary,
            modifier = Modifier.size(CouliSizes.iconMedium),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
            Text(
                text = texts.text(if (materials.tpwd != null) ShareKeys.TPWD_LABEL else ShareKeys.LINK_LABEL),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
            )
            Text(text = token, style = CouliTextStyles.bodySemibold, color = CouliColors.textPrimary)
        }
        CouliButton(
            text = texts.text(ShareKeys.COPY_SHORT),
            onClick = onCopy,
            variant = CouliButtonVariant.SECONDARY,
            size = CouliButtonSize.COMPACT,
            modifier = Modifier.testTag(ShareTags.TOKEN_COPY),
        )
    }
}

/** 分享规则提示（share_hub.rule_note：好友通过你的链接下单你得推广收益，好友本人不获得返利）。 */
@Composable
internal fun ShareRuleNote(texts: ProductTexts) {
    val note = texts.text(ShareKeys.RULE_NOTE)
    if (note.isNotEmpty()) NoticeBar(text = note, tone = NoticeTone.INFO)
}

/** 底栏的【保存图片】：[enabled] 为有勾选的图；[saving] 时显示「保存中」并置灰。 */
internal class ShareSaveAction(
    val saving: Boolean,
    val enabled: Boolean,
    val onClick: () -> Unit,
)

/**
 * 底栏（ProductShare-v2）：【只复制淘口令 / 只复制链接】【复制文案】【保存图片】+ 主按钮【分享】。编辑中都暂停，并提示先点「完成」或「取消」；
 * 口令与链接都没勾时不能复制文案与分享；一张图都没选时【保存图片】置灰；保存中四个按钮都不能点。[save] 为 null（本机存不了）时没有【保存图片】。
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

@Composable
private fun QuickActionButton(
    action: QuickAction,
    modifier: Modifier,
) {
    CouliButton(
        text = action.text,
        onClick = action.onClick,
        variant = CouliButtonVariant.SECONDARY,
        size = CouliButtonSize.COMPACT,
        enabled = action.enabled,
        leadingIcon = action.icon,
        leadingIconSize = CouliSizes.iconSmall,
        textStyle = CouliTextStyles.footnoteMedium,
        modifier = modifier.testTag(action.tag),
    )
}

@Composable
private fun QuickActionPair(
    first: QuickAction,
    second: QuickAction,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
        QuickActionButton(first, Modifier.weight(1f))
        QuickActionButton(second, Modifier.weight(1f))
    }
}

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
            Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                QuickActionPair(first, second)
                QuickActionButton(third, Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * 三个一排时的描边按钮：配色、圆角、高度与 [CouliButton] 的次要样式相同，左右内边距收到 8、图标间距 4（ProductShare-v2），标准宽度下才放得下图标。
 * 组件库的紧凑按钮左右各 16，又由资金守卫冻结，所以写在本页。
 */
@Composable
private fun TightActionButton(
    action: QuickAction,
    modifier: Modifier,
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
private val SAVE_ICON: ImageVector by lazy {
    ImageVector
        .Builder(name = "SaveImage", defaultWidth = ICON_VIEWPORT.dp, defaultHeight = ICON_VIEWPORT.dp, ICON_VIEWPORT, ICON_VIEWPORT)
        .addPath(
            pathData = PathParser().parsePathString("M12 4v11M7.5 10.5 12 15l4.5-4.5M5 19.5h14").toNodes(),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = ICON_STROKE,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).build()
}

private const val ICON_VIEWPORT = 24f
private const val ICON_STROKE = 1.75f

/** 网格与预览的格子（同序同一份）：海报在前带「含二维码」角标；状态取本页素材缓存。 */
internal fun shareTiles(
    materials: ShareMaterialsModel,
    entries: Map<String, ShareImageEntry<ImageBitmap>>,
    texts: ProductTexts,
): List<ShareTile> {
    var imageNo = 0
    return materials.tiles.map { source ->
        val label =
            if (source.poster) {
                texts.text(ShareKeys.POSTER_LABEL)
            } else {
                imageNo += 1
                texts.format(ShareKeys.IMAGE_LABEL, mapOf("index" to imageNo.toString()))
            }
        val entry = entries[source.url]
        val (state, image) =
            when (entry) {
                is ShareImageEntry.Ready -> ShareTileState.READY to entry.image
                ShareImageEntry.Failed -> ShareTileState.FAILED to null
                else -> ShareTileState.LOADING to null
            }
        ShareTile(
            label = label,
            state = state,
            image = image,
            badge = if (source.poster) texts.text(ShareKeys.POSTER_BADGE) else null,
        )
    }
}

internal fun tileTexts(texts: ProductTexts): ShareTileTexts =
    ShareTileTexts(
        checkLabel = { tile, ordinal ->
            if (ordinal != null) {
                texts.format(ShareKeys.CHECK_SELECTED, mapOf("label" to tile.label, "n" to ordinal.toString()))
            } else {
                texts.format(ShareKeys.CHECK_UNSELECTED, mapOf("label" to tile.label))
            }
        },
        openLabel = texts.text(ShareKeys.OPEN_IMAGE),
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
    )

/** 有金额可提示的口径（normal、price_compare_risk）；无返利、金额未知、需登录都不出提示条。 */
private val PROMO_BASES = setOf("normal", "price_compare_risk")

/** 生成中加载卡的最大宽（画板 232，大字号时随内容变高）。 */
private const val GENERATING_CARD_MAX_WIDTH = 280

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
