package com.couli.app.agent

import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.router.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** BR-AI-12: the existing ConfigStore is the only fetcher, including its one pending fresh read. */
class AgentEntryConfirmationTest {
    private val member = AgentEntryOwner("test", 1, SessionState.PHONE_BOUND, "member")
    private val other = member.copy(loginEpoch = 2, bindingGeneration = 1)
    private val unbound = other.copy(bindingGeneration = 0)
    private val guest = member.copy(loginEpoch = 3, session = SessionState.GUEST, privacy = "guest")
    private val replies = ArrayDeque<(ConfigReply) -> Unit>()
    private val granted = """{"features":{"flags":{"agent.entry.visible":true}},"agent":{"enabled":true}}"""
    private val store = ConfigStore({ null }, {}, { _, reply -> replies.addLast(reply) }, { 1L }, granted)
    private val gate = AgentEntryConfirmation(store)

    private fun confirm(body: String = granted) = replies.removeFirst()(ConfigReply(ConfigReply.OK, body, "v"))

    @Test
    fun exampleAndPreviousAccountCannotGrantAccess() {
        gate.sync(member)
        assertFalse(gate.visible(member))
        assertTrue(replies.isEmpty())
        store.onColdStart()
        confirm()
        assertTrue(gate.visible(member))
        assertFalse(gate.visible(other))
        gate.sync(other)
        assertFalse(gate.visible(other))
        assertEquals(2L, store.issuedFetchId)
        gate.sync(other)
        confirm()
        assertTrue(gate.visible(other))
        assertEquals(2L, store.issuedFetchId)
        assertFalse(gate.visible(member))
    }

    @Test
    fun lateOldReplyDoesNotGrantAccessAndFailureDoesNotReuseIt() {
        gate.sync(member)
        store.onColdStart()
        gate.sync(other)
        gate.sync(guest)
        confirm()
        assertFalse(gate.visible(guest))
        assertEquals(2L, store.issuedFetchId)
        replies.removeFirst()(ConfigReply(ConfigReply.FAILURE, null, null))
        assertFalse(gate.visible(guest))
        store.onForeground()
        confirm()
        assertTrue(gate.visible(guest))
    }

    @Test
    fun bindingWithoutAccountChangeRequiresNewRequestAndAcceptsAConfirmed304() {
        gate.sync(unbound)
        store.onColdStart()
        confirm()
        gate.sync(other)
        assertFalse(gate.visible(other))
        assertEquals(2L, store.issuedFetchId)
        replies.removeFirst()(ConfigReply(ConfigReply.NOT_MODIFIED, null, null))
        assertTrue(gate.visible(other))
        store.clearForEnvironmentSwitch()
        assertFalse(gate.visible(other))
    }

    @Test
    fun environmentChangeAfterNewFetchRequiresOwnConfirmation() {
        gate.sync(member)
        store.onColdStart()
        confirm()
        store.clearForEnvironmentSwitch()
        store.onColdStart()
        val next = member.copy(environment = "next")
        gate.sync(next)
        confirm()
        assertFalse(gate.visible(next))
        confirm()
        assertTrue(gate.visible(next))
    }

    @Test
    fun serverMustExplicitlyOpenBothFlags() {
        gate.sync(member)
        store.onColdStart()
        val denied =
            listOf(
                "{}",
                """{"agent":{"enabled":true}}""",
                granted.replace("true", "false"),
                granted.replace("enabled\":true", "enabled\":false"),
                granted.replace("visible\":true", "visible\":\"true\""),
            )
        for (body in denied) {
            confirm(body)
            assertFalse(body, gate.visible(member))
            store.onForeground()
        }
        confirm()
        assertTrue(gate.visible(member))
    }
}
