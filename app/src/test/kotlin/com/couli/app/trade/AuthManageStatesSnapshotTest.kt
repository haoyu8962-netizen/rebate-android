@file:Suppress("MagicNumber")

package com.couli.app.trade

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.trade.AuthManageVisualHost.Companion.BIND
import com.couli.app.trade.AuthManageVisualHost.Companion.GRANT
import com.couli.core.network.ApiResult
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 授权管理页新增状态的截图：正在确认授权结果（浅 / 深 / 200%）、两个都没授权、断网。已有 34 张见 [AuthManageVisualSnapshotTest]。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AuthManageStatesSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { AuthManageVisualHost(rule) }

    @After fun tearDown() = host.close()

    @Test fun confirming() = confirming("auth-manage-confirming-light")

    @Test
    @Config(qualifiers = "w390dp-h844dp-night-xhdpi")
    fun confirmingDark() = confirming("auth-manage-confirming-dark", dark = true)

    @Test fun confirmingFont200W390() = confirming("auth-manage-confirming-font200-w390-light", fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun confirmingFont200W320() = confirming("auth-manage-confirming-font200-w320-light", fontScale = 2f)

    @Test fun bothUnbound() {
        host.launch("both_unbound")
        shot("auth-manage-both-unbound-light")
    }

    @Test fun disconnected() {
        host.launchListError(ApiResult.TransportFailure("disconnect", null, null, false))
        shot("auth-manage-disconnected-light")
    }

    private fun confirming(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.api.sticky[GRANT] = AuthManageVisualFixtures.grant("taobao_web_code")
        host.launch("both_unbound", dark = dark, fontScale = fontScale)
        host.tap(host.grantTag("taobao"))
        assertEquals("前提：绑定已提交", 1, host.api.count(BIND))
        shot(name)
    }

    private fun shot(name: String) {
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(300)
        rule.onRoot().captureRoboImage("src/test/snapshots/auth-manage-v/$name.png")
    }
}
