package com.couli.app.login

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.clipboard.ClipboardReviewLogin0724Graph
import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 登录页邀请卡的奖励行接真实 AppModule、ConfigStore 和 Router：有没有、写多少、规则打开哪篇文章。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], shadows = [ClipboardReviewLogin0724Wire::class, ClipboardReviewCipher0724::class])
class LoginInviteRewardWiringTest {
    /** 邀请奖励默认不出现；开关明确为 true、金额大于 0 才有，金额按统一格式，规则文章没配好就没有按钮。 */
    @Test
    fun inviteRewardComesOnlyFromAnExplicitlyEnabledConfig() {
        ClipboardReviewLogin0724Graph(reward("""{"reward_enabled":true,"reward_amount_fen":1000}""", RULES)).use { graph ->
            val page = graph.login.pageConfig(false)
            val reward = checkNotNull(page.inviteReward())
            assertEquals("¥10", reward.amount)
            checkNotNull(reward.onRules)()
            graph.settle()
            val outcome = checkNotNull(graph.routing.router.lastOutcome.value)
            assertEquals("Help", outcome.request.route)
            assertEquals(JsonObject(mapOf("article_id" to JsonPrimitive("reward-rules"))), outcome.request.params)
            assertTrue(outcome.decision.opensPage)

            fun update(json: String) {
                graph.configJson = json
                graph.config.store.onForeground()
                graph.settle()
            }
            update(reward("""{"reward_enabled":true,"reward_amount_fen":1000}""", """{"route":"Settings","params":{}}"""))
            assertNull("规则文章不合法就不给按钮", checkNotNull(page.inviteReward()).onRules)
            listOf(
                """{"reward_enabled":false,"reward_amount_fen":1000}""",
                """{"reward_amount_fen":1000}""",
                """{"reward_enabled":"true","reward_amount_fen":1000}""",
                """{"reward_enabled":true}""",
                """{"reward_enabled":true,"reward_amount_fen":0}""",
                """{"reward_enabled":true,"reward_amount_fen":-100}""",
                """{"reward_enabled":true,"reward_amount_fen":"1000"}""",
                "null",
            ).forEach { invite ->
                update(reward(invite, RULES))
                assertNull(invite, page.inviteReward())
            }
            update("{}")
            assertNull("没有这一段配置", page.inviteReward())
        }
    }

    /** 页面开着时配置变了，真实接线要通知到页面，页面重取到的就是新结果。 */
    @Test
    fun anOpenPageIsToldWhenTheConfigChanges() {
        ClipboardReviewLogin0724Graph(reward("""{"reward_enabled":true,"reward_amount_fen":1000}""", RULES)).use { graph ->
            val page = graph.login.pageConfig(false)
            val seen = mutableListOf<String?>()
            val scope = CoroutineScope(Dispatchers.Unconfined)
            scope.launch { page.inviteRewardChanges.collect { seen += page.inviteReward()?.amount } }
            listOf("""{"reward_enabled":true,"reward_amount_fen":500}""", """{"reward_enabled":false,"reward_amount_fen":500}""").forEach {
                graph.configJson = reward(it, RULES)
                graph.config.store.onForeground()
                graph.settle()
            }
            scope.cancel()
            assertEquals(listOf("¥10", "¥5", null), seen)
        }
    }

    private fun reward(
        invite: String,
        rules: String,
    ) = """{"invite":$invite,"help_links":{"invite_reward_rules":$rules}}"""

    private companion object {
        const val RULES = """{"route":"Help","params":{"article_id":"reward-rules"}}"""
    }
}
