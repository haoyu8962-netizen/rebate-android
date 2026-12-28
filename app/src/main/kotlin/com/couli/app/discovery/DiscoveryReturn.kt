package com.couli.app.discovery

import androidx.lifecycle.ViewModel
import com.couli.app.routing.RouteDestination
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeIdentity

/**
 * 只在从列表打开商品详情后，给同一个回退栈项留一份列表。随栈项释放，不写磁盘或 SavedStateHandle。
 * 仅保留读到的页面；请求、勾选、确认框和删除动作都不随详情返回而恢复。
 */
internal class DiscoveryReturn : ViewModel() {
    private data class Entry(
        val page: RouteDestination,
        val identity: MeIdentity,
        val state: DiscoveryState,
        val revision: Long,
    )

    private var pending: Entry? = null

    fun save(
        page: RouteDestination,
        identity: MeIdentity,
        state: DiscoveryState,
        revision: Long = 0L,
    ) {
        // 进详情时若正在翻页，原请求会随页面销毁取消。返回后由页脚决定是否继续。
        val visible = if (state.phase == DiscoveryPhase.LOADING) state.copy(phase = DiscoveryPhase.READY) else state
        pending = Entry(page, identity, visible, revision)
    }

    fun take(
        page: RouteDestination,
        deps: MeDeps,
        identity: MeIdentity,
        platforms: List<String>,
        revision: Long = 0L,
    ): DiscoveryState? {
        val entry = pending ?: return null
        pending = null
        val current = entry.identity == identity && identity.current(deps.env) && identity.epochs == deps.api.epochs()
        val allowed = entry.page == page && page.name in deps.env.availableRoutes() && deps.env.sessionScope() != "deletion_only"
        val valid =
            when (val source = entry.state.source) {
                DiscoverySource.Favorites -> page.name == FAVORITES && identity.member && revision == entry.revision
                is DiscoverySource.Hot -> page.name == HOT_RANK && source.platform in platforms
            }
        return entry.state.takeIf { current && allowed && valid }
    }
}
