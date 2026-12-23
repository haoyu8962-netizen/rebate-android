package com.couli.app.shell

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.core.privacy.PromptStage
import com.couli.generated.DefaultTexts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class PrivacyPromptCopyTest {
    @get:Rule val rule = createComposeRule()

    private val opened = mutableListOf<AgreementLink>()
    private val actions = PrivacyPromptActions({}, {}, {}, {}) { opened += it }

    @Test
    fun firstLaunchUsesContractParagraphsAndListNames() {
        rule.setContent { CouliTheme { PrivacyPromptDialog(PromptStage.FIRST, actions) } }
        rule.onNode(hasText(text("privacy.first_launch.title")) and isHeading()).assertIsDisplayed()
        text("privacy.first_launch.summary").lines().forEach { rule.onNodeWithText(it).assertExists() }
        listOf("privacy.list.collect", "privacy.list.share").forEach { key ->
            rule
                .onNodeWithText("《${text(key)}》")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
        }
        rule.runOnIdle { assertEquals(listOf(AgreementLink.COLLECT_LIST, AgreementLink.SDK_LIST), opened) }
    }

    @Test
    fun secondNoticeUsesContractTitleAndBody() {
        rule.setContent { CouliTheme { PrivacyPromptDialog(PromptStage.SECOND, actions) } }
        rule.onNode(hasText(text("privacy.second_notice.title")) and isHeading()).assertIsDisplayed()
        rule.onNodeWithText(text("privacy.second_notice.body")).assertIsDisplayed()
    }

    private fun text(key: String) = checkNotNull(DefaultTexts.text(key))
}
