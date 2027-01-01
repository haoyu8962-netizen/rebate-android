@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.clipboard

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.LINK
import com.couli.app.clipboard.Clipboard0724Fixture.Companion.json
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.clipboard.ClipRead
import com.couli.core.clipboard.ManualPasteAction
import com.couli.core.network.ApiResult
import com.couli.core.router.PrivacyState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 后台停用安卓自动读取时的整条流程（BR-ID-16 门槛 ③、细则「服务端开关」②）：真实 AppClipboard，只替换系统剪贴板、网络与时钟。
 * 看的是系统剪贴板被读了几次、有没有上传、有没有出卡。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ClipboardAutoReadFlagFlowTest {
    /** 自动任务可能启动的每个时机走一遍：冷启动、切页、失焦再获焦、弹窗关闭、反复回前台、用户重开开关、换账号。 */
    private fun everyAutoMoment(f: Clipboard0724Fixture) {
        f.foreground()
        f.clipboard.onShell("Me", false)
        f.clipboard.onShell("Home", false)
        f.settle()
        f.clipboard.onWindowFocus(false)
        f.clipboard.onWindowFocus(true)
        f.clipboard.onActivityResumed()
        f.settle()
        f.clipboard.otherDialogShowing = { true }
        f.nextRound()
        f.clipboard.otherDialogShowing = { false }
        f.clipboard.onDialogsChanged()
        f.settle()
        f.clipboard.setAutoSwitch(false)
        f.clipboard.setAutoSwitch(true)
        f.nextRound()
        f.sessionEpoch += 1
        f.clipboard.onSessionChanged()
        f.nextRound()
    }

    private fun assertNeverReads(config: String) =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                f.config = json(config)
                everyAutoMoment(f)
                f.noEffects()
            }
        }

    @Test
    fun flagOffNeverReadsAtAnyMoment() = assertNeverReads(FLAG_OFF)

    @Test
    fun nestedOffNeverReadsAtAnyMoment() = assertNeverReads(NESTED_OFF)

    @Test
    fun sameMomentsDoReadWhenTheServerSaysNothing() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                f.config = json(SILENT)
                everyAutoMoment(f)
                assertTrue("对照：没写开关时按默认开启会读", f.system.reads > 0)
            }
        }

    @Test
    fun nothingIsReadBeforePrivacyIsAgreedAndTheFlagStillAppliesAfterwards() =
        runTest {
            for (undecided in listOf(PrivacyState.NOT_DECIDED, PrivacyState.BASIC_MODE)) {
                Clipboard0724Fixture(this, enabled = null).use { f ->
                    f.config = json(FLAG_OFF)
                    f.privacy = undecided
                    f.clipboard.onPrivacyChanged(undecided)
                    everyAutoMoment(f)
                    f.noEffects()
                    f.privacy = PrivacyState.CONSENTED
                    f.clipboard.onPrivacyChanged(PrivacyState.CONSENTED)
                    everyAutoMoment(f)
                    f.noEffects()
                }
            }
        }

    @Test
    fun nothingIsReadBeforePrivacyIsAgreedEvenWithTheFlagOn() =
        runTest {
            for (undecided in listOf(PrivacyState.NOT_DECIDED, PrivacyState.BASIC_MODE)) {
                Clipboard0724Fixture(this, enabled = null).use { f ->
                    f.config = json(FLAG_ON)
                    f.privacy = undecided
                    f.clipboard.onPrivacyChanged(undecided)
                    everyAutoMoment(f)
                    f.noEffects()
                }
            }
        }

    @Test
    fun manualPasteStillFindsTheProductWhileAutoReadingIsOff() =
        runTest {
            for (config in listOf(FLAG_OFF, NESTED_OFF)) {
                Clipboard0724Fixture(this, enabled = null).use { f ->
                    f.config = json(config)
                    f.clipboard.otherDialogShowing = { true } // 弹窗挡住自动任务，只看手动这一次
                    f.foreground()
                    f.clipboard.otherDialogShowing = { false }
                    f.clipboard.paste(ManualPasteAction.ENTRY_HOME)
                    f.settle()
                    assertEquals("点一次读一次", 1, f.system.reads)
                    f.card()
                }
            }
        }

    @Test
    fun invitePasteStillFillsTheFieldWhileAutoReadingIsOff() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                f.config = json(FLAG_OFF)
                f.clipboard.onBackStack("InviteBackfill", "invite", setOf("invite"))
                f.system.content = ClipRead.Text("邀请码 K7M2QX")
                val filled = mutableListOf<String?>()
                val direct = f.clipboard.pasteInviteCode { filled += it }
                f.settle()
                assertEquals(listOf<String?>("K7M2QX"), listOfNotNull(direct) + filled)
                assertEquals("不上传", 0, f.parseBodies().size)
            }
        }

    @Test
    fun lateResultIsDroppedWhenTheFlagTurnsOffDuringRecognition() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                f.config = json(FLAG_ON)
                val reply = CompletableDeferred<ApiResult>()
                f.held.addLast(reply)
                f.foreground()
                assertEquals("前提：识别请求在途", 1, f.parseBodies().size)
                f.config = json(FLAG_OFF)
                reply.complete(Clipboard0724Fixture.success())
                f.settle()
                assertNull("停用后到的结果不出卡", f.clipboard.result.value)
            }
        }

    @Test
    fun lateResultOfThePreviousAccountIsDroppedAndTheFlagHoldsForTheNextOne() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                f.config = json(FLAG_ON)
                val reply = CompletableDeferred<ApiResult>()
                f.held.addLast(reply)
                f.foreground()
                assertEquals("前提：识别请求在途", 1, f.parseBodies().size)
                f.config = json(FLAG_OFF)
                f.sessionEpoch += 1
                f.clipboard.onSessionChanged()
                reply.complete(Clipboard0724Fixture.success())
                f.settle()
                assertNull("上一个账号的结果不出卡", f.clipboard.result.value)
                f.nextRound()
                assertEquals("换账号不会恢复自动读取", 1, f.system.reads)
            }
        }

    @Test
    fun restoredFlagReadsAgainOnTheNextReturnWithoutTouchingTheSwitch() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                f.config = json(FLAG_OFF)
                f.foreground()
                f.noEffects()
                assertTrue("用户的开关不变", f.clipboard.autoSwitch.value)
                assertNull(f.preferences.snapshot().enabled)
                f.config = json(FLAG_ON)
                f.nextRound()
                assertEquals(1, f.system.reads)
                f.card()
            }
        }

    // ---------------------------------------------------------------- 配置拉取失败（真实 ConfigStore）

    private class Remote(
        var disk: String? = null,
        bundled: String = SILENT,
    ) {
        var reply = ConfigReply(ConfigReply.FAILURE, null, null)
        val store =
            ConfigStore(
                readFile = { disk },
                writeFile = { disk = it },
                fetcher = { _, done -> done(reply) },
                clock = { 0L },
                bundled = bundled,
            )

        fun publishes(body: String) {
            reply = ConfigReply(ConfigReply.OK, body, null)
        }

        fun fails() {
            reply = ConfigReply(ConfigReply.FAILURE, null, null)
        }
    }

    private fun Clipboard0724Fixture.follow(remote: Remote) {
        config = remote.store.snapshots.value.data
        remote.store.onEachSnapshot { config = it.data }
    }

    @Test
    fun failedRefreshKeepsAutoReadingOff() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                val remote = Remote()
                f.follow(remote)
                remote.publishes(FLAG_OFF)
                remote.store.onColdStart()
                f.foreground()
                f.noEffects()
                remote.fails()
                remote.store.onForeground()
                f.nextRound()
                f.noEffects()
            }
        }

    @Test
    fun coldStartWithoutNetworkKeepsTheLastKnownOff() =
        runTest {
            val previous = Remote()
            previous.publishes(FLAG_OFF)
            previous.store.onColdStart()
            Clipboard0724Fixture(this, enabled = null).use { f ->
                val remote = Remote(disk = previous.disk)
                f.follow(remote)
                remote.store.onColdStart()
                f.foreground()
                f.noEffects()
                f.nextRound()
                f.noEffects()
            }
        }

    @Test
    fun firstRunWithoutNetworkFollowsTheDefaultOn() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                val remote = Remote()
                f.follow(remote)
                remote.store.onColdStart()
                f.system.content = ClipRead.Text(LINK)
                f.foreground()
                assertEquals("从没拿到过配置：缺键按开启", 1, f.system.reads)
            }
        }

    @Test
    fun firstRunWithoutNetworkObeysAnExplicitOffInTheBundledConfig() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                val remote = Remote(bundled = FLAG_OFF)
                f.follow(remote)
                remote.store.onColdStart()
                f.foreground()
                f.noEffects()
            }
        }

    /** 停用再恢复：停用那一刻在途的自动识别已经作废，恢复后回来的旧结果也不出卡。 */
    @Test
    fun aRecognitionInFlightWhenTheFlagWentOffStaysDroppedAfterItComesBack() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                val remote = Remote(bundled = FLAG_ON)
                f.follow(remote)
                f.clipboard.watchRules(remote.store)
                val reply = CompletableDeferred<ApiResult>()
                f.held.addLast(reply)
                f.foreground()
                assertEquals("前提：识别请求在途", 1, f.parseBodies().size)
                assertTrue("前提：识别中", f.clipboard.busy.value)
                remote.publishes(FLAG_OFF)
                remote.store.onColdStart()
                f.settle()
                assertFalse("停用那一刻就撤掉，不用等网络返回，手动粘贴马上能用", f.clipboard.busy.value)
                remote.publishes(FLAG_ON)
                remote.store.onForeground()
                assertEquals("前提：开关已恢复", json(FLAG_ON), f.config)
                reply.complete(Clipboard0724Fixture.success())
                f.settle()
                assertNull("停用之前发出的不出卡", f.clipboard.result.value)
                assertTrue("用户的开关不变", f.clipboard.autoSwitch.value)
                f.nextRound()
                assertEquals("下一次回到 App 照常读", 2, f.system.reads)
            }
        }

    /** 识别结果已经排队等主线程，配置才连着停用、恢复：先处理结果、后处理配置，也不出卡。 */
    @Test
    fun aQueuedResultIsDroppedWhenTheFlagGoesOffAndOnBeforeItIsHandled() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                val remote = Remote(bundled = FLAG_ON)
                f.follow(remote)
                f.clipboard.watchRules(remote.store)
                val reply = CompletableDeferred<ApiResult>()
                f.held.addLast(reply)
                f.foreground()
                assertEquals("前提：识别请求在途", 1, f.parseBodies().size)
                reply.complete(Clipboard0724Fixture.success())
                launch {
                    remote.publishes(FLAG_OFF)
                    remote.store.onColdStart()
                    remote.publishes(FLAG_ON)
                    remote.store.onForeground()
                }
                f.settle()
                assertEquals("前提：开关已恢复", json(FLAG_ON), f.config)
                assertNull("停用之前发出的不出卡", f.clipboard.result.value)
                assertFalse(f.clipboard.busy.value)
                f.nextRound()
                assertEquals("下一次回到 App 照常读", 2, f.system.reads)
            }
        }

    /** 手动粘贴在途时停用、恢复：不受影响，照常出结果。 */
    @Test
    fun aManualRecognitionInFlightSurvivesTheFlagGoingOff() =
        runTest {
            Clipboard0724Fixture(this, enabled = null).use { f ->
                val remote = Remote(bundled = FLAG_ON)
                f.follow(remote)
                f.clipboard.watchRules(remote.store)
                f.clipboard.otherDialogShowing = { true } // 弹窗挡住自动任务，只看手动这一次
                f.foreground()
                f.clipboard.otherDialogShowing = { false }
                val reply = CompletableDeferred<ApiResult>()
                f.held.addLast(reply)
                f.clipboard.paste(ManualPasteAction.ENTRY_HOME)
                f.settle()
                assertEquals("前提：识别请求在途", 1, f.parseBodies().size)
                remote.publishes(FLAG_OFF)
                remote.store.onColdStart()
                reply.complete(Clipboard0724Fixture.success())
                f.settle()
                f.card()
            }
        }

    private companion object {
        const val SILENT = """{"features":{"flags":{},"platform_status":{}},"share_domains":["share.example.test"]}"""
        const val FLAG_OFF =
            """{"features":{"flags":{"clipboard.auto_read.android":false},"platform_status":{}},"share_domains":["share.example.test"]}"""
        const val FLAG_ON =
            """{"features":{"flags":{"clipboard.auto_read.android":true},"platform_status":{}},"share_domains":["share.example.test"]}"""
        const val NESTED_OFF =
            """{"features":{"flags":{},"clipboard":{"auto_read":{"android":false}}},"share_domains":["share.example.test"]}"""
    }
}
