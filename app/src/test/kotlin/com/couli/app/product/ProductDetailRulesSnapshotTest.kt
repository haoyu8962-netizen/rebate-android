package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.generated.DefaultTexts
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 规格限定语（BR-PROD-04）与进页无返利（BR-PRICE-08）的截图。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductDetailRulesSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun specUncertain() = specNote("state-spec-uncertain-light")

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun specUncertainFont200() = specNote("state-spec-uncertain-font200-w320-light", fontScale = 2f)

    @Test fun entryNoRebate() = noRebate("state-no-rebate-entry-light")

    @Test fun entryNoRebateDark() = noRebate("state-no-rebate-entry-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun entryNoRebateFont200() = noRebate("state-no-rebate-entry-font200-w320-light", fontScale = 2f)

    private fun specNote(
        name: String,
        fontScale: Float = 1f,
    ) {
        val card = JsonObject(ProductVisualFixtures.card() + ("price_spec_hint" to JsonPrimitive("spec_uncertain")))
        host.api.answer = ApiResult.Success(card, ProductVisualApi.TRACE, null)
        host.launch(fontScale = fontScale, statusBar = true)
        capture(name, "spec_min_price_note")
    }

    private fun noRebate(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.launch("tb_rebate_gone", dark = dark, fontScale = fontScale, statusBar = true)
        capture(name, "no_rebate.notice")
    }

    private fun capture(
        name: String,
        textKey: String,
    ) {
        rule.onNodeWithText(DefaultTexts.text(textKey).orEmpty()).assertExists()
        rule.onRoot().captureRoboImage("src/test/snapshots/product-v/$name.png")
    }
}
