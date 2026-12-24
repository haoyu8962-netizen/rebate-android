package com.couli.feature.product

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 【保存图片】的执行规则（08 BR-TEXT-14 表 C share.save_images）：提示按实际张数、去重、合并点击、离开即停。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ShareSaveRunnerTest {
    private val asked = mutableListOf<List<String>>()
    private val notices = mutableListOf<Pair<String, Map<String, String>>>()
    private val counts = mutableListOf<ShareSaveCount>()
    private var gate: CompletableDeferred<Unit>? = null
    private var failing = emptySet<String>()

    private val saver =
        ShareImageSaver { images, onResult ->
            asked += images.map { it.url }
            images.forEachIndexed { index, image ->
                onResult(index, image.url !in failing)
                gate?.await()
            }
        }

    private fun TestScope.runner(saver: ShareImageSaver? = this@ShareSaveRunnerTest.saver) =
        ShareSaveRunner(
            scope = backgroundScope,
            saver = { saver },
            bytes = { null },
            notify = { key, vars -> notices += key to vars },
            onFinished = { counts += it },
        )

    @Test
    fun theNoticeFollowsTheRealCount() =
        runTest {
            val runner = runner()
            failing = setOf("b", "c")
            runner.save(listOf("a", "b"))
            runCurrent()
            runner.save(listOf("c"))
            runCurrent()
            runner.save(listOf("d", "e"))
            runCurrent()
            val expected =
                listOf(
                    ShareKeys.SAVE_PARTIAL to mapOf("succeeded" to "1", "total" to "2"),
                    ShareKeys.SAVE_FAILED to emptyMap(),
                    ShareKeys.SAVED to mapOf("n" to "2"),
                )
            assertEquals(expected, notices)
            assertEquals(listOf(ShareSaveCount(2, 1, 1), ShareSaveCount(1, 0, 1), ShareSaveCount(2, 2, 0)), counts)
        }

    @Test
    fun savedImagesAreSkippedAndFailedOnesAreRetried() =
        runTest {
            val runner = runner()
            failing = setOf("b")
            runner.save(listOf("a", "b"))
            runCurrent()
            failing = emptySet()
            runner.save(listOf("a", "b", "c"))
            runCurrent()
            runner.save(listOf("c", "a"))
            runCurrent()
            assertEquals(listOf(listOf("a", "b"), listOf("b", "c")), asked)
            assertEquals(ShareKeys.SAVE_DEDUP_ALL, notices.last().first)
            assertEquals("只提示，不算一次保存", 2, counts.size)
            // 换一次进页：重新存
            val again = runner()
            again.save(listOf("a"))
            runCurrent()
            assertEquals(listOf("a"), asked.last())
        }

    @Test
    fun repeatedTapsRunOnceAndLeavingCountsTheRestAsCancelled() =
        runTest {
            gate = CompletableDeferred()
            val runner = runner()
            runner.save(listOf("a", "b", "c"))
            assertTrue(runner.saving.value)
            runCurrent()
            runner.save(listOf("a", "b", "c"))
            runCurrent()
            assertEquals(1, asked.size)
            runner.cancel()
            runCurrent()
            assertFalse(runner.saving.value)
            assertEquals(listOf(ShareSaveCount(3, 1, 0)), counts)
            assertEquals(2, counts.single().cancelled)
            assertTrue("离开后不再提示", notices.isEmpty())
        }

    @Test
    fun nothingHappensWithoutASaverOrASelection() =
        runTest {
            runner(saver = null).save(listOf("a"))
            runner().save(emptyList())
            runCurrent()
            assertTrue(asked.isEmpty() && notices.isEmpty() && counts.isEmpty())
            assertNull(gate)
        }
}
