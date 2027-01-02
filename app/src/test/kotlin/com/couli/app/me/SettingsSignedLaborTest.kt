@file:OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)

package com.couli.app.me

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.me.account.AccountRaw
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.PageApi
import com.couli.feature.me.AccountIdentity
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeIdentity
import com.couli.feature.me.MeTags
import com.couli.feature.me.SettingsController
import com.couli.feature.me.SignedLabor
import com.couli.feature.me.SignedLaborController
import com.couli.feature.me.SignedLaborState
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 设置的协议半屏里查看已签的劳务协议（BR-WDR-31）：只有签过的人看得到，只读；签的是旧版本时不拿现行正文冒充。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsSignedLaborTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val host by lazy { SettingsVisualTestHost(rule) }
    private val fetched = mutableListOf<Pair<String, String>>()
    private var answer: suspend () -> String? = { TEXT }

    @After fun tearDown() = host.close()

    private fun launch(
        realname: String = "verified",
        agreement: ApiResult = agreement(signed = 2),
        dark: Boolean = false,
        fontScale: Float = 1f,
        session: String = "settings_member",
    ) {
        val me = (SettingsVisualFixtures.me() as ApiResult.Success).data as JsonObject
        host.api.answers[SettingsVisualApi.GET_ME] =
            SettingsVisualFixtures.ok(JsonObject(me + ("realname_status" to JsonPrimitive(realname))))
        host.api.answers[GET_LABOR] = agreement
        host.laborText = { url, sha ->
            fetched += url to sha
            answer()
        }
        host.launch(session = session, dark = dark, fontScale = fontScale)
    }

    private fun openSheet() {
        host.tapRow(SettingsRows.AGREEMENT)
        assertTrue(host.has(MeTags.AGREEMENT_SHEET))
    }

    private fun openLabor() {
        openSheet()
        host.tap(MeTags.AGREEMENT_LABOR)
        assertTrue(host.has(MeTags.LABOR_PAGE))
    }

    private fun assertNoEntry() {
        openSheet()
        assertFalse("没有「劳务协议」", host.has(MeTags.AGREEMENT_LABOR))
        assertTrue("另外两份照常", host.has(MeTags.AGREEMENT_USER) && host.has(MeTags.AGREEMENT_PRIVACY))
        assertFalse("不因此多出提示", host.has(MeTags.TOAST))
        assertFalse(host.has(MeTags.SETTINGS_ME_ERROR))
    }

    // ---------------------------------------------------------------- 谁看得到

    @Test fun withoutARealNameThereIsNoEntryAndNoRequest() {
        launch(realname = "none", agreement = SettingsVisualFixtures.failure(30304))
        assertNoEntry()
        assertEquals(0, host.api.count(GET_LABOR))
    }

    @Test fun guestsHaveNoEntryAndNoRequest() {
        launch(session = "guest_consented")
        assertNoEntry()
        assertEquals(0, host.api.count(GET_LABOR))
    }

    @Test fun someoneWhoNeverSignedHasNoEntry() {
        launch(agreement = agreement(signed = null))
        assertNoEntry()
        assertEquals(1, host.api.count(GET_LABOR))
    }

    @Test fun aFailedLookupHidesTheEntryQuietly() {
        launch(agreement = SettingsVisualFixtures.failure())
        assertNoEntry()
    }

    /** 只能注销的账号：进设置不查（同一个人正常登录时会查）。 */
    @Test fun aDeletionOnlyAccountIsNotLookedUp() {
        launch()
        val before = host.api.count(GET_LABOR)
        enter(AccountRaw.DELETION_ONLY)
        assertEquals("受限时不查", before, host.api.count(GET_LABOR))
        enter(AccountRaw.FULL)
        assertEquals("对照：正常登录时查一次", before + 1, host.api.count(GET_LABOR))
    }

    private fun enter(scope: String) {
        val me = host.env.identity()
        val controller = SettingsController(host.deps, me, null, host.account, AccountIdentity(me, scope))
        rule.runOnUiThread {
            controller.refresh()
            controller.onProfile()
        }
        host.idle()
    }

    // ---------------------------------------------------------------- 结果回来时已经换了人

    @Test fun aLookupAnsweredAfterTheAccountChangesIsDropped() = lookupAnsweredAfter(OTHER)

    @Test fun aLookupAnsweredAfterLoggingOutIsDropped() = lookupAnsweredAfter(SettingsVisualEnv.guest())

    @Test fun aTextThatArrivesAfterTheAccountChangesIsDropped() = textArrivesAfter(OTHER)

    @Test fun aTextThatArrivesAfterLoggingOutIsDropped() = textArrivesAfter(SettingsVisualEnv.guest())

    private fun lookupAnsweredAfter(next: MeIdentity) {
        launch()
        val hold = CompletableDeferred<Unit>()
        val controller = SettingsController(depsWith(HeldLabor(host.api, hold)), host.env.identity(), null)
        val before = host.api.count(GET_LABOR)
        rule.runOnUiThread {
            controller.refresh()
            controller.onProfile()
        }
        host.settle("查询已发出") { host.api.count(GET_LABOR) == before + 1 }
        switchTo(next, hold)
        assertNull("上一个人的协议不显示", controller.state.value.labor)
    }

    private fun textArrivesAfter(next: MeIdentity) {
        launch()
        val hold = CompletableDeferred<Unit>()
        answer = {
            hold.await()
            TEXT
        }
        val labor = SignedLabor(signedVersion = 2, signedAt = 0L, version = 2, textUrl = URL, textSha256 = SHA)
        val controller = SignedLaborController(host.deps, host.env.identity(), labor)
        rule.runOnUiThread { controller.load() }
        host.settle("全文在取") { fetched.size == 1 }
        switchTo(next, hold)
        assertEquals("上一个人的全文不显示", SignedLaborState(), controller.state.value)
    }

    /** 先换人，结果随后才到；页面还没来得及作废原来的执行器。 */
    private fun switchTo(
        next: MeIdentity,
        hold: CompletableDeferred<Unit>,
    ) {
        rule.runOnUiThread {
            host.env.identityFlow.value = next
            hold.complete(Unit)
        }
        host.idle()
    }

    private fun depsWith(api: PageApi) =
        MeDeps(
            api,
            host.env,
            host.deps.gates,
            host.deps.texts,
            clock = host.deps.clock,
            service = host.deps.service,
            laborText = host.deps.laborText,
        )

    /** 协议查询发出后等 [hold] 才有回答，其余照常。 */
    private class HeldLabor(
        private val api: PageApi,
        private val hold: CompletableDeferred<Unit>,
    ) : PageApi by api {
        override suspend fun send(call: ApiCall): ApiResult {
            val result = api.send(call)
            if (call.operationId == GET_LABOR) hold.await()
            return result
        }
    }

    // ---------------------------------------------------------------- 正文还在下载就走了

    @Test fun goingBackStopsTheDownloadAndReopeningStartsOnlyOne() {
        holdDownloads()
        launch()
        openLabor()
        host.settle("正文在下载") { downloading == 1 }
        pressBack()
        assertTrue("前提：回到设置", host.has(MeTags.SETTINGS_PAGE))
        assertEquals("离开就停", 0, downloading)
        openLabor()
        host.settle("重新下载") { fetched.size == 2 }
        assertEquals("只有一次在下载", 1, downloading)
    }

    @Test fun changingAccountsStopsTheDownload() = downloadStopsAfter(OTHER)

    @Test fun loggingOutStopsTheDownload() = downloadStopsAfter(SettingsVisualEnv.guest())

    @Test fun aNewDownloadReplacesTheOneInProgress() {
        holdDownloads()
        launch()
        val labor = SignedLabor(signedVersion = 2, signedAt = 0L, version = 2, textUrl = URL, textSha256 = SHA)
        val controller = SignedLaborController(host.deps, host.env.identity(), labor)
        rule.runOnUiThread {
            controller.load()
            controller.load()
        }
        host.settle("正文在下载") { fetched.size == 2 }
        assertEquals(1, downloading)
    }

    private fun downloadStopsAfter(next: MeIdentity) {
        holdDownloads()
        launch()
        openLabor()
        host.settle("正文在下载") { downloading == 1 }
        rule.runOnUiThread { host.env.identityFlow.value = next }
        host.idle()
        assertEquals(0, downloading)
    }

    /** 正在下载的正文份数；被取消的减掉。 */
    private var downloading = 0

    private fun holdDownloads() {
        answer = {
            downloading += 1
            try {
                CompletableDeferred<String?>().await()
            } finally {
                downloading -= 1
            }
        }
    }

    private fun pressBack() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        host.idle()
    }

    // ---------------------------------------------------------------- 看到什么

    @Test fun theCurrentVersionShowsItsFullTextAndSigningTimeReadOnly() {
        launch()
        openLabor()
        host.settle("全文") { host.has(MeTags.LABOR_TEXT) }
        assertEquals(1, host.count(TEXT))
        assertEquals(1, host.count("版本 2"))
        assertEquals(1, host.count("签署时间 2026-10-17 09:30"))
        assertEquals("按服务端给的地址和摘要取", listOf(URL to SHA), fetched)
        assertEquals("没有签署按钮", 0, rule.onAllNodes(hasText("签署", substring = true) and hasClickAction()).fetchSemanticsNodes().size)
        assertEquals(
            "只读过协议，没有别的请求",
            setOf(GET_LABOR, SettingsVisualApi.GET_ME),
            host.api.calls
                .map { it.operationId }
                .toSet(),
        )
        pressBack()
        assertTrue("返回到设置", host.has(MeTags.SETTINGS_PAGE))
        assertEquals(0, host.backs)
    }

    @Test fun anOlderVersionNeverShowsTheCurrentText() {
        launch(agreement = agreement(signed = 1))
        openLabor()
        assertEquals(1, host.count("版本 1"))
        assertEquals(1, host.count("签署时间 2026-10-17 09:30"))
        assertEquals(1, host.count("协议后来更新过，当时签的全文这里看不到"))
        assertFalse(host.has(MeTags.LABOR_TEXT))
        assertEquals("不取现行正文", emptyList<Pair<String, String>>(), fetched)
        assertEquals(0, host.count("版本 2"))
    }

    @Test fun aTextThatCannotBeVerifiedOffersRetry() {
        answer = { null }
        launch()
        openLabor()
        host.settle("没有加载出来") { host.has(MeTags.LABOR_ERROR) }
        assertFalse(host.has(MeTags.LABOR_TEXT))
        answer = { TEXT }
        host.tap(rule.onNode(hasText("重试") and hasClickAction()))
        host.settle("重试后有全文") { host.has(MeTags.LABOR_TEXT) }
        assertFalse(host.has(MeTags.LABOR_ERROR))
    }

    // ---------------------------------------------------------------- 画面

    @Test fun sheetLight() {
        launch()
        openSheet()
        shot("sheet-light")
    }

    @Test fun textLight() = textShot("text-light")

    @Test fun textDark() = textShot("text-dark", dark = true)

    @Test
    @Config(qualifiers = "w320dp-h844dp-xhdpi")
    fun textNarrowFont200() = textShot("text-320-font200-light", fontScale = 2f)

    @Test fun replacedLight() {
        launch(agreement = agreement(signed = 1))
        openLabor()
        shot("replaced-light")
    }

    @Test fun errorLight() {
        answer = { null }
        launch()
        openLabor()
        host.settle("没有加载出来") { host.has(MeTags.LABOR_ERROR) }
        shot("error-light")
    }

    @Test fun loadingLight() {
        answer = { CompletableDeferred<String?>().await() }
        launch()
        openLabor()
        rule.mainClock.advanceTimeBy(SKELETON_WAIT)
        shot("loading-light")
    }

    private fun textShot(
        name: String,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        answer = { List(PARAGRAPHS) { "第 ${it + 1} 条　$TEXT。这一条是样例正文，用来看长文的排版与折行。" }.joinToString("\n\n") }
        launch(dark = dark, fontScale = fontScale)
        openLabor()
        host.settle("全文") { host.has(MeTags.LABOR_TEXT) }
        shot(name)
    }

    private fun shot(name: String) = captureScreenRoboImage("src/test/snapshots/settings-labor/$name.png")

    private companion object {
        const val GET_LABOR = "getLaborAgreement"
        val OTHER = SettingsVisualEnv.member().copy(account = "another-member", epoch = 2)
        const val TEXT = "样例协议正文"
        const val URL = "https://cdn.example.test/legal/labor-agreement-v2.html"
        const val SHA = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        const val PARAGRAPHS = 8
        const val SKELETON_WAIT = 1_000L

        /** 契约样例的形状：现行版本是 2。 */
        fun agreement(signed: Int?): ApiResult {
            val at = signed?.let { "\"2026-10-17T09:30:00+08:00\"" }
            return SettingsVisualFixtures.ok(
                Json.parseToJsonElement(
                    """{"version":2,"text_url":"$URL","text_sha256":"$SHA","need_sign":${signed == null},""" +
                        """"signed_version":$signed,"signed_at":$at}""",
                ) as JsonObject,
            )
        }
    }
}
