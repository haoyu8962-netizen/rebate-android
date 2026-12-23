package com.couli.core.privacy

import com.couli.core.privacy.DeviceRetryTrigger.LOGIN_TAP
import com.couli.core.privacy.DeviceRetryTrigger.NETWORK_RECOVERED
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * BR-ID-11（负责人 2026-12-23 确认）：设备注册退避等待期间，网络恢复、点登录 / 获取验证码各可提前补一次；同一时刻只有一次在进行，
 * 失败后仍按原来的时间与间隔继续。
 */
class PrivacyGateEarlyRetryTest {
    private class MemoryStore : PrivacyStore {
        override var decisionRaw: String = "not_decided"
        override var consentedVersion: String? = null
        override var consentedAtMillis: Long? = null
        override var basicMode: Boolean = false
        override var withdrawalCleanupPending: Boolean = false
    }

    private val delays = mutableListOf<Long>()
    private val timers = ArrayDeque<() -> Unit>()

    /** 每次注册的回调，由测试决定何时、以什么结果回来。 */
    private val attempts = mutableListOf<(Boolean) -> Unit>()

    private val gate =
        PrivacyGate(MemoryStore(), clock = { 1_000L }, bundledPolicyVersion = "1").apply {
            withdrawalCleanup = {}
            retryScheduler =
                RetryScheduler { delay, action ->
                    delays += delay
                    timers += action
                }
            registerDeviceStep { onResult -> attempts += onResult }
        }

    private fun consent() {
        gate.agree()
        gate.onConsented()
    }

    /** 断网首次打开：第一次注册失败，正在等第一段退避。 */
    private fun offlineFirstLaunch() {
        consent()
        attempts.last()(false)
        assertEquals(1, attempts.size)
        assertEquals(listOf(PrivacyGate.retryDelayMillis(1)), delays)
    }

    @Test
    fun networkRecoveryRegistersAtOnceAndEndsTheWait() {
        offlineFirstLaunch()

        gate.retryDeviceRegistrationEarly(NETWORK_RECOVERED)
        assertEquals("不等退避到点", 2, attempts.size)
        attempts.last()(true)

        timers.removeFirst()()
        gate.retryDeviceRegistrationEarly(LOGIN_TAP)
        assertEquals("已注册：原定时间到点、再点登录都不再发", 2, attempts.size)
        assertEquals(1, delays.size)
    }

    @Test
    fun repeatedTapsSendOneRequestAndEachTriggerIsUsedOncePerWait() {
        offlineFirstLaunch()

        repeat(5) { gate.retryDeviceRegistrationEarly(LOGIN_TAP) }
        gate.retryDeviceRegistrationEarly(NETWORK_RECOVERED)
        assertEquals("进行中只有一次", 2, attempts.size)

        attempts.last()(false)
        repeat(5) { gate.retryDeviceRegistrationEarly(LOGIN_TAP) }
        assertEquals("这段等待里点登录已经用过", 2, attempts.size)
        gate.retryDeviceRegistrationEarly(NETWORK_RECOVERED)
        assertEquals("网络恢复还没用过，进行中被忽略的那次不算", 3, attempts.size)
        attempts.last()(false)
        gate.retryDeviceRegistrationEarly(NETWORK_RECOVERED)
        assertEquals(3, attempts.size)
    }

    @Test
    fun failedEarlyRetryKeepsTheOriginalSchedule() {
        offlineFirstLaunch()
        gate.retryDeviceRegistrationEarly(LOGIN_TAP)
        attempts.last()(false)
        assertEquals("不重新排、不从头算", listOf(PrivacyGate.retryDelayMillis(1)), delays)

        timers.removeFirst()()
        assertEquals(3, attempts.size)
        attempts.last()(false)
        assertEquals(listOf(PrivacyGate.retryDelayMillis(1), PrivacyGate.retryDelayMillis(2)), delays)

        gate.retryDeviceRegistrationEarly(LOGIN_TAP)
        assertEquals("新的一段等待可以再补一次", 4, attempts.size)
    }

    @Test
    fun timerDueWhileEarlyRetryIsRunningDoesNotSendASecondRequest() {
        offlineFirstLaunch()
        gate.retryDeviceRegistrationEarly(NETWORK_RECOVERED)
        timers.removeFirst()()
        assertEquals(2, attempts.size)

        attempts.last()(false)
        assertEquals("当作原定那一次的失败，进入下一档", listOf(PrivacyGate.retryDelayMillis(1), PrivacyGate.retryDelayMillis(2)), delays)
        timers.removeFirst()()
        assertEquals(3, attempts.size)
    }

    @Test
    fun nothingHappensBeforeConsentWhileRegisteringOrWhenHeld() {
        gate.retryDeviceRegistrationEarly(LOGIN_TAP)
        assertEquals("还没同意", 0, attempts.size)

        consent()
        gate.retryDeviceRegistrationEarly(NETWORK_RECOVERED)
        assertEquals("第一次还在进行", 1, attempts.size)

        gate.deviceRetryHeld = { true }
        attempts.last()(false)
        gate.retryDeviceRegistrationEarly(LOGIN_TAP)
        assertEquals("被限流：照原退避等", 1, attempts.size)

        gate.deviceRetryHeld = { false }
        gate.retryDeviceRegistrationEarly(LOGIN_TAP)
        assertEquals("被限流挡下的那次不占名额", 2, attempts.size)
    }

    @Test
    fun withdrawalAndRestartDropTheWaitAndLateResults() {
        offlineFirstLaunch()
        gate.retryDeviceRegistrationEarly(LOGIN_TAP)
        val late = attempts.last()
        gate.withdraw()
        late(false)
        timers.removeFirst()()
        gate.retryDeviceRegistrationEarly(NETWORK_RECOVERED)
        assertEquals("撤回后不再注册", 2, attempts.size)
        assertEquals(1, delays.size)

        gate.requestFullFunction()
        consent()
        assertEquals(3, attempts.size)
        val stale = attempts.last()
        gate.restartDeviceRegistration()
        assertEquals(4, attempts.size)
        stale(false)
        assertEquals("旧代次的晚到失败不排重试", 1, delays.size)
    }
}
