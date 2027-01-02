package com.couli.app.shell

import android.animation.ValueAnimator
import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.designsystem.CouliAnnouncer
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalCouliAnnouncer
import com.couli.generated.DefaultTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 底栏再点一次、换 Tab 的淡入，以及进入基本模式时的播报。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class TabShellMotionTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun onlyTappingTheCurrentTabAsksItToScrollToTop() {
        var selected by mutableStateOf(ShellTab.HOME)
        val again = mutableListOf<ShellTab>()
        rule.setContent {
            CouliTheme(darkTheme = false) {
                TabShell(selected = selected, onSelect = { selected = it }, tabRoot = {
                    val requests = LocalTabAgain.current
                    LaunchedEffect(requests) { requests.collect { tab -> again += tab } }
                })
            }
        }
        rule.onNodeWithText(ShellDraftTexts.TAB_HOME).performClick()
        rule.waitForIdle()
        assertEquals(listOf(ShellTab.HOME), again)
        rule.onNodeWithText(ShellDraftTexts.TAB_ORDERS).performClick()
        rule.waitForIdle()
        assertEquals("换到别的 Tab 不算再点一次", listOf(ShellTab.HOME), again)
        rule.onNodeWithText(ShellDraftTexts.TAB_ORDERS).performClick()
        rule.waitForIdle()
        assertEquals(listOf(ShellTab.HOME, ShellTab.ORDERS), again)
    }

    @Test
    fun eachTabOnlyHearsItsOwnRepeatedTap() {
        var selected by mutableStateOf(ShellTab.ORDERS)
        val heard = mutableListOf<ShellTab>()
        rule.setContent {
            CouliTheme(darkTheme = false) {
                TabShell(selected = selected, onSelect = { selected = it }, tabRoot = { tab ->
                    val requests = rememberTabAgain(tab)
                    LaunchedEffect(requests) { requests.collect { heard += tab } }
                })
            }
        }
        listOf(ShellDraftTexts.TAB_ORDERS, ShellDraftTexts.TAB_ME, ShellDraftTexts.TAB_ME).forEach {
            rule.onNodeWithText(it).performClick()
            rule.waitForIdle()
        }
        assertEquals(listOf(ShellTab.ORDERS, ShellTab.ME), heard)
    }

    @Test
    fun switchingTabsNeverKeepsTheOldPageAround() {
        assertTrue("这条用例要在动画开着时跑", ValueAnimator.areAnimatorsEnabled())
        var selected by mutableStateOf(ShellTab.HOME)
        rule.setContent {
            CouliTheme(darkTheme = false) {
                TabShell(selected = selected, onSelect = {}, tabRoot = { Text("page-$it", Modifier.fillMaxSize()) })
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        selected = ShellTab.ORDERS
        repeat(20) {
            rule.mainClock.advanceTimeByFrame()
            if (rule.onAllNodesWithText("page-ORDERS").fetchSemanticsNodes().isNotEmpty()) {
                rule.onAllNodesWithText("page-HOME").assertCountEquals(0)
            }
        }
        rule.onNodeWithText("page-ORDERS").assertExists()
    }

    @Test
    fun basicModeIsAnnouncedOnceAndNotAgainAfterComingBack() {
        val spoken = mutableListOf<String>()
        var covered by mutableStateOf(false)
        rule.setContent {
            CouliTheme(darkTheme = false) {
                CompositionLocalProvider(LocalCouliAnnouncer provides CouliAnnouncer { spoken += it }) {
                    val holder = rememberSaveableStateHolder()
                    if (!covered) {
                        holder.SaveableStateProvider("basic") {
                            BasicModePage(onSearch = {}, onSettings = {}, onEnableFullFunction = {}, content = {})
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val notice = DefaultTexts.text("privacy.basic_mode.notice").orEmpty()
        assertEquals(listOf(notice), spoken)
        covered = true
        rule.waitForIdle()
        covered = false
        rule.waitForIdle()
        rule.onNodeWithText(notice).assertExists()
        assertEquals("从搜索、设置返回不再读", listOf(notice), spoken)
    }
}
