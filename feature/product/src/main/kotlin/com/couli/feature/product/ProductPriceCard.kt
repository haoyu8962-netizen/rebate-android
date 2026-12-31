package com.couli.feature.product

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.couli.core.designsystem.BadgedTitle
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.CouliRadius
import com.couli.core.designsystem.CouliSizes
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTag
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.core.designsystem.PriceTagMain
import com.couli.core.designsystem.PriceTagSize
import com.couli.core.designsystem.PriceTerms
import com.couli.core.designsystem.ProductCardData
import com.couli.core.designsystem.WholeNumberText
import com.couli.core.designsystem.couliCard
import com.couli.core.designsystem.couliFocusTarget
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonObject

/** 价格卡里除商品以外的输入。 */
internal class PriceCardExtras(
    /** 服务端校准后的此刻，只用来写券的结束时间。 */
    val now: Long,
    /** 京东 PLUS 提示的开关（`features.flags.jd_plus_note`）。 */
    val plusNote: Boolean,
    /** 统一客服；没有接入时不画按钮。 */
    val onCustomerService: (() -> Unit)?,
    /** 比价无返利的原因行，排在价格与标题之间。 */
    val compareReason: (@Composable () -> Unit)?,
)

/** 优惠说明的三个数，都是接口原值，客户端不相减。 */
internal data class CouponDetail(
    val priceFen: Long,
    val couponFen: Long,
    val finalFen: Long,
    val pdd: Boolean,
)

/** 没有券，或三个数缺任何一个时为 null：不出券标签，也就没有半屏。 */
internal fun couponDetail(product: JsonObject): CouponDetail? {
    val coupon = product.amountFen("coupon_fen")?.takeIf { it > 0L }
    val price = product.amountFen("price_fen")
    val final = product.amountFen("final_price_fen")
    return if (coupon != null && price != null && final != null) {
        CouponDetail(price, coupon, final, product.textOf("platform") == PDD)
    } else {
        null
    }
}

/**
 * 详情的价格卡（BR-PRICE-04 细则「商品详情的券标签」）：一个大价格 → 券标签那一行 → 取价提示 → 标题 → 客服。
 * 券前价只在优惠说明半屏里写，返利只写在购买按钮上。
 */
@Composable
internal fun ProductPriceCard(
    data: ProductCardData,
    product: JsonObject,
    texts: ProductTexts,
    extras: PriceCardExtras,
) {
    val price = data.price.takeUnless { data.priceUnavailable }
    // 客服按钮自带 48 的命中高，卡片下边距相应少留
    val bottom = if (extras.onCustomerService == null) CouliSpacing.space4 else CouliSpacing.space1
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .couliCard()
                .padding(horizontal = CouliSpacing.space4)
                .padding(top = CouliSpacing.space4, bottom = bottom)
                .testTag(ProductTags.PRICE_CARD),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3),
    ) {
        data.priceUnavailableText?.let {
            Text(text = it, style = CouliTextStyles.bodySemibold, color = CouliColors.textSecondary)
        }
        if (price != null) {
            val from = product.textOf("price_spec_hint") == PRICE_FROM
            val shown =
                if (from) {
                    price.copy(
                        mainAmount = texts.format(FROM_KEY, mapOf("amount" to price.mainAmount)),
                        mainSpoken = texts.format(FROM_KEY, mapOf("amount" to price.mainSpoken)),
                    )
                } else {
                    price
                }
            PriceTagMain(content = shown, size = PriceTagSize.LARGE)
            PriceLabels(data, product, texts, extras)
            data.staleQuoteNotice?.let {
                WholeNumberText(text = it, style = CouliTypography.caption, color = CouliColors.statusWarningText)
            }
        }
        // 上面的券标签与原因行里的按钮命中区都溢出到行外，多留一档间距才不重叠
        extras.compareReason?.let { reason -> Box(Modifier.padding(top = CouliSpacing.space3)) { reason() } }
        // 标题角色与测试标记放外层合并节点，平台与商品名读成一句
        Box(Modifier.semantics(mergeDescendants = true) { heading() }.testTag(DETAIL_TITLE_TAG)) {
            BadgedTitle(
                platformName = data.platformName,
                title = data.title,
                style = CouliTextStyles.bodySemibold,
                platformCode = data.platformCode,
                color = CouliColors.textPrimary,
            )
        }
        product.salesText()?.let {
            Text(
                text = texts.format("rank.sales.neutral", mapOf("sales" to it)),
                style = CouliTypography.caption,
                color = CouliColors.textSecondary,
            )
        }
        extras.onCustomerService?.let { ServiceRow(texts.text("product.customer_service"), it) }
    }
}

@Composable
private fun ServiceRow(
    label: String,
    open: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space1)) {
        Box(Modifier.fillMaxWidth().height(CouliSizes.hairline).background(CouliColors.borderSubtle))
        CouliButton(
            text = label,
            onClick = open,
            modifier = Modifier.testTag(ProductTags.CUSTOMER_SERVICE),
            variant = CouliButtonVariant.TEXT,
            size = CouliButtonSize.COMPACT,
            leadingIcon = CouliIcons.headset,
        )
    }
}

