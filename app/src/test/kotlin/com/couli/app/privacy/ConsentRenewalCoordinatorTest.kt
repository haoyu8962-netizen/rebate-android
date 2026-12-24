package com.couli.app.privacy

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ConsentDemand
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import com.couli.core.network.RequestSigner
import com.couli.core.network.SessionIdentity
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.PrivacyStore
import java.time.OffsetDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 当场补同意（BR-ID-11 细则 ②、BR-ID-12）：同一账号只问一次、看的是线上当前版本、上报成功才算同意、会话变了就关掉。网络用替身；
 * 与真实 ApiClient、AppModule 的接线见 ConsentRenewalWiringTest。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LargeClass") // 同一套替身，规则逐条一个用例
class ConsentRenewalCoordinatorTest {
    /** 线上的隐私政策与接口替身。 */
    private inner class Server : PageApi {
        var version = 3
        var text = TEXT
        var pointer: (JsonObject) -> JsonObject = { it }
        var article: (JsonObject) -> JsonObject = { it }

        /** 非 null 时这个接口按它回答；挂起可以停在途中。 */
        var override: suspend (ApiCall) -> ApiResult? = { null }
        val calls = mutableListOf<ApiCall>()

        val posts get() = calls.filter { it.operationId == POST }

        fun count(operation: String) = calls.count { it.operationId == operation }

        override suspend fun send(call: ApiCall): ApiResult {
            calls += call
            return override(call) ?: ApiResult.Success(answer(call), "trace", null)
        }

        private fun answer(call: ApiCall): JsonObject =
            when (call.operationId) {
                POINTER -> {
                    assertEquals(mapOf("type" to "privacy"), call.pathParams)
                    pointer(pointerOf(version, text))
                }

                ARTICLE -> {
                    assertEquals(mapOf("article_id" to "article-$version"), call.pathParams)
                    assertEquals("version=${version + 10}", call.query)
                    article(articleOf(version, text))
                }

                else -> {
                    JsonObject(emptyMap())
                }
            }

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs(): CallEpochs = epochs
    }

    private var epochs = CallEpochs(0, 0)
    private var who = signedIn("account-A", 1)
    private var consented = true
    private var now = 1_800_000_000_000L
    private val server = Server()
    private val accepted = mutableListOf<Pair<String, Int>>()
    private val declined = mutableListOf<String>()

    /** account-A 在首启弹窗里同意过、还在报的版本。 */
    private var firstLaunch: Int? = null

    private fun TestScope.coordinator(enabled: Boolean = true) =
        ConsentRenewalCoordinator(
            api = { server },
            identity = { who },
            consented = { consented },
            onAccepted = { account, version -> accepted += account to version },
            scope = backgroundScope,
            clock = { now },
            onDeclined = { declined += it },
            pendingFirstLaunch = { account -> firstLaunch.takeIf { account == "account-A" } },
        ).also { if (enabled) it.enable() }

    private fun demand(
        account: String = "account-A",
        loginEpoch: Long = 1,
        startedAt: Long = now,
    ) = ConsentDemand(account, loginEpoch, epochs, startedAt)

    private fun TestScope.ask(
        renewal: ConsentRenewalCoordinator,
        demand: ConsentDemand = demand(),
    ): Deferred<Boolean> = backgroundScope.async { renewal.awaitConsent(demand) }.also { runCurrent() }

    // ---------------------------------------------------------------- 正常路径

    @Test
    fun theUserReadsTheOnlineVersionAndTheReportIsMadeBeforeTheCallGoesOn() =
        runTest {
            val renewal = coordinator()
            val waiting = ask(renewal)
            val document = ConsentRenewalDocument("隐私政策", 3, Json.parseToJsonElement(TEXT).jsonObject)
            assertEquals(ConsentRenewalState.Ready(document), renewal.state.value)
            assertFalse("看到不等于同意", waiting.isCompleted)
            assertTrue(server.posts.isEmpty())

            renewal.agree()
            val tapped = now
            now += 4_000
            runCurrent()

            assertTrue(waiting.await())
            assertEquals("上报前再核一次版本", listOf(POINTER, ARTICLE, POINTER, POST), server.calls.map { it.operationId })
            val post = server.posts.single()
            val body = Json.parseToJsonElement(post.body!!).jsonObject
            assertEquals(setOf("type", "version", "accepted", "channel", "client_at"), body.keys)
            assertEquals(JsonPrimitive("privacy"), body["type"])
            assertEquals(JsonPrimitive(3), body["version"])
            assertEquals(JsonPrimitive(true), body["accepted"])
            assertEquals(JsonPrimitive("privacy_center"), body["channel"])
            assertEquals(tapped, clientAt(post))
            assertEquals("只替发起的账号上报", "account-A", post.expectedAccount)
            assertTrue("没有可用的会话就不发，不记成设备级", post.requiresSession)
            assertFalse(post.withoutSession)
            assertEquals(epochs, post.ownership!!.epochs)
            assertEquals(listOf("account-A" to 3), accepted)
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertTrue(declined.isEmpty())
        }

