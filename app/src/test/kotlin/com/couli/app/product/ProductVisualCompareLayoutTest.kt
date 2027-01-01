package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.purchase.pageTexts
import com.couli.feature.product.ProductTags
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 详情不再有比价原因行（BR-PRICE-07）：带不带比价原因，排法和能点的东西都一样。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductVisualCompareLayoutTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    private fun dropCause() {
        rule.runOnIdle { host.controller.updateProduct { JsonObject(it - "no_rebate_cause") } }
        rule.waitForIdle()
    }

    private fun clickable() = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { it.boundsInRoot }

    @Test fun theCauseAddsNoText() {
        host.launchCompare()
        val withCause = rule.pageTexts()
        dropCause()
        assertEquals(rule.pageTexts(), withCause)
    }

    @Test fun theCauseAddsNothingToClickAndBuyStillWorks() {
        host.launchCompare()
        val withCause = clickable()
        rule.onNodeWithTag(ProductTags.BUY).assertIsDisplayed().performClick()
        assertEquals(1, host.buys.size)
        assertEquals(0, host.similar.size)
        dropCause()
        assertEquals(clickable(), withCause)
    }
}
