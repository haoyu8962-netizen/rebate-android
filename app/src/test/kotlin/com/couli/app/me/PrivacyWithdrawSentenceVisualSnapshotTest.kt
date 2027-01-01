@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.me.MeTags
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 撤回同意确认框的另外三句（没有注销入口的安装包、没登录、从强更页进来）与同一情形的卡片说明。有注销入口的那一句见 PrivacyVisualSnapshotTest。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h864dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PrivacyWithdrawSentenceVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PrivacyVisualTestHost(rule) }

    @After fun tearDown() = host.close()

    @Test fun withoutADeletionEntry() {
        host.env.routes = setOf("Agreement", "Help")
        dialog("no-deletion-entry-light")
    }

    @Test fun guest() = dialog("guest-light", session = "privacy_guest")

    @Test fun guestDark() = dialog("guest-dark", session = "privacy_guest", dark = true)

    @Test fun forceUpdate() = dialog("force-update-light", session = "privacy_force_update")

    @Test
    @Config(qualifiers = "w320dp-h864dp-xhdpi")
    fun forceUpdateFont200W320() = dialog("force-update-font200-w320-light", session = "privacy_force_update", fontScale = 2f)

    private fun dialog(
        name: String,
        session: String = "privacy_member",
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.launchPrivacy(session = session, dark = dark, fontScale = fontScale)
        host.tap(MeTags.PRIVACY_WITHDRAW)
        assertTrue("确认框已显示", host.has(MeTags.WITHDRAW_DIALOG))
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(SETTLE_MS)
        captureScreenRoboImage("src/test/snapshots/privacy-withdraw/$name.png")
    }

    private companion object {
        const val SETTLE_MS = 600L
    }
}
