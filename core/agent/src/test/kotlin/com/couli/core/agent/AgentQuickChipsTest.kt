package com.couli.core.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第 4 批 AI 页的快捷胶囊（执行层）：【查余额】与【查订单】同一张对话票据，按普通消息发送。显示的是短名，发出去的是 BR-AI-01 收益例句——
 * 服务端无模型降级时「查余额」三个字会被分流成商品搜索，例句才进只读收益。
 */
class AgentQuickChipsTest {
    private val kit = AgentTestKit()

    private fun AgentTestKit.Stream.sentText(): String = bodyJson.toString()

    @Test
    fun balanceChipShowsShortNameAndSendsTheEarningsQuestionOnce() {
        val c = kit.controller()
        val chip = requireNotNull(c.snapshot.value.balanceChip) { "空对话里应有【查余额】" }
        assertEquals("查余额", chip.text)
        assertEquals("我余额还有多少", chip.sendText)
        assertTrue("出现胶囊不等于发送", kit.port.streams.isEmpty())
        c.chip(chip)
        assertEquals(1, kit.port.streams.size)
        assertTrue(
            kit.port.streams
                .single()
                .sentText()
                .contains("我余额还有多少"),
        )
        assertEquals(
            "我余额还有多少",
            c.snapshot.value.turns
                .single()
                .userText,
        )
        // 发送中再点：不重复发
        c.chip(chip)
        assertEquals(1, kit.port.streams.size)
    }

    @Test
    fun balanceChipFromAnOldConversationIsRejected() {
        val c = kit.controller()
        val old = requireNotNull(c.snapshot.value.balanceChip)
        c.newChat(c.snapshot.value.page)
        c.chip(old)
        assertTrue(kit.port.streams.isEmpty())
    }

    @Test
    fun expiredReadOnlyConversationHasNoSendingChips() {
        kit.port.currentReply = { AgentTestKit.ok(AgentJson.obj("session" to AgentJson.obj("session_id" to "s1"))) }
        val item =
            AgentJson.obj(
                "message_id" to "0199a3b4-5c6d-7e8f-9a0b-000000000331",
                "role" to "user",
                "created_at" to "2026-10-06T09:58:00+08:00",
                "text" to "返利什么时候到账",
                "cards" to JsonArray(emptyList<JsonObject>()),
                "finish_reason" to null,
            )
        kit.port.historyReply = {
            AgentTestKit.ok(AgentJson.obj("items" to JsonArray(listOf(item)), "next_cursor" to null, "expired" to true))
        }
        val c = kit.controller()
        assertTrue(c.snapshot.value.readOnly)
        assertFalse(c.snapshot.value.canCompose)
        assertNull(c.snapshot.value.ordersChip)
        assertNull(c.snapshot.value.balanceChip)
    }
}
