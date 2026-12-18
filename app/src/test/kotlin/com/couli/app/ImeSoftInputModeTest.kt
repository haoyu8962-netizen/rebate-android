package com.couli.app

import android.app.Application
import android.content.ComponentName
import android.view.WindowManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 键盘弹出时页面不被顶两次：MainActivity 是 edge-to-edge（enableEdgeToEdge），页面各自按键盘 inset 留白（imePadding / safeDrawingPadding）。
 * 清单必须声明 adjustResize——不声明时由系统自己选，三星 A54（Android 14）实测选的是 adjustPan：整体上推窗口，再叠上页面自己的留白
 * （AI 助手页标题被推出屏幕，输入框和键盘之间空出一大截）。这里读合并后的清单（debug / staging 的清单只合并深链 intent-filter，不得把它改回去）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ImeSoftInputModeTest {
    @Test
    @Suppress("DEPRECATION") // SOFT_INPUT_ADJUST_RESIZE 在 API 30 标为废弃（改用 inset），清单里的声明仍是这个值
    fun mainActivityDeclaresAdjustResizeInTheMergedManifest() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(
            "MainActivity 的 windowSoftInputMode 须为 adjustResize（实际 0x${Integer.toHexString(info.softInputMode)}）",
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
            info.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST,
        )
    }

    @Test
    fun adjustResizeStaysPairedWithEdgeToEdge() {
        // adjustResize 只在 edge-to-edge 下才是「窗口不缩、只发 inset」；两者要一起保留，页面的键盘留白才只生效一次
        val activity = File("src/main/kotlin/com/couli/app/MainActivity.kt").readText(Charsets.UTF_8)
        assertTrue("MainActivity.onCreate 须保留 enableEdgeToEdge()", "enableEdgeToEdge()" in activity)
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue(
            "src/main 的清单须在 MainActivity 上声明 android:windowSoftInputMode=\"adjustResize\"",
            Regex("""android:name="\.MainActivity"[^>]*android:windowSoftInputMode="adjustResize"""").containsMatchIn(manifest),
        )
        listOf("src/debug/AndroidManifest.xml", "src/staging/AndroidManifest.xml").forEach { path ->
            assertTrue("$path 不得另行声明 windowSoftInputMode", "windowSoftInputMode" !in File(path).readText(Charsets.UTF_8))
        }
    }
}
