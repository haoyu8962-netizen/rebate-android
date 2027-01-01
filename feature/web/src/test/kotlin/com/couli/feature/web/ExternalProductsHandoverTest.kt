package com.couli.feature.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 第三方页移出组合、换识别入口时，旧入口当场作废，不再接新的命中；新入口不受牵连（BR-ATTR-29 ②(a)）。 */
class ExternalProductsHandoverTest {
    private val slot = ProductsSlot()

    @Test
    fun aPageOutOfSightHasNoEntryToPin() {
        val first = Products()
        slot.current = first
        assertNotNull("前提：看得见时能识别", slot.pin())
        slot.release(first)
        assertEquals("旧入口作废", 1, first.cancelled)
        assertNull("网页还活着，也没有入口可用", slot.pin())
    }

    @Test
    fun replacingTheEntryCancelsOnlyTheOldOne() {
        val first = Products()
        val second = Products()
        slot.current = first
        slot.current = second
        slot.release(first)
        assertEquals("旧入口作废", 1, first.cancelled)
        assertEquals("新入口照常", 0, second.cancelled)
        assertSame(second, slot.pin())
    }

    @Test
    fun aHitCaughtWhileThePageIsLeavingIsNotKept() {
        val first = Products()
        first.onPin = { slot.release(first) }
        slot.current = first
        assertNull("取入口的同时页面走了", slot.pin())
    }

    private class Products : ExternalProducts {
        var cancelled = 0
        var onPin: () -> Unit = {}

        override fun pin(): ExternalProducts = also { onPin() }

        override suspend fun open(
            url: String,
            onStarted: () -> Unit,
        ): ProductOpening = ProductOpening.Dropped

        override fun cancel() {
            cancelled += 1
        }
    }
}
