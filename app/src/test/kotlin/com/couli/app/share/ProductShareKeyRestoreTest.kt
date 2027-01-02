package com.couli.app.share

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.share.ProductShareHost.Companion.CONTACT
import com.couli.app.share.ProductShareHost.Companion.CREATE
import com.couli.app.share.ProductShareHost.Companion.changed
import com.couli.app.share.ProductShareHost.Companion.failure
import com.couli.app.share.ProductShareHost.Companion.materials
import com.couli.app.share.ProductShareHost.Companion.offline
import com.couli.app.share.ProductShareHost.Companion.ok
import com.couli.core.network.ApiResult
import com.couli.core.router.UpdateCheck
import com.couli.feature.product.ProductShareViewModel
import com.couli.feature.product.ShareFailureKind
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.SharePhase
import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * App 进程被系统回收、分享页重建之后用哪个幂等键（BR-ID-10 细则「恢复执行时用哪个幂等键」、BR-ATTR-10、契约 createShare：成功与 3xxxx 按键
 * 存下、原样重放）：得知返利停用之前发出的键、服务端已经明确拒绝的键都不再用，重建后是新的请求；结果不明的沿用原键，不多生成一份。
 * 重建凭两样东西：系统存下的页面状态（可能比得知停用还早，之后再删也改不到它），和本机按账号、平台存着的停用记录；上一次运行的内存都没有了。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1400dp-xhdpi")
class ProductShareKeyRestoreTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { ProductShareHost(rule) }
    private val saved = SavedStateHandle()

    @After fun close() = host.close()

    // ---------------------------------------------------------------- 停用之后

    /** 已经生成好的页被别的页停用。 */
    @Test fun aReadyPageStoppedElsewhereAsksWithANewKey() {
        host.open("jd")
        host.server.keep(CREATE, ok(materials()))
        assertEquals("前提：已经生成好", SharePhase.READY, phase(build(saved)))
        val before = lastKey()
        pushBlocked("taobao")
        assertAsksAnew(before)
    }

    /** 回包丢了、停在可以重试的失败，随后被停用。 */
    @Test fun aLostPageStoppedElsewhereAsksWithANewKey() {
        loseTheFirst()
        val before = lastKey()
        pushBlocked("taobao")
        assertAsksAnew(before)
    }

    /** 生成还在路上就得知停用。 */
    @Test fun aPageStoppedWhileGeneratingAsksWithANewKey() {
        host.open("jd")
        host.server.hold(CREATE)
        build(saved)
        val before = lastKey()
        pushBlocked("taobao")
        assertAsksAnew(before)
    }

    /** 停用之后页面重建，还没来得及再问，进程又被回收：停用之前的键也已经不在了。 */
    @Test fun aKeyFoundUnusableIsGoneEvenBeforeTheNextRequest() {
        loseTheFirst()
        val before = lastKey()
        val older = copyOf(saved)
        pushBlocked("taobao")
        val asked = host.creates().size
        versionCheck(UpdateCheck.CHECKING)
        build(older)
        assertEquals("前提：还在等版本检查，没有发", asked, host.creates().size)
        val kept = copyOf(older)
        // 上一次运行到此为止，不再发请求
        rule.runOnUiThread { host.share.followBackStackIds(setOf("none")) }
        versionCheck(UpdateCheck.OK)
        assertAsksAnew(before, kept)
    }

    private fun versionCheck(state: UpdateCheck) {
        rule.runOnUiThread {
            host.base.clipboard.routing.update.value = state
        }
        host.settle()
    }

    /** 重建后发的是新键，服务端现在的答复（仍是停用）才算数；停用之前的成功不再出现。 */
    private fun assertAsksAnew(
        before: String?,
        state: SavedStateHandle = saved,
    ) {
        val asked = host.creates().size
        host.server.reply(CREATE, failure(BLOCKED))
        val page = restart(state)
        assertEquals("重建后问一次", asked + 1, host.creates().size)
        assertNotEquals("停用之前的键不再用", before, lastKey())
        assertEquals(
            ShareFailureKind.BLOCKED,
            page.controller.state.value.failure
                ?.kind,
        )
    }

    /** 停用之后用户再点【重试】发的新键，回包又丢了：这一把是停用之后的，重建后沿用。 */
    @Test fun aRetrySentAfterTheStopKeepsItsKey() {
        val page = loseTheFirst()
        pushBlocked("taobao")
        host.server.lose(CREATE, ok(materials()))
        rule.runOnUiThread { page.retry() }
        host.settle()
        val after = lastKey()
        val again = restart(saved)
        assertEquals("停用之后的键沿用", after, lastKey())
        assertEquals(SharePhase.READY, phase(again))
    }

    /** 停用的是别的平台。 */
    @Test fun aStopOfAnotherPlatformKeepsTheKey() {
        loseTheFirst()
        val before = lastKey()
        pushBlocked("jd")
        assertEquals(SharePhase.READY, phase(restart(saved)))
        assertEquals("沿用原键", before, lastKey())
    }

    // ---------------------------------------------------------------- 系统存下页面状态之后才得知停用

    /** 这一页已经生成好，系统存下了它的状态；在后台的另一页随后问出停用，App 没再回前台就被回收。 */
    @Test fun aStateSavedBeforeTheStopAsksWithANewKey() {
        host.open("jd")
        host.server.keep(CREATE, ok(materials()))
        assertEquals("前提：已经生成好", SharePhase.READY, phase(build(saved)))
        val before = lastKey()
        val late = host.server.hold(CREATE)
        host.push("taobao")
        val older = copyOf(saved)
        late.complete(failure(BLOCKED))
        host.settle()
        assertTrue("前提：得知停用", host.share.rebateBlocked("taobao"))
        assertAsksAnew(before, older)
    }

    /** 同样的先后，另一页没问出停用：还是那一次请求，不多生成一份。 */
    @Test fun aStateSavedWithoutALaterStopKeepsItsKey() {
        host.open("jd")
        host.server.keep(CREATE, ok(materials()))
        build(saved)
        val before = lastKey()
        val late = host.server.hold(CREATE)
        host.push("taobao")
        val older = copyOf(saved)
        late.complete(offline())
        host.settle()
        assertKeepsItsKey(before, older)
    }

    /** 存状态的时候还在等回包，后来在后台生成成功，再后来得知停用。 */
    @Test fun aStateSavedWhileGeneratingAsksWithANewKeyAfterTheStop() {
        host.open("jd")
        val answer = host.server.hold(CREATE)
        val page = build(saved)
        val before = lastKey()
        val older = copyOf(saved)
        answer.complete(ok(materials()))
        host.settle()
        assertEquals("前提：在后台生成好了", SharePhase.READY, phase(page))
        pushBlocked("taobao")
        assertAsksAnew(before, older)
    }

    /** 停用后来解除了：更早的那一份成功照样不拿回来，用的是服务端现在给的。 */
    @Test fun aStateSavedBeforeAStopThatWasLiftedAsksWithANewKey() {
        loseTheFirst()
        val before = lastKey()
        val older = copyOf(saved)
        pushBlocked("taobao")
        host.push("taobao")
        assertFalse("前提：已解除", host.share.rebateBlocked("taobao"))
        val asked = host.creates().size
        val page = restart(older)
        assertEquals("重建后问一次", asked + 1, host.creates().size)
        assertNotEquals("停用之前的键不再用", before, lastKey())
        assertEquals(SharePhase.READY, phase(page))
    }

    /** 重启之后换上的新键，回包丢了、再存一次状态、再重启：它是停用之后的，沿用。 */
    @Test fun theKeySentAfterTheStopIsKeptAcrossLaterRestarts() {
        loseTheFirst()
        val before = lastKey()
        val state = copyOf(saved)
        pushBlocked("taobao")
        host.server.lose(CREATE, ok(materials()))
        build(state, host.newShare())
        val after = lastKey()
        assertNotEquals("停用之前的键不再用", before, after)
        assertKeepsItsKey(after, state)
    }

    /** 又停用了一次：上一次停用之后发出的键也是旧的了。 */
    @Test fun onlyTheLatestStopCounts() {
        val page = loseTheFirst()
        pushBlocked("taobao")
        host.server.lose(CREATE, ok(materials()))
        rule.runOnUiThread { page.retry() }
        host.settle()
        val between = lastKey()
        val older = copyOf(saved)
        pushBlocked("taobao")
        assertAsksAnew(between, older)
    }

    // ---------------------------------------------------------------- 停用记在哪个账号、哪个平台名下

    /** 淘宝停用之后京东也停用：淘宝的记录还在。 */
    @Test fun aLaterStopOfAnotherPlatformLeavesTheFirstOneRecorded() {
        loseTheFirst()
        val before = lastKey()
        val older = copyOf(saved)
        pushBlocked("taobao")
        pushBlocked("jd")
        assertAsksAnew(before, older)
    }

    /** 同一个人退出又登录，再重启：还是这个账号的停用。 */
    @Test fun aStopIsRememberedForTheSameAccountAfterSigningInAgain() {
        loseTheFirst()
        val before = lastKey()
        val older = copyOf(saved)
        pushBlocked("taobao")
        host.signInAgain()
        assertAsksAnew(before, older)
    }

    /** 中间换别的账号登录，那个账号也停用过，再换回来：原来账号的记录还在。 */
    @Test fun aStopIsRememberedAfterAnotherAccountUsedTheApp() {
        loseTheFirst()
        val before = lastKey()
        val older = copyOf(saved)
        pushBlocked("taobao")
        signIn("u2")
        pushBlocked("taobao")
        signIn("u1")
        assertAsksAnew(before, older)
    }

    /** 别的账号停用，不动这个账号的键。 */
    @Test fun aStopOfAnotherAccountKeepsTheKey() {
        host.open("jd")
        signIn("u2")
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        val before = lastKey()
        signIn("u1")
        pushBlocked("taobao")
        signIn("u2")
        assertKeepsItsKey(before, saved)
    }

    /** 换了账号之后，上一个账号问来的停用才到：不记到现在这个账号名下。 */
    @Test fun aLateStopFromThePreviousAccountIsNotRecordedForThisOne() {
        host.open("jd")
        val late = host.server.hold(CREATE)
        host.push("taobao")
        signIn("u2")
        host.server.lose(CREATE, ok(materials()))
        build(saved)
        val before = lastKey()
        late.complete(failure(BLOCKED))
        host.settle()
        assertKeepsItsKey(before, saved)
    }

    private fun signIn(account: String) {
        host.account = account
        host.signInAgain()
    }

    /** 重启后问了一次，用的还是 [key]，拿回的就是那一份。 */
    private fun assertKeepsItsKey(
        key: String?,
        state: SavedStateHandle,
    ) {
        val asked = host.creates().size
        val page = restart(state)
        assertEquals("重建后问一次", asked + 1, host.creates().size)
        assertEquals("沿用原键", key, lastKey())
        assertEquals(SharePhase.READY, phase(page))
    }

    // ---------------------------------------------------------------- 服务端明确拒绝之后

    /** 3xxxx 已经按键存下，同键只会拿回那次的拒绝：重建后用新键，拿到的是服务端现在的答复。 */
    @Test fun aRefusedRequestIsAskedAgainWithANewKey() {
        host.open("jd")
        val refusals =
            listOf(
                "taobao" to failure(30101),
                "taobao" to failure(30102),
                "pdd" to failure(30111),
                "taobao" to failure(BLOCKED),
                "taobao" to failure(30101, reason = "auth_unavailable"),
                "taobao" to failure(30103),
                "jd" to failure(30121),
                "taobao" to failure(30141),
            )
        val stuck =
            refusals.filter { (platform, answer) ->
                val state = SavedStateHandle()
                host.server.keep(CREATE, answer)
                build(state, host.newShare(), platform)
                val before = lastKey()
                val page = restart(state, platform)
                lastKey() == before || phase(page) != SharePhase.READY
            }
        assertEquals("还拿着旧键的", emptyList<String>(), stuck.map { (platform, answer) -> "$platform ${code(answer)}" })
    }

    /** 说成功、却缺淘口令：整份不用，同键也只会拿回这一份；重建后是新的请求。 */
    @Test fun anIncompleteSuccessIsAskedAgainWithANewKey() {
        host.open("jd")
        host.server.keep(CREATE, changed("taobao", "tpwd" to JsonNull))
        assertEquals("前提：没有生成成功", SharePhase.FAILED, phase(build(saved)))
        val before = lastKey()
        val asked = host.creates().size
        val page = restart(saved)
        assertEquals("重建后问一次", asked + 1, host.creates().size)
        assertNotEquals("那一把不再用", before, lastKey())
        assertEquals(SharePhase.READY, phase(page))
    }

    // ---------------------------------------------------------------- 结果不明

    /** 回包丢了、没有停用过：还是那一次请求，拿回丢掉的那一份。 */
    @Test fun aLostResultIsFetchedWithTheSameKey() {
        loseTheFirst()
        val before = lastKey()
        assertEquals(SharePhase.READY, phase(restart(saved)))
        assertEquals("沿用原键", before, lastKey())
    }

    /** 断网、服务端出错、还在处理、被限流：都没有结果，沿用原键。 */
    @Test fun anUnknownResultKeepsTheKey() {
        host.open("jd")
        val limited = failure(42901, waitMillis = SHORT_WAIT_MILLIS)
        val unknown = listOf(offline(), limited) + listOf(50001, 50303, 50401, 40901).map { failure(it) }
        val changed =
            unknown.filter { answer ->
                val state = SavedStateHandle()
                host.server.reply(CREATE, answer)
                build(state, host.newShare())
                val before = lastKey()
                val asked = host.creates().size
                restart(state)
                host.creates().size != asked + 1 || lastKey() != before
            }
        assertEquals("换了键、或者没有再问一次的", emptyList<String>(), changed.map(::code))
    }

    /** 等回包时进程被回收。 */
    @Test fun aRequestInFlightKeepsTheKey() {
        host.open("jd")
        host.server.hold(CREATE)
        build(saved)
        val before = lastKey()
        assertEquals(SharePhase.READY, phase(restart(saved)))
        assertEquals("沿用原键", before, lastKey())
    }

    // ---------------------------------------------------------------- 量具

    /** 淘宝分享页：服务端生成成功、回包丢了，停在可以重试的失败。 */
    private fun loseTheFirst(): ProductShareViewModel {
        host.open("jd")
        host.server.lose(CREATE, ok(materials()))
        return build(saved).also {
            assertEquals(
                ShareFailureKind.RETRY,
                it.controller.state.value.failure
                    ?.kind,
            )
        }
    }

    /** 再开一页，这一页问出停用。 */
    private fun pushBlocked(platform: String) {
        host.server.reply(CREATE, failure(BLOCKED))
        host.push(platform)
        host.assertFailure(checkNotNull(DefaultTexts.text("error.30153")), CONTACT, "返回")
    }

    /** App 进程重启：只有 [state] 此刻存下的还在。 */
    private fun restart(
        state: SavedStateHandle,
        platform: String = "taobao",
    ): ProductShareViewModel = build(copyOf(state), host.newShare(), platform)

    private fun copyOf(state: SavedStateHandle) = SavedStateHandle(state.keys().associateWith { state.get<Any?>(it) })

    /** 同一个回退栈条目（[state] 是它存下的状态）的分享页。 */
    private fun build(
        state: SavedStateHandle,
        share: AppShare = host.share,
        platform: String = "taobao",
    ): ProductShareViewModel {
        val config = checkNotNull(share.config(host.page(platform), "rebuilt", ShareHandoff { true }, {}))
        return rule.runOnUiThread { ProductShareViewModel(config, state) }.also { host.settle() }
    }

    private fun phase(page: ProductShareViewModel) = page.controller.state.value.phase

    private fun lastKey() = host.creates().last().idempotencyKey

    private fun code(answer: ApiResult) = (answer as? ApiResult.Failure)?.code?.toString() ?: "断网"

    private companion object {
        const val BLOCKED = 30153
        const val SHORT_WAIT_MILLIS = 100L
    }
}
