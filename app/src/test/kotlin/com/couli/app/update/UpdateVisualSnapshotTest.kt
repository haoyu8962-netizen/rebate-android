@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.update

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 强更页（标题与说明的四种组合、暂时无法更新）与可关闭提示的截图。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpdateVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()

    private val full = UpdatePagesKit.force(UpdatePagesKit.TITLE, UpdatePagesKit.NOTES)

    @Test fun forceFull() = force("force-title-notes-light", full)

    @Test fun forceFullDark() = force("force-title-notes-dark", full, dark = true)

    @Test fun forceTitleOnly() = force("force-title-only-light", UpdatePagesKit.force(title = UpdatePagesKit.TITLE))

    @Test fun forceNotesOnly() = force("force-notes-only-light", UpdatePagesKit.force(notes = UpdatePagesKit.NOTES))

    @Test fun forceFallback() = force("force-fallback-light", UpdatePagesKit.forceWithoutResult())

    @Test fun forceUnavailableDark() = force("force-unavailable-dark", UpdatePagesKit.force(unavailable = true), dark = true)

    @Test
    @Config(fontScale = 2f)
    fun forceFont200() = force("force-title-notes-font200-w390-light", full)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi", fontScale = 2f)
    fun forceFallbackFont200Narrow() = force("force-fallback-font200-w320-light", UpdatePagesKit.forceWithoutResult())

    @Test fun promptFallback() = prompt("prompt-fallback-light")

    @Test fun promptFallbackDark() = prompt("prompt-fallback-dark", dark = true)

    private fun force(
        name: String,
        ui: UpdateUi,
        dark: Boolean = false,
    ) {
        rule.setContent {
            CouliTheme(darkTheme = dark) { ForceUpdatePage(ui, UpdatePagesKit.actions, deleteLabelKey = UpdateTexts.DELETE_ACCOUNT) }
        }
        rule.onNodeWithTag(FORCE_UPDATE_PRIMARY_TAG).assertIsDisplayed()
        captureScreenRoboImage("$DIR/$name.png")
    }

    private fun prompt(
        name: String,
        dark: Boolean = false,
    ) {
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas)) {
                    UpdatePromptDialog(ui = UpdatePagesKit.prompt(), onGoStore = {}, onLater = {})
                }
            }
        }
        rule.onNodeWithTag(UPDATE_PROMPT_TAG).assertIsDisplayed()
        captureScreenRoboImage("$DIR/$name.png")
    }

    private companion object {
        const val DIR = "src/test/snapshots/update-v"
    }
}
