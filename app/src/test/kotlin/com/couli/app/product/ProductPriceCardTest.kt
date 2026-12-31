package com.couli.app.product

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.DETAIL_TITLE_TAG
import com.couli.core.designsystem.ModalFocus
import com.couli.core.network.ApiResult
import com.couli.feature.product.ProductTags
import com.couli.feature.trade.CardPatch
import java.time.Duration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 详情的价格卡、优惠说明、店铺卡与锚点标签（app-product-detail §2，BR-PRICE-03、04，BR-PROD-04，BR-CALC-17）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductPriceCardTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun theFirstScreenHasOneMainPriceAndKeepsTheRebateOnTheButton() {
        launch("jd_no_coupon_single")
        inCard("券前", 0)
        inCard("无券", 0)
        inCard("预估返", 0)
        inCard("¥", 1)
        rule.onNodeWithTag(ProductTags.PRICE_LABELS).assertDoesNotExist()
        assertTrue(
            rule
                .onNodeWithTag(ProductTags.BUY)
                .fetchSemanticsNode()
                .readableText()
                .contains("预估返"),
        )
    }

    @Test fun couponEndIsWrittenOnlyWhenTheServerGivesAFutureTime() {
        launch("tb_coupon_range", """{"coupon_end_at":"2099-01-02T23:59:00+08:00"}""")
        rule.onNodeWithText("¥10 券 · 2099-01-02 23:59 前有效", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("10 元 券 · 2099-01-02 23:59 前有效").assert(hasClickAction())
        listOf("null", "\"2020-01-02T23:59:00+08:00\"", "\"soon\"").forEach { end ->
            change("""{"coupon_end_at":$end}""")
            rule.onNodeWithText("¥10 券", useUnmergedTree = true).assertExists()
            rule.onNodeWithText("前有效", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun theOldCouponEndNeverSticksToAnotherCoupon() {
        val card = launch("tb_coupon_range", COUPON_END)
        // 复核：原券失效，换成另一张券；先只有新券后价，再由重取补齐券额
        val open = json("""{"new_final_price_fen":5178,"availability":"coupon_gone"}""")
        rule.runOnIdle { host.controller.updateProduct { CardPatch.apply(it, open) } }
        rule.waitForIdle()
        rule.onNodeWithTag(ProductTags.COUPON).assertDoesNotExist()
        refresh(card + json("""{"price_fen":5678,"coupon_fen":500,"final_price_fen":5178}"""), CardPatch::fill)
        couponReads("¥5 券")
        // 整卡重新加载：券额和时间来自同一次返回，照写
        refresh(card + json("""{"coupon_fen":600,"coupon_end_at":"2099-03-04T23:59:00+08:00"}""")) { _, fresh -> fresh }
        couponReads("¥6 券 · 2099-03-04 23:59 前有效")
    }

    @Test fun theOldCouponEndIsDroppedWhenARefreshOnlyBringsAnotherAmount() {
        val card = launch("tb_coupon_range", COUPON_END)
        refresh(card + json("""{"coupon_fen":500,"coupon_end_at":null}""")) { shown, fresh ->
            JsonObject(shown + ("coupon_fen" to fresh.getValue("coupon_fen")))
        }
        couponReads("¥5 券")
    }

    @Test fun theCouponEndStaysWhenTheCouponDidNotChange() {
        val card = launch("tb_coupon_range", COUPON_END)
        rule.runOnIdle {
            host.controller.updateProduct { CardPatch.apply(it, json("""{"new_rebate_min_fen":100,"new_rebate_max_fen":200}""")) }
        }
        refresh(card, CardPatch::fill)
        couponReads("¥10 券 · 2099-01-02 23:59 前有效")
    }

    @Test fun startingPriceSaysSoAndNeverAddsTheSpecNote() {
        launch("tb_coupon_range", """{"price_spec_hint":"price_from"}""")
        rule.onNodeWithText("¥46.78 起", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("券后 46.78 元 起").assertExists()
        rule.onNodeWithText("规格以下单页为准").assertDoesNotExist()
    }

    @Test fun plusNoteNeedsBothJdAndTheSwitch() {
        val note = "PLUS 会员购买部分商品可能无返利"
        launch("jd_no_coupon_single")
        rule.onNodeWithText(note).assertDoesNotExist()
        host.plusNote = true
        change("""{"stale":false}""")
        host.refresh()
        change("""{"sales_text":"1"}""")
        rule.onNodeWithText(note).assertIsDisplayed()
        host.updateTo("tb_coupon_range")
        rule.onNodeWithText(note).assertDoesNotExist()
    }

    @Test fun presaleShowsItsTagAndNoteInTheLabelRow() {
        launch("presale")
        listOf("预售", "定金与尾款以下单页为准").forEach {
            rule.onNode(hasText(it) and hasAnyAncestor(hasTestTag(ProductTags.PRICE_LABELS)), useUnmergedTree = true).assertExists()
        }
    }

    @Test fun couponSheetShowsTheThreeServerAmountsAndReturnsFocus() {
        // 三个数故意对不上：客户端照接口原值写，不相减
        launch("tb_coupon_range", """{"price_fen":9900,"coupon_fen":1000,"final_price_fen":4678}""")
        rule.onNodeWithTag(ProductTags.COUPON).performClick()
        val sheet = hasAnyAncestor(hasTestTag(ProductTags.COUPON_SHEET))
        listOf("优惠说明", "券前价", "¥99", "优惠券", "-¥10", "券后", "¥46.78", "点购买时自动带上这张券。").forEach {
            rule.onNode(hasText(it) and sheet, useUnmergedTree = true).assertExists()
        }
        rule.onNode(hasText("有效", substring = true) and sheet, useUnmergedTree = true).assertDoesNotExist()
        rule.onNode(hasText("知道了") and hasClickAction()).performClick()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(ModalFocus.RESTORE_DELAY_MILLIS + 500)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ModalFocus.RESTORE_DELAY_MILLIS + 500))
        rule.waitForIdle()
        rule.onNodeWithTag(ProductTags.COUPON_SHEET).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.COUPON).assertIsFocused()
        assertTrue(host.buys.isEmpty())
    }

    @Test fun pddSheetUsesGroupPriceNames() {
        launch("pdd_coupon")
        rule.onNodeWithTag(ProductTags.COUPON).performClick()
        val sheet = hasAnyAncestor(hasTestTag(ProductTags.COUPON_SHEET))
        listOf("拼单券前价", "优惠券", "拼单券后").forEach { rule.onNode(hasText(it) and sheet, useUnmergedTree = true).assertExists() }
    }

    @Test fun customerServiceStaysWhenAiIsOff() {
        launch("tb_coupon_range")
        rule.runOnIdle { host.aiVisible.value = false }
        rule.onNodeWithTag(ProductTags.ASK_AI).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.CUSTOMER_SERVICE).assertIsDisplayed().performClick()
        assertEquals(1, host.services)
        assertEquals(0, host.asks)
    }

    @Test fun salesAreShownOnlyForPddAndOnlyWhenGiven() {
        launch("pdd_coupon", """{"sales_text":"10万+"}""")
        rule.onNodeWithText("销量（以平台返回为准）10万+").assertIsDisplayed()
        change("""{"sales_text":null}""")
        rule.onNodeWithText("销量", substring = true).assertDoesNotExist()
        host.updateTo("tb_coupon_range")
        change("""{"sales_text":"10万+"}""")
        rule.onNodeWithText("销量", substring = true).assertDoesNotExist()
    }

    @Test fun storeCardFollowsThePlatformAndCannotBeTapped() {
        val scores =
            """"shop_scores":[{"key":"lgst","value":"高"},{"key":"desc","value":"4.8"},{"key":"level","value":"4.9"},""" +
                """{"key":"future","value":"9"},{"key":"serv","value":" "}]"""
        launch("pdd_coupon", """{"shop_name":"样例店","shop_entry":true,$scores}""")
        rule.onNodeWithContentDescription("拼多多店铺，样例店").assertExists()
        store("描述 4.8", 1)
        store("物流 高", 1)
        store("服务", 0)
        store("4.9", 0)
        change("""{"platform":"jd"}""")
        store("店铺等级 4.9", 1)
        store("描述", 0)
        change("""{"platform":"taobao","shop_type":"tmall"}""")
        rule.onNodeWithContentDescription("天猫店铺，样例店").assertExists()
        store("4.", 0)
        change("""{"shop_type":null,"shop_name":null}""")
        rule.onNodeWithContentDescription("淘宝店铺，店铺").assertExists()
        store("平台暂未提供店铺信息", 1)
        rule.onNode(hasClickAction() and hasAnyAncestor(hasTestTag(ProductTags.STORE))).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.STORE).assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsActions.OnClick))
        rule.onNodeWithText("进店").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w390dp-h640dp-xhdpi")
    fun tabsScrollToTheirSectionAndFollowTheScroll() {
        launch("tb_coupon_range")
        tab("商品").assertIsSelected()
        tab("店铺").performClick()
        rule.waitForIdle()
        tab("店铺").assertIsSelected()
        rule.onNodeWithTag(ProductTags.STORE).assertIsDisplayed()
        rule.onNodeWithTag(DETAIL_TITLE_TAG).performTouchInput { swipeDown(startY = 0f, endY = 3_000f) }
        rule.waitForIdle()
        tab("商品").assertIsSelected()
        tab("店铺").performClick()
        rule.waitForIdle()
        tab("商品").performClick()
        rule.waitForIdle()
        tab("商品").assertIsSelected()
        rule.onNodeWithTag("product_hero").assertIsDisplayed()
    }

    @Test fun tabsAreAbsentWithoutABuyableProduct() {
        launch("tb_coupon_range")
        rule.onNodeWithTag(ProductTags.ANCHORS).assertIsDisplayed()
        host.updateTo("tb_off_shelf")
        rule.onNodeWithTag(ProductTags.ANCHORS).assertDoesNotExist()
        rule.onNodeWithTag(ProductTags.STORE).assertDoesNotExist()
        host.api.fail(50401)
        rule.runOnIdle { host.controller.reload() }
        rule.onNodeWithTag(ProductTags.ERROR).assertExists()
        rule.onNodeWithTag(ProductTags.ANCHORS).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h1800dp-xhdpi")
    fun allLabelsWrapWithoutClippingAtDoubleFontOnANarrowScreen() {
        host.plusNote = true
        launch("jd_no_coupon_single", ALL_LABELS, fontScale = 2f)
        listOf("¥10 券 · 2099-01-02 23:59 前有效", "预售", "定金与尾款以下单页为准", "规格以下单页为准", "PLUS 会员购买部分商品可能无返利").forEach {
            rule.onNodeWithText(it, useUnmergedTree = true).performScrollTo().assertNoTextOverflow()
        }
        val tag = rule.onNodeWithTag(ProductTags.COUPON).fetchSemanticsNode()
        assertTrue("命中区", tag.touchBoundsInRoot.height >= 48 * tag.layoutInfo.density.density)
        listOf("商品", "店铺").forEach { rule.onNodeWithText(it, useUnmergedTree = true).assertNoTextOverflow() }
    }

    private fun tab(label: String) = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab) and hasText(label))

    private fun inCard(
        text: String,
        count: Int,
    ) = rule
        .onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ProductTags.PRICE_CARD)), useUnmergedTree = true)
        .assertCountEquals(count)

    private fun store(
        text: String,
        count: Int,
    ) = rule
        .onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag(ProductTags.STORE)), useUnmergedTree = true)
        .assertCountEquals(count)

    private fun launch(
        name: String,
        extra: String = "{}",
        fontScale: Float = 1f,
    ): JsonObject {
        val card = JsonObject(ProductVisualFixtures.card(name) + Json.parseToJsonElement(extra).jsonObject)
        host.api.answer = ApiResult.Success(card, ProductVisualApi.TRACE, null)
        host.launch(name, fontScale = fontScale)
        return card
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    /** 静默重取到 [fresh]，按 [merge] 落到页面。 */
    private fun refresh(
        fresh: Map<String, JsonElement>,
        merge: (JsonObject, JsonObject) -> JsonObject,
    ) {
        host.api.answer = ApiResult.Success(JsonObject(fresh), ProductVisualApi.TRACE, null)
        rule.runOnIdle { host.controller.refreshCard(merge) }
        rule.waitForIdle()
    }

    private fun couponReads(label: String) {
        rule.onNode(hasText(label) and hasAnyAncestor(hasTestTag(ProductTags.COUPON)), useUnmergedTree = true).assertExists()
    }

    private fun change(extra: String) {
        rule.runOnIdle { host.controller.updateProduct { JsonObject(it + Json.parseToJsonElement(extra).jsonObject) } }
        rule.waitForIdle()
    }

    internal companion object {
        const val COUPON_END = """{"coupon_end_at":"2099-01-02T23:59:00+08:00"}"""
        const val ALL_LABELS =
            """{"price_fen":5560,"coupon_fen":1000,"final_price_fen":4560,"coupon_end_at":"2099-01-02T23:59:00+08:00",""" +
                """"is_presale":true,"price_spec_hint":"spec_uncertain"}"""
    }
}
