package com.couli.feature.me

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.couli.core.designsystem.CouliIcons
import com.couli.core.designsystem.EntryItem
import com.couli.core.me.MoreService
import com.couli.core.me.MoreServices
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallOwnership
import com.couli.core.network.ResultSignals
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Per-tab ownership, no disk cache. A stale menu cannot survive a change of account or environment. */
internal class MoreServicesFeed(
    private val deps: MeDeps,
    private val identity: MeIdentity,
) {
    val items = MutableStateFlow<List<MoreService>>(emptyList())
    private var owner: CallOwnership? = null
    private var job: Job? = null
    private var revision: Long? = null
    private var closed = false

    private fun current(): Boolean {
        val snapshot = deps.repo.state.value
        return !closed && identity.member && identity.current(deps.env) && deps.api.epochs() == identity.epochs &&
            !deps.env.forceUpdateContext() && deps.env.sessionScope() != MeTabController.DELETION_ONLY &&
            snapshot.identity == identity && snapshot.me != null && snapshot.version == revision
    }

    private fun reset() {
        revision = null
        items.value = emptyList()
        owner?.let(deps.api::cancelOwned)
        owner = null
        job?.cancel()
        job = null
    }

    fun close() {
        closed = true
        reset()
    }

    fun load(version: Long) {
        val eligible = identity.member && deps.env.moreServicesEnabled()
        if (closed || version == revision || !eligible) return
        reset()
        revision = version
        if (!current() || deps.gates.read.active) return
        val request = CallOwnership(identity.epochs) { current() && revision == version }
        owner = request
        job =
            deps.service.launch {
                val response =
                    deps.api.send(
                        ApiCall(
                            "getPage",
                            pathParams = mapOf("page_key" to "me"),
                            ownership = request,
                            expectedAccount = identity.account,
                        ),
                    )
                if (owner !== request || !current()) return@launch
                owner = null
                val disable = ResultSignals.disableMillis(response)
                if (disable > 0) deps.gates.read.start(disable)
                val page = (response as? ApiResult.Success)?.data ?: return@launch
                val services = MoreServices.read(page, deps.env.availableRoutes(), deps.env.appVersion(), deps.clock())
                expire(services, version)
            }
    }

    private suspend fun expire(
        services: List<MoreService>,
        version: Long,
    ) {
        var remaining = services
        while (current() && revision == version) {
            val now = deps.clock()
            val active = remaining.filter { it.expiresAt > now }
            items.value = active
            val cutoff = active.minOfOrNull { it.expiresAt } ?: break
            delay(cutoff - now)
            remaining = active.filter { it.expiresAt > cutoff }
        }
    }

    fun open(service: MoreService) {
        if (!current() || service !in items.value || deps.clock() >= service.expiresAt) return
        if (service.route in deps.env.availableRoutes()) deps.env.open(service.route, service.params)
    }
}

/** Use trusted bundled icons only. The existing product loader doesn't expose the original bytes. */
@Composable
internal fun moreServiceItems(
    feed: MoreServicesFeed,
    snapshot: MeSnapshot,
    labels: Set<String>,
): List<EntryItem> {
    val services by feed.items.collectAsStateWithLifecycle()
    if (snapshot.me == null || snapshot.phase != MeSnapshot.CONTENT) return emptyList()
    LaunchedEffect(feed, snapshot.version) { feed.load(snapshot.version) }
    return services.mapNotNull { item ->
        if (item.title in labels || (item.route == "Help" && item.params.isEmpty())) return@mapNotNull null
        val icon =
            when (item.route) {
                "Search" -> CouliIcons.search
                "Help" -> CouliIcons.help
                "Notice" -> CouliIcons.bell
                "Rules" -> CouliIcons.document
                else -> return@mapNotNull null
            }
        EntryItem(icon = icon, label = item.title) { feed.open(item) }
    }
}
