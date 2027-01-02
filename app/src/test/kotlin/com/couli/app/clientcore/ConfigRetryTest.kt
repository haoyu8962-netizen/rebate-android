package com.couli.app.clientcore

import com.couli.core.clientcore.ConfigReply
import com.couli.core.clientcore.ConfigStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 没有可用的配置时不能购买：停在前台也会自己再拉，拉到就停；有可用的配置时不多拉；进后台就停。 */
class ConfigRetryTest {
    private var file: String? = null
    private var online = false
    private var now = 0L
    private var fetches = 0
    private val waits = mutableListOf<Long>()
    private val tasks = ArrayDeque<() -> Unit>()
    private var settled = true

    /** 打开后请求先挂着，由用例决定什么时候有结果。 */
    private var delayed = false
    private val pending = ArrayDeque<(ConfigReply) -> Unit>()

    private fun reply() = if (online) ConfigReply(ConfigReply.OK, "{}", null) else ConfigReply(ConfigReply.FAILURE, null, null)

    private fun settle() = pending.removeFirst()(reply())

    private fun config() =
        AppConfig(
            ConfigStore(
                readFile = { file },
                writeFile = { file = it },
                fetcher = { _, done ->
                    fetches += 1
                    if (delayed) pending.addLast(done) else done(reply())
                },
                clock = { now },
                bundled = "{}",
                enforceMaxAge = true,
            ),
            dictionary = null,
            environmentSettled = { settled },
            retryLater = { delayMillis, task ->
                waits += delayMillis
                tasks.addLast(task)
            },
        )

    private fun runNext() = tasks.removeFirst()()

    @Test
    fun theFirstOpeningWithoutNetworkKeepsTryingUntilItSucceeds() {
        val config = config()
        config.startIfReady()
        repeat(7) { runNext() }
        assertEquals("间隔加倍，最多五分钟", listOf(5L, 10L, 20L, 40L, 80L, 160L, 300L, 300L), waits.map { it / 1_000 })
        assertTrue(config.store.expired)
        online = true
        runNext()
        assertFalse(config.store.expired)
        assertTrue("拉到就停", tasks.isEmpty())
        assertEquals(9, fetches)
    }

    @Test
    fun aUsableConfigIsNotFetchedAgainByItself() {
        online = true
        config().startIfReady()
        online = false
        val reopened = config()
        reopened.startIfReady()
        reopened.onForeground()
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun comingBackToTheForegroundStartsOver() {
        val config = config()
        config.startIfReady()
        runNext()
        config.onForeground()
        assertEquals(listOf(5_000L, 10_000L, 5_000L), waits)
        val before = fetches
        runNext()
        assertEquals("旧的一轮作废", before, fetches)
        runNext()
        assertEquals(before + 1, fetches)
    }

    /** 上次打开时拉到过配置；这次打开时离到期还剩一秒，请求挂着。 */
    private fun reopenedOneSecondBeforeTheLimit(): AppConfig {
        online = true
        config().startIfReady()
        online = false
        delayed = true
        fetches = 0
        now = WEEK - 1_000
        return config()
    }

    @Test
    fun aConfigThatExpiresDuringTheLaunchRequestIsFetchedAgain() {
        val config = reopenedOneSecondBeforeTheLimit()
        config.startIfReady()
        assertFalse(config.store.expired)
        assertTrue("还有效，不排重拉", tasks.isEmpty())
        now += 2_000
        settle()
        assertTrue(config.store.expired)
        assertEquals(listOf(5_000L), waits)
        online = true
        runNext()
        assertEquals("请求在途时只排下一次，不另发", listOf(5_000L, 10_000L), waits)
        settle()
        assertFalse(config.store.expired)
        runNext()
        assertEquals("拉到以后不再拉", 2, fetches)
        assertTrue(tasks.isEmpty())
    }

    @Test
    fun aConfigThatExpiresDuringAForegroundRequestIsFetchedAgain() {
        val config = reopenedOneSecondBeforeTheLimit()
        config.startIfReady()
        settle()
        assertTrue(tasks.isEmpty())
        config.onForeground()
        now += 2_000
        settle()
        assertEquals("只起一轮", 1, tasks.size)
        runNext()
        settle()
        assertEquals("失败了接着排，仍只有一轮", 1, tasks.size)
        assertEquals(listOf(5_000L, 10_000L), waits)
        assertEquals(3, fetches)
    }

    @Test
    fun goingToTheBackgroundStopsTheRound() {
        val config = config()
        config.startIfReady()
        config.onBackground()
        val before = fetches
        runNext()
        assertEquals("后台不拉", before, fetches)
        assertTrue("也不再排", tasks.isEmpty())
        config.onForeground()
        assertEquals("回前台马上拉一次", before + 1, fetches)
        assertEquals("再从头起一轮", listOf(5_000L, 5_000L), waits)
    }

    @Test
    fun aRequestThatSettlesInTheBackgroundStartsNothing() {
        val config = reopenedOneSecondBeforeTheLimit()
        config.startIfReady()
        config.onBackground()
        now += 2_000
        settle()
        assertTrue(config.store.expired)
        assertTrue(tasks.isEmpty())
        config.onForeground()
        assertEquals(1, tasks.size)
    }

    /** 切换环境期间清掉配置也会变成「不能用」，这时不拉；切完按新环境起一轮。 */
    @Test
    fun clearingForAnEnvironmentSwitchWaitsForTheNewEnvironment() {
        online = true
        val config = config()
        config.startIfReady()
        online = false
        settled = false
        config.store.clearForEnvironmentSwitch()
        assertTrue(config.store.expired)
        assertTrue(tasks.isEmpty())
        settled = true
        config.onEnvironmentSwitched()
        assertEquals(1, tasks.size)
    }

    private companion object {
        const val WEEK = 7 * 24 * 3600 * 1000L
    }
}
