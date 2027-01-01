package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.PRODUCT
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import com.couli.app.web.ExternalPageHarness.Companion.UNRESOLVED
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 识别期间的画面、第一个地址就是商品时的去留，以及先后点了两个商品。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageProductFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theUserSeesThatTheTapIsBeingHandled() =
        harness {
            open()
            val held = card("tb:first", held = true)
            tapLink(PRODUCT)
            assertRequests(1)
            assertShown(LOADING)
            held.release()
            assertTrue(reached { details().size == 1 })
            assertEquals(0, count(LOADING))
        }

    @Test
    fun aLaterProductReplacesTheOneStillBeingRecognized() =
        harness {
            open()
            val first = card("tb:first", held = true)
            tapLink(PRODUCT)
            assertRequests(1)
            card("tb:second")
            tapLink(OTHER)
            assertRequests(2)
            assertTrue(reached { details().isNotEmpty() })
            first.release()
            linger()
            assertEquals(listOf("tb:second"), details().map { it.getValue("product_key").jsonPrimitive.content })
            assertNoPrompt()
        }

    @Test
    fun comingBackFromTheDetailOfAFirstAddressLeavesNoEmptyContainer() =
        harness {
            card("tb:first")
            open(PRODUCT, loaded = false)
            assertTrue(reached { details().size == 1 })
            assertEquals(0, closes)
            cover()
            uncover()
            assertEquals("容器里没有网页，跟着关掉", 1, closes)
        }

    @Test
    fun aFirstAddressThatCannotBeRecognizedCanBeRetried() =
        harness {
            open(PRODUCT, loaded = false)
            assertRequests(1)
            assertTrue(reached { count(UNRESOLVED) == 1 })
            assertEquals(1, count(contentClose))
            card("tb:first")
            press(RETRY)
            assertRequests(2)
            assertTrue(reached { details().size == 1 })
            assertNeverLoaded()
        }

    @Test
    fun aFirstAddressCoveredWhileRecognizingWaitsForTheUser() =
        harness {
            val held = card("tb:first", held = true)
            open(PRODUCT, loaded = false)
            assertRequests(1)
            cover()
            held.release()
            linger()
            uncover()
            linger()
            assertEquals(0, opened.size)
            assertEquals("回来不自己再识别", 1, requests().size)
            press(RETRY)
            assertRequests(2)
            assertTrue(reached { details().size == 1 })
        }

    private fun harness(block: ExternalPageHarness.() -> Unit) = ExternalPageHarness(composeRule).use(block)

    private fun card(
        key: String,
        held: Boolean = false,
    ): ExternalPageWire.Reply {
        val row = """{"hit":{"platform":"taobao","kind":"url","raw":"$PRODUCT"},"card":{"product_key":"$key","platform":"taobao"}}"""
        return ExternalPageWire.results(row, held).also { ExternalPageWire.reply = it }
    }

    private companion object {
        const val OTHER = "https://item.shop-a.test/item.htm?id=2"
        const val LOADING = "state.loading"
    }
}
