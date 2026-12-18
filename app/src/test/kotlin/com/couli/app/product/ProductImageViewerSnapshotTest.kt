package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 商品详情看大图的截图：浅色、深色、200% 字号。 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProductImageViewerSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun viewerLight() = capture("ProductImageViewer-light")

    @Test fun viewerDark() = capture("ProductImageViewer-dark", dark = true)

    @Test fun viewerFont200() = capture("ProductImageViewer-font200-w390", fontScale = 2f)

    private fun capture(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.launch(dark = dark, fontScale = fontScale)
        rule.onNodeWithTag("product_hero").performClick()
        rule.waitForIdle()
        captureScreenRoboImage("src/test/snapshots/product-v/$name.png")
    }
}
