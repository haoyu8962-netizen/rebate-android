package com.couli.feature.product

import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.PageApi
import com.couli.core.network.ReplayMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * APP-13s F2 / F4 / F6 的执行器测试（本地假服务 [FakeApi]，不连网）：幂等键（同页重试复用、3xxxx 与授权后换新键、重进换新键）、只接受当前账号 /
 * 页面实例的回包（迟到旧回包丢弃）、预览开关前后选择与已编辑文案不变、交接载荷（图片按勾选先后、文字为当前文案、无图只交文字、取消不改状态）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProductShareControllerTest {
    private val api = FakeApi()
    private var account: String? = "u1"
    private var keys = 0

    private fun TestScope.controller(restored: String? = null): ProductShareController =
        ProductShareController(
            api = api,
            scope = backgroundScope,
            request = ShareRequest("taobao", "tb:milk", itemRef = "v1.ref"),
            account = { account },
            keyGenerator = { "key-${++keys}" },
            restoredKey = restored,
        ) { testScheduler.currentTime }

    @Test
    fun entersWithOneKeyAndSendsCreateShareWithTheBodyAndCurrentAccount() =
        runTest {
            val c = controller()
            c.start()
            c.start()
            runCurrent()
            val call = api.calls.single().call
            assertEquals(ProductShareController.CREATE_SHARE, call.operationId)
            assertEquals("key-1", call.idempotencyKey)
            assertEquals("u1", call.expectedAccount)
            assertEquals("""{"platform":"taobao","product_key":"tb:milk","item_ref":"v1.ref"}""", call.body)
            assertEquals(SharePhase.GENERATING, c.state.value.phase)
            api.succeed(0)
            runCurrent()
            val s = c.state.value
            assertEquals(SharePhase.READY, s.phase)
            assertEquals("link-1", s.materials?.linkId)
            assertEquals(listOf(0), s.selection)
        }

    @Test
    fun retryOnTheSamePageAfterALostResponseReusesTheKeyAndTheSameBodyBytes() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            api.transportFailure(0)
            runCurrent()
            assertEquals(SharePhase.FAILED, c.state.value.phase)
            assertEquals(
                ShareFailureKind.RETRY,
                c.state.value.failure
                    ?.kind,
            )
            assertEquals(
                ProductShareController.GENERATE_FAILED_KEY,
                c.state.value.failure
                    ?.textKey,
            )
            assertTrue(c.retry())
            // 合并：已在生成中，再点不再发
            assertFalse(c.retry())
            runCurrent()
            assertEquals(2, api.calls.size)
            assertEquals(api.calls[0].call.idempotencyKey, api.calls[1].call.idempotencyKey)
            assertEquals(api.calls[0].call.body, api.calls[1].call.body)
            // 40901（同键仍在途）、5xxxx 同样复用原键
            api.fail(1, 40901)
            runCurrent()
            assertEquals(
                "error.40901",
                c.state.value.failure
                    ?.textKey,
            )
            c.retry()
            runCurrent()
            api.fail(2, 50303)
            runCurrent()
            c.retry()
            runCurrent()
            assertEquals(setOf("key-1"), api.calls.map { it.call.idempotencyKey }.toSet())
            api.succeed(3)
            runCurrent()
            assertEquals(SharePhase.READY, c.state.value.phase)
        }

    @Test
    fun storedBusinessFailuresAndAuthorizationGetAFreshKeyAndFinalCodesCannotRetry() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            api.fail(0, 30101)
            runCurrent()
            val auth = checkNotNull(c.state.value.failure)
            assertEquals(ShareFailureKind.AUTH, auth.kind)
            assertEquals("error.30101", auth.textKey)
            assertFalse(auth.authVisited)
            c.markAuthVisited()
            assertTrue(
                c.state.value.failure!!
                    .authVisited,
            )
            assertTrue(c.retry())
            runCurrent()
            assertEquals("key-2", api.calls[1].call.idempotencyKey)
            api.fail(1, 30141)
            runCurrent()
            assertEquals(
                ShareFailureKind.FINAL,
                c.state.value.failure
                    ?.kind,
            )
            assertEquals(
                "error.30141",
                c.state.value.failure
                    ?.textKey,
            )
            assertFalse(c.retry())
            assertEquals(2, api.calls.size)
        }

    @Test
    fun rateLimitBlocksRetryUntilTheWindowEnds() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            api.fail(0, 42901, disableMillis = 3_000)
            runCurrent()
            assertTrue(
                c.state.value.failure!!
                    .retryBlocked,
            )
            assertFalse(c.retry())
            testScheduler.advanceTimeBy(3_001)
            runCurrent()
            assertFalse(
                c.state.value.failure!!
                    .retryBlocked,
            )
            assertTrue(c.retry())
            runCurrent()
            assertEquals("key-1", api.calls[1].call.idempotencyKey)
        }

    @Test
    fun reenteringIsANewPageInstanceWithANewKeyAndProcessRestoreKeepsTheSavedKey() =
        runTest {
            val first = controller()
            first.start()
            runCurrent()
            api.succeed(0)
            runCurrent()
            first.leave()
            val second = controller()
            second.start()
            runCurrent()
            assertNotEquals(api.calls[0].call.idempotencyKey, api.calls[1].call.idempotencyKey)
            val restored = controller(restored = "saved-key")
            restored.start()
            runCurrent()
            assertEquals("saved-key", api.calls[2].call.idempotencyKey)
        }

    @Test
    fun lateResponsesAfterLeavingOrFromAnotherAccountAreDropped() =
        runTest {
            val c = controller()
            c.start()
            runCurrent()
            c.leave()
            assertTrue(api.cancelled.isNotEmpty())
            assertFalse(api.calls[0].ownership.stillOwned())
            api.succeed(0)
            runCurrent()
            assertEquals(SharePhase.GENERATING, c.state.value.phase)
            assertNull(c.state.value.materials)

            val other = controller()
            other.start()
            runCurrent()
            account = "u2"
            api.succeed(1)
            runCurrent()
            assertEquals(SharePhase.FAILED, other.state.value.phase)
            assertNull(other.state.value.materials)
            assertTrue(
                other.state.value.failure!!
                    .freshKey,
            )
            other.retry()
            runCurrent()
            assertEquals("u2", api.calls[2].call.expectedAccount)
            assertNotEquals(api.calls[1].call.idempotencyKey, api.calls[2].call.idempotencyKey)
        }

    @Test
    fun previewOpenAndCloseKeepsSelectionOrderAndEditedCopy() =
        runTest {
            val c = ready()
            c.toggleImage(1)
            c.toggleImage(0)
            c.toggleImage(0)
            c.startEdit()
            c.updateDraft("我的话")
            c.commitEdit()
            val before = c.state.value
            assertEquals(listOf(1, 0), before.selection)
            c.openPreview(1)
            assertEquals(1, c.state.value.preview)
            // 在预览里勾选 / 取消同一份选择
            c.toggleImage(1)
            c.toggleImage(1)
            c.closePreview()
            val after = c.state.value
            assertNull(after.preview)
            assertEquals(listOf(0, 1), after.selection)
            assertEquals(before.copyState, after.copyState)
            assertEquals("我的话", after.copyState?.edited)
            assertEquals(1, api.calls.size)
            // 越界不开
            c.openPreview(7)
            assertNull(c.state.value.preview)
        }

    @Test
    fun handoffSendsImagesInTickOrderWithTheCurrentCopyAndTextOnlyWhenNoneSelected() =
        runTest {
            val c = ready()
            val store = ShareImageStore(FakeFetcher(), { it.decodeToString() }, backgroundScope)
            val handoff = RecordingHandoff()
            val runner = ShareHandoffRunner(c, store) { handoff }
            // 先选第 2 张再选第 1 张：交出去是 [2, 1]
            c.toggleImage(0)
            c.toggleImage(1)
            c.toggleImage(0)
            c.startEdit()
            c.updateDraft("编辑后的正文")
            c.commitEdit()
            val before = c.state.value
            assertEquals(ShareHandoffOutcome.HANDED_OFF, runner.run("basis"))
            val payload = handoff.payloads.single()
            assertEquals(listOf("img2", "img1"), payload.images.map { it.decodeToString() })
            assertEquals(c.fullText("basis"), payload.text)
            assertTrue(payload.text.startsWith("编辑后的正文\n"))
            // 用户取消系统面板：本页状态不变
            assertEquals(before, c.state.value)
            // 全不选：只交文字
            c.toggleImage(1)
            c.toggleImage(0)
            assertEquals(ShareHandoffOutcome.HANDED_OFF, runner.run("basis"))
            assertTrue(handoff.payloads[1].images.isEmpty())
            assertEquals(c.fullText("basis"), handoff.payloads[1].text)
        }

    @Test
    fun anImageThatCannotBeDecodedIsDiscardedSoARetryDownloadsItAgain() =
        runTest {
            val fetcher = FakeFetcher(failing = setOf(ProductShareLogicTest.IMG2))
            var good = false
            val store = ShareImageStore(fetcher, { bytes -> bytes.decodeToString().takeIf { good } }, backgroundScope)
            store.request(listOf(ProductShareLogicTest.IMG1, ProductShareLogicTest.IMG2))
            runCurrent()
            assertEquals("没取到的不用丢", listOf(ProductShareLogicTest.IMG1), fetcher.discarded)
            assertEquals(ShareImageEntry.Failed, store.entries.value[ProductShareLogicTest.IMG1])
            good = true
            store.retry(ProductShareLogicTest.IMG1)
            runCurrent()
            assertTrue(store.entries.value[ProductShareLogicTest.IMG1] is ShareImageEntry.Ready)
            assertEquals("好图留着", 1, fetcher.discarded.size)
        }

    @Test
    fun handoffIsRefusedWhileEditingOrWhenASelectedImageCannotBeFetched() =
        runTest {
            val c = ready()
            val handoff = RecordingHandoff()
            val broken = ShareImageStore(FakeFetcher(failing = setOf(ProductShareLogicTest.IMG2)), { it.decodeToString() }, backgroundScope)
            val runner = ShareHandoffRunner(c, broken) { handoff }
            c.toggleImage(1)
            assertEquals(ShareHandoffOutcome.IMAGES_NOT_READY, runner.run("basis"))
            c.startEdit()
            assertEquals(ShareHandoffOutcome.NOT_READY, runner.run("basis"))
            assertTrue(handoff.payloads.isEmpty())
            val shown = ShareImageStore(FakeFetcher(), { it.decodeToString() }, backgroundScope)
            shown.request(listOf(ProductShareLogicTest.IMG1))
            runCurrent()
            val entry = shown.entries.value[ProductShareLogicTest.IMG1] as ShareImageEntry.Ready<String>
            // 显示与交接是同一份字节
            assertArrayEquals(entry.bytes, shown.bytes(ProductShareLogicTest.IMG1))
        }

    private fun TestScope.ready(): ProductShareController {
        val c = controller()
        c.start()
        runCurrent()
        api.succeed(api.calls.lastIndex)
        runCurrent()
        assertEquals(SharePhase.READY, c.state.value.phase)
        return c
    }

    private class FakeFetcher(
        private val failing: Set<String> = emptySet(),
    ) : ShareImageFetcher {
        val discarded = mutableListOf<String>()

        override suspend fun discard(url: String) {
            discarded += url
        }

        override suspend fun fetch(url: String): ByteArray? =
            when {
                url in failing -> null
                url == ProductShareLogicTest.IMG1 -> "img1".encodeToByteArray()
                url == ProductShareLogicTest.IMG2 -> "img2".encodeToByteArray()
                else -> null
            }
    }

    private class RecordingHandoff : ShareHandoff {
        val payloads = mutableListOf<SharePayload>()

        override suspend fun handOff(payload: SharePayload): Boolean {
            payloads += payload
            return true
        }
    }

    private class Pending(
        val call: ApiCall,
        val ownership: CallOwnership,
        val result: CompletableDeferred<ApiResult>,
    )

    private class FakeApi : PageApi {
        val calls = mutableListOf<Pending>()
        val cancelled = mutableListOf<CallOwnership>()

        override suspend fun send(call: ApiCall): ApiResult {
            val pending = Pending(call, call.ownership!!, CompletableDeferred())
            calls += pending
            return pending.result.await()
        }

        override fun cancelOwned(owner: CallOwnership) {
            cancelled += owner
        }

        override fun epochs(): CallEpochs = CallEpochs(0, 0)

        fun succeed(index: Int) {
            calls[index].result.complete(ApiResult.Success(ProductShareLogicTest.materials(linkId = "link-${index + 1}"), TRACE, null))
        }

        fun transportFailure(index: Int) {
            calls[index].result.complete(ApiResult.TransportFailure("disconnect", null, calls[index].call.idempotencyKey, false))
        }

        fun fail(
            index: Int,
            code: Int,
            disableMillis: Long? = null,
        ) {
            val kind = if (disableMillis != null) ErrorEffectKind.DISABLE_BUTTON else ErrorEffectKind.PAGE_ACTION
            val effect = ErrorEffect(code, kind, ReplayMode.NONE, registerPending = false, disableMillis = disableMillis)
            val data = JsonObject(mapOf("platform" to JsonPrimitive("taobao")))
            calls[index].result.complete(ApiResult.Failure(code, "", data, TRACE, effect, calls[index].call.idempotencyKey))
        }
    }

    private companion object {
        const val TRACE = "trace-000789"
    }
}
