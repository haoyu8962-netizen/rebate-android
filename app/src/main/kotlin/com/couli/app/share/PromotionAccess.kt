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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.app.discovery.value
import com.couli.app.login.AfterLoginFill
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
import com.couli.core.me.inviterKnown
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

    /** 这一页刚绑定成功、还在最上面：轻提示还在时资料会变成不能补填，页面仍照旧，由它自己离开。 */
    var bound by mutableStateOf(false)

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

    /** 此刻能不能去看分享订单。 */
    val canOpenOrders: Boolean get() = allows(HUB) && "OrderList" in deps.env.availableRoutes()

    fun orders() {
        if (canOpenOrders) {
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

/** 刚替这个账号读到的资料，还没有共享资料时直接用。 */
internal fun PromotionAccess.adopt(me: Me) {
    if (reading()) deps.repo.adopt(user, me)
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
    known: (MeIdentity) -> Me? = { null },
    body: @Composable (PromotionAccess, MeSnapshot) -> Unit,
) {
    val user by me.identity.collectAsStateWithLifecycle()
    val snapshot by me.deps.repo.state
        .collectAsStateWithLifecycle()
    key(user) {
        body(rememberAccess(me, user, known), snapshot)
    }
}

/** [known]：打开页面之前已经替这个账号读到的资料，有就不再取。 */
@Composable
private fun rememberAccess(
    me: AppMe,
    user: MeIdentity,
    known: (MeIdentity) -> Me? = { null },
): PromotionAccess {
    val access = remember(me, user) { PromotionAccess(me.deps, user) }
    DisposableEffect(access) {
        known(user)?.let(access::adopt)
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

/** [afterLogin]：按登录世代给出登录成功后打开的「填写邀请码」要显示的；资料取不到或不能再补填时，没生效的原因和【跳过】也要在（BR-INV-03 细则）。 */
@Composable
internal fun PromotionPage(
    me: AppMe,
    route: String,
    back: () -> Unit,
    afterLogin: (Long) -> AfterLoginFill? = { null },
    content: @Composable (PromotionAccess) -> Unit,
) {
    val original = remember(me) { me.identity.value }
    WithAccount(me, { afterLogin(it.epoch)?.takeProfile() }) { access, snapshot ->
        val login = remember(access) { afterLogin(access.user.epoch) }
        val active = snapshot.identity == access.user && snapshot.phase == MeSnapshot.CONTENT
        val sameAccount = original == access.user && access.user.member && access.deps.env.sessionScope() != "deletion_only"
        val usable = access.bound || (active && access.allows(route))
        if (sameAccount && usable) {
            content(access)
        } else {
            PromotionBlocked(access, snapshot, route, sameAccount, login, back)
        }
    }
}

/** 这一页此刻用不了：说明原因，能重试的给【重试】。 */
@Composable
private fun PromotionBlocked(
    access: PromotionAccess,
    snapshot: MeSnapshot,
    route: String,
    sameAccount: Boolean,
    login: AfterLoginFill?,
    back: () -> Unit,
) {
    val me = access.current()
    // 绑定成功后还没重新取到资料：说不出能不能补填，按加载中或加载失败显示；此刻没有在取就取一次
    val unread = route == BACKFILL && me?.inviterKnown == false
    val reread = { access.deps.repo.rereadInviter(access.user) }
    LaunchedEffect(access) { if (unread && !snapshot.refreshing) reread() }
    val failed = if (unread) !snapshot.refreshing else snapshot.phase == MeSnapshot.ERROR
    val loaded = !unread && snapshot.identity == access.user && snapshot.phase == MeSnapshot.CONTENT
    val message =
        // 「本人不能邀请」只管分享赚和邀请；补填邀请码页照旧说明自己的原因（已绑定等）
        if (sameAccount && route != BACKFILL && me?.hidePromotion == true) {
            "error.$PROMOTION_RESTRICTED"
        } else {
            promotionMessage(sameAccount, route == BACKFILL && me?.inviterBound == true, failed, loaded)
        }
    val retry = (if (unread) reread else access::refresh).takeIf { failed }
    if (login != null && sameAccount) {
        BackfillUnavailable(login.rejected, ShareDraftTexts.text(message), retry, skip = back)
    } else {
        PromotionUnavailable(route, ShareDraftTexts.text(message), retry, back)
    }
}

@Composable
private fun PromotionUnavailable(
    route: String,
    message: String,
    retry: (() -> Unit)?,
    back: () -> Unit,
) {
    // 填写邀请码页的标题写在内容里（BackfillTitle），顶栏不再写一遍
    val title = if (route == BACKFILL) "" else ShareDraftTexts.text("share_hub.title")
    Column(Modifier.fillMaxWidth().safeDrawingPadding()) {
        NavBar(title, ShareDraftTexts.text("share.page.back"), back)
        if (route == BACKFILL) BackfillTitle(Modifier.padding(horizontal = CouliSpacing.space4))
        Text(message, modifier = Modifier.padding(CouliSpacing.space4), color = CouliColors.textSecondary)
        if (retry != null) CouliButton(ShareDraftTexts.text("hub.retry"), retry, Modifier.padding(CouliSpacing.space4))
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
