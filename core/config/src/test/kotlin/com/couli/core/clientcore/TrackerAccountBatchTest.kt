package com.couli.core.clientcore

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 埋点真正上报（POST /v1/events）对队列的要求：一批只放同一个 user_id；登录账号的事件只在它自己登录时交给 sink，游客事件随时可交；
 * 触发上报可换到后台线程；读账号、设备号不占队列锁（网络层会在别的线程回头核对 ticket，拿队列锁）。
 */
class TrackerAccountBatchTest {
    private class Batch(
        val account: String?,
        val userIds: List<String?>,
        val ids: List<String>,
    )

    private var file: String? = null
    private var account: String? = null
    private var online = true
    private val batches = mutableListOf<Batch>()
    private val sink =
        TrackerSink { events, ticket ->
            val parsed = events.map { Json.parseToJsonElement(it).jsonObject }
            batches += Batch(ticket.account, parsed.map { it["user_id"]?.jsonPrimitive?.content }, parsed.map { it.eventId() })
            online
        }

    private fun JsonObject.eventId() = getValue("event_id").jsonPrimitive.content

    private fun queue(
        userId: () -> String? = { account },
        deviceId: () -> String? = { "device-fixture" },
        flushExecutor: Executor = Executor { it.run() },
        epochs: () -> Any? = { null },
        onWrite: () -> Unit = {},
    ) = TrackerQueue(
        readFile = { file },
        writeFile = {
            onWrite()
            file = it
        },
        sink = sink,
        privacy = PrivacyStateRaw.CONSENTED,
        userId = userId,
        deviceId = deviceId,
        platform = ClientPlatformRaw.ANDROID,
        appVersion = "1.0.0",
        sessionId = { "session-test" },
        clock = { 0L },
        canUpload = { true },
        flushExecutor = flushExecutor,
        epochs = epochs,
    )

    private fun TrackerQueue.trackOnce() = assertTrue(track(ClientEvents.appLaunch(page = "Home")))

    @Test
    fun aBatchHoldsTheEventsOfOneAccountOnly() {
        val queue = queue()
        queue.trackOnce()
        account = "A"
        repeat(2) { queue.trackOnce() }

        queue.flush()

        assertEquals(listOf(null, "A"), batches.map { it.account })
        assertEquals(listOf(listOf(null), listOf("A", "A")), batches.map { it.userIds })
        assertEquals(0, queue.queueSize)
    }

    /** 定时器每 10 秒来一次：没有可报的就不读会话（安全存储）。 */
    @Test
    fun theSessionIsNotReadWhenThereIsNothingToUpload() {
        var reads = 0
        val queue =
            queue(userId = {
                reads += 1
                account
            })
        queue.flush()
        assertEquals("队列是空的", 0, reads)

        queue.trackOnce()
        queue.flush()
        assertEquals(1, batches.size)
        reads = 0
        queue.flush()
        assertEquals("报完之后", 0, reads)
    }

    /** 受理之后、删批之前又有一次触发（定时器在别的线程）：同一批不再报一次。核对归属时、删批落盘那一刻各插一次。 */
    @Test
    fun aTriggerBetweenAcceptanceAndRemovalDoesNotSendTheBatchAgain() {
        lateinit var queue: TrackerQueue
        val moments = mutableListOf<String>()
        val trigger = { moment: String ->
            if (batches.isNotEmpty() && moment !in moments) {
                moments += moment
                queue.flush()
            }
        }
        queue =
            queue(
                epochs = {
                    trigger("核对归属")
                    null
                },
                onWrite = { trigger("删批落盘") },
            )
        queue.trackOnce()
        queue.flush()
        assertEquals("确实各插进来过一次", listOf("核对归属", "删批落盘"), moments)
        assertEquals(1, batches.size)
        assertEquals(0, queue.queueSize)
    }

    @Test
    fun eventsOfAnotherAccountWaitUntilThatAccountIsBack() {
        val queue = queue()
        account = "A"
        repeat(2) { queue.trackOnce() }
        account = "B"
        queue.trackOnce()

        queue.flush()

        assertEquals("只交 B 自己的", listOf<String?>("B"), batches.map { it.account })
        assertEquals("A 的留着", 2, queue.queueSize)

        account = null
        queue.flush()
        assertEquals("退出后也不交", 1, batches.size)

        account = "A"
        // 重启后归属从队列文件里读回
        val restarted = queue()
        restarted.flush()
        assertEquals(listOf<String?>("A", "A"), batches.last().userIds)
        assertEquals(0, restarted.queueSize)
    }

