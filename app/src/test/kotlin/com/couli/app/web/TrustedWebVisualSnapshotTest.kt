@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.web

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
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

/** 自有 H5 页外壳的四种状态画面（app-web-page §1）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrustedWebVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()

    private enum class State(
        val file: String,
    ) {
        LOADING("loading"),
        OFFLINE("offline"),
        FAILED("failed"),
        MAINTENANCE("maintenance"),
    }

    @Test fun loadingLight() = capture(State.LOADING, "light")

    @Test fun loadingDark() = capture(State.LOADING, "dark", dark = true)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun loadingNarrowFont200() = capture(State.LOADING, NARROW_NAME, title = LONGEST)

    @Test fun offlineLight() = capture(State.OFFLINE, "light")

    @Test fun offlineDark() = capture(State.OFFLINE, "dark", dark = true)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun offlineNarrowFont200() = capture(State.OFFLINE, NARROW_NAME)

    @Test fun failedLight() = capture(State.FAILED, "light")

    @Test fun failedDark() = capture(State.FAILED, "dark", dark = true)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun failedNarrowFont200() = capture(State.FAILED, NARROW_NAME)

    @Test fun maintenanceLight() = capture(State.MAINTENANCE, "light")

    @Test fun maintenanceDark() = capture(State.MAINTENANCE, "dark", dark = true)

    @Test
    @Config(qualifiers = NARROW, fontScale = 2f)
    fun maintenanceNarrowFont200() = capture(State.MAINTENANCE, NARROW_NAME)

    private fun capture(
        state: State,
        name: String,
        dark: Boolean = false,
        title: String = "help.title",
    ) {
        val failing = state == State.OFFLINE || state == State.FAILED
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                TrustedWebScreen(
                    url = "$TRUSTED/help",
                    // 没有可信源时不加载，直接是失败态
                    config = TrustedWebConfig(if (failing) emptySet() else setOf(TRUSTED), emptySet(), "1.0.0"),
                    hostFactory = { _, _ -> null },
                    onOpenExternal = {},
                    onClose = {},
                    defaultTitle = text(title),
                    underMaintenance = { state == State.MAINTENANCE },
                    isOffline = { state == State.OFFLINE },
                )
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
        rule.waitForIdle()
        when (state) {
            State.LOADING -> rule.onNode(hasContentDescription(text("state.loading"))).assertExists()
            State.OFFLINE -> rule.onNodeWithText(text("net.unavailable")).assertExists()
            State.FAILED -> rule.onNodeWithText(text("h5.load_failed")).assertExists()
            State.MAINTENANCE -> rule.onNodeWithText(text("web_page.maintenance")).assertExists()
        }
        captureScreenRoboImage("src/test/snapshots/web-v/${state.file}-$name.png")
    }

    private fun text(key: String): String = checkNotNull(DefaultTexts.text(key))

    private companion object {
        const val TRUSTED = "https://h5.example.test"
        const val NARROW = "w320dp-h844dp-xhdpi"
        const val NARROW_NAME = "320-font200-light"
        const val LONGEST = "agreement.title"
    }
}
