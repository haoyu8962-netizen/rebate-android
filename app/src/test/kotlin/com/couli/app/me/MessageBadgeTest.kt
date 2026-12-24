package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.me.MeLevel
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorActionMapper
import com.couli.core.network.ErrorEffectKind
import com.couli.feature.me.MeTags
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1032dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageBadgeTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeVisualTestHost(rule) }
    private val requests get() = host.api.calls.filter { it.operationId == UNREAD_OPERATION }

    @After fun close() = host.close()

    @Test fun failureAndMalformedCountsKeepTheLastResultSilently() {
        host.api.badge = { MeVisualFixtures.offline() }
        host.launch()
        bell(false)
        refresh(unreadCount(3))
        bell(true)
        refresh(MeVisualFixtures.failure())
        bell(true)
        for (bad in listOf("{}", """{"unread_count":"0"}""", """{"unread_count":null}""", """{"unread_count":0.5}""")) {
            refresh(MeVisualFixtures.ok(Json.parseToJsonElement(bad).jsonObject))
            bell(true)
        }
        refresh(unreadCount(-1))
        bell(false)
        refresh(MeVisualFixtures.ok(Json.parseToJsonElement("""{"unread_count":"3"}""").jsonObject))
        bell(false)
        rule.meTag(MeTags.ME_BALANCE).assertExists()
        rule.meTag(MeTags.TOAST).assertDoesNotExist()
        assertTrue(host.spoken.isEmpty())
    }

    @Test fun returnFromMessagesKeepsTheDotUntilTheServerReportsZero() {
        host.api.badge = { unreadCount(3) }
        host.launch()
        repeat(2) { index ->
            rule.meTag(MeTags.ME_BELL).performClick()
            assertEquals(List(index + 1) { "Messages" }, host.env.opened.map { it.first })
            bell(true)
            rule.runOnIdle {
                host.deps.tab.leave()
                host.visible.value = false
            }
            rule.runOnIdle {
                host.api.badge = { if (index == 0) MeVisualFixtures.offline() else unreadCount(0) }
                host.visible.value = true
            }
            bell(index == 0)
            assertEquals(index + 2, requests.size)
        }
    }

    @Test fun overlappingResumeAndPullShareOneRequestEvenWhenProfileFails() {
        val pending = CompletableDeferred<ApiResult>()
        host.api.answer = MeVisualFixtures.offline()
        host.api.badge = { pending.await() }
        host.launch()
        rule.runOnIdle {
            host.controller.autoRefresh()
            host.controller.refresh(pull = true)
        }
        assertEquals(1, requests.size)
        rule.runOnIdle { pending.complete(unreadCount(3)) }
        bell(true)
        rule.meTag(MeTags.ME_ERROR).assertExists()
        refresh(unreadCount(0))
        bell(false)
        assertEquals(2, requests.size)
    }

    @Test fun retryAfterBlocksNewReadsAndNetworkReplays() {
        val pending = CompletableDeferred<ApiResult>()
        host.api.badge = { pending.await() }
        host.launch()
        val gate = host.deps.gates.read
        val allowed = checkNotNull(requests.single().ownership?.sendAllowed)
        assertTrue(allowed())
        rule.runOnIdle { gate.start(1000) }
        assertFalse(allowed())
        val failure = MeVisualFixtures.failure(42901) as ApiResult.Failure
        val delay = ErrorActionMapper.retryAfterMillis(mapOf("Retry-After" to "17"))
        val effect = failure.effect.copy(kind = ErrorEffectKind.DISABLE_BUTTON, disableMillis = delay)
        rule.runOnIdle { pending.complete(failure.copy(effect = effect)) }
        rule.waitForIdle()
        assertEquals(17_000L, gate.remainingMillis())
        rule.meTag(MeTags.TOAST).assertDoesNotExist()
        rule.runOnIdle {
            host.controller.autoRefresh()
            host.controller.refresh(pull = true)
        }
        host.assertReads(1)
        rule.runOnIdle { gate.reset() }
        refresh(unreadCount(3))
        bell(true)
        host.assertReads(2, badges = 2)
    }

    @Test fun onlyFullSessionsCanReadOrDisplayTheDot() {
        host.api.badge = { unreadCount(3) }
        host.launch()
        bell(true)
        for (scope in listOf("deletion_only", "", "unknown", "full")) {
            rule.runOnIdle {
                host.env.scope = scope
                host.env.forced = scope == "full"
                host.controller.autoRefresh()
                host.controller.refresh(pull = true)
            }
            bell(false)
            assertEquals(1, requests.size)
        }
        for (level in listOf(MeLevel.GUEST, MeLevel.BASIC)) {
            rule.runOnIdle {
                host.env.forced = false
                host.env.identityFlow.value = host.env.identity().copy(level = level, account = null)
            }
            rule.meTag(MeTags.ME_BELL).assertDoesNotExist()
            rule.runOnIdle { host.controller.refresh(pull = true) }
            assertEquals(1, requests.size)
        }
    }

    @Test fun scopeOrUpdateChangeHidesUnreadWithoutWaitingForResume() {
        host.api.badge = { unreadCount(3) }
        host.launch()
        bell(true)
        rule.runOnIdle {
            host.env.scope = "deletion_only"
            host.deps.repo.syncMessageBadge()
        }
        bell(false)
        rule.runOnIdle { host.env.scope = "full" }
        refresh(unreadCount(3))
        bell(true)
        rule.runOnIdle {
            host.env.forced = true
            host.deps.repo.syncMessageBadge()
        }
        bell(false)
        assertEquals(2, requests.size)
    }

    @Test fun accountChangeDropsLateResponseAndLogoutRemovesTheBell() {
        host.api.badge = { unreadCount(3) }
        host.launch()
        bell(true)
        // 模拟传输层在取消之后仍然回调，不能只靠协程取消挡住旧结果。
        lateinit var late: Continuation<ApiResult>
        rule.runOnIdle {
            host.api.badge = { suspendCoroutine { late = it } }
            host.controller.autoRefresh()
        }
        rule.waitForIdle()
        val first = requests.last()
        assertEquals(host.env.identity().account, first.expectedAccount)
        val owner = checkNotNull(first.ownership)
        assertTrue(owner.stillOwned())
        rule.runOnIdle {
            host.api.badge = { MeVisualFixtures.offline() }
            host.env.identityFlow.value = host.env.identity().copy(account = "account-b", epoch = 2)
        }
        bell(false)
        assertEquals("account-b", requests.last().expectedAccount)
        assertTrue(owner in host.api.cancelled)
        assertFalse(owner.stillOwned())
        refresh(unreadCount(3))
        bell(true)
        rule.runOnIdle { late.resume(unreadCount(0)) }
        bell(true)
        rule.runOnIdle { host.env.identityFlow.value = host.env.identity().copy(level = MeLevel.GUEST, account = null, epoch = 3) }
        rule.meTag(MeTags.ME_BELL).assertDoesNotExist()
        assertTrue(rule.meReadouts(true).none { "未读" in it })
    }

    @Test fun sessionResetClearsTheDotAndRevokesPendingReadBeforeRecomposition() {
        host.api.badge = { unreadCount(3) }
        host.launch()
        bell(true)
        val pending = CompletableDeferred<ApiResult>()
        rule.runOnIdle {
            host.api.badge = { pending.await() }
            host.controller.autoRefresh()
        }
        rule.runOnIdle {
            val owner = checkNotNull(requests.last().ownership)
            assertTrue(owner.stillOwned())
            host.deps.repo.reset()
            assertFalse(owner.stillOwned())
            assertTrue(owner in host.api.cancelled)
            pending.complete(unreadCount(3))
        }
        bell(false)
    }

    private fun refresh(response: ApiResult) {
        rule.runOnIdle {
            host.api.badge = { response }
            host.controller.refresh(pull = true)
        }
        rule.waitForIdle()
    }

    private fun bell(unread: Boolean) {
        rule.meTag(MeTags.ME_BELL).assertContentDescriptionEquals(if (unread) "消息中心 未读" else "消息中心")
    }
}
