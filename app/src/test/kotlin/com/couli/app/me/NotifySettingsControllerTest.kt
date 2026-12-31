package com.couli.app.me

import com.couli.core.network.ApiResult
import com.couli.core.network.LocalRejectReason
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import com.couli.feature.me.NotifyBackend
import com.couli.feature.me.NotifySettingsController
import com.couli.feature.me.NotifySwitches
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 通知设置执行器（F-MSG-04、BR-WATCH-19 ③）：更新是整体替换，没有界面的订阅、营销两项按刚读到的值原样带回，没读全就不提交；写入在途、失败回滚、
 * 换账号后到达的结果各自的处理。
 */
class NotifySettingsControllerTest {
    private val service = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val env = SettingsVisualEnv()
    private val backend = Backend()
    private val clock = { 0L }
    private val gates = MeGates(service, clock = clock)
    private val deps = MeDeps(SettingsVisualApi(), env, gates, notify = backend, clock = clock, service = service)
    private val controller = NotifySettingsController(deps, env.identity())

    /** 读写都可以扣住再放行；记下每次提交的整份设置。 */
    private class Backend : NotifyBackend {
        val gets = mutableListOf<String>()
        val puts = mutableListOf<Pair<String, NotifySwitches>>()
        var read: ApiResult = data("""{"service_push":true,"subscription_push":false,"marketing_push":true}""")
        var write: (NotifySwitches) -> ApiResult = { SettingsVisualFixtures.ok(it.toJson()) }
        var holdWrite: CompletableDeferred<Unit>? = null
        var holdRead: CompletableDeferred<Unit>? = null

        override suspend fun get(
            account: String,
            allowed: () -> Boolean,
        ): ApiResult {
            if (!allowed()) return ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
            gets += account
            val answer = read
            holdRead?.await()
            return answer
        }

        override suspend fun put(
            account: String,
            switches: NotifySwitches,
            allowed: () -> Boolean,
        ): ApiResult {
            if (!allowed()) return ApiResult.LocalReject(LocalRejectReason.CALL_CANCELLED)
            puts += account to switches
            holdWrite?.await()
            return write(switches)
        }
    }

    @After
    fun tearDown() = service.cancel()

    @Test
    fun theOtherTwoSwitchesGoBackExactlyAsRead() {
        controller.load()
        controller.toggle(false)
        controller.toggle(true)
        assertEquals(
            listOf(
                NotifySwitches(service = false, subscription = false, marketing = true),
                NotifySwitches(service = true, subscription = false, marketing = true),
            ),
            backend.puts.map { it.second },
        )
        assertEquals(true, controller.state.value.service)
    }

    @Test
    fun nothingIsSubmittedBeforeACompleteRead() {
        controller.toggle(false)
        assertEquals("还没读", 0, backend.puts.size)
        listOf(
            data("""{"service_push":true}"""),
            data("""{"service_push":true,"subscription_push":true,"marketing_push":"true"}"""),
            data("""{"service":true}"""),
            SettingsVisualFixtures.failure(),
        ).forEach { answer ->
            backend.read = answer
            controller.load()
            assertNull("没读全不显示开关：$answer", controller.state.value.service)
            assertNotNull("按读取失败给【重试】：$answer", controller.state.value.loadError)
            controller.toggle(false)
            assertEquals("没读到不许提交：$answer", 0, backend.puts.size)
        }
        backend.read = data("""{"service_push":true,"subscription_push":true,"marketing_push":true}""")
        controller.load()
        controller.toggle(false)
        assertEquals("重试读到之后照常提交", 1, backend.puts.size)
    }

    @Test
    fun aFailedSaveRestoresTheReadValuesForTheNextTry() {
        controller.load()
        backend.write = { SettingsVisualFixtures.failure() }
        controller.toggle(false)
        assertEquals("回到切换前的值", true, controller.state.value.service)
        val failed = controller.state.value.toast
        assertEquals("notify.switch_failed", failed?.key)
        assertFalse(controller.state.value.switching)
        backend.write = { SettingsVisualFixtures.ok(it.toJson()) }
        controller.toggle(false)
        assertEquals(NotifySwitches(service = false, subscription = false, marketing = true), backend.puts.last().second)
        assertEquals(false, controller.state.value.service)
    }

    /** 设置页读到、改了的值马上给两处开启通知的引导用；保存失败不改。 */
    @Test
    fun guidesFollowTheSavedServiceSwitch() {
        val feed = deps.servicePush
        assertNull("还没读到", feed.of(env.identity()))
        controller.load()
        assertEquals(true, feed.of(env.identity()))
        controller.toggle(false)
        assertEquals(false, feed.of(env.identity()))
        backend.write = { SettingsVisualFixtures.failure() }
        controller.toggle(true)
        assertEquals("没保存成功仍按关着", false, feed.of(env.identity()))
    }