    @Test
    fun callsBlockedTogetherAskOnceAndAllGoOn() =
        runTest {
            val renewal = coordinator()
            val waiting = List(3) { ask(renewal) }
            renewal.prompt(demand())
            runCurrent()
            assertEquals("只取一次正文", 1, server.count(ARTICLE))
            renewal.agree()
            runCurrent()
            assertEquals(listOf(true, true, true), waiting.map { it.await() })
            assertEquals("只上报一次", 1, server.posts.size)
            assertEquals(1, accepted.size)
        }

    /** 同意成功之前就发出、成功之后才收到的 10004：服务端当时还没有这条记录，直接重放，不再弹一次。 */
    @Test
    fun aLateAnswerToAnEarlierCallIsNotAskedAgain() =
        runTest {
            val renewal = coordinator()
            val early = demand()
            ask(renewal)
            now += 1_000
            renewal.agree()
            runCurrent()
            val calls = server.calls.size

            assertTrue(ask(renewal, early).await())
            renewal.prompt(early)
            runCurrent()
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertEquals(calls, server.calls.size)

            now += 1
            val later = ask(renewal, demand())
            assertFalse("同意之后才发出的又被拦：最低版本又提高了，要再问", later.isCompleted)
            assertTrue(renewal.state.value is ConsentRenewalState.Ready)
        }

    @Test
    fun tappingTwiceReportsOnceAndASubmissionCannotBeDeclined() =
        runTest {
            val answer = CompletableDeferred<ApiResult>()
            server.override = { if (it.operationId == POST) answer.await() else null }
            val renewal = coordinator()
            val waiting = ask(renewal)
            renewal.agree()
            renewal.agree()
            runCurrent()
            assertTrue(renewal.state.value is ConsentRenewalState.Submitting)
            renewal.agree()
            renewal.retry()
            renewal.declineTwice()
            runCurrent()
            assertFalse(renewal.declining.value)
            assertTrue("已经发出去了，等结果", renewal.state.value is ConsentRenewalState.Submitting)
            answer.complete(ApiResult.Success(null, null, null))
            assertTrue(waiting.await())
            assertEquals(1, server.posts.size)
            assertTrue(declined.isEmpty())
        }

    // ---------------------------------------------------------------- 取不到、对不上、又换了版

    @Test
    fun nothingCanBeAgreedToUnlessTheOnlineTextChecksOut() =
        runTest {
            val cases =
                mapOf<String, Server.() -> Unit>(
                    "断网" to { override = { OFFLINE } },
                    "从没发布过" to { override = { failure(30701) } },
                    "正文取不到" to { override = { if (it.operationId == ARTICLE) OFFLINE else null } },
                    "摘要不符" to { article = { it + ("body" to JsonPrimitive("$TEXT ")) } },
                    "别的文章" to { article = { it + ("article_id" to JsonPrimitive("article-9")) } },
                    "文章版本不对" to { article = { it + ("version" to JsonPrimitive(12)) } },
                    "不是协议" to { article = { it + ("category" to JsonPrimitive("help")) } },
                    "没有标题" to { article = { it + ("title" to JsonPrimitive(" ")) } },
                    "正文不是文档" to { text = "纯文字" },
                    "别的协议" to { pointer = { it + ("type" to JsonPrimitive("agreement")) } },
                    "版本是文字" to { pointer = { it + ("version" to JsonPrimitive("3")) } },
                    "版本是 0" to { pointer = { it + ("version" to JsonPrimitive(0)) } },
                    "最低版本高于当前" to { pointer = { it + ("min_version" to JsonPrimitive(4)) } },
                    "没有摘要" to { pointer = { JsonObject(it - "text_sha256") } },
                )
            cases.forEach { (label, breakIt) ->
                val server = Server().apply(breakIt)
                val renewal =
                    ConsentRenewalCoordinator({ server }, { who }, { true }, { _, _ -> error(label) }, backgroundScope, { now }, {})
                renewal.enable()
                val waiting = ask(renewal)
                assertEquals(label, ConsentRenewalState.Failed(ConsentRenewalFailure.LOAD, null, 0L), renewal.state.value)
                renewal.agree()
                runCurrent()
                assertTrue("$label：不能同意", server.posts.isEmpty())
                assertFalse(label, waiting.isCompleted)

                server.override = { null }
                server.text = TEXT
                server.pointer = { it }
                server.article = { it }
                renewal.retry()
                runCurrent()
                assertTrue("$label：重试后能看到", renewal.state.value is ConsentRenewalState.Ready)
                renewal.declineTwice()
                assertFalse(waiting.await())
            }
        }

