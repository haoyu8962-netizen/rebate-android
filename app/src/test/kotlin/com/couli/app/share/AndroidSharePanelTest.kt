package com.couli.app.share

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.service.chooser.ChooserResult
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.ShareReceiverActivity
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowToast

/** 系统分享面板（规划/04 §9「结果字段的语义」）：选了应用才算分享；关掉面板回来是取消；上一次面板迟到的回调不算到下一次头上。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidSharePanelTest {
    private class Opened(
        val chooser: Intent,
        val requestCode: Int,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: ActivityController<ComponentActivity>
    private lateinit var panel: AndroidSharePanel
    private val results = mutableListOf<SharePanelResult>()

    @Before
    fun start() {
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        panel = AndroidSharePanel { controller.get() }
    }

    @After
    fun close() = scope.cancel()

    @Test
    fun theSystemChooserCarriesTheContentAndLeavesOutOurOwnApp() {
        show("hello https://example.com/about")
        val chooser = opened().chooser
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        assertEquals("hello https://example.com/about", send.getStringExtra(Intent.EXTRA_TEXT))
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java).orEmpty()
        assertTrue("不分享给自己", ComponentName(controller.get(), ShareReceiverActivity::class.java) in excluded)
        assertTrue("还没选，不返回", results.isEmpty())
    }

    @Test
    fun choosingAnAppCountsAsShared() {
        show("a")
        val sheet = opened()
        controller.pause()
        idle()
        assertTrue(results.isEmpty())
        choose(sheet)
        assertEquals(listOf(SharePanelResult.CHOSEN), results)
        comeBack(sheet)
        assertEquals("回来之后不再变成取消", listOf(SharePanelResult.CHOSEN), results)
    }

    @Test
    fun comingBackWithoutChoosingIsACancel() {
        show("a")
        val sheet = opened()
        controller.pause()
        comeBack(sheet)
        assertEquals(listOf(SharePanelResult.DISMISSED), results)
    }

    @Test
    fun aLateChoiceFromTheFirstPanelDoesNotSettleTheSecond() {
        show("first")
        val first = opened()
        controller.pause()
        comeBack(first)
        assertEquals("前提：第一次已取消", listOf(SharePanelResult.DISMISSED), results)
        show("second")
        val second = opened()
        controller.pause()
        choose(first)
        assertEquals("第二次还没选", 1, results.size)
        choose(second)
        assertEquals(listOf(SharePanelResult.DISMISSED, SharePanelResult.CHOSEN), results)
    }

    @Test
    fun aChoiceAfterThePageGaveUpIsIgnored() {
        val job = show("a")
        val sheet = opened()
        controller.pause()
        job.cancel()
        idle()
        choose(sheet)
        comeBack(sheet)
        assertTrue(results.isEmpty())
    }

    @Test
    fun withoutAVisiblePageNothingOpens() {
        panel = AndroidSharePanel { null }
        show("a")
        assertEquals(listOf(SharePanelResult.UNAVAILABLE), results)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    /** 主页面不在前台时系统可能悄悄拦下启动：不去弹、不提示，直接按没弹出来结束；回到前台可以再分享。 */
    @Test
    fun aPageThatIsNotInFrontOpensNothingAndSaysNothing() {
        controller.pause()
        show("a", HINT)
        assertNull("不弹面板", shadowOf(controller.get()).nextStartedActivity)
        assertEquals(listOf(SharePanelResult.UNAVAILABLE), results)
        controller.resume()
        idleFor(OPEN_SECONDS * 2)
        assertEquals("只有一个结果", listOf(SharePanelResult.UNAVAILABLE), results)
        assertEquals("不提示", 0, ShadowToast.shownToastCount())
        results.clear()
        show("a")
        val sheet = opened()
        controller.pause()
        choose(sheet)
        assertEquals(listOf(SharePanelResult.CHOSEN), results)
    }

    @Test
    fun aPageTheUserCannotSeeOpensNothingAndSaysNothing() {
        controller.pause().stop()
        show("a", HINT)
        assertNull("不弹面板", shadowOf(controller.get()).nextStartedActivity)
        assertEquals(listOf(SharePanelResult.UNAVAILABLE), results)
        assertEquals("不提示", 0, ShadowToast.shownToastCount())
    }

    /** 没装微信改弹系统面板时要提示一次（BR-ID-04「未安装微信时」）。 */
    @Test
    fun aHintIsReallyShownOnceWithThePanel() {
        show("a", HINT)
        val sheet = opened()
        assertEquals(HINT, ShadowToast.getTextOfLatestToast())
        controller.pause()
        choose(sheet)
        comeBack(sheet)
        assertEquals("只提示一次", 1, ShadowToast.shownToastCount())
    }

    @Test
    fun withoutAHintNothingIsShown() {
        show("a")
        opened()
        assertEquals(0, ShadowToast.shownToastCount())
    }

    /** Android 15 起面板也会回报「复制」「编辑」这类操作：没有选应用，不算分享。 */
    @Test
    fun copyingOrEditingInThePanelIsNotSharing() {
        for (type in listOf(ChooserResult.CHOOSER_RESULT_COPY, ChooserResult.CHOOSER_RESULT_EDIT, ChooserResult.CHOOSER_RESULT_UNKNOWN)) {
            results.clear()
            show("a")
            val sheet = opened()
            controller.pause()
            answer(sheet, type)
            assertTrue("类型 $type 不算分享成功", results.isEmpty())
            comeBack(sheet)
            assertEquals("类型 $type", listOf(SharePanelResult.DISMISSED), results)
        }
    }

    @Test
    fun anAppReportedOnlyThroughTheTypedResultCountsAsShared() {
        show("a")
        val sheet = opened()
        controller.pause()
        answer(sheet, ChooserResult.CHOOSER_RESULT_SELECTED_COMPONENT, SystemShareSheet.CHAT)
        assertEquals(listOf(SharePanelResult.CHOSEN), results)
    }

    /** 系统没有让面板盖上来、也没有任何回调：到时限按没弹出来结束，之后不再有第二个结果。 */
    @Test
    fun aPanelTheSystemSilentlyBlocksFailsOnceAfterTenSeconds() {
        show("a")
        val sheet = opened()
        idleFor(OPEN_SECONDS - 1)
        assertTrue("没到时限，还在等", results.isEmpty())
        idleFor(2)
        assertEquals(listOf(SharePanelResult.UNAVAILABLE), results)
        controller.pause()
        choose(sheet)
        comeBack(sheet)
        assertEquals("迟到的选择和回到页面都不再算", listOf(SharePanelResult.UNAVAILABLE), results)
    }

    /** 连点两下：第一个面板还没盖上来时，第二次不再叠一个，也不提示；第一次照常等结果。 */
    @Test
    fun aSecondTapWhileThePanelIsOpeningDoesNotStackAnotherOne() {
        show("a")
        val sheet = opened()
        show("b", HINT)
        assertNull("不叠第二个面板", shadowOf(controller.get()).nextStartedActivityForResult)
        assertEquals("不提示", 0, ShadowToast.shownToastCount())
        assertEquals(listOf(SharePanelResult.UNAVAILABLE), results)
        controller.pause()
        choose(sheet)
        assertEquals(listOf(SharePanelResult.UNAVAILABLE, SharePanelResult.CHOSEN), results)
    }

    /** 关掉面板后马上再分享：不用等上一次的取消确认完，照样弹；时限到了没弹出来的也可以再试。 */
    @Test
    fun sharingAgainRightAfterClosingOrFailingOpensANewPanel() {
        show("a")
        opened()
        controller.pause()
        controller.resume()
        show("b")
        opened()
        idleFor(OPEN_SECONDS + 1)
        results.clear()
        show("c")
        val sheet = opened()
        controller.pause()
        choose(sheet)
        assertEquals(listOf(SharePanelResult.CHOSEN), results)
    }

    /** 上一次还在等选择回调时又开了一个：上一次照样按时结束，不跟着第二个面板一直等；两次各算各的。 */
    @Test
    fun theFirstShareSettlesOnTimeEvenWhenASecondPanelIsOpen() {
        show("a")
        opened()
        controller.pause()
        controller.resume()
        show("b")
        val second = opened()
        controller.pause()
        idleFor(SETTLE_SECONDS)
        assertEquals("第一次按时算取消", listOf(SharePanelResult.DISMISSED), results)
        choose(second)
        assertEquals(listOf(SharePanelResult.DISMISSED, SharePanelResult.CHOSEN), results)
    }

    /** 第一次的选择晚到一点，第二个面板已经打开：仍算第一次的。 */
    @Test
    fun aChoiceForTheFirstPanelStillCountsAfterTheSecondOpened() {
        show("a")
        val first = opened()
        controller.pause()
        controller.resume()
        show("b")
        val second = opened()
        controller.pause()
        choose(first)
        assertEquals(listOf(SharePanelResult.CHOSEN), results)
        comeBack(second)
        assertEquals(listOf(SharePanelResult.CHOSEN, SharePanelResult.DISMISSED), results)
    }

    /** 弹出途中系统出错：这一次失败，之后还能再分享。 */
    @Test
    fun aCrashWhileOpeningDoesNotBlockLaterShares() {
        val faulty = Robolectric.buildActivity(FaultyActivity::class.java).setup()
        panel = AndroidSharePanel { faulty.get() }
        faulty.get().broken = true
        val failures = mutableListOf<Throwable>()
        scope.launch { runCatching { panel.show(Intent(Intent.ACTION_SEND), null) }.onFailure { failures += it } }
        idle()
        assertEquals("前提：第一次出错", 1, failures.size)
        faulty.get().broken = false
        show("b")
        assertNotNull("再分享照常弹出", shadowOf(faulty.get()).nextStartedActivityForResult)
    }

    class FaultyActivity : ComponentActivity() {
        var broken = false

        override fun getApplicationContext(): Context = if (broken) error("system service died") else super.getApplicationContext()
    }

    @Test
    fun anOpenPanelWaitsAsLongAsTheUserTakes() {
        show("a")
        val sheet = opened()
        controller.pause()
        idleFor(OPEN_SECONDS * 6)
        assertTrue("面板开着，慢慢选", results.isEmpty())
        choose(sheet)
        assertEquals(listOf(SharePanelResult.CHOSEN), results)
    }

    /** 面板快到时限才盖上来：从盖上那一刻起不再计时。 */
    @Test
    fun aPanelThatCoversJustInTimeIsNotCutOff() {
        show("a")
        val sheet = opened()
        idleFor(OPEN_SECONDS - 1)
        controller.pause()
        idleFor(OPEN_SECONDS * 2)
        assertTrue("面板开着，慢慢选", results.isEmpty())
        comeBack(sheet)
        assertEquals(listOf(SharePanelResult.DISMISSED), results)
    }

    @Test
    fun turningThePhoneWhileChoosingStillCountsTheChoice() {
        val sheet = openThenTurn()
        choose(sheet)
        assertEquals(listOf(SharePanelResult.CHOSEN), results)
    }

    @Test
    fun turningThePhoneThenClosingThePanelIsACancel() {
        val sheet = openThenTurn()
        comeBack(sheet)
        assertEquals(listOf(SharePanelResult.DISMISSED), results)
    }

    /** 面板开着时旋转：主页面换成新实例，仍被面板盖着。 */
    private fun openThenTurn(): Opened {
        show("a")
        val sheet = opened()
        controller.pause().stop().destroy()
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().pause()
        idleFor(OPEN_SECONDS * 2)
        assertTrue("还在选", results.isEmpty())
        return sheet
    }

    private fun show(
        text: String,
        notice: String? = null,
    ): Job {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        return scope.launch { results += panel.show(send, notice) }.also { idle() }
    }

    private fun opened(): Opened {
        val started = shadowOf(controller.get()).nextStartedActivityForResult
        assertNotNull("弹出系统分享面板", started)
        return Opened(started.intent, started.requestCode)
    }

    /** 用户在面板里选了一个应用。 */
    private fun choose(sheet: Opened) {
        SystemShareSheet(controller.get(), sheet.chooser).choose()
        idle()
    }

    private fun answer(
        sheet: Opened,
        type: Int,
        app: ComponentName? = null,
    ) {
        SystemShareSheet(controller.get(), sheet.chooser).answer(type, app)
        idle()
    }

    /** 面板收起、回到页面；用带结果的方式弹出时系统另给一次「取消」。 */
    private fun comeBack(sheet: Opened) {
        if (sheet.requestCode >= 0) shadowOf(controller.get()).receiveResult(sheet.chooser, Activity.RESULT_CANCELED, null)
        controller.resume()
        idleFor(SETTLE_SECONDS)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun idleFor(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(seconds, TimeUnit.SECONDS)

    private companion object {
        /** 选择回调可能比回到页面晚一点到，判成取消之前允许等一小会儿。 */
        const val SETTLE_SECONDS = 5L

        /** 面板一直没盖上来时最多等多久。 */
        const val OPEN_SECONDS = 10L
        const val HINT = "share-hint"
    }
}
