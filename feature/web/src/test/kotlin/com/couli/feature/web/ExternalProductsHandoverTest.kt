package com.couli.feature.web

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 第三方页移出组合、换识别入口时，旧入口当场作废，不再接新的命中；新入口不受牵连（BR-ATTR-29 ②(a)）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ExternalProductsHandoverTest {
    private val holder = ExternalWebHolder()

    @Test
    fun aPageOutOfSightHasNoEntryToPin() {
        val first = Products()
        holder.products = first
        assertNotNull("前提：看得见时能识别", holder.pinProducts())
        holder.releaseProducts(first)
        assertEquals("旧入口作废", 1, first.cancelled)
        assertNull("网页还活着，也没有入口可用", holder.pinProducts())
    }

    @Test
    fun replacingTheEntryCancelsOnlyTheOldOne() {
        val first = Products()
        val second = Products()
        holder.products = first
        holder.products = second
        holder.releaseProducts(first)
        assertEquals("旧入口作废", 1, first.cancelled)
        assertEquals("新入口照常", 0, second.cancelled)
        assertSame(second, holder.pinProducts())
    }

    @Test
    fun aHitCaughtWhileThePageIsLeavingIsNotKept() {
        val first = Products()
        first.onPin = { holder.releaseProducts(first) }
        holder.products = first
        assertNull("取入口的同时页面走了", holder.pinProducts())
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
