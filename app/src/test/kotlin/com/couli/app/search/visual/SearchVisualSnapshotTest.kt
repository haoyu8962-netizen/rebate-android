package com.couli.app.search.visual

import android.app.Application
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.search.SearchTags
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 仅登记入口；不录制基准。半屏使用 captureScreenRoboImage，包含独立模态窗口。 */
@Suppress("TooManyFunctions")
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchVisualSnapshotTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SearchVisualHost(rule) }

    @After fun close() = host.close()

    @Test fun typingHistory() = capture("SearchTyping-v2-light", "history")

    @Test fun typingEmpty() = capture("SearchTyping-empty-light", "idle")

    @Test fun normal() = capture("Search-v2-light", "normal")

    @Test fun category() = capture("SearchCategory-v2-light", "category")

    @Test fun pdd() = capture("Search-pdd-light", "pdd")

    @Test fun price() = capture("SearchFilterPrice-v2-light", "price")

    @Test fun priceInvalid() = capture("SearchFilterPrice-invalid-light", "price_invalid")

    @Test fun emptyFallback() = capture("SearchEmpty-v2-light", "empty_fallback")

    @Test fun empty() = capture("SearchEmpty-no-fallback-light", "empty")

    @Test fun disclaimer() = capture("SearchDisclaimerNote-v2-light", "disclaimer")

    @Test fun loading() = capture("SearchLoading-light", "loading")

    @Test fun paging() = capture("SearchPaging-light", "paging")

    @Test fun error() = capture("SearchError-light", "error")

    @Test fun limited() = capture("Search42901-light", "limited")

    @Test fun pagingError() = capture("SearchPagingError-light", "paging_error")

    @Test fun disabled() = capture("SearchDisabled-light", "disabled")

    @Test fun oneOff() = capture("SearchOneOff-light", "one_off")

    @Test fun notice() = capture("SearchDisabledNotice-light", "notice")

    @Test fun stale() = capture("SearchStale-light", "stale")

    @Test fun offline() = capture("SearchOffline-light", "offline")

    @Test fun offlineDark() = capture("SearchOffline-dark", "offline", dark = true)

    @Test fun sortMenu() = sortMenu("SearchSortMenu-light")

    @Test fun sortMenuDark() = sortMenu("SearchSortMenu-dark", dark = true)

    @Test fun sortMenuFont200() = sortMenu("SearchSortMenu-font200w390", fontScale = 2f)

    @Test fun priceInvalidDark() = capture("SearchFilterPrice-invalid-dark", "price_invalid", dark = true)

    @Test fun priceInvalidFont200() = capture("SearchFilterPrice-invalid-font200w390", "price_invalid", fontScale = 2f)

    @Test fun disabledDark() = capture("SearchDisabled-dark", "disabled", dark = true)

    @Test fun disabledFont200() = capture("SearchDisabled-font200w390", "disabled", fontScale = 2f)

    @Test fun noticeDark() = capture("SearchDisabledNotice-dark", "notice", dark = true)

    @Test fun noticeFont200() = capture("SearchDisabledNotice-font200w390", "notice", fontScale = 2f)

    @Test fun pagingErrorDark() = capture("SearchPagingError-dark", "paging_error", dark = true)

    @Test fun pagingErrorFont200() = capture("SearchPagingError-font200w390", "paging_error", fontScale = 2f)

    /** 没同意隐私政策：说明和页面都不提粘贴。 */
    @Test fun noticeWithoutPaste() {
        host.paste = false
        capture("SearchDisabledNotice-basic-light", "notice")
    }

    @Test fun disabledWithoutPaste() {
        host.paste = false
        capture("SearchDisabled-basic-light", "disabled")
    }

    @Test fun refused() = refused("SearchRefused-light")

    @Test fun refusedDark() = refused("SearchRefused-dark", dark = true)

    /** 320 宽加两倍字：原因与按钮都完整。 */
    @Test
    @Config(qualifiers = "w320dp-h956dp-xhdpi")
    fun refusedLargeText() = refused("SearchRefused-font200-w320-light", code = 30121, fontScale = 2f)

    @Test fun unavailablePrice() = capture("SearchPriceUnavailable-light", "price_unavailable")

    @Test fun longTitle() = capture("SearchLongTitle-light", "long_title")

    @Test fun longPrice() = capture("SearchLongPrice-light", "long_price")

    /** 菜单是弹层，captureScreenRoboImage 截不到，从弹层节点截。 */
    private fun sortMenu(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        host.launch("normal", dark, fontScale)
        rule.onNodeWithTag(SearchTags.SORT).performClick()
        rule.waitForIdle()
        rule.onNode(isPopup()).captureRoboImage("src/test/snapshots/search-v/$name.png")
    }

    /** 第一张卡买不了：移走后剩下的卡与一句原因 +【搜相似商品】。 */
    private fun refused(
        name: String,
        code: Int = 30141,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) = capture(name, "normal", dark, fontScale) {
        rule.runOnIdle {
            host.controller.refuse(
                host.controller.state.value.items
                    .first(),
                code,
            )
        }
        rule.waitForIdle()
    }

    private fun capture(
        name: String,
        scenario: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
        then: () -> Unit = {},
    ) {
        host.launch(scenario, dark, fontScale)
        then()
        rule.mainClock.autoAdvance = false
        rule.mainClock.advanceTimeBy(300)
        captureScreenRoboImage("src/test/snapshots/search-v/$name.png")
    }
}
