package com.couli.app.share

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.discovery.value
import com.couli.app.me.AppMe
import com.couli.core.designsystem.CouliButton
import com.couli.core.designsystem.CouliButtonSize
import com.couli.core.designsystem.CouliButtonVariant
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliSpacing
import com.couli.core.designsystem.NavBar
import com.couli.core.me.GridCell
import com.couli.core.me.Me
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.MeView
import com.couli.core.me.promotionEntries
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeIdentity
import com.couli.feature.me.MeReader
import com.couli.feature.me.MeSnapshot
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val PROMOTION_RESTRICTED = 30413
internal const val HUB = "ShareHub"
internal const val BACKFILL = "InviteBackfill"
internal const val INVITE = "InviteShare"
private const val ORDER_DETAIL = "OrderDetail"

internal class PromotionAccess(
    val deps: MeDeps,
    val user: MeIdentity,
) : MeReader {
    private val alive = AtomicBoolean(true)

    override fun reading(): Boolean = alive.get() && user.member && user.current(deps.env)

    fun current(): Me? = deps.repo.meOf(user)?.takeIf { reading() && deps.env.sessionScope() != "deletion_only" }

    fun allows(route: String): Boolean =
        if (route == AppShare.PRODUCT_SHARE_ROUTE) {
            current()?.hidePromotion == false && route in deps.env.availableRoutes()
        } else {
            entries().any { it.route == route }
        }

    fun open(route: String) {
        if (allows(route)) deps.env.open(route)
    }

    fun help(key: String): (() -> Unit)? {
        val id = article(key) ?: return null
        return {
            if (current()?.hidePromotion == false && article(key) == id && "Help" in deps.env.availableRoutes()) {
                deps.env.open("Help", JsonObject(mapOf("article_id" to JsonPrimitive(id))))
            }
        }
    }

    fun orders() {
        if (allows(HUB) && "OrderList" in deps.env.availableRoutes()) {
            deps.env.open("OrderList", JsonObject(mapOf("scope" to JsonPrimitive("share"))))
        }
    }

    /** 详情页保留游客的登录引导，会员需等待本人资料。点击时再次读取最新资格。 */
    fun detailShareAllowed(snapshot: MeSnapshot): Boolean {
        if (!alive.get() || user != deps.env.identity()) return false
        return !user.member || (snapshot.identity == user && snapshot.phase == MeSnapshot.CONTENT && allows(AppShare.PRODUCT_SHARE_ROUTE))
    }

    fun refresh() {
        if (reading() && deps.env.sessionScope() != "deletion_only") deps.repo.refresh(user, this)
    }

    fun restricted() {
        if (reading()) deps.repo.hidePromotionForSession(user)
    }

    fun close() {
        alive.set(false)
        deps.repo.release(this)
    }
}

/** 首页「我的返利」能不能给这个账号看：本人、仍在登录、不在注销冷静期。 */
internal fun PromotionAccess.member(): Boolean = reading() && deps.env.sessionScope() != "deletion_only"

/** 「我的返利」右上角去哪：收益看板放行了去收益看板，没放行去钱包（两者都不看推广资格）。 */
internal fun PromotionAccess.benefitsRoute(): String? {
    val routes = deps.env.availableRoutes()
    return when {
        MeView.EARNINGS in routes && deps.env.earningsFlag() == true -> MeView.EARNINGS
        MeView.WALLET in routes -> MeView.WALLET
        else -> null
    }
}

internal fun PromotionAccess.openBenefits(route: String) {
    if (member() && route == benefitsRoute()) deps.env.open(route)
}

internal fun PromotionAccess.openOrder(id: String) {
    if (member() && ORDER_DETAIL in deps.env.availableRoutes()) {
        deps.env.open(ORDER_DETAIL, JsonObject(mapOf("order_id" to JsonPrimitive(id))))
    }
}

internal fun PromotionAccess.entries(): List<GridCell> =
    current()?.promotionEntries(deps.env.availableRoutes(), deps.env.earningsFlag()).orEmpty()

private fun PromotionAccess.article(key: String): String? {
    val links = deps.env.configData()?.get("help_links") as? JsonObject
    return promotionArticle(links?.get(key) as? JsonObject)
}

@Composable
private fun WithAccount(
    me: AppMe,
    body: @Composable (PromotionAccess, MeSnapshot) -> Unit,
) {
    val user by me.identity.collectAsStateWithLifecycle()
    val snapshot by me.deps.repo.state
        .collectAsStateWithLifecycle()
    key(user) {
        body(rememberAccess(me, user), snapshot)
    }
}

