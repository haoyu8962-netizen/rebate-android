package com.couli.feature.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主文档加载提示的状态（[DocumentLoading]）：何时显示、何时收起；计时器换成手动触发。 */
class DocumentLoadingTest {
    private val changes = mutableListOf<Boolean>()
    private var timer: Runnable? = null
    private var timersStarted = 0
    private var stalls = 0
    private val loading =
        DocumentLoading(
            onChanged = { changes += it },
            onStalled = { stalls += 1 },
            startTimer = { task, delay ->
                assertEquals("最长 21 秒", 21_000L, delay)
                timer = task
                timersStarted += 1
            },
            stopTimer = { if (timer === it) timer = null },
        )

    @Test
    fun showsFromTheRequestUntilTheDocumentFinishes() {
        loading.begin(PAGE)
        assertTrue("请求发出就显示，不等新文档提交", loading.visible)
        loading.committed(PAGE)
        assertTrue(loading.visible)
        loading.finished(PAGE)
        assertFalse(loading.visible)
        assertEquals("只变两次", listOf(true, false), changes)
        assertEquals("计时器随之取消", null, timer)
    }

    @Test
    fun theInterceptorReportingTheSameRequestDoesNotRestartTheTimer() {
        loading.begin(PAGE)
        loading.begin("$PAGE#top")
        assertEquals(1, timersStarted)
        assertEquals(listOf(true), changes)
    }

    @Test
    fun timesOutAsStalledOnceAndALateCommitDoesNotBringItBack() {
        loading.begin(PAGE)
        checkNotNull(timer).run()
        assertFalse(loading.visible)
        assertEquals(1, stalls)
        loading.close()
        assertEquals("失败处理收起加载提示后，重试仍知道要重新请求哪个地址", PAGE, loading.stalledUrl)
        loading.committed(PAGE)
        assertEquals("文档到了就能照常刷新", null, loading.stalledUrl)
        loading.finished(PAGE)
        assertEquals("同一次加载收起后不再出现", listOf(true, false), changes)
        loading.begin(PAGE)
        assertTrue("下一次加载照常显示", loading.visible)
    }

    @Test
    fun aCommittedDocumentIsOnlyUncoveredWhenTimeRunsOut() {
        loading.begin(PAGE)
        loading.committed(PAGE)
        checkNotNull(timer).run()
        assertFalse(loading.visible)
        assertEquals("已经有内容，不算失败", 0, stalls)
        assertEquals(null, loading.stalledUrl)
    }

    @Test
    fun theErrorDocumentCommittedAfterAFailureDoesNotShowItAgain() {
        loading.begin(PAGE)
        loading.close()
        loading.committed(PAGE)
        assertFalse(loading.visible)
        loading.finished(PAGE)
        assertEquals(listOf(true, false), changes)
    }

    @Test
    fun finishingTheReplacedDocumentDoesNotHideTheNextOne() {
        loading.begin(PAGE)
        loading.committed(PAGE)
        loading.begin(NEXT)
        loading.finished(PAGE)
        assertTrue("旧文档被打断的完成回调不算新文档的", loading.visible)
        loading.finished(NEXT)
        assertFalse(loading.visible)
    }

    @Test
    fun aServerRedirectMovesTheAwaitedAddress() {
        loading.begin(PAGE)
        loading.redirected(NEXT)
        loading.finished(NEXT)
        assertFalse(loading.visible)
    }

    @Test
    fun aDocumentSeenOnlyAtCommitStillShowsAndFinishes() {
        loading.committed(PAGE)
        assertTrue(loading.visible)
        loading.finished(PAGE)
        assertFalse(loading.visible)
    }

    private companion object {
        const val PAGE = "https://h5.example.test/a"
        const val NEXT = "https://h5.example.test/b"
    }
}
