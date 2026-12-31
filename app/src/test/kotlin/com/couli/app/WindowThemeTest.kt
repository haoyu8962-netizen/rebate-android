package com.couli.app

import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import android.util.TypedValue
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 窗口主题跟随系统深浅色：WebView 按它决定网页的 prefers-color-scheme（targetSdk 33 起），自有 H5 才能在系统深色下画成深色。
 * 系统的强制反色两种模式都不开，窗口底色取各自的画布色，冷启动不闪另一种底色。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class WindowThemeTest {
    @Test
    @Config(qualifiers = "notnight")
    fun lightSystemUsesALightWindowTheme() {
        val theme = mainActivityTheme()
        assertTrue("浅色系统：窗口主题是浅色", theme.flag(android.R.attr.isLightTheme))
        assertFalse("不开系统强制反色", theme.flag(android.R.attr.forceDarkAllowed))
        assertEquals("窗口底色是浅色画布", theme.resources.getColor(R.color.couli_window_background, theme), theme.windowBackground())
    }

    @Test
    @Config(qualifiers = "night")
    fun darkSystemUsesADarkWindowTheme() {
        val theme = mainActivityTheme()
        assertFalse("深色系统：窗口主题不是浅色，网页才会收到深色", theme.flag(android.R.attr.isLightTheme))
        assertFalse("不开系统强制反色", theme.flag(android.R.attr.forceDarkAllowed))
        assertEquals("窗口底色是深色画布", theme.resources.getColor(R.color.couli_window_background, theme), theme.windowBackground())
    }

    private fun mainActivityTheme(): Resources.Theme {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val id = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0).themeResource
        return app.resources.newTheme().apply { applyStyle(id, true) }
    }

    private fun Resources.Theme.flag(attr: Int): Boolean = resolve(attr).data != 0

    private fun Resources.Theme.windowBackground(): Int = resolve(android.R.attr.windowBackground).data

    private fun Resources.Theme.resolve(attr: Int): TypedValue =
        TypedValue().also { assertTrue("主题里有 ${resources.getResourceName(attr)}", resolveAttribute(attr, it, true)) }
}
