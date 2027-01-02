package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.feature.product.ShareTags
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 离开分享商品页（F-SHARE-10、BR-TEXT-20 细则「分享页文案」）：页面出栈之后不再弹系统分享；App 切到后台不算离开，没完成的文案还在。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class ProductShareLeaveTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductShareHost(rule) }

    @After fun close() = host.close()

    private fun startSharing() {
        host.preparing = CountDownLatch(1)
        host.open("taobao")
        rule.onNodeWithTag(ShareTags.SHARE).performClick()
        host.settle()
        assertEquals("还在准备", 0, host.panels.size)
    }

    /** 点了【分享】、临时文件还在写就返回：写完也不弹系统分享面板。 */
    @Test fun leavingWhilePreparingNeverOpensTheSharePanel() {
        startSharing()
        host.pop()
        checkNotNull(host.preparing).countDown()
        host.linger()
        assertEquals("没有打开系统分享", 0, host.panels.size)
    }

    /** 条目离开回退栈之后，就不再算还在显示。 */
    @Test fun aPageThatLeftTheBackStackIsNoLongerShown() {
        host.open("taobao")
        val entry = checkNotNull(host.entryId)
        assertTrue("前提：还在回退栈里", host.share.shows(entry))
        host.pop()
        assertFalse(host.share.shows(entry))
    }

    /** 上面那一页退掉，下面那一页还算在显示；没有栈项的地方（拿不到条目号）不拦。 */
    @Test fun onlyThePageThatLeftIsNoLongerShown() {
        host.open("taobao")
        val below = checkNotNull(host.entryId)
        host.push("jd")
        val above = checkNotNull(host.entryId)
        assertTrue("前提：两页都在", below != above && host.share.shows(below) && host.share.shows(above))
        host.back()
        assertTrue("下面那一页", host.share.shows(below))
        assertFalse("退掉的那一页", host.share.shows(above))
        assertTrue("没有条目号", host.share.shows(null))
    }

    /** 没有离开：准备好照常弹一次。 */
    @Test fun stayingOpensTheSharePanelOnce() {
        startSharing()
        checkNotNull(host.preparing).countDown()
        host.waitUntil("系统分享打开了") { host.panels.size == 1 }
        host.linger()
        assertEquals(1, host.panels.size)
    }

    /** 收起没完成的文案，去别的 App 再回来：接着改的还是那一份。 */
    @Test fun anUnfinishedTextSurvivesAnotherApp() {
        host.open("taobao")
        rule.onNodeWithTag(ShareTags.EDIT).performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement(DRAFT)
        rule.onNodeWithContentDescription("收起").performClick()
        host.awayAndBack()
        rule.onNodeWithTag(ShareTags.EDIT_CONTINUE).performClick()
        host.settle()
        rule.onNode(hasSetTextAction()).assertTextContains(DRAFT)
    }

    private companion object {
        const val DRAFT = "自己写的一句"
    }
}