    /** 引导读开关：同一账号不重复发，换号后旧账号的值与迟到的结果都不作数。 */
    @Test
    fun guideReadIsBoundToTheAccount() {
        val feed = deps.servicePush
        val first = env.identity()
        val hold = CompletableDeferred<Unit>()
        backend.holdRead = hold
        feed.load(first)
        feed.load(first)
        assertEquals("在途时不重复发", 1, backend.gets.size)
        val second = first.copy(account = "settings-visual-b", epoch = first.epoch + 1)
        env.identityFlow.value = second
        hold.complete(Unit)
        assertNull("迟到的旧账号结果丢弃", feed.of(first))
        assertNull(feed.of(second))
        backend.holdRead = null
        feed.load(second)
        assertEquals(listOf(first.account, second.account), backend.gets)
        assertEquals(true, feed.of(second))
        backend.read = SettingsVisualFixtures.failure()
        feed.load(second)
        assertEquals("重读失败保留读到过的值", true, feed.of(second))
    }

    /** 设置页保存之前发出的读取晚到，不能把刚关掉的开关改回去。 */
    @Test
    fun aLateGuideReadDoesNotOverrideTheSavedSwitch() {
        controller.load()
        val hold = CompletableDeferred<Unit>()
        backend.holdRead = hold
        deps.servicePush.load(env.identity())
        controller.toggle(false)
        hold.complete(Unit)
        assertEquals(false, deps.servicePush.of(env.identity()))
    }

    /** 保存成功以服务端返回的「已保存的设置」为准：下一次整体替换带的也是它。 */
    @Test
    fun theSavedAnswerBecomesTheNextBase() {
        controller.load()
        backend.write = { data("""{"service_push":false,"subscription_push":true,"marketing_push":false}""") }
        controller.toggle(false)
        controller.toggle(true)
        assertEquals(NotifySwitches(service = true, subscription = true, marketing = false), backend.puts.last().second)
    }

    /** 写入在途：不再接受第二次切换，也不发读取（读到的可能是写入之前的值）；写入结束后恢复。 */
    @Test
    fun oneWriteAtATimeAndNoReadWhileWriting() {
        controller.load()
        val hold = CompletableDeferred<Unit>()
        backend.holdWrite = hold
        controller.toggle(false)
        controller.toggle(true)
        controller.load()
        assertEquals("只有一次提交", 1, backend.puts.size)
        assertEquals("写入在途不读", 1, backend.gets.size)
        hold.complete(Unit)
        assertEquals(false, controller.state.value.service)
        controller.toggle(true)
        assertEquals(2, backend.puts.size)
    }

    /** 更早发起、晚到的读取不盖掉刚保存的值，也不成为下一次整体替换的底。 */
    @Test
    fun aLateReadDoesNotOverwriteTheSavedValues() {
        controller.load()
        val hold = CompletableDeferred<Unit>()
        backend.holdRead = hold
        backend.read = data("""{"service_push":true,"subscription_push":true,"marketing_push":true}""")
        controller.load()
        controller.toggle(false)
        hold.complete(Unit)
        assertEquals(false, controller.state.value.service)
        controller.toggle(true)
        assertEquals(NotifySwitches(service = true, subscription = false, marketing = true), backend.puts.last().second)
    }

    /** 换账号：旧页面的读写结果到达后不改状态，也不能再用旧账号读到的值提交。 */
    @Test
    fun afterAnAccountSwitchTheOldPageNeitherShowsNorSubmits() {
        controller.load()
        val hold = CompletableDeferred<Unit>()
        backend.holdWrite = hold
        controller.toggle(false)
        env.identityFlow.value = env.identity().copy(account = "settings-visual-b", epoch = 2)
        backend.write = { SettingsVisualFixtures.failure() }
        hold.complete(Unit)
        assertNull("旧账号的失败不提示给新账号", controller.state.value.toast)
        controller.toggle(true)
        controller.load()
        assertEquals("提交只带旧账号那一次", listOf(SettingsVisualEnv.ACCOUNT), backend.puts.map { it.first })
        assertEquals(1, backend.gets.size)
    }

    private companion object {
        fun data(json: String): ApiResult = SettingsVisualFixtures.ok(Json.parseToJsonElement(json) as JsonObject)
    }
}
