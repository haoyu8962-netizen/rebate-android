package com.couli.app.product

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.search.AppSearch
import com.couli.app.search.SearchDraftTexts
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.ProductCardMapper
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiResult
import com.couli.core.network.ClientIdentity
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.ReplayMode
import com.couli.core.network.UnregisteredDevice
import com.couli.core.network.UpdateRaw
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ProductDetailController
import com.couli.feature.product.ProductDetailScreen
import com.couli.feature.product.ProductPageConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 详情取价时间按服务端校准后的时钟判断「是不是当天」（BR-TEXT-11、BR-PRICE-11）；限时禁用的计时仍用手机时钟。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w390dp-h844dp-xhdpi")
class DetailDisplayClockTest {
    @get:Rule val rule = createComposeRule()

    private val oldZone = TimeZone.getDefault()
    private val server = ProductVisualFixtures.now
    private var phone = server
    private val api = ProductVisualApi()

    @Before fun shanghai() = TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))

    @After fun restoreZone() = TimeZone.setDefault(oldZone)

    @Test fun aFastPhoneStillShowsTodaysQuoteAsToday() = assertQuoteFollowsTheServer(phoneOffset = DAY)

    @Test fun aSlowPhoneShowsYesterdaysQuoteWithItsDate() = assertQuoteFollowsTheServer(phoneOffset = -DAY, quoteAge = DAY)

    /** 报价在服务端时间的 [quoteAge] 之前取得；手机时钟偏 [phoneOffset]。显示的取价时间与服务端时间算出来的一致。 */
    private fun assertQuoteFollowsTheServer(
        phoneOffset: Long,
        quoteAge: Long = 0L,
    ) {
        phone = server + phoneOffset
        val card = staleCard(quotedAt = server - quoteAge)
        val expected = checkNotNull(ProductCardMapper.map(card, SearchDraftTexts, server).data.quotedAt)
        val byPhone = ProductCardMapper.map(card, SearchDraftTexts, phone).data.quotedAt
        assertNotEquals("两个时钟判出的日子不同，用例才有意义", expected, byPhone)
        api.answer = ApiResult.Success(card, ProductVisualApi.TRACE, null)

        rule.setContent { CouliTheme { ProductDetailScreen(config(card)) } }
        rule.waitForIdle()

        rule.onNodeWithText(expected, substring = true, useUnmergedTree = true).performScrollTo().assertExists()
        rule.onNodeWithText(checkNotNull(byPhone), substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun rateLimitStillCountsOnThePhoneClock() {
        lateinit var controller: ProductDetailController
        val limited = ErrorEffect(LIMITED, ErrorEffectKind.DISABLE_BUTTON, ReplayMode.NONE, false, disableMillis = MINUTE)
        api.answer = ApiResult.Failure(LIMITED, "", JsonObject(emptyMap()), ProductVisualApi.TRACE, limited, null)
        rule.setContent { CouliTheme { ProductDetailScreen(config(staleCard(server)) { controller = it }) } }
        rule.waitForIdle()

        rule.runOnIdle { assertFalse("禁用期内不重试", controller.retry()) }
        phone += MINUTE
        rule.runOnIdle { assertTrue("手机时钟走完就恢复，展示时钟没动也一样", controller.retry()) }
    }

    @Test fun theAppGivesTheServerClockForDisplayOnly() {
        MockWebServer().use { web ->
            web.start()
            phone = server + DAY
            val client =
                ApiClient(
                    identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
                    baseUrl = { web.url("/").toString() },
                    context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
                    device = UnregisteredDevice,
                    tokens = MemorySessionTokens(),
                    pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                    clock = { phone },
                    sleeper = {},
                )
            val gate = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
            val routing = AppRouting(ApplicationProvider.getApplicationContext<Context>(), gate)
            val store = ConfigStore({ null }, {}, { _, _ -> }, { server }, """{"features":{"flags":{}}}""")
            val search = AppSearch(client, store, routing, { PrivacyState.CONSENTED }, api = api)
            val route = RouteDestination("ProductDetail", """{"platform":"taobao","product_key":"tb:visual-milk"}""", false)
            val config = checkNotNull(search.productConfig(route, "entry") {})
            assertEquals("还没收到服务端时间：用手机时间", phone, config.displayClock())

            val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
            web.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setHeader("Date", date.format(Date(server)))
                    .setBody("""{"code":0,"msg":"","data":{},"trace_id":"trace-000001"}"""),
            )
            val call = Thread { client.execute(ApiCall("searchProducts", query = "q=milk&platform=taobao")) }.apply { start() }
            call.join(WAIT_MS)
            assertEquals(1, web.requestCount)
            assertEquals("收到之后按服务端时间", server / SECOND, config.displayClock() / SECOND)
            assertTrue("限流与连点仍按手机时钟", abs(config.clock() - System.currentTimeMillis()) < DAY / 2)
            assertTrue(abs(config.displayClock() - System.currentTimeMillis()) > DAY)
        }
    }

    private fun staleCard(quotedAt: Long): JsonObject {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'+08:00'", Locale.US).format(Date(quotedAt))
        return JsonObject(ProductVisualFixtures.card("stale") + ("quoted_at" to JsonPrimitive(iso)) + ("image" to JsonNull))
    }

    private fun config(
        card: JsonObject,
        bind: (ProductDetailController) -> Unit = {},
    ) = ProductPageConfig(
        api = api,
        texts = SearchDraftTexts,
        platform = (card.getValue("platform") as JsonPrimitive).content,
        productKey = (card.getValue("product_key") as JsonPrimitive).content,
        itemRef = null,
        context = {
            JsonObject(
                mapOf(
                    "loggedIn" to JsonPrimitive(true),
                    "privacy" to JsonPrimitive("consented"),
                    "platformStatus" to JsonPrimitive("on"),
                ),
            )
        },
        clock = { phone },
        displayClock = { server },
        bindController = bind,
    )

    private companion object {
        const val SECOND = 1_000L
        const val MINUTE = 60_000L
        const val DAY = 86_400_000L
        const val WAIT_MS = 30_000L
        const val LIMITED = 42901
    }
}
