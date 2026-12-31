package com.couli.app.routing

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.router.GuardDecision
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.SessionState
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 点推送之后去哪（BR-ID-10 细则「推送点击的落点」）：从 [AppRouting.onPushClicked] 走到打开页面，只把网络换成替身。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class PushMessageLookupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val looper get() = shadowOf(Looper.getMainLooper())
    private val api = Api()
    private val opened = mutableListOf<Pair<String, JsonObject>>()
    private var account: String? = "user-a"
    private var login = 1L

    private class Api : PageApi {
        val calls = mutableListOf<ApiCall>()
        val cancelled = mutableListOf<CallOwnership>()
        var answer = CompletableDeferred<ApiResult>()

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            return answer.await()
        }

        override fun cancelOwned(owner: CallOwnership) {
            cancelled += owner
        }

        override fun epochs() = CallEpochs(0, 0)
    }

    private val navigator =
        object : RouteNavigator {
            override fun open(
                route: String,
                params: JsonObject,
                readonly: Boolean,
            ) {
                opened += route to params
            }

            override fun showUpgradePrompt(request: RouteRequest) = error("不应出升级提示")

            override fun requestConsent(request: RouteRequest) = error("不应要求同意")

            override fun blocked(
                request: RouteRequest,
                decision: GuardDecision,
            ) = error("不应被拦：${decision.reason}")
        }

    private fun routing(): AppRouting {
        val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        return AppRouting(context, gate).also {
            it.router.sessionTag = { login }
            it.pushLookup = PushMessageLookup(api, { account }, { login })::find
            it.session.value = SessionState.LOGGED_IN
            looper.idle()
        }
    }

    private fun click(
        routing: AppRouting = routing(),
        coldStart: Boolean = false,
    ) {
        if (!coldStart) routing.attach(navigator)
        routing.onPushClicked("msg-1", coldStart)
        if (coldStart) routing.attach(navigator)
        looper.idle()
    }

    private fun answer(result: ApiResult) {
        api.answer.complete(result)
        looper.idle()
    }

    private fun message(route: String) = ApiResult.Success(Json.parseToJsonElement("""{"message_id":"msg-1","route":$route}"""), null, null)

    private fun failure(code: Int) =
        ApiResult.Failure(
            code,
            "",
            JsonObject(emptyMap()),
            null,
            ErrorEffect(code, ErrorEffectKind.TOAST, ReplayMode.NONE, false),
            null,
        )

    private val orderRoute = """{"route":"OrderDetail","params":{"order_id":"o-1"}}"""
    private val messages = listOf("Messages" to JsonObject(emptyMap()))

    @Test
    fun opensTheLandingOfTheMessageOnWarmAndColdStart() {
        listOf(false, true).forEach { cold ->
            opened.clear()
            api.calls.clear()
            api.answer = CompletableDeferred()
            click(coldStart = cold)
            val call = api.calls.single()
            assertEquals("getMessage", call.operationId)
            assertEquals(mapOf("message_id" to "msg-1"), call.pathParams)
            assertEquals("user-a", call.expectedAccount)
            answer(message(orderRoute))
            assertEquals(listOf("OrderDetail" to Json.parseToJsonElement("""{"order_id":"o-1"}""")), opened)
        }
    }

    @Test
    fun everythingWithoutALandingGoesToMessages() {
        listOf(
            message("null"),
            message(""""OrderDetail""""),
            ApiResult.Success(null, null, null),
            failure(30701),
            failure(50001),
            ApiResult.TransportFailure("disconnect", null, null, false),
        ).forEach { result ->
            opened.clear()
            api.answer = CompletableDeferred()
            click()
            answer(result)
            assertEquals("$result", messages, opened)
        }
    }

    @Test
    fun afterFiveSecondsItOpensMessagesAndCancelsTheRequest() {
        click()
        looper.idleFor(Duration.ofMillis(4_900))
        assertTrue("还在等", opened.isEmpty())
        looper.idleFor(Duration.ofMillis(200))
        assertEquals(messages, opened)
        assertEquals(listOf(api.calls.single().ownership), api.cancelled)
        answer(message(orderRoute))
        assertEquals("迟到的结果丢弃", messages, opened)
    }

    @Test
    fun switchingAccountsDropsTheRequestAndTheResult() {
        click()
        val request = api.calls.single()
        assertTrue(request.ownership!!.stillOwned())
        account = "user-b"
        login = 2L
        assertFalse("换号后不再写出", request.ownership!!.stillOwned())
        answer(message(orderRoute))
        assertTrue("不替新账号打开任何页面", opened.isEmpty())
    }
}