/** 销量只有拼多多给，原样填进「以平台返回为准」的句子。 */
private fun JsonObject.salesText(): String? = textOf("sales_text")?.takeIf { textOf("platform") == PDD && it.isNotBlank() }

/** 券、预售、规格、京东 PLUS 依次排，放不下折行；一项都没有时整行不占位置。 */
@Composable
private fun PriceLabels(
    data: ProductCardData,
    product: JsonObject,
    texts: ProductTexts,
    extras: PriceCardExtras,
) {
    val coupon = couponDetail(product)
    val presale = data.price?.presaleLabel
    val spec =
        texts
            .text("spec_min_price_note")
            .takeIf { product.textOf("price_spec_hint") == SPEC_UNCERTAIN && it.isNotEmpty() }
    val plus = if (extras.plusNote && product.textOf("platform") == JD) texts.text("jd.plus_note") else null
    if (listOfNotNull(coupon, presale, spec, plus).isEmpty()) return
    FlowRow(
        modifier = Modifier.fillMaxWidth().testTag(ProductTags.PRICE_LABELS),
        horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        verticalArrangement = Arrangement.spacedBy(CouliSpacing.space2),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (coupon != null) CouponTag(coupon, product, texts, extras.now)
        if (presale != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space2)) {
                CouliTag(text = presale)
                LabelNote(texts.text("presale.price_note"))
            }
        }
        if (spec != null) CouliTag(text = spec)
        if (plus != null) LabelNote(plus)
    }
}

@Composable
private fun LabelNote(text: String) {
    Text(text = text, style = CouliTypography.caption, color = CouliColors.textSecondary)
}

/** 券标签：点开优惠说明，关闭后焦点回到这里。视觉高与旁边的标签一致，命中区仍不小于 48。 */
@Composable
private fun CouponTag(
    coupon: CouponDetail,
    product: JsonObject,
    texts: ProductTexts,
    now: Long,
) {
    var open by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val interaction = remember { MutableInteractionSource() }
    val until =
        product.couponEnd()?.takeIf { it > now }?.let {
            texts.format("coupon.valid_until", mapOf("end_at" to CouliFormat.timeListFuture(it, now)))
        }

    fun label(amount: String): String =
        listOfNotNull(texts.format("coupon.tag", mapOf("amount" to amount)), until).joinToString(PriceTerms.DOT_SEPARATOR)
    val spoken = label(CouliFormat.moneySpoken(coupon.couponFen))
    // 折成两行时圆角不压到首尾的字
    val shape = RoundedCornerShape(CouliRadius.card)
    Box(
        modifier =
            Modifier
                .touchBeyondTag()
                .couliFocusTarget(focus)
                .testTag(ProductTags.COUPON)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClickLabel = texts.text("coupon.detail.title"),
                ) { open = true }
                .semantics { contentDescription = spoken }
                .heightIn(min = CouliSizes.touchTarget),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = CouliSizes.tagHeight)
                    .clip(shape)
                    .background(CouliColors.brandSubtle)
                    .padding(horizontal = CouliSpacing.space2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CouliSpacing.space1),
        ) {
            WholeNumberText(
                text = label(CouliFormat.money(coupon.couponFen)),
                style = CouliTypography.caption,
                color = CouliColors.brandEmphasis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                CouliIcons.chevron,
                contentDescription = null,
                tint = CouliColors.brandEmphasis,
                modifier = Modifier.size(CouliSizes.iconTiny),
            )
        }
    }
    if (open) ProductCouponSheet(coupon, texts, focus) { open = false }
}

/** 向父布局只报告标签的视觉高，48 的命中区上下等量溢出到行外；标签自己折行长高后按实际高度排。 */
private fun Modifier.touchBeyondTag(): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val touch = CouliSizes.touchTarget.roundToPx()
        val line = maxOf(CouliSizes.tagHeight.roundToPx(), CouliTypography.caption.lineHeight.roundToPx())
        val height = if (placeable.height > touch) placeable.height else minOf(line, placeable.height)
        layout(placeable.width, height) { placeable.place(0, (height - placeable.height) / 2) }
    }

/** 券结束时间由服务端按开关决定给不给，客户端有值才写；格式不对按没有处理。 */
private fun JsonObject.couponEnd(): Long? =
    try {
        textOf("coupon_end_at")?.let { OffsetDateTime.parse(it).toInstant().toEpochMilli() }
    } catch (_: DateTimeParseException) {
        null
    }

private const val FROM_KEY = "product.price_from"
private const val PRICE_FROM = "price_from"
private const val SPEC_UNCERTAIN = "spec_uncertain"
internal const val PDD = "pdd"
internal const val JD = "jd"
