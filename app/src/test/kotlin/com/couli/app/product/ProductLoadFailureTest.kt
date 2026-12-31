package com.couli.app.product

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import com.couli.feature.product.ProductTags
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 整页加载失败的字（BR-TEXT-14 `state.load_failed`、`state.timeout`、`net.unavailable`）：断网、超时、其他失败和错误码各说各的。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1800dp-xhdpi")
class ProductLoadFailureTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun disconnectIsTheOnlyOneCalledOffline() = transport("disconnect", "网络不可用", "请检查网络后重试")

    @Test fun timeoutSaysTheNetworkIsUnstable() = transport("timeout", "加载失败", "网络不稳定，请重试")

    @Test fun gatewayPageSaysTheContentDidNotLoad() = transport("no_envelope", "加载失败", "内容没有加载出来，请重试")

    @Test fun serverErrorKeepsItsTraceCode() {
        host.api.fail(50401)
        host.launch()
        shows("加载失败", "出了点问题，请稍后再试（000123）")
    }

    @Test fun rateLimitKeepsRetryDisabledAndSaysWhy() {
        val effect = ErrorEffect(42901, ErrorEffectKind.DISABLE_BUTTON, ReplayMode.NONE, false, disableMillis = 60_000)
        host.api.answer = ApiResult.Failure(42901, "", JsonObject(emptyMap()), ProductVisualApi.TRACE, effect, null)
        host.launch()
        shows("加载失败", "操作太频繁，请稍后再试（000123）")
        rule.onNodeWithTag(ProductTags.RETRY).assertIsNotEnabled().performClick()
        assertEquals(1, host.api.calls.size)
    }

    private fun transport(
        kind: String,
        title: String,
        message: String,
    ) {
        host.api.answer = ApiResult.TransportFailure(kind, null, null, false)
        host.launch()
        shows(title, message)
        assertEquals(listOf("$title，$message"), host.spoken)
        rule.onNodeWithTag(ProductTags.RETRY).assertIsEnabled().performClick()
        assertEquals(2, host.api.calls.size)
    }

    private fun shows(vararg texts: String) = texts.forEach { rule.onNodeWithText(it).assertIsDisplayed() }
}
