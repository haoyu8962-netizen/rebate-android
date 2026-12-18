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
 * 首页「我的返利」卡随分享赚一起开放：分享赚的路由在本构建打不开时（正式包里契约的 since 还是 null），首页不加这张卡，也不为它取本人资料。
 * 卡片现在只有账户级的预估合计，和定稿的「单笔订单进度」还有差距（接口没有这项数据），放不放进正式包由负责人定。
 */
internal fun homeBenefitsOpen(routes: Set<String>): Boolean = HUB in routes

@Composable
internal fun HomePromotions(
    me: AppMe,
    orders: () -> Unit,
) {
    WithAccount(me) { access, snapshot ->
        // 遮罩状态取不到时按「隐藏」处理
        val hidden =
            me.mask
                ?.hidden
                ?.collectAsStateWithLifecycle()
                ?.value ?: true
        HomePromotionsContent(access, snapshot, hidden, orders)
    }
}

/** 取到本人、当前这个账号的资料后才画；金额遮罩打开时不把金额交给卡片。 */
@Composable
internal fun HomePromotionsContent(
    access: PromotionAccess,
    snapshot: MeSnapshot,
    hidden: Boolean,
    orders: () -> Unit,
) {
    val account = access.current()
    if (account != null && snapshot.identity == access.user && snapshot.phase == MeSnapshot.CONTENT) {
        HomeBenefits(
            actions = access.entries(),
            inviteReady = account.inviteCode != null,
            estimate = if (hidden) null else account.estimatedTotalFen,
            open = access::open,
            orders =
                if ("OrderList" in access.deps.env.availableRoutes()) {
                    { if (access.current() != null && "OrderList" in access.deps.env.availableRoutes()) orders() }
                } else {
                    null
                },
        )
    }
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
