@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.trade

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.clipboard.Clipboard0724Fixture
import com.couli.app.share.ShareServer
import com.couli.core.network.SessionIdentity
import com.couli.feature.trade.PlatformAuthResult
import javax.inject.Provider
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 分享商品页自己的平台授权也算敏感浮层（BR-ID-16：授权进行中回前台不读剪贴板）：真 [AppTrade] 接真剪贴板，接法和 AppModule 一样；
 * 替换的只有接口、外跳端口和系统剪贴板。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class AppTradePlatformAuthOverlayTest {
    private val server = ShareServer()
    private val ports = AuthManageVisualPorts()

    private fun trade(fixture: Clipboard0724Fixture): AppTrade =
        AppTrade(
            api = server,
            store = null,
            routing = fixture.routing,
            tracker = Provider { error("单独的授权不记外跳埋点") },
            baichuan = ports,
            webCode = ports,
            ports = ports,
            sessionAccount = { "u1" },
            sessionIdentity = { SessionIdentity(known = true, account = "u1", loginEpoch = 1, partition = null) },
        ).also {
            it.onSensitiveOverlay = fixture.clipboard::onSensitiveOverlay
            fixture.clipboard.overlay = it::sensitiveOverlay
        }

    /** 授权说明出现：正显示的识别结果立即收起。 */
    private fun TestScope.openSheet(
        fixture: Clipboard0724Fixture,
        trade: AppTrade,
    ): Deferred<PlatformAuthResult> {
        fixture.foreground()
        assertEquals("平时回前台会读", 1, fixture.system.reads)
        assertNotNull(fixture.clipboard.result.value)
        trade.platformAuth.onForeground()
        val result = backgroundScope.async { trade.platformAuth.authorize("pdd") }
        runCurrent()
        assertNull("识别结果收起", fixture.clipboard.result.value)
        return result
    }

    @Test
    fun theClipboardIsNotReadWhileTheExplanationIsOpen() =
        runTest {
            Clipboard0724Fixture(this).use { fixture ->
                val trade = trade(fixture)
                val result = openSheet(fixture, trade)
                fixture.nextRound(OTHER)
                assertEquals("说明开着，回前台不读", 1, fixture.system.reads)
                trade.platformAuth.dismiss()
                assertEquals(PlatformAuthResult.Cancelled, result.await())
                fixture.nextRound(OTHER)
                assertEquals("关掉之后照常读", 2, fixture.system.reads)
            }
        }

    @Test
    fun theClipboardIsNotReadWhenComingBackFromTheAuthorizationPage() =
        runTest {
            Clipboard0724Fixture(this).use { fixture ->
                val trade = trade(fixture)
                val result = openSheet(fixture, trade)
                trade.platformAuth.agree()
                runCurrent()
                assertEquals("去了拼多多", 1, ports.apps.size)
                trade.platformAuth.onBackground()
                fixture.nextRound(OTHER)
                assertEquals("从授权页回来不读", 1, fixture.system.reads)
                server.binding = "active"
                trade.platformAuth.onForeground()
                runCurrent()
                assertEquals(PlatformAuthResult.Authorized, result.await())
                fixture.nextRound(OTHER)
                assertEquals("授权结束之后照常读", 2, fixture.system.reads)
            }
        }

    private companion object {
        const val OTHER = "https://e.tb.cn/h.GhIjKl?tk=Ab34"
    }
}
