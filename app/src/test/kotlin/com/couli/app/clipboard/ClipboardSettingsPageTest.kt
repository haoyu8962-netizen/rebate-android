package com.couli.app.clipboard

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.CallSiteIdentityPin
import com.couli.app.home.HomeVisualPrivacyStore
import com.couli.app.me.AppMe
import com.couli.app.me.MeSystemPorts
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.routing.RouteDestination
import com.couli.app.shell.shellRoutePages
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliTheme
import com.couli.core.me.MeLocalStore
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.SessionTokens
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.RetryScheduler
import com.couli.core.push.PushTokenSource
import com.couli.core.router.UpdateCheck
import com.couli.feature.login.PendingInviteCode
import com.couli.feature.me.MeTags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 整张设置页（外壳登记的 Settings 页面 + 真实 AppMe，已同意的游客）里剪贴板一行的显示（BR-ID-16「设置项」）：
 * 后台停用本端自动读取时整行不在，上下两行之间仍只有一条分隔线；页面开着时随配置变化。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class ClipboardSettingsPageTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var store: ConfigStore

    @After
    fun tearDown() {
        work.cancel()
        server.close()
    }

    private fun launch(config: String) {
        context
            .getSharedPreferences(CouliPreferenceNamespaces.CLIPBOARD, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        val gate = PrivacyGate(HomeVisualPrivacyStore("consented"), { NOW }, bundledPolicyVersion = "3")
        gate.retryScheduler = RetryScheduler { _, _ -> }
        val privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { NOW }).also { it.coldStart() }
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val routing = AppRouting(context, environment, initialPrivacy = privacy.conclusion, initialUpdate = UpdateCheck.OK)
        val tokens = CallSiteIdentityPin.guest()
        val client = CallSiteIdentityPin.client(server, tokens)
        store = ConfigStore({ null }, {}, { _, done -> done(reply) }, { 0L }, config)
        lateinit var clipboard: AppClipboard
        lateinit var me: AppMe
        rule.runOnUiThread {
            clipboard =
                AppClipboard(
                    system = CountingClipboard0724(),
                    api = ApiClientPageApi(client),
                    routing = routing,
                    privacy = { privacy.conclusion },
                    promptShowing = { privacy.promptShowing },
                    configData = { store.snapshots.value.data },
                    prefs = ClipboardPreferences(context, SampleCipher),
                    importPreferences = regressionImportPreferences(context, { NOW }, null),
                    clock = { NOW },
                    workScope = work,
                    pendingInvite = PendingInviteCode(),
                )
            clipboard.connectRules(store)
            me = appMe(client, tokens, routing, privacy)
        }
        rule.setContent {
            CouliTheme {
                val pages = shellRoutePages(routing, privacy, rememberNavController(), {}, clipboard = clipboard, me = me)
                pages.getValue("Settings")(RouteDestination("Settings", "{}", readonly = false))
            }
        }
        idle()
    }

    private fun appMe(
        client: ApiClient,
        tokens: SessionTokens,
        routing: AppRouting,
        privacy: AppPrivacy,
    ) = AppMe(
        client = client,
        tokens = tokens,
        routing = routing,
        privacy = privacy,
        store = null,
        login = { null },
        updateCheck = { UpdateCheck.OK },
        serverForced = {},
        writer = { false },
        local = MeLocalStore(context),
        mask = null,
        system = NoSystem,
        pushSource = NoPush,
        nickname = null,
        notify = null,
        clock = { NOW },
    )

    private var reply = ConfigReply(ConfigReply.FAILURE, null, null)

    private fun publish(config: String) {
        reply = ConfigReply(ConfigReply.OK, config, null)
        rule.runOnUiThread { store.onForeground() }
        idle()
    }

    private fun idle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private fun clipboardRow() = rule.onNodeWithTag(ClipboardScreens.SETTINGS_ROW)

    private fun row(key: String) = rule.onNodeWithTag(MeTags.SETTINGS_ROW_PREFIX + key, useUnmergedTree = true)

    /** 两行之间的空隙（dp）：同一张卡里相邻的两行只隔一条 1dp 分隔线。 */
    private fun gap(
        upper: SemanticsNodeInteraction,
        lower: SemanticsNodeInteraction,
    ): Float {
        val density = rule.density.density
        return (lower.fetchSemanticsNode().boundsInRoot.top - upper.fetchSemanticsNode().boundsInRoot.bottom) / density
    }

    @Test
    fun rowsAroundTheHiddenRowKeepASingleDivider() {
        launch(OFF)
        clipboardRow().assertDoesNotExist()
        assertEquals("上下两行之间一条分隔线", 1f, gap(row("settings.about"), row("settings.clear_cache")), TOLERANCE)
    }

    @Test
    fun rowFollowsTheConfigWhileThePageIsOpen() {
        launch(ON)
        clipboardRow().assertIsDisplayed().assertIsOn()
        assertEquals("前提：显示时与下一行只隔分隔线", 1f, gap(clipboardRow(), row("settings.clear_cache")), TOLERANCE)
        publish(OFF)
        clipboardRow().assertDoesNotExist()
        assertEquals(1f, gap(row("settings.about"), row("settings.clear_cache")), TOLERANCE)
        publish(ON)
        clipboardRow().assertIsDisplayed().assertIsOn()
    }

    private object NoSystem : MeSystemPorts {
        override fun pushStatus(): String = "not_asked"

        override fun pushDeniedAt(): Long? = null

        override fun openNotificationSettings() = Unit

        override fun openAppSettings() = Unit

        override fun openExternal(url: String): Boolean = false

        override fun wechatInstalled(): String = "unknown"

        override fun cacheBytes(): Long? = null

        override fun clearCache(): Boolean = true

        override fun clearWebCache(): Boolean = true

        override fun deviceId(): String = CallSiteIdentityPin.DEVICE_ID

        override fun osVersion(): String = "TEST_OS"

        override fun model(): String = "TEST_MODEL"
    }

    private object NoPush : PushTokenSource {
        override fun start() = Unit

        override fun stop() = Unit

        override fun current(): String? = null

        override fun subscribe(listener: () -> Unit): () -> Unit = {}
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val TOLERANCE = 0.5f
        const val ON = """{"features":{"flags":{"clipboard.auto_read.android":true}}}"""
        const val OFF = """{"features":{"flags":{"clipboard.auto_read.android":false}}}"""
    }
}