    @Test
    fun aVersionPublishedWhileReadingMustBeReadAgain() =
        runTest {
            val renewal = coordinator()
            val waiting = ask(renewal)
            server.version = 4
            renewal.agree()
            runCurrent()
            assertEquals(ConsentRenewalState.Failed(ConsentRenewalFailure.VERSION_CHANGED, null, 0L), renewal.state.value)
            assertTrue("没看过的版本不上报，看过的旧版也不上报", server.posts.isEmpty())

            renewal.retry()
            runCurrent()
            assertEquals(4, (renewal.state.value as ConsentRenewalState.Ready).document.version)
            assertTrue("重试只是重新看，不算同意", server.posts.isEmpty())
            now += 9_000
            renewal.agree()
            runCurrent()
            assertTrue(waiting.await())
            assertEquals("时间是点第二次的时间", now, clientAt(server.posts.single()))
            assertEquals(listOf("account-A" to 4), accepted)
        }

    /** 版本号没变、正文换了，同样算变了。 */
    @Test
    fun aChangedTextUnderTheSameVersionMustBeReadAgain() =
        runTest {
            val renewal = coordinator()
            ask(renewal)
            server.text = """{"type":"doc","content":[]}"""
            renewal.agree()
            runCurrent()
            assertEquals(ConsentRenewalFailure.VERSION_CHANGED, (renewal.state.value as ConsentRenewalState.Failed).reason)
            assertTrue(server.posts.isEmpty())
        }

    /** 正文读不出文字等于没取到：不能同意，修好后重试能重新取。 */
    @Test
    fun aTextWithNothingToReadIsFetchedAgainOnRetry() =
        runTest {
            server.text = """{"type":"doc","content":[{"type":"horizontalRule"}]}"""
            val renewal = coordinator()
            val waiting = ask(renewal)
            assertEquals(ConsentRenewalState.Failed(ConsentRenewalFailure.LOAD, null, 0L), renewal.state.value)
            renewal.agree()
            runCurrent()
            assertTrue("看不到正文不能上报", server.posts.isEmpty())

            server.text = TEXT
            renewal.retry()
            runCurrent()
            assertTrue(renewal.state.value is ConsentRenewalState.Ready)
            assertFalse(waiting.isCompleted)
        }

    /** 新旧两个 Activity 重叠：旧的后走，不能关掉新的正在显示的弹窗；都走了才停用。 */
    @Test
    fun theDialogStaysUntilTheLastScreenLeaves() =
        runTest {
            val renewal = coordinator()
            renewal.enable()
            val waiting = ask(renewal)
            renewal.disable()
            assertTrue(renewal.enabled)
            assertTrue(renewal.state.value is ConsentRenewalState.Ready)
            assertFalse(waiting.isCompleted)

            renewal.disable()
            assertFalse(renewal.enabled)
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertFalse("没同意，按原来的 10004 结束", waiting.await())
        }

    // ---------------------------------------------------------------- 上报失败

