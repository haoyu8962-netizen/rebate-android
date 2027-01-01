package com.couli.app.clipboard

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.home.HomeVisualPrivacyStore
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.app.shell.ClipboardSettingsSlot
import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.RetryScheduler
import com.couli.feature.login.PendingInviteCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 设置页剪贴板开关一行什么时候显示（BR-ID-16 正文「设置项」）：已同意隐私政策才显示；后台停用本端自动读取时不显示，
 * 用户原来的选择保留，恢复后还是原值。配置经真实 ConfigStore 与 AppModule 用的 connectRules 接线。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
class ClipboardSettingsAvailabilityTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var reply = ConfigReply(ConfigReply.FAILURE, null, null)
    private lateinit var store: ConfigStore
    private lateinit var clipboard: AppClipboard

    private object NoApi : PageApi {
        override suspend fun send(call: ApiCall): ApiResult = error("设置页开关不发请求")

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    @After fun tearDown() = work.cancel()

    private fun launch(
        config: String,
        decision: String = "consented",
        enabled: Boolean? = null,
    ) {
        context
            .getSharedPreferences(CouliPreferenceNamespaces.CLIPBOARD, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        val gate = PrivacyGate(HomeVisualPrivacyStore(decision), { 1L }, bundledPolicyVersion = "3")
        gate.retryScheduler = RetryScheduler { _, _ -> }
        val privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { 1L }).also { it.coldStart() }
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        store = ConfigStore({ null }, {}, { _, done -> done(reply) }, { 0L }, config)
        rule.runOnUiThread {
            clipboard =
                AppClipboard(
                    system = CountingClipboard0724(),
                    api = NoApi,
                    routing = AppRouting(context, environment, initialPrivacy = privacy.conclusion),
                    privacy = { privacy.conclusion },
                    promptShowing = { privacy.promptShowing },
                    configData = { store.snapshots.value.data },
                    prefs = ClipboardPreferences(context, SampleCipher),
                    importPreferences = regressionImportPreferences(context, { 1L }, enabled),
                    clock = { 1L },
                    workScope = work,
                    pendingInvite = PendingInviteCode(),
                )
            clipboard.connectRules(store)
        }
        rule.setContent { CouliTheme { ClipboardSettingsSlot(clipboard, privacy) } }
        idle()
    }

    private fun publish(config: String) {
        reply = ConfigReply(ConfigReply.OK, config, null)
        rule.runOnUiThread { store.onForeground() }
        idle()
    }

    private fun failRefresh() {
        reply = ConfigReply(ConfigReply.FAILURE, null, null)
        rule.runOnUiThread { store.onForeground() }
        idle()
    }

    private fun idle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    private fun row() = rule.onNodeWithTag(ClipboardScreens.SETTINGS_ROW)

    @Test
    fun flagOffHidesTheRow() {
        launch(FLAG_OFF)
        row().assertDoesNotExist()
    }

    @Test
    fun nestedOffHidesTheRow() {
        launch(NESTED_OFF)
        row().assertDoesNotExist()
    }

    @Test
    fun missingKeyShowsTheRowSwitchedOn() {
        launch(SILENT)
        row().assertIsDisplayed().assertIsOn()
    }

    @Test
    fun aValueThatIsNotABooleanShowsTheRow() {
        launch("""{"features":{"flags":{"clipboard.auto_read.android":"off"}}}""")
        row().assertIsDisplayed().assertIsOn()
    }

    @Test
    fun flagsOfOtherClientsDoNotHideTheRow() {
        launch("""{"features":{"flags":{"clipboard.auto_read.ios":false,"clipboard.auto_read.harmony":false}}}""")
        row().assertIsDisplayed()
    }

    @Test
    fun basicModeNeverShowsTheRow() {
        launch(FLAG_ON, decision = "basic_mode")
        row().assertDoesNotExist()
        publish(SILENT)
        row().assertDoesNotExist()
    }

    @Test
    fun rowLeavesAndReturnsWithTheUsersOffChoice() {
        launch(FLAG_ON)
        row().assertIsOn().performClick()
        idle()
        row().assertIsOff()
        publish(FLAG_OFF)
        row().assertDoesNotExist()
        assertEquals("停用时保留用户的选择", false, regressionSnapshot())
        publish(FLAG_ON)
        row().assertIsDisplayed().assertIsOff()
        assertEquals(false, regressionSnapshot())
    }

    @Test
    fun rowLeavesAndReturnsWithTheDefaultWhenNeverChosen() {
        launch(SILENT)
        publish(FLAG_OFF)
        row().assertDoesNotExist()
        assertEquals("配置不替用户作选择", null, regressionSnapshot())
        publish(SILENT)
        row().assertIsDisplayed().assertIsOn()
        assertEquals(null, regressionSnapshot())
    }

    @Test
    fun failedRefreshKeepsTheRowHidden() {
        launch(SILENT)
        publish(FLAG_OFF)
        failRefresh()
        row().assertDoesNotExist()
    }

    @Test
    fun failedRefreshKeepsTheRowVisible() {
        launch(FLAG_ON)
        failRefresh()
        row().assertIsDisplayed()
    }

    /** 本机存着的选择：null = 从未选择。 */
    private fun regressionSnapshot(): Boolean? = regressionImportPreferences(context, { 1L }, enabled = null).snapshot().enabled

    private companion object {
        const val SILENT = """{"features":{"flags":{}}}"""
        const val FLAG_OFF = """{"features":{"flags":{"clipboard.auto_read.android":false}}}"""
        const val FLAG_ON = """{"features":{"flags":{"clipboard.auto_read.android":true}}}"""
        const val NESTED_OFF = """{"features":{"flags":{},"clipboard":{"auto_read":{"android":false}}}}"""
    }
}
