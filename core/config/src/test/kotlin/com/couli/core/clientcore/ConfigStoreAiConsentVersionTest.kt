package com.couli.core.clientcore

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BR-AI-13 细则「当前版本的取值」②④：AI 同意的版本只取上一次成功的配置（本进程的或 LKG 文件的），包内默认配置不算；[ConfigStore.refresh]
 * 重新拉取一次并等它结算。
 */
class ConfigStoreAiConsentVersionTest {
    private val pending = mutableListOf<(ConfigReply) -> Unit>()
    private var file: String? = null
    private var brokenWrites = false

    private fun store(fetcher: (String?, (ConfigReply) -> Unit) -> Unit = { _, done -> pending += done }) =
        ConfigStore(
            readFile = { file },
            writeFile = {
                check(!brokenWrites) { "写盘失败" }
                file = it
            },
            fetcher = fetcher,
            clock = { 0L },
            bundled = BundledConfig.dataJson,
        )

    private fun ok(version: String) = ConfigReply(ConfigReply.OK, """{"legal":{"ai_third_party":{"version":$version}}}""", null)

    private val without = ConfigReply(ConfigReply.OK, """{"legal":{"privacy":{"version":3}}}""", null)

    private fun ConfigStore.refreshing(): Job = CoroutineScope(Dispatchers.Unconfined).launch { refresh() }

    @Test
    fun bundledDefaultIsNotALastSuccessfulConfig() {
        val bundled = ConfigResolver.parseObject(BundledConfig.dataJson)!!
        assertEquals("前提：包内默认配置带了版本", 1, ConfigResolver.aiConsentVersionIn(bundled))
        assertNull(store().also { it.loadLocal() }.aiConsentVersion)
    }

    @Test
    fun comesFromTheLastSuccessfulConfigInMemoryOrOnDisk() {
        val first = store().also { it.onColdStart() }
        pending[0](ok("2"))
        assertEquals(2, first.aiConsentVersion)

        val restarted = store().also { it.loadLocal() }
        assertEquals("下次启动先用 LKG 文件里的", 2, restarted.aiConsentVersion)

        restarted.onForeground()
        pending[1](without)
        assertNull("最近一次成功的配置里没有：不沿用更早的", restarted.aiConsentVersion)
    }

    @Test
    fun onlyIntegersFromOneToInt32MaxAreValid() {
        val invalid = listOf("0", "-1", "\"2\"", "2.5", "2147483648", "null", "true", "{}", "[2]")
        for (value in invalid) {
            val layer = ConfigResolver.parseObject("""{"legal":{"ai_third_party":{"version":$value}}}""")!!
            assertNull(value, ConfigResolver.aiConsentVersionIn(layer))
        }
        for (text in listOf("{}", """{"legal":1}""", """{"legal":{}}""", """{"legal":{"ai_third_party":2}}""")) {
            assertNull(text, ConfigResolver.aiConsentVersionIn(ConfigResolver.parseObject(text)!!))
        }
        val max = ConfigResolver.parseObject("""{"legal":{"ai_third_party":{"version":2147483647}}}""")!!
        assertEquals(Int.MAX_VALUE, ConfigResolver.aiConsentVersionIn(max))
    }

    @Test
    fun refreshReturnsOnceTheFetchSettlesWhateverTheResult() {
        val replies = listOf(ok("2"), ConfigReply(ConfigReply.NOT_MODIFIED, null, null), ConfigReply(ConfigReply.FAILURE, null, null))
        for (reply in replies) {
            pending.clear()
            val waiting = store().refreshing()
            assertFalse("结算前不返回", waiting.isCompleted)
            pending.single()(reply)
            assertTrue(reply.kindRaw, waiting.isCompleted)
        }
        assertTrue("拉取器同步抛错也算结算", store { _, _ -> error("network") }.refreshing().isCompleted)
    }

    @Test
    fun refreshJoinsTheFetchAlreadyInFlight() {
        val store = store().also { it.onColdStart() }
        val waiting = listOf(store.refreshing(), store.refreshing())
        assertEquals("不另发", 1, pending.size)
        pending.single()(ok("2"))
        assertTrue(waiting.all { it.isCompleted })
        assertEquals(1, pending.size)
        assertEquals(2, store.aiConsentVersion)
    }

    /** 切换环境作废在途拉取：等的人照样返回（清理写盘失败时也一样），旧环境晚到的版本不算数。 */
    @Test
    fun environmentSwitchReleasesTheWaiterWithoutAVersion() {
        for (broken in listOf(false, true)) {
            pending.clear()
            file = null
            val store = store()
            val waiting = store.refreshing()
            brokenWrites = broken
            assertEquals(broken, runCatching { store.clearForEnvironmentSwitch() }.isFailure)
            brokenWrites = false
            assertTrue(waiting.isCompleted)
            pending.single()(ok("2"))
            assertNull(store.aiConsentVersion)
        }
    }
}
