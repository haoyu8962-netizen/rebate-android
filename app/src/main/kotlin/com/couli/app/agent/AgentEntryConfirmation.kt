package com.couli.app.agent

import com.couli.core.agent.AgentJson
import com.couli.core.clientcore.ConfigStore
import com.couli.core.router.SessionState
import kotlinx.serialization.json.JsonObject

internal data class AgentEntryOwner(
    val environment: String,
    val loginEpoch: Long,
    val session: SessionState,
    val privacy: String,
    val bindingGeneration: Long = 0L,
)

internal class AgentEntryConfirmation(
    private val store: ConfigStore,
    private val configLoginEpoch: Long? = null,
) {
    private data class Binding(
        val owner: AgentEntryOwner,
        val after: Long,
    )

    @Volatile private var binding: Binding? = null

    /** Main thread. Invalidate before requesting, including when the fetcher answers synchronously. */
    fun sync(owner: AgentEntryOwner) {
        val previous = binding
        if (previous?.owner == owner) return
        val canUseStartup = previous == null && (configLoginEpoch == null || owner.loginEpoch == configLoginEpoch)
        val after = if (canUseStartup) 0L else store.issuedFetchId
        binding = Binding(owner, after)
        if (after > 0L) store.requestFresh()
    }

    /** A prior identity's reply, an unconfirmed LKG and the bundled example cannot grant access. */
    fun visible(owner: AgentEntryOwner): Boolean {
        val current = binding
        val confirmed = store.appliedFetchId
        if (owner != current?.owner || confirmed <= current.after) return false
        val data = store.snapshots.value.data
        val flags = (data["features"] as? JsonObject)?.get("flags") as? JsonObject
        return AgentJson.boolOf(flags?.get("agent.entry.visible")) == true &&
            AgentJson.boolOf((data["agent"] as? JsonObject)?.get("enabled")) == true &&
            current === binding && confirmed == store.appliedFetchId
    }
}
