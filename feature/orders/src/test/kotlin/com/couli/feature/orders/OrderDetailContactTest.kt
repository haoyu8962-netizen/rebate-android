package com.couli.feature.orders

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 点【联系客服】时的核对（BR-TEXT-05 细则「未知状态下不显示写动作按钮」）：本端不认识的状态不打开客服，认识的照常。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class OrderDetailContactTest {
    private class Session : OrderEnv {
        val contacts = mutableListOf<String>()
        val opened = mutableListOf<String>()

        override fun loggedIn() = true

        override fun sessionEpoch() = 1L

        override fun account() = "user-a"

        override fun helpLinks(): JsonObject? = null

        override fun copy(text: String) = true

        override fun open(
            route: String,
            params: JsonObject,
        ) {
            opened += route
        }

        override fun forceUpdate() = Unit

        override fun contactService(fromRoute: String) {
            contacts += fromRoute
        }
    }

    private class Sends : PageApi {
        var body = ""

        override suspend fun send(call: ApiCall): ApiResult = ApiResult.Success(Json.parseToJsonElement(body), "trace-000123", null)

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val session = Session()
    private val sends = Sends()
    private val controller = OrderDetailController(sends, session, cache = null, scope = scope, orderId = ORDER, clock = { NOW })

    @After fun close() = scope.cancel()

    private fun load(
        status: String,
        share: Boolean,
    ) {
        sends.body = detail(status, share)
        controller.load()
        assertEquals(OrderDetailPhase.CONTENT, controller.state.value.phase)
    }

    private fun contact() = controller.contactService(controller.state.value.version)

    @Test fun unknownShareOrderDoesNotOpenCustomerService() {
        load(UNKNOWN, share = true)
        assertFalse("分享单状态认不出，点了不打开客服", contact())
        assertTrue(session.contacts.isEmpty() && session.opened.isEmpty())
    }

    @Test fun unknownOwnOrderDoesNotOpenCustomerService() {
        load(UNKNOWN, share = false)
        assertFalse("自购单状态认不出，点了不打开客服", contact())
        assertTrue(session.contacts.isEmpty() && session.opened.isEmpty())
    }

    @Test fun orderHelpStillOpensForAnUnknownStatus() {
        load(UNKNOWN, share = true)
        controller.openOrderHelp(controller.state.value.version)
        assertEquals(listOf("Help"), session.opened)
        assertTrue(session.contacts.isEmpty())
    }

    @Test fun knownShareOrderAndReviewingOrderOpenCustomerServiceOnce() {
        load("WAITING", share = true)
        assertTrue(contact())
        load("REVIEWING", share = false)
        assertTrue(contact())
        assertEquals(listOf("OrderDetail", "OrderDetail"), session.contacts)
    }

    private companion object {
        const val ORDER = "ord-a"
        const val UNKNOWN = "SETTLING_V2"
        const val NOW = 1_760_000_000_000L

        fun detail(
            status: String,
            share: Boolean,
        ): String {
            val number = if (share) "\"masked_order_no\":\"3756****21\"" else "\"order_no\":\"3768888888888888888\""
            return """{"order_id":"$ORDER","platform":"taobao","title":"测试剃须刀","image_url":null,"pay_amount_fen":19900,"quantity":1,""" +
                """$number,"display_status":"$status","reason":null,"est_rebate_fen":100,"paid_at":"2026-10-01T10:00:00+08:00",""" +
                """"is_other_product":false,"product_key":null,"reason_action":["CONTACT_CS"],"timeline":[],""" +
                """"expected_credit_period":null,"credit_overdue":false,"actual_fen":null,"clawback_fen":null,""" +
                """"appeal_pending":false,"is_price_compare":false}"""
        }
    }
}
