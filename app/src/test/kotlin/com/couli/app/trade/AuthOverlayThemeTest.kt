package com.couli.app.trade

import android.app.Application
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/**
 * 授权中转页的窗口主题。debug 单测编不到中转页本身，这里取覆盖清单里写的那个主题，按页面同样的方式叠上浅色基底（`force = false`：只补缺的，
 * 已有的一项不覆盖），再读合成后的属性：
 * - h01、h02：弹窗文字与浅色弹窗底有足够对比，系统浅色、深色下相同，且系统不会把它强制反色；
 * - h03：仍是透明中转页：不画背景、没有标题、没有切换动画、不变暗、占满窗口；
 * - h04：清单里这一页只有名字、不导出、配置变化不重建和主题四项（没有单独的任务栈，最近任务里不多一项）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class AuthOverlayThemeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private val declaration: Element by lazy {
        val root =
            generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
                .first { File(it, "contract.lock").isFile }
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val activities = factory.newDocumentBuilder().parse(File(root, MANIFEST)).getElementsByTagName("activity")
        (0 until activities.length)
            .map { activities.item(it) as Element }
            .single { it.getAttributeNS(ANDROID, "name") == ACTIVITY }
    }

    /** 清单主题先套上，再补浅色基底缺的项；补的那份兼容主题在 debug 里没有，用它自己的平台基底代替。 */
    private val theme: Resources.Theme by lazy {
        val reference = declaration.getAttributeNS(ANDROID, "theme").removePrefix("@")
        val owner = reference.substringBefore(":style/", app.packageName)
        val style = app.resources.getIdentifier(reference.substringAfter("style/"), "style", owner)
        assertNotEquals("清单里的主题解析得到：$reference", 0, style)
        ContextThemeWrapper(app, style).theme.apply { applyStyle(android.R.style.Theme_Material_Light_NoActionBar, false) }
    }

    private fun value(attr: Int): TypedValue = TypedValue().also { theme.resolveAttribute(attr, it, true) }

    private fun flag(attr: Int): Boolean = value(attr).data != 0

    private fun color(attr: Int): Int {
        val attributes = theme.obtainStyledAttributes(intArrayOf(attr))
        return try {
            attributes.getColor(0, Color.TRANSPARENT)
        } finally {
            attributes.recycle()
        }
    }

    private fun assertReadable() {
        for ((name, attr) in TEXT) {
            val text = ColorUtils.compositeColors(color(attr), DIALOG_BACKGROUND)
            val contrast = ColorUtils.calculateContrast(text, DIALOG_BACKGROUND)
            assertTrue("$name 在浅色弹窗上的对比度 $contrast", contrast >= MIN_CONTRAST)
        }
        assertTrue("平台弹窗底也是浅色", ColorUtils.calculateLuminance(color(android.R.attr.colorBackground)) > LIGHT)
        assertTrue("窗口按浅色主题", flag(android.R.attr.isLightTheme))
        assertTrue("不许系统强制深色", !flag(android.R.attr.forceDarkAllowed))
    }

    @Test
    fun h01_dialogTextIsReadableOnTheLightDialog() = assertReadable()

    @Test
    @Config(qualifiers = "night")
    fun h02_dialogTextStaysReadableWhenTheSystemIsDark() = assertReadable()

    @Test
    fun h03_theWindowStaysATransparentFullSizeTrampoline() {
        assertTrue("透明窗口", flag(android.R.attr.windowIsTranslucent))
        val background = value(android.R.attr.windowBackground)
        assertEquals("不画背景", Color.TRANSPARENT, ColorDrawable(background.data).color)
        assertTrue("背景是颜色", background.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT)
        assertTrue("没有标题", flag(android.R.attr.windowNoTitle))
        assertEquals("标题下没有阴影", 0, value(android.R.attr.windowContentOverlay).resourceId)
        assertEquals("没有切换动画", android.R.style.Animation, value(android.R.attr.windowAnimationStyle).resourceId)
        assertTrue("不变暗", !flag(android.R.attr.backgroundDimEnabled))
        assertTrue("占满窗口，不是浮动窗口", !flag(android.R.attr.windowIsFloating))
    }

    @Test
    fun h04_theActivityDeclaresNothingBeyondNameThemeExportedAndConfigChanges() {
        val attributes = declaration.attributes
        val names = (0 until attributes.length).map { attributes.item(it).localName }.toSet()
        assertEquals(setOf("name", "theme", "exported", "configChanges"), names)
        assertEquals("false", declaration.getAttributeNS(ANDROID, "exported"))
        assertEquals(
            "配置变化不重建",
            setOf(
                "density",
                "fontScale",
                "keyboard",
                "keyboardHidden",
                "layoutDirection",
                "locale",
                "navigation",
                "orientation",
                "screenLayout",
                "screenSize",
                "smallestScreenSize",
                "uiMode",
            ),
            declaration.getAttributeNS(ANDROID, "configChanges").split("|").toSet(),
        )
        assertEquals("没有 intent-filter", 0, declaration.getElementsByTagName("*").length)
    }

    private companion object {
        const val MANIFEST = "app/src/baichuanSdk/AndroidManifest.xml"
        const val ACTIVITY = "com.couli.app.trade.baichuan.BaichuanAuthActivity"
        const val ANDROID = "http://schemas.android.com/apk/res/android"
        const val MIN_CONTRAST = 4.5
        const val LIGHT = 0.8

        /** 浅色弹窗的底色。 */
        const val DIALOG_BACKGROUND = Color.WHITE

        val TEXT =
            listOf(
                "正文" to android.R.attr.textColorPrimary,
                "次要文字" to android.R.attr.textColorSecondary,
                "前景" to android.R.attr.colorForeground,
            )
    }
}
