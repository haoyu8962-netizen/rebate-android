package com.couli.app.me

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.network.ApiResult
import com.couli.feature.me.AccountTags
import com.couli.feature.me.MeTags
import com.couli.feature.me.SettingsController
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 设置页「手机号」一行：写什么（BR-ID-33 只显示服务端给的脱敏串），自助换号关着时点了怎样（BR-ID-06 细则「开关的客户端副本」）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1039dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsPhoneRowTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { SettingsVisualTestHost(rule) }
    private val offText = "暂不支持自助更换手机号，请联系客服"

    @After fun tearDown() = host.close()

    @Test fun boundPhoneShowsAndSpeaksTheMaskedNumber() {
        open(SettingsVisualFixtures.meWithPhone(MASKED))
        assertEquals("读屏一行读「手机号」和脱敏号", listOf("手机号", MASKED), spoken())
    }

    @Test fun boundPhoneWithoutAUsableNumberStillSaysBound() {
        open(SettingsVisualFixtures.meWithPhone(null))
        assertEquals(listOf("手机号", "已绑定"), spoken())
    }

    @Test fun numberInAnUnexpectedFormatIsNotShown() {
        open(SettingsVisualFixtures.meWithPhone("138-0000-5678"))
        assertEquals("格式不对就不显示号码", listOf("手机号", "已绑定"), spoken())
    }

    @Test fun unboundPhoneSaysUnbound() {
        open(SettingsVisualFixtures.meWithPhone(MASKED, bound = false))
        assertEquals("没绑时即使带了号码也不显示", listOf("手机号", "未绑定"), spoken())
    }

    @Test
    @Config(qualifiers = "w320dp-h1039dp-xhdpi")
    fun largeTextKeepsTheNumberInOnePiece() {
        host.api.answers[SettingsVisualApi.GET_ME] = SettingsVisualFixtures.meWithPhone(MASKED)
        host.launch(fontScale = 2f)
        val value = rule.textUnder(ROW, MASKED)
        assertEquals("号码不从中间断开", 1, value.lines())
        value.assertTextFully()
        rule.textUnder(ROW, "手机号").assertTextFully()
    }

    @Test fun switchedOffPhoneChangeOnlyShowsATip() {
        host.env.config = SettingsVisualFixtures.phoneChangeConfig("false")
        open(SettingsVisualFixtures.meWithPhone(MASKED))
        val requests = host.api.calls.size
        host.tapRow(SettingsRows.PHONE)
        host.settle("提示") { host.count(offText) == 1 }
        assertFalse("不进换号页", host.has(AccountTags.PHONE_PAGE))
        assertTrue("还在设置页", host.has(MeTags.SETTINGS_PAGE))
        assertEquals("不发请求", requests, host.api.calls.size)
        assertTrue("不跳别的页", host.env.opened.isEmpty() && host.accountEnv.opened.isEmpty())
    }

    @Test fun switchIsReadWhenTapped() {
        open(SettingsVisualFixtures.meWithPhone(MASKED))
        host.env.config = SettingsVisualFixtures.phoneChangeConfig("false")
        host.tapRow(SettingsRows.PHONE)
        host.settle("提示") { host.count(offText) == 1 }
        assertFalse(host.has(AccountTags.PHONE_PAGE))
        host.env.config = SettingsVisualFixtures.phoneChangeConfig("true")
        host.tapRow(SettingsRows.PHONE)
        host.settle("重新开启后进换号页") { host.has(AccountTags.PHONE_PAGE) }
    }

    @Test fun missingKeyOpensPhoneChange() = opensPhoneChange(null)

    @Test fun nonBooleanValueOpensPhoneChange() = opensPhoneChange("\"false\"")

    @Test fun switchedOffPhoneChangeDoesNotBlockTheFirstBinding() {
        host.env.config = SettingsVisualFixtures.phoneChangeConfig("false")
        open(SettingsVisualFixtures.meWithPhone(null, bound = false))
        host.tapRow(SettingsRows.PHONE)
        assertEquals("没绑手机的仍去绑定页", listOf(SettingsController.BIND_PHONE), host.env.opened.map { it.first })
        assertEquals(0, host.count(offText))
    }

    private fun opensPhoneChange(flag: String?) {
        host.env.config = SettingsVisualFixtures.phoneChangeConfig(flag)
        open(SettingsVisualFixtures.meWithPhone(MASKED))
        host.tapRow(SettingsRows.PHONE)
        host.settle("进换号页") { host.has(AccountTags.PHONE_PAGE) }
        assertEquals(0, host.count(offText))
    }

    private fun open(me: ApiResult) {
        host.api.answers[SettingsVisualApi.GET_ME] = me
        host.launch()
    }

    private fun spoken(): List<String> = rule.onNodeWithTag(ROW).fetchSemanticsNode().spokenParts()

    private companion object {
        const val MASKED = "138****5678"
        const val ROW = MeTags.SETTINGS_ROW_PREFIX + SettingsRows.PHONE
    }
}
