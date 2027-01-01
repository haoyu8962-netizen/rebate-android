package com.couli.app.update

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 强更页与可关闭提示的标题、说明：后台下发的优先，没有时各用自己的兜底句（BR-TEXT-14 表 A 10405、表 C app_update.optional.*）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class UpdatePagesTest {
    @get:Rule val rule = createComposeRule()

    private val tooOld = text("error.10405")
    private val optionalBody = text("app_update.optional.body")

    @Test fun forceShowsTheServerTitleAndNotes() {
        force(UpdatePagesKit.force(UpdatePagesKit.TITLE, UpdatePagesKit.NOTES))
        heading(UpdatePagesKit.TITLE)
        UpdatePagesKit.lines.forEach { rule.onNodeWithText(it).assertIsDisplayed() }
        absent(tooOld)
    }

    @Test fun forceWithTitleOnlyExplainsWithTheFallback() {
        force(UpdatePagesKit.force(title = UpdatePagesKit.TITLE, notes = " \n "))
        heading(UpdatePagesKit.TITLE)
        rule.onNodeWithText(tooOld).assertIsDisplayed()
        absent(UpdateDraftTexts.NOTES_TITLE)
    }

    @Test fun forceWithNotesOnlyUsesTheFallbackAsTitle() {
        force(UpdatePagesKit.force(title = " ", notes = UpdatePagesKit.NOTES))
        heading(tooOld)
        rule.onAllNodesWithText(tooOld).assertCountEquals(1)
        UpdatePagesKit.lines.forEach { rule.onNodeWithText(it).assertIsDisplayed() }
    }

    @Test fun forceWithNeitherSaysTheFallbackOnce() {
        force(UpdatePagesKit.force())
        heading(tooOld)
        rule.onAllNodesWithText(tooOld).assertCountEquals(1)
        absent(UpdateDraftTexts.NOTES_TITLE)
    }

    @Test fun forceBeforeTheCheckAnswersSwitchesToTheServerTextsLater() {
        var ui by mutableStateOf(UpdatePagesKit.forceWithoutResult())
        rule.setContent { CouliTheme(darkTheme = false) { ForceUpdatePage(ui, UpdatePagesKit.actions) } }
        heading(tooOld)
        rule.onAllNodesWithText(tooOld).assertCountEquals(1)
        rule.runOnIdle { ui = UpdatePagesKit.force(UpdatePagesKit.TITLE, UpdatePagesKit.NOTES) }
        heading(UpdatePagesKit.TITLE)
        absent(tooOld)
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun longNotesScrollWhileTheButtonStays() {
        val notes = List(LONG_NOTES) { "第 ${it + 1} 条更新内容" }
        force(UpdatePagesKit.force(UpdatePagesKit.TITLE, notes.joinToString("\n")))
        rule.onNodeWithTag(FORCE_UPDATE_PRIMARY_TAG).assertIsDisplayed()
        rule.onNodeWithText(notes.last()).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag(FORCE_UPDATE_PRIMARY_TAG).assertIsDisplayed()
        rule.onNodeWithTag(FORCE_UPDATE_PRIVACY_TAG).assertIsDisplayed()
    }

    @Test fun promptShowsTheServerTitleAndNotes() {
        prompt(UpdatePagesKit.prompt(UpdatePagesKit.TITLE, "订单页可以按平台筛选"))
        rule.onNodeWithText(UpdatePagesKit.TITLE).assertIsDisplayed()
        rule.onNodeWithText("订单页可以按平台筛选").assertIsDisplayed()
        absent(optionalBody)
    }

    @Test fun promptWithoutTextsNamesTheRecommendedVersion() {
        prompt(UpdatePagesKit.prompt())
        rule.onNodeWithText("凑狸 2.0.0 已发布").assertIsDisplayed()
        rule.onNodeWithText(optionalBody).assertIsDisplayed()
        absent(tooOld)
    }

    @Test fun promptWithoutAVersionLeavesItOut() {
        prompt(UpdatePagesKit.prompt(recommended = null))
        rule.onNodeWithText("凑狸新版本已发布").assertIsDisplayed()
        absent(tooOld)
    }

    private fun force(ui: UpdateUi) = rule.setContent { CouliTheme(darkTheme = false) { ForceUpdatePage(ui, UpdatePagesKit.actions) } }

    private fun prompt(ui: UpdateUi) =
        rule.setContent { CouliTheme(darkTheme = false) { UpdatePromptDialog(ui = ui, onGoStore = {}, onLater = {}) } }

    private fun heading(text: String) = rule.onNode(hasText(text) and isHeading()).assertIsDisplayed()

    private fun absent(text: String) = rule.onAllNodesWithText(text).assertCountEquals(0)

    private fun text(key: String) = checkNotNull(DefaultTexts.text(key))

    private companion object {
        const val LONG_NOTES = 30
    }
}