@Composable
private fun rememberAccess(
    me: AppMe,
    user: MeIdentity,
): PromotionAccess {
    val access = remember(me, user) { PromotionAccess(me.deps, user) }
    DisposableEffect(access) {
        if (access.current() == null) access.refresh()
        onDispose { access.close() }
    }
    return access
}

@Composable
internal fun detailShareCheck(me: AppMe): () -> Boolean {
    val user by me.identity.collectAsStateWithLifecycle()
    val access = rememberAccess(me, user)
    val snapshot =
        me.deps.repo.state
            .collectAsStateWithLifecycle()
    return remember(access, snapshot) { { access.detailShareAllowed(snapshot.value) } }
}

/**
 * 首页「我的返利」：一笔要跟进的订单、右上角的收益看板或钱包、分享赚和邀请好友。每一格各看各的路由，分享赚、收益看板没放行时
 * 只是不出那一格，订单和邀请照常。订单什么时候取由首页决定，这里只画。
 */
@Composable
internal fun HomePromotions(
    me: AppMe,
    guide: () -> Unit,
) {
    WithAccount(me) { access, snapshot ->
        val order by me.homeOrder.state.collectAsStateWithLifecycle()
        // 遮罩状态取不到时按「隐藏」处理
        val hidden =
            me.mask
                ?.hidden
                ?.collectAsStateWithLifecycle()
                ?.value ?: true
        HomePromotionsContent(access, snapshot, order, hidden, guide)
    }
}

/** 只画当前这个账号的东西：订单结果和本人资料都要对得上账号，对不上就当没取到。金额遮罩打开时金额不进任何文字。 */
@Composable
internal fun HomePromotionsContent(
    access: PromotionAccess,
    snapshot: MeSnapshot,
    order: HomeOrderState,
    hidden: Boolean,
    guide: () -> Unit,
) {
    if (!access.member()) return
    // 推广入口看本人资料里的资格，资料没取到就先不出
    val loaded = snapshot.identity == access.user && snapshot.phase == MeSnapshot.CONTENT
    HomeBenefits(
        shortcuts = if (loaded) access.entries().mapNotNull { it.route } else emptyList(),
        link = access.benefitsRoute(),
        order = if (ORDER_DETAIL in access.deps.env.availableRoutes()) order.of(access.user) else HomeOrder.Missing,
        hidden = hidden,
        actions = HomeBenefitsActions(access::open, access::openBenefits, access::openOrder, guide),
    )
}

@Composable
internal fun PromotionPage(
    me: AppMe,
    route: String,
    back: () -> Unit,
    content: @Composable (PromotionAccess) -> Unit,
) {
    val original = remember(me) { me.identity.value }
    WithAccount(me) { access, snapshot ->
        val active = snapshot.identity == access.user && snapshot.phase == MeSnapshot.CONTENT
        val sameAccount = original == access.user && access.user.member && access.deps.env.sessionScope() != "deletion_only"
        val bound = route == BACKFILL && access.current()?.inviterBound == true
        if (active && sameAccount && access.allows(route)) {
            content(access)
        } else {
            val failed = snapshot.phase == MeSnapshot.ERROR
            val message =
                // 「本人不能邀请」只管分享赚和邀请；补填邀请码页照旧说明自己的原因（已绑定等）
                if (sameAccount && route != BACKFILL && access.current()?.hidePromotion == true) {
                    "error.$PROMOTION_RESTRICTED"
                } else {
                    promotionMessage(sameAccount, bound, failed, active)
                }
            val title = if (route == BACKFILL) "backfill.title" else "share_hub.title"
            Column(Modifier.fillMaxWidth().safeDrawingPadding()) {
                NavBar(ShareDraftTexts.text(title), ShareDraftTexts.text("share.page.back"), back)
                Text(ShareDraftTexts.text(message), modifier = Modifier.padding(CouliSpacing.space4), color = CouliColors.textSecondary)
                if (failed) CouliButton(ShareDraftTexts.text("hub.retry"), access::refresh, Modifier.padding(CouliSpacing.space4))
            }
        }
    }
}

private fun promotionMessage(
    sameAccount: Boolean,
    bound: Boolean,
    failed: Boolean,
    active: Boolean,
) = when {
    !sameAccount -> "hub.unavailable"
    bound -> "invite.bound_toast"
    failed -> "hub.error"
    active -> "hub.unavailable"
    else -> "hub.loading"
}

internal fun promotionArticle(target: JsonObject?): String? {
    if (target?.value("route") != "Help") return null
    val params = target["params"] as? JsonObject
    return params?.value("article_id")?.takeIf { it.isNotBlank() }
}
