package com.couli.app.wallet.labor

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.wallet.visual.PayoutIdentityPage
import com.couli.app.wallet.visual.PayoutIdentityVisualFixtures
import com.couli.app.wallet.visual.PayoutIdentityVisualHost
import com.couli.core.network.ApiResult
import com.couli.core.network.ErrorEffect
import com.couli.core.network.ErrorEffectKind
import com.couli.core.network.ReplayMode
import com.couli.feature.wallet.WalletTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 签署成功后的那一次复查（BR-WDR-31：每个版本各签一次；规格 app-labor-agreement §1、§2；契约 getLaborAgreement 的 version 是整数）：只有服务端给出比刚签的
 * 更新的版本、并且写明需要签（need_sign=true），才换成那一版；其余都按已签成功返回一次。换成新的一份时从头读起。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Suppress("TooManyFunctions") // 复查的每种回答一条
class LaborRecheckTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { PayoutIdentityVisualHost(rule) }

    @After fun close() = host.close()

    // ---------------------------------------------------------------- 全文区的位置

    @Test fun aNewerVersionStartsFromTheTopOfItsText() {
        launch(agreement(3))
        scrollText()
        signThenRecheck(agreement(4, signed = 3))
        assertShows(4)
        assertEquals("新的一份从头读起", 0f, offset(), 0f)
        assertEquals("不沿用上一版的勾选", ToggleableState.Off, checkState())
        assertEquals("新版本还没签：停在本页", 0, host.backs)
    }

    /** 还是同一份全文：勾选不会把读到的位置弹回开头。 */
    @Test fun tickingKeepsTheReadingPosition() {
        launch(agreement(3))
        val before = scrollText()
        tap(WalletTags.LABOR_CHECK)
        assertEquals(ToggleableState.On, checkState())
        assertEquals("读到的位置不变", before, offset(), 0f)
    }

    // ---------------------------------------------------------------- 换成新版，还是按已签返回

    /** 版本按整数比大小：10 比 9 新。 */
    @Test fun versionTenIsNewerThanNine() {
        launch(agreement(9))
        signThenRecheck(agreement(10, signed = 9))
        assertShows(10)
        assertEquals(0, host.backs)
    }

    /** 复查读到签署之前的旧记录：不换回旧版再要一次签名。 */
    @Test fun anOlderVersionDoesNotReplaceTheSignedOne() {
        launch(agreement(3))
        signThenRecheck(agreement(2, signed = 1))
        assertLeftAsSigned(3)
    }

    /** 9 比 10 旧，不因为写出来「9」排在「1」后面就当成新版。 */
    @Test fun versionNineIsOlderThanTen() {
        launch(agreement(10))
        signThenRecheck(agreement(9, signed = 8))
        assertLeftAsSigned(10)
    }

    /** 同一版本、签署记录还没跟上：按已签成功返回。 */
    @Test fun theSameVersionNotYetRecordedLeavesAsSigned() {
        launch(agreement(3))
        signThenRecheck(agreement(3, signed = 2))
        assertLeftAsSigned(3)
    }

    /** 有更新的版本但不要求重签：刚签的仍然有效。 */
    @Test fun aNewerVersionThatNeedsNoSignatureLeavesAsSigned() {
        launch(agreement(3))
        signThenRecheck(agreement(4, signed = 3, needSign = false))
        assertLeftAsSigned(3)
    }

    /** 没写明要不要签：不推断成要签。 */
    @Test fun aNewerVersionWithoutNeedSignLeavesAsSigned() {
        launch(agreement(3))
        signThenRecheck(JsonObject(agreement(4, signed = 3) - "need_sign"))
        assertLeftAsSigned(3)
    }

    // ---------------------------------------------------------------- 强更、会话结束

    @Test fun aForcedUpdateOnTheRecheckLeavesOnceAndNoMore() {
        launch(agreement(3))
        signThenRecheck(forcedUpdate())
        assertLeftAsSigned(3)
    }

    /** 页面不可见时复查得到强更：回来只返回一次。 */
    @Test fun aForcedUpdateOnAHiddenRecheckLeavesOnceOnReturn() {
        launch(agreement(3))
        val hold = signWithHeldRecheck()
        shown(false)
        host.backends.currentAnswer = forcedUpdate()
        complete(hold)
        assertEquals("不可见时不返回", 0, host.backs)
        shown(true)
        assertLeftAsSigned(3)
    }

    /** 复查时会话结束：会话结束有自己的去处，本页不再退一页，清空前后回到可见也不补。 */
    @Test fun anEndedSessionOnTheRecheckLeavesNothing() {
        launch(agreement(3))
        val hold = signWithHeldRecheck()
        host.backends.currentAnswer =
            ApiResult.SessionEnded(ErrorEffect(0, ErrorEffectKind.CLEAR_SESSION_LOGIN, ReplayMode.NONE, false, null))
        rule.runOnIdle { host.env.epoch += 1 }
        complete(hold)
        assertEquals("会话已结束：不退页", 0, host.backs)
        shown(false)
        shown(true)
        assertEquals("回到可见也不补", 0, host.backs)
        host.backends.currentAnswer = PayoutIdentityVisualFixtures.ok(agreement(3))
        rule.runOnIdle { host.laborModel.controller.onSessionChanged() }
        shown(false)
        shown(true)
        assertEquals("清空之后也不补", 0, host.backs)
        assertEquals("不重签", 1, host.backends.signs.size)
    }

    // ---------------------------------------------------------------- 工具

    private fun launch(first: JsonObject) {
        host.backends.currentAnswer = PayoutIdentityVisualFixtures.ok(first)
        host.launch(PayoutIdentityPage.LABOR)
    }

    private fun signThenRecheck(answer: JsonObject) = signThenRecheck(PayoutIdentityVisualFixtures.ok(answer))

    private fun signThenRecheck(answer: ApiResult) {
        tap(WalletTags.LABOR_CHECK)
        host.backends.currentAnswer = answer
        tap(WalletTags.LABOR_SIGN)
        assertEquals("签署成功后再取一次", 2, host.backends.reads)
    }

    /** 签署已成功，复查在途。 */
    private fun signWithHeldRecheck(): CompletableDeferred<Unit> {
        tap(WalletTags.LABOR_CHECK)
        val hold = CompletableDeferred<Unit>().also { host.backends.readHold = it }
        tap(WalletTags.LABOR_SIGN)
        assertEquals("前提：复查在途", 2, host.backends.reads)
        assertEquals(0, host.backs)
        return hold
    }

    private fun complete(hold: CompletableDeferred<Unit>) {
        rule.runOnIdle { hold.complete(Unit) }
        rule.waitForIdle()
    }

    /** 按已签返回一次：没有换成别的版本、没有再签，之后回到可见也不多退一页。 */
    private fun assertLeftAsSigned(version: Int) {
        assertEquals("按已签成功返回一次", 1, host.backs)
        assertEquals("只签过这一版", listOf(version.toString()), host.backends.signs.map { it.first })
        assertShows(version)
        shown(false)
        shown(true)
        assertEquals("不多退一页", 1, host.backs)
    }

    private fun shown(visible: Boolean) {
        rule.runOnIdle { host.laborModel.controller.onVisibility(visible) }
        rule.waitForIdle()
    }

    private fun tap(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun checkState(): ToggleableState? =
        rule
            .onNodeWithTag(WalletTags.LABOR_CHECK)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ToggleableState)

    private fun offset(): Float =
        rule
            .onNodeWithTag(WalletTags.LABOR_TEXT)
            .fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange]
            .value()

    /** 往下读一段，返回停下来的位置。 */
    private fun scrollText(): Float {
        rule.onNodeWithTag(WalletTags.LABOR_TEXT).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, SCROLL) }
        rule.waitForIdle()
        return offset().also { assertTrue("前提：已经往下读了一段（$it）", it > 0f) }
    }

    /** 页面上的全文是第 [version] 版。 */
    private fun assertShows(version: Int) {
        val shown =
            (1..MAX_VERSION).filter {
                rule.onAllNodes(hasText(heading(it), substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        assertEquals("显示的版本", listOf(version), shown)
    }

    private fun agreement(
        version: Int,
        signed: Int = version - 1,
        needSign: Boolean = true,
    ): JsonObject =
        JsonObject(
            PayoutIdentityVisualFixtures.labor() +
                mapOf(
                    "version" to JsonPrimitive(version.toString()),
                    "text" to JsonPrimitive(heading(version) + (1..CLAUSES).joinToString("") { "\n第 $it 条（测试替身，不是正式条款）" }),
                    "text_sha256" to JsonPrimitive("%064d".format(version)),
                    "need_sign" to JsonPrimitive(needSign),
                    "signed_version" to JsonPrimitive(signed.toString()),
                ),
        )

    private fun heading(version: Int) = "测试正文·版本〔$version〕"

    private fun forcedUpdate(): ApiResult =
        ApiResult.Failure(
            10405,
            "",
            JsonObject(emptyMap()),
            PayoutIdentityVisualFixtures.TRACE,
            ErrorEffect(10405, ErrorEffectKind.FORCE_UPDATE, ReplayMode.NONE, false, null),
            null,
        )

    private companion object {
        const val SCROLL = 600f
        const val CLAUSES = 60
        const val MAX_VERSION = 12
    }
}
