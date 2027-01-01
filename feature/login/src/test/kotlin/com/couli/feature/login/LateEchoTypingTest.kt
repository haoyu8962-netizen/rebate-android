package com.couli.feature.login

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiClient
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.SessionScopeRaw
import com.couli.core.network.UpdateRaw
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 登录手机号、验证码与绑手机的快速输入：真实页面接真实 ViewModel。打字期间把页面的生命周期降到 CREATED，界面收不到 StateFlow 的新值
 * （等同于设备卡顿时回写晚到），打完再恢复。界面与 ViewModel 都必须是按键的先后次序。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class LateEchoTypingTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var f: Login17aFixture
    private lateinit var bind: BindPhoneViewModel
    private val lifecycle =
        object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
    private val store =
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }

    @Before
    fun start() {
        f = Login17aFixture(useTestMain = false, pumpMain = { shadowOf(Looper.getMainLooper()).idle() })
        lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED
    }

    @After
    fun close() {
        store.viewModelStore.clear()
        f.close()
    }

    private inline fun <reified M : ViewModel> own(model: M) {
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = model as T
            }
        ViewModelProvider(store, factory)[M::class.java]
    }

    private fun show(page: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycle, LocalViewModelStoreOwner provides store, content = page)
        }
        rule.waitForIdle()
    }

    private fun showBind() {
        val tokens = MemorySessionTokens("access-one", "refresh-one", SessionScopeRaw.FULL, "user-one")
        // 只打字、不发请求；地址不可达，误发也到不了外面
        val api =
            ApiClient(
                identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
                baseUrl = { "http://127.0.0.1:1/" },
                context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
                device = Device,
                tokens = tokens,
                pendingKeys = PendingKeyStore(MemoryPendingKeyBackend()) { 0L },
                sleeper = {},
            )
        val service = BindPhoneService(api, tokens, f.service, PhoneBindingState(), Host)
        val config = BindPhonePageConfig(service, f.config.texts, "wechat")
        bind = BindPhoneViewModel(config, SavedStateHandle())
        own(bind)
        show { BindPhoneScreen(config) }
    }

    private fun typeFast(
        tag: String,
        text: String,
    ) {
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.CREATED }
        text.forEach {
            rule.onNodeWithTag(tag).performTextInput(it.toString())
            rule.mainClock.advanceTimeByFrame()
        }
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    /** 输入法每批提交几位，界面同样收不到新值。 */
    private fun typeInBatches(
        tag: String,
        vararg batches: String,
    ) {
        val keyboard = rule.inputConnection(tag)
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.CREATED }
        batches.forEach { digits ->
            rule.runOnUiThread { keyboard.batch { digits.forEach { commitText(it.toString(), 1) } } }
            rule.mainClock.advanceTimeByFrame()
        }
        rule.runOnUiThread { lifecycle.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    private fun shown(tag: String) =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    @Test
    fun loginPhoneKeepsTheTypedOrder() {
        own(f.model)
        f.model.onClearPhone()
        show { LoginScreen(f.config) }
        typeFast(LoginTags.PHONE, PHONE)
        assertEquals(PHONE, shown(LoginTags.PHONE))
        assertEquals(PHONE, f.model.state.value.phone)
    }

    @Test
    fun loginCodeKeepsTheTypedOrder() {
        own(f.model)
        f.model.onToggleAgreement()
        f.model.onGetCode()
        f.settle()
        show { LoginScreen(f.config) }
        typeFast(LoginTags.CODE, "13024")
        assertEquals("13024", shown(LoginTags.CODE))
        assertEquals("13024", f.model.state.value.code)
    }

    @Test
    fun bindPhoneAndCodeKeepTheTypedOrder() {
        showBind()
        typeFast(BindPhoneTags.PHONE, PHONE)
        typeFast(BindPhoneTags.CODE, "13024")
        assertEquals(PHONE, shown(BindPhoneTags.PHONE))
        assertEquals("13024", shown(BindPhoneTags.CODE))
        assertEquals(PHONE, bind.state.value.phone)
        assertEquals("13024", bind.state.value.code)
    }

    @Test
    fun loginCodeKeepsTheOrderOfBatchedDigits() {
        own(f.model)
        f.model.onToggleAgreement()
        f.model.onGetCode()
        f.settle()
        show { LoginScreen(f.config) }
        typeInBatches(LoginTags.CODE, "13", "02", "4")
        assertEquals("13024", shown(LoginTags.CODE))
        assertEquals("13024", f.model.state.value.code)
    }

    @Test
    fun bindCodeKeepsTheOrderOfBatchedDigits() {
        showBind()
        typeInBatches(BindPhoneTags.CODE, "13", "02", "4")
        assertEquals("13024", shown(BindPhoneTags.CODE))
        assertEquals("13024", bind.state.value.code)
    }

    private object Device : DeviceCredentials {
        override val deviceId = "device-late-echo"
        override val installSecret = "fixture-late-echo"
    }

    private object Host : BindPhoneHost {
        override fun phoneBound(owner: BindPhoneOwner) = Unit
    }

    private companion object {
        const val PHONE = "13800000000"
    }
}
