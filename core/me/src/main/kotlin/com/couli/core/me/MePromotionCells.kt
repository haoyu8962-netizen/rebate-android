package com.couli.core.me

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** 推广组与收藏的宫格格子。item 是稿上的名字，界面经 [MeDraftTexts.gridKey] 取键。 */
object MePromotionCells {
    const val SHARE_HUB = "ShareHub"
    const val PRODUCT_SHARE = "ProductShare"
    const val INVITE = "InviteShare"
    const val BACKFILL = "InviteBackfill"
    const val FAVORITES = "Favorites"
    val share = GridCell(MeView.GROUP_PROMO, "分享赚", SHARE_HUB)
    val invite = GridCell(MeView.GROUP_PROMO, "邀请好友", INVITE)
    val earnings = GridCell(MeView.GROUP_PROMO, "收益看板", MeView.EARNINGS)
    val backfill = GridCell(MeView.GROUP_PROMO, "补填邀请码", BACKFILL)
    val favorites = GridCell(MeView.GROUP_MORE, "我的收藏", FAVORITES)
}

/**
 * 同一份入口条件供首页、我的和分享工作台使用。只认当前账号的服务端快照。
 * [Me.hidePromotion]（本人已识别为未满 18 周岁，或邀请、分享接口回了 30413）只隐藏邀请与分享赚两个入口（BR-INV-19）；
 * 收益看板照旧跟服务端开关走，补填邀请码照旧跟服务端给的资格走（BR-INV-07），本机不另加条件。
 */
fun Me.promotionEntries(
    routes: Set<String>,
    earnings: Boolean?,
): List<GridCell> =
    buildList {
        val promote = !hidePromotion
        if (promote && MePromotionCells.SHARE_HUB in routes && MePromotionCells.PRODUCT_SHARE in routes) add(MePromotionCells.share)
        if (promote && MePromotionCells.INVITE in routes) add(MePromotionCells.invite)
        if (MeView.EARNINGS in routes && earnings == true) add(MePromotionCells.earnings)
        if (MePromotionCells.BACKFILL in routes && canBackfill()) add(MePromotionCells.backfill)
    }

private val INVITER_FIELDS = setOf("inviter_bound", "invite_backfill")

/** 服务端说过现在有没有邀请人。绑定成功后、还没重新取到资料时为假（[withoutInviter]）。 */
val Me.inviterKnown: Boolean get() = "inviter_bound" in raw

/** 刚绑定成功、还没重新取到：有没有邀请人、能不能补填都当服务端没给，不照旧的说，也不替服务端说。 */
fun Me.withoutInviter(): Me = copy(raw = JsonObject(raw - INVITER_FIELDS), inviterBound = false)

/** 能不能补填只看服务端算好的 invite_backfill.eligible（BR-INV-07 细则），本机不拿手机时钟重算期限。 */
fun Me.canBackfill(): Boolean {
    val eligible = (raw["invite_backfill"] as? JsonObject)?.get("eligible") as? JsonPrimitive
    return !inviterBound && eligible?.booleanOrNull == true && !eligible.isString
}
