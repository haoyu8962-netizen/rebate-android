package com.couli.app.orders

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.orders.OrderDraftTexts
import com.couli.feature.orders.OrderTags
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OrderDetailVisualReasonTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { OrderDetailVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun pendingRefundKeepsOriginalDescription() = pendingReason("REFUND")

    @Test fun pendingRightsKeepsOriginalDescription() = pendingReason("RIGHTS")

    // 合法字典说明含「提交」；不能再以整张状态卡禁词误伤它（r1 S2-1 / T2）。
    @Test fun pendingRelationInvalidKeepsLegalSubmissionWording() = pendingReason("RELATION_INVALID")

    private fun pendingReason(reason: String) {
        host.launch(
            OrderDetailVisualFixtures.change(
                OrderDetailVisualFixtures.detail("detail_appeal_pending"),
                "reason" to JsonPrimitive(reason),
            ),
        )
        rule.onNodeWithTag(OrderTags.DETAIL_APPEAL).assertExists()
        assertReasonTexts("order_detail.why_no_rebate", "order_reason.$reason.title", "order_reason.$reason.desc")
        assertEquals(1, host.api.calls.size)
    }

    /** OrderDetailAppealPending-v2.dc.html:32–36 / 同名 PNG：INVALID + BLACKLIST + 申诉中只留原因标题。 */
    @Test fun onlyIllustratedPendingInvalidBlacklistOmitsDescription() {
        host.launch(OrderDetailVisualFixtures.detail("detail_appeal_pending"))
        rule.onNodeWithTag(OrderTags.DETAIL_APPEAL).assertExists()
        assertReasonTexts("order_detail.why_no_rebate", "order_reason.BLACKLIST.title")
    }

    @Test fun blacklistWithoutPendingKeepsDescription() {
        host.launch(OrderDetailVisualFixtures.detail("detail_blacklist"))
        rule.onNodeWithTag(OrderTags.DETAIL_APPEAL).assertDoesNotExist()
        assertReasonTexts("order_detail.why_no_rebate", "order_reason.BLACKLIST.title", "order_reason.BLACKLIST.desc")
    }

    /** 说明「如有疑问可提交申诉」在申诉处理中不出（BR-TEXT-05 BLACKLIST 行），扣回同样；「已从余额扣除」保留。 */
    @Test fun pendingClawedBlacklistOmitsAppealHintButKeepsDeduction() {
        host.launch(
            OrderDetailVisualFixtures.change(
                OrderDetailVisualFixtures.detail("detail_clawed_back"),
                "reason" to JsonPrimitive("BLACKLIST"),
                "appeal_pending" to JsonPrimitive(true),
            ),
        )
        rule.onNodeWithTag(OrderTags.DETAIL_APPEAL).assertExists()
        assertReasonTexts("order_reason.BLACKLIST.title", "order_reason.clawed_back_extra")
    }

    /** 没有子原因的处罚单按 BR-TEXT-05 显示标题与说明。 */
    @Test fun invalidPunishWithoutSubreasonShowsTitleAndDescription() {
        host.launch(OrderDetailVisualFixtures.detail("detail_reason_02"))
        assertReasonTexts("order_detail.why_no_rebate", "order_reason.PUNISH.title", "order_reason.PUNISH.desc")
    }

    @Test fun clawedPunishWithoutSubreasonShowsDescriptionAndDeduction() {
        host.launch(OrderDetailVisualFixtures.detail("detail_reason_08"))
        assertEquals(
            listOf(text("order_reason.PUNISH.title"), text("order_reason.PUNISH.desc") + "；" + text("order_reason.clawed_back_extra")),
            reasonTexts(),
        )
    }

    /** 有子原因：「标题：子原因」一行，不再写原说明（BR-TEXT-05「子原因 reason_sub」）。 */
    @Test fun invalidSubreasonReplacesDescription() {
        sub("detail_reason_02", "FAKE_TRADE")
        assertEquals(listOf(text("order_detail.why_no_rebate"), "订单被联盟判定违规：虚假交易"), reasonTexts())
    }

    @Test fun refundAndRightsSubreasonsUseTheSameForm() {
        sub("detail_no_rebate", "AFTER_SETTLE")
        assertEquals(listOf(text("order_detail.why_no_rebate"), "订单已退款或取消：结算后退款"), reasonTexts())
    }

    @Test fun clawedSubreasonKeepsDeduction() {
        sub("detail_reason_08", "FAKE_TRADE")
        assertEquals(listOf("订单被联盟判定违规：虚假交易", text("order_reason.clawed_back_extra")), reasonTexts())
    }

    @Test fun unknownSubreasonFallsBackToDescriptionWithoutShowingTheCode() {
        sub("detail_reason_02", "FUTURE_SUB")
        assertReasonTexts("order_detail.why_no_rebate", "order_reason.PUNISH.title", "order_reason.PUNISH.desc")
    }

    private fun sub(
        fixture: String,
        code: String,
    ) = host.launch(OrderDetailVisualFixtures.change(OrderDetailVisualFixtures.detail(fixture), "reason_sub" to JsonPrimitive(code)))

    private fun text(key: String) = OrderDraftTexts.text(key)

    private fun assertReasonTexts(vararg keys: String) {
        assertEquals("原因区真实绘制文本必须精确匹配字典；不增造缺字段说明", keys.map { OrderDraftTexts.text(it) }, reasonTexts())
    }

    private fun reasonTexts() = rule.detailDrawn(OrderTags.DETAIL_REASON).map { it.result.layoutInput.text.text }
}
