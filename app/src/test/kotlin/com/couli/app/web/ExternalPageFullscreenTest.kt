package com.couli.app.web

import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ClipboardReviewCipher0724
import com.couli.app.web.ExternalPageHarness.Companion.BRAND
import com.couli.app.web.ExternalPageHarness.Companion.LOAD_FAILED
import com.couli.app.web.ExternalPageHarness.Companion.RETRY
import com.couli.feature.web.FULLSCREEN_TAG
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 第三方页全屏时打不开：先退出全屏再显示错误说明，打不开期间不再进全屏；没有显示错误说明的不打断正在看的视频。 */
@RunWith(AndroidJUnit4::class)
@Config(
    application = Application::class,
    sdk = [36],
    shadows = [ExternalPageWire::class, ExternalPageIsolation::class, ClipboardReviewCipher0724::class],
)
class ExternalPageFullscreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aRejectedCertificateLeavesFullscreen() = failsInFullscreen { certificateRejected(PICTURE) }

    @Test
    fun aPageThatCannotBeReachedLeavesFullscreen() = failsInFullscreen { pageFailed() }

    @Test
    fun aNextPageThatNeverArrivesLeavesFullscreen() =
        failsInFullscreen {
            follow(NEXT)
            assertEquals("还在等的时候照常看", 1, fullscreens())
            timePasses(LIMIT_MS)
        }

    private fun failsInFullscreen(fail: ExternalPageHarness.() -> Unit) =
        page {
            val exits = requestFullscreen()
            assertEquals("前提：全屏中", 1, fullscreens())
            assertEquals(0, exits())
            fail()
            assertShown(LOAD_FAILED)
            assertEquals("全屏内容不盖着错误说明", 0, fullscreens())
            assertEquals("告诉系统退出全屏，只说一次", 1, exits())
        }

    @Test
    fun fullscreenIsRefusedWhileFailedAndWorksAgainAfterARetry() =
        page {
            pageFailed()
            val refused = requestFullscreen()
            assertEquals(0, fullscreens())
            assertEquals("拒绝时也告诉系统", 1, refused())
            assertShown(LOAD_FAILED)
            press(RETRY)
            pageStarted(BRAND)
            val exits = requestFullscreen()
            assertEquals("重试成功后照常全屏", 1, fullscreens())
            assertEquals(0, exits())
        }

    /** 按返回退出全屏后系统还没回话，页面就打不开了：退出只告诉系统一次。 */
    @Test
    fun leavingFullscreenIsReportedOnceEvenIfThePageFailsRightAfter() =
        page {
            val exits = requestFullscreen(hidesAtOnce = false)
            systemBack()
            assertEquals("按一次返回就退出全屏", 0, fullscreens())
            pageFailed()
            assertShown(LOAD_FAILED)
            assertEquals(1, exits())
        }

    /** 一张图没加载出来、等下一页时当前网页的一张图证书被拒，都没有错误说明：不退出全屏。 */
    @Test
    fun aPictureThatFailsDoesNotInterruptFullscreen() =
        page {
            val exits = requestFullscreen()
            resourceFailed(PICTURE)
            follow(NEXT)
            certificateRejected(PICTURE)
            assertEquals(0, count(LOAD_FAILED))
            assertEquals(1, fullscreens())
            assertEquals(0, exits())
        }

    private fun ExternalPageHarness.fullscreens() = count(hasTestTag(FULLSCREEN_TAG))

    private fun page(block: ExternalPageHarness.() -> Unit) =
        ExternalPageHarness(composeRule).use {
            it.open()
            it.block()
        }

    private companion object {
        const val NEXT = "https://www.brand.test/next"
        const val PICTURE = "https://img.brand.test/a.png"

        /** 加载时限 21 秒再多一点。 */
        const val LIMIT_MS = 21_500L
    }
}