    @Test
    fun aFailedReportStaysOpenAndCanBeRetried() =
        runTest {
            val renewal = coordinator()
            val waiting = ask(renewal)
            val document = (renewal.state.value as ConsentRenewalState.Ready).document
            server.override = { if (it.operationId == POST) OFFLINE else null }
            val tapped = now
            renewal.agree()
            runCurrent()
            assertEquals(ConsentRenewalState.Failed(ConsentRenewalFailure.SUBMIT, document, 0L), renewal.state.value)
            assertFalse("没报成功不能往下走", waiting.isCompleted)
            assertTrue(accepted.isEmpty())

            now += 60_000
            server.override = { null }
            renewal.retry()
            runCurrent()
            assertTrue(waiting.await())
            assertEquals("时间仍是点同意的时间，不是重试时间", listOf(tapped, tapped), server.posts.map(::clientAt))
        }

    @Test
    fun theReportIsNotMadeWhenTheVersionCannotBeCheckedAgain() =
        runTest {
            val renewal = coordinator()
            ask(renewal)
            server.override = { OFFLINE }
            renewal.agree()
            runCurrent()
            assertEquals(ConsentRenewalFailure.SUBMIT, (renewal.state.value as ConsentRenewalState.Failed).reason)
            assertTrue(server.posts.isEmpty())
        }

    @Test
    fun aRateLimitHoldsTheRetryButton() =
        runTest {
            val renewal = coordinator()
            ask(renewal)
            server.override = { if (it.operationId == POST) failure(42901, disableMillis = 7_000) else null }
            renewal.agree()
            runCurrent()
            assertEquals(7_000L, (renewal.state.value as ConsentRenewalState.Failed).retryAfterMillis)
            now += 6_999
            renewal.retry()
            runCurrent()
            assertEquals("没到时间不发", 1, server.posts.size)
            now += 1
            renewal.retry()
            runCurrent()
            assertEquals(2, server.posts.size)
        }

    // ---------------------------------------------------------------- 拒绝

    private fun ConsentRenewalCoordinator.declineTwice() {
        decline()
        confirmDecline()
    }

    /** 第一次【不同意】只给二次说明：弹窗、等待的调用、正在取的正文都不受影响。 */
    @Test
    fun theFirstRefusalOnlyShowsTheSecondNotice() =
        runTest {
            val article = CompletableDeferred<Unit>()
            server.override = {
                if (it.operationId == ARTICLE) article.await()
                null
            }
            val renewal = coordinator()
            val waiting = ask(renewal)
            renewal.confirmDecline()
            assertEquals("没看过二次说明，不能直接拒绝", ConsentRenewalState.Loading, renewal.state.value)
            renewal.decline()
            assertTrue(renewal.declining.value)
            assertEquals(ConsentRenewalState.Loading, renewal.state.value)
            renewal.agree()
            assertTrue("正文还没到，不能同意", renewal.declining.value)
            article.complete(Unit)
            runCurrent()
            assertTrue("取正文照常完成", renewal.state.value is ConsentRenewalState.Ready)
            assertTrue(renewal.declining.value)
            assertTrue(declined.isEmpty() && !waiting.isCompleted)

            renewal.backFromDecline()
            assertFalse(renewal.declining.value)
            renewal.confirmDecline()
            assertFalse("返回之后要重新点一次【不同意】", waiting.isCompleted)

            renewal.decline()
            renewal.agree()
            assertFalse("二次说明里同意就是同意", renewal.declining.value)
            runCurrent()
            assertTrue(waiting.await())
            assertEquals(1, server.posts.size)
            assertTrue(declined.isEmpty())
        }

    /** 上报发出后超时：服务端可能已经记下同意，仍然允许拒绝，照样进基本模式。 */
    @Test
    fun aReportWithAnUnknownResultCanStillBeDeclined() =
        runTest {
            server.override = { if (it.operationId == POST) OFFLINE else null }
            val renewal = coordinator()
            val waiting = ask(renewal)
            renewal.agree()
            runCurrent()
            assertEquals(ConsentRenewalFailure.SUBMIT, (renewal.state.value as ConsentRenewalState.Failed).reason)
            renewal.declineTwice()
            assertFalse(waiting.await())
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertEquals(listOf("account-A"), declined)
            assertTrue("不当成同意", accepted.isEmpty())
            assertEquals("不再报", 1, server.posts.size)
        }

