package com.couli.app.routing

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliTheme
import com.couli.generated.DefaultTexts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 升级提示页（本端没有页面、未发布的路由都落到这里）：打不开商店时不给没反应的【去更新】，只说明并能返回；能打开时走外壳给的同一条商店出口，
 * 真正打开失败时收起按钮改成说明。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class UpgradePromptPageTest {
    @get:Rule
    val rule = createComposeRule()

    private var opens = 0
    private var backs = 0

    private fun show(
        canOpen: Boolean,
        opened: Boolean = true,
    ) {
        val store =
            UpgradeStore(canOpen = { canOpen }) {
                opens += 1
                opened
            }
        rule.setContent { CouliTheme { UpgradePromptPage(store) { backs += 1 } } }
    }

    private fun text(key: String) = checkNotNull(DefaultTexts.text(key)) { key }

    @Test
    fun withoutAStoreThePageExplainsAndOffersOnlyTheWayBack() {
        show(canOpen = false)
        rule.onNodeWithTag(UPGRADE_PAGE_TAG).assertIsDisplayed()
        rule.onNodeWithText(text("app_update.unavailable")).assertIsDisplayed()
        rule.onNodeWithText(text("app_update.go_store")).assertDoesNotExist()

        rule.onNodeWithContentDescription(text("web_page.back")).performClick()
        assertEquals(1, backs)
        assertEquals(0, opens)
    }

    @Test
    fun withAStoreTheButtonOpensItOncePerTap() {
        show(canOpen = true)
        rule.onNodeWithText(text("error.10405")).assertIsDisplayed()
        rule.onNodeWithText(text("app_update.unavailable")).assertDoesNotExist()
        rule.onNodeWithText(text("app_update.go_store")).performClick()
        assertEquals(1, opens)
        rule.onNodeWithText(text("app_update.go_store")).assertIsDisplayed()
    }

    @Test
    fun whenTheStoreFailsToOpenTheButtonGivesWayToTheExplanation() {
        show(canOpen = true, opened = false)
        rule.onNodeWithText(text("app_update.go_store")).performClick()
        rule.onNodeWithText(text("app_update.unavailable")).assertIsDisplayed()
        rule.onNodeWithText(text("app_update.go_store")).assertDoesNotExist()
        assertEquals(1, opens)
    }
}
