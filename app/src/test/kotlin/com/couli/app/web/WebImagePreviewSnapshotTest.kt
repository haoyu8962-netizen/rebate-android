@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.web

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.bridge.BridgeUi
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.couli.core.designsystem.ProductImageLoader
import com.couli.feature.web.TrustedWebConfig
import com.couli.feature.web.TrustedWebScreen
import com.couli.generated.DefaultTexts
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 网页经 media.previewImage 打开的全屏看图：看得见图、没加载出来，浅色、深色、320 宽 200% 字号。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebImagePreviewSnapshotTest {
    @get:Rule val rule = createComposeRule()

    @Test fun pictureLight() = capture("light")

    @Test fun pictureDark() = capture("dark", dark = true)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun pictureNarrowFont200() = capture(NARROW_NAME)

    @Test fun failedLight() = capture("light", broken = true)

    @Test fun failedDark() = capture("dark", dark = true, broken = true)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun failedNarrowFont200() = capture(NARROW_NAME, broken = true)

    private fun capture(
        name: String,
        dark: Boolean = false,
        broken: Boolean = false,
    ) {
        var ui: BridgeUi? = null
        rule.setContent {
            CompositionLocalProvider(LocalProductImageLoader provides ProductImageLoader { if (broken) null else poster() }) {
                CouliTheme(darkTheme = dark) {
                    TrustedWebScreen(
                        url = "$TRUSTED/invite",
                        config = TrustedWebConfig(setOf(TRUSTED), emptySet(), "1.0.0"),
                        hostFactory = { containerUi, _ ->
                            ui = containerUi
                            null
                        },
                        onOpenExternal = {},
                        onClose = {},
                    )
                }
            }
        }
        settle()
        rule.runOnUiThread { checkNotNull(ui).previewImages(List(3) { "https://img.example.test/$it.png" }, 1) }
        settle()
        if (broken) rule.onNodeWithText(checkNotNull(DefaultTexts.text("state.retry"))).assertExists()
        captureScreenRoboImage("src/test/snapshots/web-v/preview-${if (broken) "failed" else "picture"}-$name.png")
    }

    private fun settle() =
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }

    /** 竖版海报：上半一种颜色、下半一种颜色，看得出有没有被裁切或拉伸。 */
    private fun poster() =
        Bitmap
            .createBitmap(300, 450, Bitmap.Config.ARGB_8888)
            .also { bitmap ->
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.rgb(255, 224, 178))
                canvas.drawRect(0f, 225f, 300f, 450f, Paint().apply { color = Color.rgb(128, 203, 196) })
                canvas.drawCircle(150f, 225f, 80f, Paint().apply { color = Color.WHITE })
            }.asImageBitmap()

    private companion object {
        const val TRUSTED = "https://h5.example.test"
        const val NARROW = "w320dp-h844dp-xhdpi"
        const val NARROW_NAME = "320-font200-light"
    }
}
