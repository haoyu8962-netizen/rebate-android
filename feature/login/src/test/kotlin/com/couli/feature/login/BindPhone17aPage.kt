package com.couli.feature.login

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.couli.core.designsystem.CouliTheme
import com.couli.core.network.SessionScopeRaw

/** 真实页面接测试手里的 ViewModel：先把它放进页面会去取的 store。 */
internal class PageStore17a : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()

    inline fun <reified M : ViewModel> own(model: M) {
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = model as T
            }
        ViewModelProvider(this, factory)[M::class.java]
    }
}

/** 已登录、还没绑手机的账号打开绑手机页；发码走 [Login17aFixture.sendAnswer]，时钟用夹具的。 */
internal class BindPhone17aPage(
    f: Login17aFixture,
    texts: LoginTexts,
) {
    val config: BindPhonePageConfig
    val model: BindPhoneViewModel

    init {
        f.tokens.save("access-bind", "refresh-bind", SessionScopeRaw.FULL, "user-bind")
        val service = BindPhoneService(f.api, f.tokens, f.service, PhoneBindingState(), Host) { f.now }
        config = BindPhonePageConfig(service, texts, "wechat", clock = { f.now })
        model = BindPhoneViewModel(config, SavedStateHandle())
    }

    private object Host : BindPhoneHost {
        override fun phoneBound(owner: BindPhoneOwner) = Unit
    }
}

internal fun ComposeContentTestRule.showPage(
    store: PageStore17a,
    page: @Composable () -> Unit,
) {
    setContent {
        CompositionLocalProvider(LocalViewModelStoreOwner provides store) { CouliTheme(content = page) }
    }
    waitForIdle()
}