    /** 弹窗因为别的原因关掉：二次说明一起收起，不算用户拒绝；下一个弹窗从头来。 */
    @Test
    fun theSecondNoticeGoesAwayWithTheDialog() =
        runTest {
            val ends =
                changes.mapValues { (_, change) ->
                    { renewal: ConsentRenewalCoordinator ->
                        change()
                        renewal.onSessionChanged()
                    }
                } + mapOf("关闭" to { it.close() }, "停用" to { it.disable() })
            ends.forEach { (label, end) ->
                reset()
                val renewal = coordinator()
                val waiting = ask(renewal)
                renewal.decline()
                end(renewal)
                assertFalse(label, renewal.declining.value)
                assertFalse(label, waiting.await())
                renewal.confirmDecline()
                assertTrue("$label：没有拒绝", declined.isEmpty())
            }
            // 通知还没到就点了【仍不同意】：弹窗问的已经不是现在这个人，只关掉
            reset()
            val renewal = coordinator()
            ask(renewal)
            renewal.decline()
            who = signedIn("account-B", 3)
            renewal.confirmDecline()
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertTrue(declined.isEmpty())
            ask(renewal, demand("account-B", 3))
            assertFalse(renewal.declining.value)
        }

    /** 进基本模式之前，弹窗与等待的调用都已经结束。 */
    @Test
    fun theDialogIsOverBeforeTheRefusalTakesEffect() =
        runTest {
            val seen = mutableListOf<Any>()
            lateinit var renewal: ConsentRenewalCoordinator
            renewal =
                ConsentRenewalCoordinator(
                    { server },
                    { who },
                    { true },
                    { _, _ -> },
                    backgroundScope,
                    { now },
                    { seen.add(listOf(renewal.state.value, renewal.declining.value)) },
                )
            renewal.enable()
            ask(renewal)
            val owned = server.calls.last().ownership!!
            renewal.declineTwice()
            assertEquals(listOf<Any>(listOf(ConsentRenewalState.Hidden, false)), seen)
            assertFalse(owned.stillOwned())
        }

    @Test
    fun decliningEndsEveryWaitingCallAndTheNextOneAsksAgain() =
        runTest {
            val renewal = coordinator()
            val waiting = List(2) { ask(renewal) }
            renewal.declineTwice()
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertEquals(listOf(false, false), waiting.map { it.await() })
            assertEquals(listOf("account-A"), declined)
            assertTrue("不写任何记录", server.posts.isEmpty() && accepted.isEmpty())

            val next = ask(renewal)
            assertTrue("不静默吞掉", renewal.state.value is ConsentRenewalState.Ready)
            assertFalse(next.isCompleted)
        }

    @Test
    fun decliningIsPossibleWhileLoadingAndAfterAFailure() =
        runTest {
            val slow = CompletableDeferred<ApiResult>()
            server.override = { slow.await() }
            val renewal = coordinator()
            val first = ask(renewal)
            assertEquals(ConsentRenewalState.Loading, renewal.state.value)
            renewal.declineTwice()
            assertFalse(first.await())
            slow.complete(OFFLINE)
            runCurrent()
            assertEquals("迟到的结果不把弹窗带回来", ConsentRenewalState.Hidden, renewal.state.value)

            server.override = { OFFLINE }
            val second = ask(renewal)
            renewal.declineTwice()
            assertFalse(second.await())
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
        }

    // ---------------------------------------------------------------- 会话、撤回、环境

    private val changes =
        mapOf<String, () -> Unit>(
            "退出" to { who = SessionIdentity(known = true, account = null, loginEpoch = 2, partition = null) },
            "换账号" to { who = signedIn("account-B", 3) },
            "同一账号重新登录" to { who = signedIn("account-A", 3) },
            "撤回同意" to { consented = false },
            "切换环境" to { epochs = CallEpochs(0, 1) },
        )

    private fun reset() {
        who = signedIn("account-A", 1)
        consented = true
        epochs = CallEpochs(0, 0)
        server.override = { null }
        server.calls.clear()
        accepted.clear()
        declined.clear()
        firstLaunch = null
    }

    @Test
    fun theDialogClosesWithoutAReportOnceTheSessionIsAnotherOne() =
        runTest {
            changes.forEach { (label, change) ->
                reset()
                val renewal = coordinator()
                val waiting = ask(renewal)
                change()
                renewal.onSessionChanged()
                assertEquals(label, ConsentRenewalState.Hidden, renewal.state.value)
                assertFalse(label, waiting.await())
                renewal.agree()
                runCurrent()
                assertTrue(label, server.posts.isEmpty() && accepted.isEmpty())
            }
            assertTrue("不是用户拒绝的", declined.isEmpty())
        }

