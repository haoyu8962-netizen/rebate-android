package com.couli.app.product

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.router.PrivacyState
import com.couli.feature.product.ProductDetailScreen
import com.couli.generated.DefaultTexts
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 使用真实外壳装配，补充原独立商品卡快照没有覆盖的 APP-16 入口。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailActionsSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val fixture by lazy { DetailFavoriteTrendFixture(PrivacyState.CONSENTED) }

    @After fun close() {
        rule.runOnIdle { fixture.close() }
    }

    @Test fun guestCollapsed() {
        show()
        rule.onNodeWithTag("product_favorite").assertIsDisplayed()
        capture("guest-collapsed")
    }

    @Test fun selectedAndExpanded() {
        show()
        val star = rule.onNodeWithTag("product_favorite")
        star.performClick()
        rule.runOnIdle { fixture.finishLogin() }
        star.assertIsOn()
        rule.mainClock.advanceTimeBy(3000L)
        expand()
        rule.onNodeWithText(text("price_trend.mode.note")).assertIsDisplayed()
        capture("saved-expanded")
    }

    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun expandedWithLargeText() {
        show(large = true)
        expand()
        rule.onNodeWithText(text("price_trend.mode.note")).performScrollTo().assertIsDisplayed()
        capture("guest-expanded-dark-w320-font200")
    }

    private fun show(large: Boolean = false) {
        val config = fixture.attach()
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalProductImageLoader provides ProductVisualFixtures.images,
                LocalDensity provides Density(density.density, if (large) 2f else 1f),
            ) {
                CouliTheme(darkTheme = large) { ProductDetailScreen(config) }
            }
        }
        rule.waitForIdle()
    }

    private fun text(key: String): String = checkNotNull(DefaultTexts.text(key))

    private fun expand() {
        rule.onNodeWithTag("product_price_trend").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText(text("price_trend.mode")).assertIsDisplayed()
    }

    private fun capture(name: String) {
        rule.mainClock.advanceTimeBy(600L)
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("src/test/snapshots/product-app16/$name.png")
    }
}
