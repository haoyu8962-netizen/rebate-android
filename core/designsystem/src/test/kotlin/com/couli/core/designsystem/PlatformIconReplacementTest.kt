package com.couli.core.designsystem

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import java.awt.image.BufferedImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 后台替换的平台图标（BR-TEXT-24）：有就换掉包内图，没有就用包内图；大小、徽标的读屏名都不变。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h914dp-xxhdpi")
class PlatformIconReplacementTest(
    private val dark: Boolean,
) {
    @get:Rule val rule = createComposeRule()

    @get:Rule val temporary = TemporaryFolder()

    private var replaced by mutableStateOf(emptyMap<String, ImageBitmap>())
    private var code by mutableStateOf("taobao")

    private fun pixels(): BufferedImage {
        rule.waitForIdle()
        return rule.fx05aPixels("icon", temporary.root)
    }

    private fun BufferedImage.center() = getRGB(width / 2, height / 2)

    @Test
    fun theReplacementTakesTheBundledImagesPlaceAndGoesAwayWithTheConfig() {
        var size by mutableStateOf(PlatformIconSize.BADGE)
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalPlatformIconImages provides replaced) {
                    Column(Modifier.background(CouliColors.backgroundCanvas).testTag("icon")) { PlatformIcon(code, size = size) }
                }
            }
        }
        PlatformIconSize.entries.forEach { preset ->
            rule.runOnIdle {
                size = preset
                replaced = emptyMap()
            }
            val bundled = pixels()
            rule.runOnIdle { replaced = mapOf("taobao" to mark(Color.GREEN)) }
            val shown = pixels()
            assertEquals("替换图照原样显示，不着色", Color.GREEN, shown.center())
            assertNotEquals(bundled.center(), shown.center())
            rule.onNodeWithTag("icon").assertWidthIsEqualTo(preset.dp).assertHeightIsEqualTo(preset.dp)
            rule.runOnIdle { replaced = emptyMap() }
            assertFx05aPixelsEqual("$preset 恢复内置", bundled, pixels())
        }
    }

    @Test
    fun aReplacementOnlyAffectsItsOwnPlatform() {
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalPlatformIconImages provides replaced) {
                    Column(Modifier.background(CouliColors.backgroundCanvas).testTag("icon")) { PlatformIcon(code) }
                }
            }
        }
        rule.runOnIdle { code = "jd" }
        val bundled = pixels()
        rule.runOnIdle { replaced = mapOf("taobao" to mark(Color.GREEN)) }
        assertFx05aPixelsEqual("京东不变", bundled, pixels())
        // 包内没有天猫的图：后台发布了才有，撤掉后不占位置
        rule.runOnIdle {
            code = "tmall"
            replaced = mapOf("tmall" to mark(Color.GREEN))
        }
        rule.onNodeWithTag("icon").assertWidthIsEqualTo(PlatformIconSize.BADGE.dp)
        rule.runOnIdle { replaced = emptyMap() }
        rule.onNodeWithTag("icon").assertWidthIsEqualTo(0.dp)
    }

    @Test
    fun badgesKeepTheirNameAndLayout() {
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalPlatformIconImages provides replaced) {
                    Column(
                        Modifier.background(CouliColors.backgroundCanvas).padding(16.dp).testTag("matrix"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf("taobao" to "淘宝", "tmall" to "天猫", "jd" to "京东").forEach { (code, name) ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PlatformIcon(code, size = PlatformIconSize.HOME)
                                PlatformBadge(name = name, platformCode = code, modifier = Modifier.testTag(code))
                            }
                        }
                    }
                }
            }
        }
        val before = rule.onNodeWithTag("taobao").fetchSemanticsNode().size
        rule.runOnIdle { replaced = mapOf("taobao" to mark(Color.GREEN), "tmall" to mark(Color.MAGENTA)) }
        rule.waitForIdle()
        assertEquals(before, rule.onNodeWithTag("taobao").fetchSemanticsNode().size)
        rule.onNodeWithTag("taobao").assertContentDescriptionEquals("淘宝")
        rule.onNodeWithTag("tmall").assertContentDescriptionEquals("天猫")
        rule.onNodeWithTag("matrix").captureRoboImage("src/test/snapshots/platform-replaced-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        private const val EDGE = 224

        /** 测试用的图：透明底上一个纯色圆，不是任何平台的标识。 */
        private fun mark(color: Int): ImageBitmap {
            val bitmap = Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            Canvas(bitmap).drawCircle(EDGE / 2f, EDGE / 2f, EDGE / 2f, paint)
            return bitmap.asImageBitmap()
        }

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun parameters(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}