    /** 换账号的通知还没到，用户先点了同意：点的那一刻自己核对，绝不以旧账号上报。 */
    @Test
    fun agreeingAfterTheSessionChangedReportsNothing() =
        runTest {
            changes.forEach { (label, change) ->
                reset()
                val renewal = coordinator()
                val waiting = ask(renewal)
                change()
                renewal.agree()
                runCurrent()
                assertTrue(label, server.posts.isEmpty())
                assertFalse(label, waiting.await())
                assertEquals(label, ConsentRenewalState.Hidden, renewal.state.value)
            }
        }

    @Test
    fun aSessionThatChangesWhileReportingIsNotTakenAsConsent() =
        runTest {
            changes.forEach { (label, change) ->
                listOf(POINTER, POST).forEach { stage ->
                    reset()
                    val renewal = coordinator()
                    val waiting = ask(renewal)
                    val answer = CompletableDeferred<Unit>()
                    server.override = {
                        if (it.operationId == stage) answer.await()
                        null
                    }
                    renewal.agree()
                    runCurrent()
                    val owned = server.calls.last().ownership!!
                    assertTrue(owned.stillOwned())
                    change()
                    answer.complete(Unit)
                    runCurrent()
                    assertFalse("$label $stage", waiting.await())
                    assertTrue("$label $stage：不写本机版本", accepted.isEmpty())
                    if (stage == POINTER) assertTrue("$label：不上报", server.posts.isEmpty())
                    assertFalse("$label $stage：在途请求随之作废", owned.stillOwned())
                }
            }
        }

    /** 身份暂时读不出：不当成换了账号，弹窗留着；这时点同意不发，留着重试。 */
    @Test
    fun anUnreadableSessionNeitherClosesNorReports() =
        runTest {
            val renewal = coordinator()
            val waiting = ask(renewal)
            who = SessionIdentity.unknown(1)
            renewal.onSessionChanged()
            assertTrue(renewal.state.value is ConsentRenewalState.Ready)
            renewal.agree()
            runCurrent()
            assertEquals(ConsentRenewalFailure.SUBMIT, (renewal.state.value as ConsentRenewalState.Failed).reason)
            assertTrue(server.posts.isEmpty())

            who = signedIn("account-A", 1)
            renewal.retry()
            runCurrent()
            assertTrue(waiting.await())
        }

    @Test
    fun aDemandOfAnotherSessionIsNotShownAndTheNewAccountIsAskedForItself() =
        runTest {
            val renewal = coordinator()
            val old = ask(renewal)
            who = signedIn("account-B", 3)
            assertFalse("旧账号迟到的不弹", ask(renewal, demand()).await())
            val fresh = ask(renewal, demand("account-B", 3))
            assertFalse("旧账号的一并结束", old.await())
            renewal.agree()
            runCurrent()
            assertTrue(fresh.await())
            assertEquals("account-B", server.posts.single().expectedAccount)
        }

    /** 离开页面、桥调用 10 / 15 秒到期：那次等待结束，弹窗还在，同意照样有效。 */
    @Test
    fun aCallerThatGoesAwayDoesNotCloseTheDialog() =
        runTest {
            val renewal = coordinator()
            val waiting = ask(renewal)
            waiting.cancelAndJoin()
            runCurrent()
            assertTrue(renewal.state.value is ConsentRenewalState.Ready)
            renewal.agree()
            runCurrent()
            assertEquals(1, server.posts.size)
            assertEquals(listOf("account-A" to 3), accepted)
        }

    // ---------------------------------------------------------------- 首启同意还在报

    private fun ConsentRenewalCoordinator.firstLaunchSettled(
        reported: Boolean,
        account: String = "account-A",
    ) {
        val version = firstLaunch ?: 3
        if (account == "account-A") firstLaunch = null
        onFirstLaunchSettled(account, version, reported)
    }

    @Test
    fun aFirstLaunchConsentBeingReportedIsWaitedForWithoutADialog() =
        runTest {
            firstLaunch = 3
            val renewal = coordinator()
            val early = demand()
            val waiting = List(2) { ask(renewal) }
            renewal.decline()
            assertFalse("没有弹窗，谈不上拒绝", renewal.declining.value)
            advanceTimeBy(9_000)
            renewal.firstLaunchSettled(reported = true, account = "account-B")
            runCurrent()
            assertFalse("别人的不算", waiting.any { it.isCompleted })
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)

