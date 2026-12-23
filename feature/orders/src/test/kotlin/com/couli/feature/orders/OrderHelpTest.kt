package com.couli.feature.orders

import com.couli.core.orders.OrderActionButton
import com.couli.core.orders.OrderDetailActions
import com.couli.core.orders.OrderJson
import com.couli.core.orders.OrderQuery
import com.couli.core.orders.PendingTrackCardView
import com.couli.core.orders.PendingTrackState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class OrderHelpTest {
    private val plain = PendingTrackCardView("jd", "a", "1", claimEntry = false, notificationRow = true)
    private val help = PendingTrackCardView("taobao", "b", "2", claimEntry = true, notificationRow = false)

    @Test fun exactlyOneLocationForEveryScopePinAndVisibleCardCombination() {
        val title = OrderHelpPlacement.TITLE
        val pinned = OrderHelpPlacement.PINNED
        val card = OrderHelpPlacement.CARD
        val cases =
            listOf(
                null to listOf(title, pinned, title, title),
                PendingTrackState() to listOf(title, pinned, title, title),
                PendingTrackState(listOf(plain)) to listOf(title, pinned, title, title),
                PendingTrackState(listOf(help)) to listOf(card, card, title, title),
                PendingTrackState(listOf(plain, help)) to listOf(card, card, title, title),
                PendingTrackState(listOf(plain.copy(claimEntry = true), help)) to listOf(card, card, title, title),
            )
        for ((state, expected) in cases) {
            assertEquals(
                expected,
                listOf(
                    orderHelpPlacement(OrderQuery.SELF, false, state),
                    orderHelpPlacement(OrderQuery.SELF, true, state),
                    orderHelpPlacement(OrderQuery.SHARE, false, state),
                    orderHelpPlacement(OrderQuery.SHARE, true, state),
                ),
            )
        }
    }

    @Test fun closingLastEligibleCardRestoresHeaderEvenWhenAnotherCardRemains() {
        val before = PendingTrackState(listOf(plain, help))
        val after = before.copy(cards = listOf(plain))
        assertEquals(OrderHelpPlacement.CARD, orderHelpPlacement(OrderQuery.SELF, true, before))
        assertEquals(OrderHelpPlacement.PINNED, orderHelpPlacement(OrderQuery.SELF, true, after))
        assertEquals(OrderHelpPlacement.TITLE, orderHelpPlacement(OrderQuery.SELF, false, after))
    }

    @Test fun retiredActionDoesNotConsumeAButtonSlotOrChangePriority() {
        val detail = OrderJson.lenientDetail(Json.parseToJsonElement("""{"display_status":"CREDITED"}""").jsonObject)

        fun actions(vararg raw: String) = OrderDetailActions.of(detail.copy(reasonAction = raw.toList())).buttons
        val withdraw = OrderActionButton("withdraw", "Withdraw", true)
        val reauth = OrderActionButton("reauth", "AuthManage", true)
        val contact = OrderActionButton("contact_cs", "Help", true)
        assertEquals(listOf(withdraw), actions("CLAIM"))
        assertEquals(listOf(reauth, withdraw.copy(primary = false)), actions("CLAIM", "REAUTH"))
        assertEquals(listOf(contact, withdraw.copy(primary = false)), actions("CONTACT_CS", "CLAIM"))
        assertEquals(listOf(reauth, contact.copy(primary = false)), actions("CLAIM", "REAUTH", "CONTACT_CS"))
    }
}
