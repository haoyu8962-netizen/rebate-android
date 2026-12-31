package com.couli.feature.product

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliFormat
import com.couli.core.designsystem.CouliSheet
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.CouliTextStyles
import com.couli.core.designsystem.CouliTypography
import com.couli.core.designsystem.KeyValueRow
import com.couli.core.designsystem.ProductCardKeys
import com.couli.core.designsystem.WholeNumberText

/** 优惠说明半屏（BR-TEXT-14 `coupon.detail.*`）。不写有效期和使用门槛。 */
@Composable
internal fun ProductCouponSheet(
    coupon: CouponDetail,
    texts: ProductTexts,
    restoreFocusTo: FocusRequester,
    onDismiss: () -> Unit,
) {
    // 拼多多的行名加「拼单」（BR-PRICE-04、05）
    val suffix = if (coupon.pdd) ".pdd" else ""
    CouliSheet(
        title = texts.text("coupon.detail.title"),
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(ProductTags.COUPON_SHEET),
        restoreFocusTo = restoreFocusTo,
        actions = {
            CouliButton(
                text = texts.text(ProductCardKeys.DISCLAIMER_CLOSE),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                variant = CouliButtonVariant.SECONDARY,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(CouliSpacing.space3)) {
            CouponRow(texts.text("coupon.detail.pre_coupon$suffix"), coupon.priceFen)
            CouponRow(texts.text("coupon.detail.coupon"), -coupon.couponFen)
            CouponRow(texts.text("coupon.detail.final$suffix"), coupon.finalFen, emphasized = true)
            Text(texts.text("coupon.detail.auto_apply"), style = CouliTypography.footnote, color = CouliColors.textSecondary)
        }
    }
}

@Composable
private fun CouponRow(
    label: String,
    fen: Long,
    emphasized: Boolean = false,
) {
    val spoken = CouliFormat.moneySpoken(fen)
    KeyValueRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, centerVertically = true, valueAtEnd = true) {
        Text(label, style = CouliTypography.body, color = CouliColors.textSecondary)
        WholeNumberText(
            text = CouliFormat.money(fen),
            style = if (emphasized) CouliTextStyles.bodySemibold else CouliTypography.body,
            color = CouliColors.textPrimary,
            textModifier = Modifier.semantics { contentDescription = spoken },
        )
    }
}
