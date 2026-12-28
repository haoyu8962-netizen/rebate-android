package com.couli.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.routing.ROUTE_OVERRIDE_FILE
import com.couli.app.routing.variantRouteOverrides
import com.couli.core.config.AppEnvironment
import com.couli.core.config.EnvironmentEndpointsCatalog
import com.couli.core.config.EnvironmentSwitchCleanerRegistry
import com.couli.core.config.EnvironmentSwitcher
import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 热销榜预览仅限 TEST 的一次显式选择。路由读取器在选择之前建立，模拟已启动的应用。 */
@OptIn(RawFakeServerSwitch::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class DebugRankGateAcceptanceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val switcher = EnvironmentSwitcher(context, buildDefaultEnvironment(), EnvironmentSwitchCleanerRegistry())
    private val environment = switcher.current
    private val ready = DebugMockGate.environmentReady
    private val wasOn = DebugMockGate.switchOn(context)
    private val gate = DebugMockGate.of(context)
    private val overrides = variantRouteOverrides(context)
    private val file = File(DebugMockGate.stateDir(context), ROUTE_OVERRIDE_FILE)
    private val previous = file.takeIf { it.isFile }?.readBytes()

    @Before
    fun setUp() {
        DebugRankPreview.stop()
        DebugMockGate.environmentReady = { true }
        switcher.switchTo(AppEnvironment.TEST)
        DebugMockGate.setSwitch(context, true)
        assertTrue(gate())
        file.writeText("DeleteAccount\n")
    }

    @After
    fun tearDown() {
        DebugRankPreview.stop()
        if (previous == null) file.delete() else file.writeBytes(previous)
        DebugMockGate.setSwitch(context, wasOn)
        switcher.switchTo(environment)
        DebugMockGate.environmentReady = ready
    }

    @Test
    fun onlyExplicitPreviewAddsTheRankRouteAndLeavesOtherOverridesIntact() {
        assertEquals(setOf("DeleteAccount"), overrides())
        assertTrue(DebugRankPreview.start(context, RankScene.NORMAL))
        assertEquals(RankScene.NORMAL, DebugRankPreview.current(context))
        assertEquals(setOf("DeleteAccount", "HotRankList"), overrides())
        DebugRankPreview.stop()
        assertNull(DebugRankPreview.current(context))
        assertEquals(setOf("DeleteAccount"), overrides())
        file.writeText("DeleteAccount\n  HotRankList  \n")
        assertEquals(setOf("DeleteAccount"), overrides())
        assertNull(DebugRankPreview.current(context))
    }

    @Test
    fun closingAndReopeningTheSwitchWithoutReadingInBetweenDoesNotResumeAPreview() {
        assertTrue(DebugRankPreview.start(context, RankScene.TIMEOUT))
        DebugMockGate.setSwitch(context, false)
        DebugMockGate.setSwitch(context, true)
        assertTrue(gate())
        assertNull(DebugRankPreview.current(context))
        assertEquals(setOf("DeleteAccount"), overrides())
        DebugMockGate.setSwitch(context, false)
        assertFalse(gate())
        assertFalse(DebugRankPreview.start(context, RankScene.NORMAL))
        assertNull(DebugRankPreview.current(context))
        assertTrue(overrides().isEmpty())
    }

    @Test
    fun anEnvironmentTransitionInvalidatesTheSceneAndCannotStartAnother() {
        assertTrue(DebugRankPreview.start(context, RankScene.NO_SOURCES))
        assertEquals(RankScene.NO_SOURCES, DebugRankPreview.current(context))
        DebugMockGate.environmentReady = { false }
        assertFalse(gate())
        assertTrue(overrides().isEmpty())
        assertNull(DebugRankPreview.current(context))
        assertFalse(DebugRankPreview.start(context, RankScene.NORMAL))
        DebugMockGate.environmentReady = { true }
        assertNull(DebugRankPreview.current(context))
        assertEquals(setOf("DeleteAccount"), overrides())
    }

    @Test
    fun thePreviewInterceptsOnlyTestRankGetsAndForwardsAllOtherRequestsUnchanged() {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor(DebugRankInterceptor(context))
                .addInterceptor { chain ->
                    // 终止在本地，任何环境下都不发出网络请求。
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("next")
                        .body("next".toResponseBody())
                        .build()
                }.build()
        val rank = "/v1/rank/hot?platform=jd"

        fun get(
            environment: AppEnvironment,
            path: String = rank,
            head: Boolean = false,
        ): String {
            val endpoint = EnvironmentEndpointsCatalog.endpoints(environment).apiBaseUrl.toHttpUrl()
            val request =
                Request
                    .Builder()
                    .url(checkNotNull(endpoint.resolve(path)))
                    .apply { if (head) this.head() }
                    .build()
            return client.newCall(request).execute().use { checkNotNull(it.body).string() }
        }
        assertEquals("next", get(AppEnvironment.TEST))
        assertTrue(DebugRankPreview.start(context, RankScene.NORMAL))
        assertTrue(get(AppEnvironment.TEST).contains(RANK_PREVIEW_MARKER))
        assertEquals("next", get(AppEnvironment.TEST, head = true))
        assertEquals("next", get(AppEnvironment.TEST, "/v1/me/favorites"))
        assertEquals("next", get(AppEnvironment.TEST, "/v1/rank/hot/other?platform=jd"))
        assertEquals("next", get(AppEnvironment.PROD))
        assertEquals("next", get(AppEnvironment.STAGING))
        DebugMockGate.setSwitch(context, false)
        assertEquals("next", get(AppEnvironment.TEST))
    }

    @Test
    fun leavingTestDiscardsTheSceneEvenWhereOtherMocksAreAllowed() {
        for (target in listOf(AppEnvironment.LOCAL, AppEnvironment.STAGING, AppEnvironment.PROD)) {
            assertTrue(DebugRankPreview.start(context, RankScene.NORMAL))
            switcher.switchTo(target)
            assertFalse(target.key, "HotRankList" in overrides())
            assertNull(target.key, DebugRankPreview.current(context))
            assertFalse(target.key, DebugRankPreview.start(context, RankScene.TIMEOUT))
            switcher.switchTo(AppEnvironment.TEST)
            assertNull(DebugRankPreview.current(context))
            assertEquals(setOf("DeleteAccount"), overrides())
        }
    }
}