            now += 1_000
            renewal.firstLaunchSettled(reported = true)
            runCurrent()
            assertEquals(listOf(true, true), waiting.map { it.await() })
            assertTrue("报成之前发出的，晚到也不问", ask(renewal, early).await())
            assertEquals("没有显示、没有取正文、没有另报", listOf(POINTER), server.calls.map { it.operationId })
            assertTrue(accepted.isEmpty() && declined.isEmpty())

            now += 1
            assertFalse("之后又被拦：最低版本又提高了，要问", ask(renewal, demand()).isCompleted)
            assertTrue(renewal.state.value is ConsentRenewalState.Ready)
        }

    /** 首启时看到的那一版已经低于最低版本：报成了也还会被拦，不等它。 */
    @Test
    fun aFirstLaunchConsentBelowTheMinimumIsNotEnough() =
        runTest {
            listOf(true, false).forEach { alreadyReported ->
                reset()
                firstLaunch = 1
                val renewal = coordinator()
                if (alreadyReported) renewal.firstLaunchSettled(reported = true)
                val waiting = ask(renewal)
                assertTrue("$alreadyReported", renewal.state.value is ConsentRenewalState.Ready)
                assertFalse("$alreadyReported", waiting.isCompleted)
            }
        }

    @Test
    fun theDialogOpensOnceTheFirstLaunchReportFailsOrTakesTooLong() =
        runTest {
            firstLaunch = 3
            val failed = coordinator()
            val first = ask(failed)
            assertEquals(ConsentRenewalState.Hidden, failed.state.value)
            failed.firstLaunchSettled(reported = false)
            runCurrent()
            assertTrue(failed.state.value is ConsentRenewalState.Ready)
            assertFalse(first.isCompleted)

            firstLaunch = 3
            val slow = coordinator()
            val second = ask(slow)
            advanceTimeBy(9_999)
            assertEquals("还没到时限", ConsentRenewalState.Hidden, slow.state.value)
            advanceTimeBy(2)
            assertTrue(slow.state.value is ConsentRenewalState.Ready)
            assertFalse(second.isCompleted)
            slow.agree()
            runCurrent()
            assertTrue(second.await())
        }

    /** 最低版本一直取不到：首启那条报成了就放行，不因此弹窗，也不死等。 */
    @Test
    fun aHangingVersionCheckDoesNotHoldASuccessfulReport() =
        runTest {
            firstLaunch = 3
            server.override = { CompletableDeferred<ApiResult>().await() }
            val renewal = coordinator()
            val waiting = ask(renewal)
            renewal.firstLaunchSettled(reported = true)
            advanceTimeBy(10_001)
            assertTrue(waiting.await())
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
        }

    @Test
    fun waitingForTheFirstLaunchReportEndsWithTheSession() =
        runTest {
            val ends =
                changes.mapValues { (_, change) ->
                    { renewal: ConsentRenewalCoordinator ->
                        change()
                        renewal.onSessionChanged()
                    }
                } + mapOf("关闭" to { it.close() }, "停用" to { it.disable() })
            ends.forEach { (label, end) ->
                reset()
                firstLaunch = 3
                val renewal = coordinator()
                val waiting = ask(renewal)
                assertFalse(label, waiting.isCompleted)
                end(renewal)
                runCurrent()
                assertFalse(label, waiting.await())
                renewal.firstLaunchSettled(reported = false)
                advanceTimeBy(20_000)
                assertEquals("$label：之后也不弹", ConsentRenewalState.Hidden, renewal.state.value)
            }
        }

    /** 敏感操作与前置步骤：首启那条还在报就不弹，页面照样拿到 10004；报不成了才弹。 */
    @Test
    fun aSensitiveCallDoesNotOpenADialogWhileTheFirstLaunchReportIsPending() =
        runTest {
            firstLaunch = 3
            val renewal = coordinator()
            renewal.prompt(demand())
            advanceTimeBy(20_000)
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertTrue(server.calls.isEmpty())
            renewal.firstLaunchSettled(reported = false)
            renewal.prompt(demand())
            runCurrent()
            assertTrue(renewal.state.value is ConsentRenewalState.Ready)
        }

    // ---------------------------------------------------------------- 启用与关闭

    @Test
    fun nothingHappensUntilItIsEnabled() =
        runTest {
            val renewal = coordinator(enabled = false)
            assertFalse(renewal.enabled)
            assertFalse(ask(renewal).await())
            renewal.prompt(demand())
            runCurrent()
            assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            assertTrue(server.calls.isEmpty())
        }

    @Test
    fun disablingOrClosingReleasesEveryWaitingCall() =
        runTest {
            listOf<ConsentRenewalCoordinator.() -> Unit>({ disable() }, { close() }).forEach { end ->
                val renewal = coordinator()
                val waiting = ask(renewal)
                renewal.end()
                assertFalse(waiting.await())
                assertEquals(ConsentRenewalState.Hidden, renewal.state.value)
            }
            assertTrue(declined.isEmpty())
        }

    // ---------------------------------------------------------------- 本机已同意版本

    private class Store(
        override var decisionRaw: String = PrivacyDecision.CONSENTED.raw,
        override var consentedVersion: String? = "9",
        override var basicMode: Boolean = false,
        override var withdrawalCleanupPending: Boolean = false,
    ) : PrivacyStore {
        override var consentedAtMillis: Long? = 5L
    }

    @Test
    fun theLocalVersionOnlyGoesUpAndNothingElseIsTouched() {
        mapOf(10 to "10", 9 to "9", 8 to "9").forEach { (version, expected) ->
            val store = Store()
            raiseConsentedPrivacy(store, version)
            assertEquals(expected, store.consentedVersion)
            assertEquals(PrivacyDecision.CONSENTED.raw, store.decisionRaw)
            assertEquals(5L, store.consentedAtMillis)
        }
        listOf(
            Store(decisionRaw = PrivacyDecision.BASIC_MODE.raw, consentedVersion = null, basicMode = true),
            Store(decisionRaw = PrivacyDecision.NOT_DECIDED.raw, consentedVersion = null),
            Store(consentedVersion = null, withdrawalCleanupPending = true),
        ).forEach { store ->
            raiseConsentedPrivacy(store, 10)
            assertNull("已经不是同意状态，不写", store.consentedVersion)
        }
    }

    private fun clientAt(call: ApiCall): Long {
        val body = Json.parseToJsonElement(call.body!!).jsonObject
        return OffsetDateTime.parse((body.getValue("client_at") as JsonPrimitive).content).toInstant().toEpochMilli()
    }

    private companion object {
        const val POINTER = "getAgreementVersion"
        const val ARTICLE = "getArticle"
        const val POST = "recordConsent"
        const val TEXT = """{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"正文"}]}]}"""
        val OFFLINE = ApiResult.TransportFailure("disconnect", null, null, pendingKeyUnknown = false)

        operator fun JsonObject.plus(entry: Pair<String, JsonPrimitive>) = JsonObject(toMap() + entry)

        fun signedIn(
            account: String,
            epoch: Long,
        ) = SessionIdentity(known = true, account = account, loginEpoch = epoch, partition = "p-$epoch")

        fun failure(
            code: Int,
            disableMillis: Long? = null,
        ): ApiResult {
            val kind = if (disableMillis == null) ErrorEffectKind.TOAST else ErrorEffectKind.DISABLE_BUTTON
            val effect = ErrorEffect(code, kind, ReplayMode.NONE, registerPending = false, disableMillis = disableMillis)
            return ApiResult.Failure(code, "", JsonObject(emptyMap()), null, effect, null)
        }

        fun pointerOf(
            version: Int,
            text: String,
        ) = Json
            .parseToJsonElement(
                """{"type":"privacy","version":$version,"min_version":2,"article_id":"article-$version","article_version":${version + 10},
                "text_sha256":"${RequestSigner.sha256Hex(text.encodeToByteArray())}","url":"https://cdn.example.test/p.html",
                "published_at":"2026-12-01T09:00:00+08:00"}""",
            ).jsonObject

        fun articleOf(
            version: Int,
            text: String,
        ) = JsonObject(
            mapOf(
                "article_id" to JsonPrimitive("article-$version"),
                "category" to JsonPrimitive("agreement"),
                "title" to JsonPrimitive("隐私政策"),
                "version" to JsonPrimitive(version + 10),
                "published_at" to JsonPrimitive("2026-12-01T09:00:00+08:00"),
                "body" to JsonPrimitive(text),
            ),
        )
    }
}