    @Test
    fun waitingEventsDoNotCountTowardsTheBatchTrigger() {
        val queue = queue()
        online = false
        account = "A"
        repeat(TrackerQueue.BATCH_SIZE) { queue.trackOnce() }
        batches.clear()
        online = true

        account = "B"
        repeat(TrackerQueue.BATCH_SIZE - 1) { queue.trackOnce() }
        assertTrue("B 不满 10 条不触发", batches.isEmpty())
        queue.trackOnce()

        assertEquals(TrackerQueue.BATCH_SIZE, batches.single().ids.size)
    }

    @Test
    fun aFailedBatchIsResentWithTheSameEventIds() {
        val queue = queue()
        repeat(3) { queue.trackOnce() }
        online = false
        queue.flush()
        online = true
        queue.flush()

        assertEquals(2, batches.size)
        assertEquals("重发沿用原 event_id", batches[0].ids, batches[1].ids)
    }

    @Test
    fun oneDamagedRecordDoesNotDropTheRest() {
        val queue = queue()
        repeat(2) { queue.trackOnce() }
        file = checkNotNull(file).replaceFirst("\"event\":\"{", "\"event\":\"<")

        queue().flush()

        assertEquals(1, batches.single().ids.size)
    }

    @Test
    fun theTriggerRunsOnTheInjectedExecutorAndIsNotQueuedTwice() {
        val tasks = ArrayDeque<Runnable>()
        val queue = queue(flushExecutor = { tasks += it })
        repeat(TrackerQueue.BATCH_SIZE + 3) { queue.trackOnce() }
        queue.requestFlush()

        assertTrue("采集线程上不调 sink", batches.isEmpty())
        assertEquals("已排队的不重复排", 1, tasks.size)

        tasks.removeFirst().run()
        assertEquals(0, queue.queueSize)
        queue.requestFlush()
        assertEquals("跑过之后可以再排", 1, tasks.size)
    }

    @Test
    fun aBrokenExecutorDoesNotBreakTrackingOrLaterTriggers() {
        var broken = true
        val queue = queue(flushExecutor = { if (broken) error("rejected") else it.run() })
        repeat(TrackerQueue.BATCH_SIZE) { queue.trackOnce() }
        assertTrue(batches.isEmpty())

        broken = false
        queue.requestFlush()
        assertEquals(1, batches.size)
    }

    @Test
    fun accountAndDeviceAreReadOutsideTheQueueLock() {
        lateinit var queue: TrackerQueue
        // 另一个线程此刻要拿队列锁（网络层核对 ticket）：读取方占着队列锁就等不到
        val expectFreeLock = {
            val free = runCatching { CompletableFuture.supplyAsync { queue.queueSize }.get(2, TimeUnit.SECONDS) }.isSuccess
            assertTrue("读账号 / 设备号时不占队列锁", free)
        }
        queue =
            queue(
                userId = {
                    expectFreeLock()
                    null
                },
                deviceId = {
                    expectFreeLock()
                    "device-fixture"
                },
            )
        queue.trackOnce()
        queue.flush()
        assertEquals(0, queue.queueSize)
    }

    @Test
    fun anEventReadAcrossAWithdrawalOrAnEnvironmentSwitchIsNotKept() {
        val withdrawnAndAgreedAgain = { queue: TrackerQueue ->
            queue.onPrivacyChanged(PrivacyStateRaw.BASIC_MODE)
            queue.onPrivacyChanged(PrivacyStateRaw.CONSENTED)
        }
        val switched = { queue: TrackerQueue -> queue.clear() }
        for (invalidate in listOf(switched, withdrawnAndAgreedAgain)) {
            lateinit var queue: TrackerQueue
            queue =
                queue(deviceId = {
                    invalidate(queue)
                    "device-of-the-old-environment"
                })
            assertFalse(queue.track(ClientEvents.appLaunch(page = "Home")))
            assertEquals(0, queue.queueSize)
            assertNull(file)
        }
    }
}
