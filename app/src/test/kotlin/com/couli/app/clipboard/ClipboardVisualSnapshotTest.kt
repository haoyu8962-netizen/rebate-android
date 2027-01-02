@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.clipboard

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.clipboard.ClipboardUi
import com.couli.core.network.ApiResult
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A6/A16–18：真实 AppShell + ClipboardResultHost；先断言状态出现，禁止录空白背景。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1305dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClipboardVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val driver by lazy { ClipboardVisualDriver(rule) }

    @After fun close() = driver.close()

    @Test fun singleProductLight() {
        driver.launch()
        driver.parse()
        capture("HomeClipboardCard-v3-light", ClipboardScreens.CARD_LIST)
    }

    @Test
    @Config(qualifiers = "w390dp-h1047dp-xhdpi")
    fun singleProductDark() {
        driver.launch(dark = true)
        driver.parse()
        capture("HomeClipboardCardDark-v3-dark", ClipboardScreens.CARD_LIST)
    }

    @Test
    @Config(qualifiers = "w390dp-h2042dp-xhdpi")
    fun resultOneUnrecognized() {
        driver.launch()
        driver.parse(ClipboardVisualFixtures.unrecognized())
        capture("HomeClipboardResults-v3-1-light", ClipboardScreens.REFUSED + "_0")
    }

    @Test
    @Config(qualifiers = "w390dp-h2042dp-xhdpi")
    fun resultFourPriceUnavailable() {
        driver.launch()
        driver.parse(ClipboardVisualFixtures.cards(ClipboardVisualFixtures.card(availability = "price_unavailable")))
        capture("HomeClipboardResults-v3-4-light", ClipboardScreens.CARD_LIST)
    }

    @Test
    @Config(qualifiers = "w390dp-h2042dp-xhdpi")
    fun resultFiveNetworkFailure() {
        driver.launch()
        driver.parse(ApiResult.TransportFailure("io", null, null, false))
        capture("HomeClipboardResults-v3-5-light", ClipboardScreens.REFUSED + "_0")
    }

    @Test
    @Config(qualifiers = "w390dp-h1127dp-xhdpi")
    fun inviteBar() {
        driver.launch(guest = true)
        driver.invite()
        capture("HomeClipboardInvite-v3-light", ClipboardUi.PROMPT_BAR)
    }

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun productFont200Dark() {
        driver.launch(fontScale = 2f, dark = true)
        driver.parse()
        capture("HomeClipboardCard-v3-font200-w320-dark", ClipboardScreens.CARD_LIST)
    }

    /** 买不了的商品不出卡（BR-PRICE-08「无返利不出卡」、BR-PRICE-14）：一句话加【搜相似商品】。 */
    @Test fun noRebateLight() = refused("HomeClipboardNoRebate-light", ClipboardVisualFixtures.noRebate())

    @Test fun offShelfDark() = refused("HomeClipboardOffShelf-dark", ClipboardVisualFixtures.card("off_shelf"), dark = true)

    @Test fun noRebateFont200() = refused("HomeClipboardNoRebate-font200-light", ClipboardVisualFixtures.noRebate(), fontScale = 2f)

    /** 几件一起：买不了的各占一行、带上商品名，其余照常出卡。 */
    @Test fun severalWithRefused() = refused("HomeClipboardSeveralRefused-light", *several())

    @Test
    @Config(qualifiers = "w320dp-h1600dp-xhdpi")
    fun severalWithRefusedFont200() = refused("HomeClipboardSeveralRefused-font200-w320-dark", *several(), dark = true, fontScale = 2f)

    /** 结果还没回来：标题已经在，下面是骨架。 */
    @Test fun recognizingLight() {
        driver.launch()
        driver.waiting()
        capture("HomeClipboardRecognizing-light", ClipboardScreens.LOADING)
    }

    /** 两件都出卡：按钮写全「购买预估返 ¥x」，卡间一条线，最后两句口径。 */
    @Test fun twoProductsLight() = products("HomeClipboardTwo-light")

    @Test
    @Config(qualifiers = "w320dp-h1600dp-xhdpi")
    fun twoProductsFont200() = products("HomeClipboardTwo-font200-w320-dark", dark = true, fontScale = 2f)

    /** 单一返利金额：通宽的【购买预估返 ¥x】。 */
    @Test fun wholeButtonFont200() = products("HomeClipboardOneRebate-font200-light", count = 1, fontScale = 2f)

    @Test fun wholeButtonLight() = products("HomeClipboardOneRebate-light", count = 1)

    /** 提示条浮在底栏上方，大字号、窄屏也不挡底栏。 */
    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun inviteBarFont200Dark() {
        driver.launch(guest = true, fontScale = 2f, dark = true)
        driver.invite()
        capture("HomeClipboardInvite-font200-w320-dark", ClipboardUi.PROMPT_BAR)
    }

    /** 游客点【绑定】之后的轻提示。 */
    @Test
    @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun inviteSavedLight() {
        driver.launch(guest = true)
        driver.invite()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag(ClipboardUi.PROMPT_ACTION).performClick()
        rule.mainClock.advanceTimeBy(500)
        capture("HomeClipboardInviteSaved-light", ClipboardScreens.NOTICE)
    }

    private fun products(
        name: String,
        count: Int = 2,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        driver.launch(dark = dark, fontScale = fontScale)
        driver.parse(ClipboardVisualFixtures.cards(*Array(count) { ClipboardVisualFixtures.oneRebate("tb:visual-$it") }))
        capture(name, ClipboardScreens.CARD_LIST)
    }

    private fun several() =
        arrayOf(
            ClipboardVisualFixtures.noRebate(),
            ClipboardVisualFixtures.card(key = "tb:second"),
            ClipboardVisualFixtures.card("off_shelf", "tb:third"),
        )

    private fun refused(
        name: String,
        vararg cards: JsonObject,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        driver.launch(dark = dark, fontScale = fontScale)
        driver.parse(ClipboardVisualFixtures.cards(*cards))
        capture(name, ClipboardScreens.REFUSED + "_0")
    }

    private fun capture(
        name: String,
        tag: String,
    ) {
        rule.onNodeWithTag(tag).assertIsDisplayed()
        captureScreenRoboImage("src/test/snapshots/home-v/$name.png")
    }
}
