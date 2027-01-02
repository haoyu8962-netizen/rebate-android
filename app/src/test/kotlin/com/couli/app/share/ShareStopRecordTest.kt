package com.couli.app.share

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.config.AppEnvironment
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.SharedPreferencesNamespaceCleaner
import com.couli.feature.product.ProductShareConfig
import com.couli.feature.product.ShareHandoff
import com.couli.feature.trade.webCodeAccountTag
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 本机按账号、平台存着的停用记录（BR-ID-17、BR-ATTR-10）：停用之前发出的幂等键，App 进程重启之后也不放行；记录先写进文件再让各页停下；
 * 读不出、写不进按更严的来；不存账号原文，不会一直变多，切换环境时清掉。页面重建用哪个键见 [ProductShareKeyRestoreTest]。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class ShareStopRecordTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductShareHost(rule) }

    @Before fun open() = host.open("jd")

    @After fun close() = host.close()

    /** [share] 里的一张淘宝分享页。 */
    private fun page(
        share: AppShare = host.share,
        entryId: String? = null,
    ): ProductShareConfig = checkNotNull(share.config(host.page("taobao"), entryId, ShareHandoff { true }, {}))

    private fun restarted() = page(host.newShare())

    /** 一页问出停用。 */
    private fun stop(share: AppShare = host.share) = page(share).onRebate(true)

    // ---------------------------------------------------------------- 先写进文件，再停下

    /** 让各页停下的那一刻，记录已经在文件里：这时进程被收走，重启后也知道。 */
    @Test fun theStopIsOnDiskBeforeAnyPageStops() {
        val open = page(entryId = "open")
        val mark = open.keyMark()
        val usable = mutableListOf<Boolean>()
        open.bindStop { usable += restarted().keyUsable(mark) }
        assertTrue("前提：没有停用过，重启后沿用", restarted().keyUsable(mark))
        stop()
        assertEquals("停下的时候重启，停用之前的键", listOf(false), usable)
    }

    /** 存着的键旁边没有记号：没停用过照用，停用过就不用。 */
    @Test fun aKeyWithoutAMarkIsOnlyUsableWithoutAStop() {
        assertTrue(restarted().keyUsable(null))
        stop()
        assertFalse(restarted().keyUsable(null))
    }

    /** 重启之后还不知道服务端现在怎么说：出口不先拦着，由页面重新问。 */
    @Test fun aRestartAsksTheServerInsteadOfAssumingTheStop() {
        stop()
        assertTrue("前提：这次使用里知道停用", host.share.rebateBlocked("taobao"))
        val share = host.newShare()
        assertFalse(share.rebateBlocked("taobao"))
        assertTrue("能复制", page(share).copy("文案"))
    }

    // ---------------------------------------------------------------- 读不出、写不进

    /** 记录读不出来，不知道停用过没有：存着的键不用，页面照常打开。 */
    @Test fun anUnreadableRecordRetiresTheKey() {
        val mark = page().keyMark()
        stop()
        host.stopDisk.readable = false
        val page = restarted()
        assertFalse(page.keyUsable(mark))
        page.keyMark()
    }

    /** 记录写不进去：各页照样停下，这次使用里停用之前的键照样不用。 */
    @Test fun aRecordThatCannotBeWrittenStillStopsThePages() {
        host.stopDisk.writable = false
        val open = page(entryId = "open")
        val mark = open.keyMark()
        var stopped = 0
        open.bindStop { stopped += 1 }
        stop()
        assertEquals(1, stopped)
        assertTrue(host.share.rebateBlocked("taobao"))
        assertFalse(page().keyUsable(mark))
    }

    /** 写的时候直接抛错：这次使用里照样按停用过算，不回到文件里更早的标识；停用之后发出的键照常沿用。 */
    @Test fun aRecordThatFailsToWriteWithAnErrorStillRetiresTheKey() {
        stop()
        val before = page().keyMark()
        host.stopDisk.crashes = true
        stop()
        assertFalse("停用之前的键", page().keyUsable(before))
        assertTrue("停用之后的键", page().keyUsable(page().keyMark()))
    }

    @Test fun aStopThatFailedWithAnErrorIsSavedByTheNextWrite() = savedByTheNextWrite { host.stopDisk.crashes = it }

    @Test fun aStopThatWasNotWrittenIsSavedByTheNextWrite() = savedByTheNextWrite { host.stopDisk.writable = !it }

    /** 没写进去的那次停用，下一次（别的账号停用）写成功时一起进文件，重启之后也知道。 */
    private fun savedByTheNextWrite(failing: (Boolean) -> Unit) {
        stop()
        val before = page().keyMark()
        val account = host.account
        failing(true)
        stop()
        val after = page().keyMark()
        failing(false)
        host.account = OTHER
        stop()
        host.account = account
        assertFalse("停用之前的键", restarted().keyUsable(before))
        assertTrue("停用之后的键", restarted().keyUsable(after))
    }

    /** 得知停用时原来的记录读不出来：别的账号停用过没有也不知道了，都按停用过算；之后发出的键照常沿用。 */
    @Test fun aStopOverAnUnreadableRecordRetiresEveryAccountsKeys() {
        val account = host.account
        host.account = OTHER
        val others = page().keyMark()
        host.account = account
        host.stopDisk.readable = false
        stop()
        host.stopDisk.readable = true
        host.account = OTHER
        assertFalse("别的账号之前的键", restarted().keyUsable(others))
        assertTrue("别的账号之后的键", restarted().keyUsable(restarted().keyMark()))
    }

    // ---------------------------------------------------------------- 存了什么

    /** 账号只存认得出是不是同一个的标签。 */
    @Test fun theAccountIsNotStoredInPlainText() {
        host.account = ACCOUNT
        stop()
        assertTrue("记下了", host.stopDisk.text().isNotEmpty())
        assertFalse("没有账号原文", ACCOUNT in host.stopDisk.text())
    }

    /** 很多账号先后停用过：记录不再变多，最近的那一个仍然有效。 */
    @Test fun theRecordsDoNotGrowForever() {
        var mark = ""
        val sizes =
            (1..2).map { round ->
                repeat(MANY) {
                    host.account = "member-$round-$it"
                    mark = page().keyMark()
                    stop()
                }
                host.stopDisk.text().length
            }
        assertFalse("最近停用的那个账号", restarted().keyUsable(mark))
        assertTrue("记录的大小：$sizes", sizes[1] <= sizes[0] + SLACK)
    }

    /** 记录满了之后被去掉的账号：停用之前的键仍然不用，停用之后发出的照旧沿用。 */
    @Test fun anAccountPushedOutOfTheRecordsStaysStopped() {
        val before = page().keyMark()
        stop()
        val after = page().keyMark()
        val account = host.account
        var others = 0
        while (webCodeAccountTag(checkNotNull(account)) in host.stopDisk.text() && others < MANY) {
            host.account = "member-${others++}"
            stop()
        }
        host.account = account
        assertTrue("前提：已经被去掉", others in 1 until MANY)
        assertFalse("停用之前的键", restarted().keyUsable(before))
        assertTrue("停用之后的键", restarted().keyUsable(after))
    }

    /** 撤回同意（BR-ID-13）：认得出账号的都不留，撤回之前的键也不会因此又能用。 */
    @Test fun withdrawingConsentForgetsTheAccountsButNotTheStop() {
        val before = page().keyMark()
        stop()
        val after = page().keyMark()
        ShareStopRecords(host.stopDisk.open()).forgetAccounts()
        assertFalse("不留账号标签", webCodeAccountTag(checkNotNull(host.account)) in host.stopDisk.text())
        val page = restarted()
        assertFalse(page.keyUsable(before))
        assertFalse(page.keyUsable(after))
        assertTrue("之后发出的键照常沿用", restarted().keyUsable(page.keyMark()))
    }

    /** 没有停用过的人撤回同意：什么都不写，之后照样沿用原键。 */
    @Test fun withdrawingConsentWithoutAStopLeavesNothing() {
        val mark = page().keyMark()
        ShareStopRecords(host.stopDisk.open()).forgetAccounts()
        assertEquals("", host.stopDisk.text())
        assertTrue(restarted().keyUsable(mark))
    }

    /** 撤回时没能写进文件：要报出来，隐私闸门才会再清一次。 */
    @Test fun aWithdrawalThatCannotBeWrittenIsReported() {
        stop()
        host.stopDisk.writable = false
        assertThrows(IllegalStateException::class.java) { ShareStopRecords(host.stopDisk.open()).forgetAccounts() }
        host.stopDisk.writable = true
        ShareStopRecords(host.stopDisk.open()).forgetAccounts()
        assertFalse(webCodeAccountTag(checkNotNull(host.account)) in host.stopDisk.text())
    }

    /** 撤回时写文件直接抛错：同样要报出来。 */
    @Test fun aWithdrawalThatFailsWithAnErrorIsReported() {
        stop()
        host.stopDisk.crashes = true
        assertThrows(IllegalStateException::class.java) { ShareStopRecords(host.stopDisk.open()).forgetAccounts() }
    }

    /** 撤回时原来的记录读不出来，不知道有没有账号：照样换成一个和账号无关的新标识。 */
    @Test fun withdrawingConsentOverAnUnreadableRecordStillReplacesIt() {
        stop()
        val before = page().keyMark()
        host.stopDisk.readable = false
        ShareStopRecords(host.stopDisk.open()).forgetAccounts()
        host.stopDisk.readable = true
        assertFalse("不留账号标签", webCodeAccountTag(checkNotNull(host.account)) in host.stopDisk.text())
        assertFalse("有停用记录的键", restarted().keyUsable(before))
        assertFalse("没有记号的键", restarted().keyUsable(null))
    }

    /** 还没写进文件的停用，撤回同意时也一起换掉：撤回之前的键不能用，之后再写也不带出那个账号。 */
    @Test fun withdrawingConsentAlsoForgetsAStopThatWasNotWritten() {
        val prefs = host.stopDisk.open()
        val share = host.newShare(prefs)
        val account = checkNotNull(host.account)
        val before = page(share).keyMark()
        host.stopDisk.crashes = true
        stop(share)
        val after = page(share).keyMark()
        host.stopDisk.crashes = false
        ShareStopRecords(prefs).forgetAccounts()
        assertFalse("停用之前的键", page(share).keyUsable(before))
        assertFalse("撤回之前的键", page(share).keyUsable(after))
        host.account = OTHER
        stop(share)
        assertTrue("前提：又写了一次", webCodeAccountTag(OTHER) in host.stopDisk.text())
        assertFalse("不留账号标签", webCodeAccountTag(account) in host.stopDisk.text())
    }

    /** 换了环境就是另一套服务器：记录随命名空间清掉。 */
    @Test fun switchingTheEnvironmentClearsTheRecords() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mark = page(host.newShare(shareStopPreferences(context))).keyMark()
        stop(host.newShare(shareStopPreferences(context)))
        assertTrue("记下了", shareStopPreferences(context).all.isNotEmpty())
        assertTrue("登记过", CouliPreferenceNamespaces.SHARE_STOPS in CouliPreferenceNamespaces.registered)
        SharedPreferencesNamespaceCleaner(context).clean(AppEnvironment.TEST, AppEnvironment.STAGING)
        assertTrue("清掉了", shareStopPreferences(context).all.isEmpty())
        assertTrue("等于没有停用过", page(host.newShare(shareStopPreferences(context))).keyUsable(mark))
    }

    // ---------------------------------------------------------------- 装配

    @Test fun theAppGivesTheSharePageItsStopRecords() {
        val share = appModule().substringAfter("AppShare(").substringBefore("loginEpoch =")
        assertTrue("AppModule 把停用记录交给 AppShare", "shareStopPreferences(" in share)
    }

    @Test fun withdrawingConsentRunsTheCleanup() {
        val cleaners = appModule().substringAfter("fun credentialCleaners(").substringBefore("@Provides")
        assertTrue("撤回同意的清理名单里有它", "ShareStopRecords(shareStopPreferences(context)).forgetAccounts()" in cleaners)
    }

    private fun appModule(): String {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
        return root.map { File(it, "app/src/main/kotlin/com/couli/app/AppModule.kt") }.first { it.isFile }.readText()
    }

    private companion object {
        const val ACCOUNT = "member-7788"
        const val OTHER = "member-7799"
        const val MANY = 200

        /** 编号位数不同带来的零头。 */
        const val SLACK = 200
    }
}
