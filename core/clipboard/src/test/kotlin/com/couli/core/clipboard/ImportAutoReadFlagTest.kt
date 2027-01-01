@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.core.clipboard

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 服务端按端停用自动读取（BR-ID-16 门槛 ③ 与细则「服务端开关」②；契约 ConfigFeatures.flags）：
 * - 键是 `features.flags["clipboard.auto_read.android"]`；`features.clipboard.auto_read.android` 同样认，任一处明确为 false 就不自动读；
 * - 缺键按开启，只有布尔 false 才停；别的端的键与本端无关；
 * - 配置只能关，不改用户的开关；手动粘贴不受影响。
 */
class ImportAutoReadFlagTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject

    /** 参数是 JSON 字面量；null = 不写这个键。 */
    private fun config(
        flag: String?,
        nested: String? = null,
    ): JsonObject {
        val flags = flag?.let { """"$FLAG":$it""" }.orEmpty()
        val clipboard = nested?.let { ""","clipboard":{"auto_read":{"android":$it}}""" }.orEmpty()
        return json("""{"features":{"flags":{$flags},"platform_status":{}$clipboard}}""")
    }

    private fun TestScope.fixture(
        config: JsonObject,
        enabled: Boolean? = null,
    ) = ImportCoordinator0723Fixture(this, enabled).also { it.environment = it.environment.copy(configData = config) }

    /** 回前台并多次通知页面就绪后，自动读取了几次。 */
    private fun TestScope.readsWith(config: JsonObject): Int {
        val f = fixture(config)
        f.foreground()
        f.settle()
        repeat(3) { f.coordinator.onPageReady() }
        f.settle()
        return f.reads.size
    }

    @Test
    fun flagFalseStopsAutoReading() =
        runTest {
            assertEquals(0, readsWith(config(flag = "false")))
        }

    @Test
    fun flagFalseWinsOverNestedTrue() =
        runTest {
            assertEquals(0, readsWith(config(flag = "false", nested = "true")))
        }

    @Test
    fun flagFalseStopsAutoReadingWhateverTheNestedValueLooksLike() =
        runTest {
            for (nested in MALFORMED) {
                assertEquals("nested=$nested", 0, readsWith(config(flag = "false", nested = nested)))
            }
        }

    @Test
    fun nestedFalseStopsAutoReadingWhateverTheFlagSays() =
        runTest {
            for (flag in listOf(null, "true", "false") + MALFORMED) {
                assertEquals("flag=$flag", 0, readsWith(config(flag = flag, nested = "false")))
            }
        }

    @Test
    fun missingOrTrueKeysLeaveAutoReadingOn() =
        runTest {
            for (config in listOf(
                config(flag = null),
                config(flag = "true"),
                config(flag = null, nested = "true"),
                config(flag = "true", nested = "true"),
                json("{}"),
                json("""{"features":{}}"""),
            )) {
                assertEquals("config=$config", 1, readsWith(config))
            }
        }

    @Test
    fun onlyABooleanFalseCounts() =
        runTest {
            for (value in MALFORMED) {
                assertEquals("flag=$value", 1, readsWith(config(flag = value)))
            }
            for (features in listOf("null", "[]", "\"off\"", """{"flags":null}""", """{"flags":[]}""", """{"flags":"off"}""")) {
                assertEquals("features=$features", 1, readsWith(json("""{"features":$features}""")))
            }
        }

    @Test
    fun flagsThatAreNotAnObjectDoNotHideNestedFalse() =
        runTest {
            for (flags in listOf("null", "[]", "\"off\"")) {
                val config = json("""{"features":{"flags":$flags,"clipboard":{"auto_read":{"android":false}}}}""")
                assertEquals("flags=$flags", 0, readsWith(config))
            }
        }

    @Test
    fun flagsOfOtherClientsDoNotAffectAndroid() =
        runTest {
            val others = """"clipboard.auto_read.ios":false,"clipboard.auto_read.harmony":false"""
            assertEquals(1, readsWith(json("""{"features":{"flags":{$others}}}""")))
        }

    @Test
    fun androidFlagCountsWhenOtherClientsAreOn() =
        runTest {
            val others = """"clipboard.auto_read.ios":true,"clipboard.auto_read.harmony":true"""
            assertEquals(0, readsWith(json("""{"features":{"flags":{$others,"$FLAG":false}}}""")))
        }

    @Test
    fun flagTurnedOffBeforeTheScheduledReadRunsPreventsTheRead() =
        runTest {
            val f = fixture(config(flag = "true"))
            f.foreground() // 读取已排队、还没执行
            f.environment = f.environment.copy(configData = config(flag = "false"))
            f.settle()
            assertEquals(0, f.reads.size)
        }

    @Test
    fun flagTurnedOffWhileReadingDropsTheTextWithoutExtractingOrUploading() =
        runTest {
            val f = fixture(config(flag = "true"))
            val task = f.start()
            f.environment = f.environment.copy(configData = config(flag = "false"))
            f.readText(task)
            assertEquals("不提取", 0, f.extractions.size)
            assertEquals("不上传", 0, f.parses.size)
            f.assertFinished(task, "expired")
        }

    @Test
    fun flagTurnedOffBeforeUploadDropsTheCandidates() =
        runTest {
            val f = fixture(config(flag = "true"))
            val task = f.start()
            f.readText(task)
            f.environment = f.environment.copy(configData = config(flag = "false"))
            f.candidates(task)
            assertEquals("不上传", 0, f.parses.size)
            f.assertFinished(task, "expired")
        }

    @Test
    fun flagTurnedOffWhileParsingDropsTheLateResult() =
        runTest {
            val f = fixture(config(flag = "true"))
            val task = f.parsing()
            f.environment = f.environment.copy(configData = config(flag = "false"))
            f.parsed(task)
            assertEquals("不弹卡", 0, f.cards.size)
            f.assertFinished(task, "expired")
        }

    /** 停用又恢复，回调看到的配置已经是开：出发之后停用过就作废，三个回调点都一样。 */
    @Test
    fun aStopSinceDepartureDropsEveryLateCallbackEvenIfTheFlagIsBackOn() =
        runTest {
            fun ImportCoordinator0723Fixture.stopAndResume() {
                environment = environment.copy(autoReadStops = environment.autoReadStops + 1)
            }
            val reading = fixture(config(flag = "true"))
            val first = reading.start()
            reading.stopAndResume()
            reading.readText(first)
            assertEquals("不提取", 0, reading.extractions.size)
            reading.assertFinished(first, "expired")

            val extracting = fixture(config(flag = "true"))
            val second = extracting.start()
            extracting.readText(second)
            extracting.stopAndResume()
            extracting.candidates(second)
            assertEquals("不上传", 0, extracting.parses.size)
            extracting.assertFinished(second, "expired")

            val parsing = fixture(config(flag = "true"))
            val third = parsing.parsing()
            parsing.stopAndResume()
            parsing.parsed(third)
            assertEquals("不弹卡", 0, parsing.cards.size)
            parsing.assertFinished(third, "expired")
        }

    /** 停用的通知晚到：只撤在它之前出发的，恢复之后新出发的照常走完。 */
    @Test
    fun aLateStopNoticeCancelsOnlyWhatLeftBeforeIt() =
        runTest {
            val old = fixture(config(flag = "true"))
            val task = old.parsing()
            old.environment = old.environment.copy(autoReadStops = 1)
            old.coordinator.onAutoReadStopped(1)
            old.assertFinished(task, "cancelled")

            val fresh = fixture(config(flag = "true"))
            fresh.environment = fresh.environment.copy(autoReadStops = 1)
            val next = fresh.parsing()
            fresh.coordinator.onAutoReadStopped(1)
            fresh.parsed(next)
            assertEquals("恢复之后出发的照常出卡", 1, fresh.cards.size)
            fresh.assertFinished(next, "success")
        }

    /** 第 [nth] 次取完状态之后，停用又恢复。 */
    private fun ImportCoordinator0723Fixture.stopAndResumeAfterRead(nth: Int) {
        var count = 0
        onEnvironmentRead = {
            count += 1
            if (count == nth) environment = environment.copy(autoReadStops = 1)
        }
    }

    /** 出发前正在取状态时停用又恢复：这一次是恢复之后出发的，照常走完，晚到的停用通知也撤不掉它。 */
    @Test
    fun aStopAndResumeWhileCollectingTheStateDoesNotCostTheRound() =
        runTest {
            val f = fixture(config(flag = "true"))
            f.foreground()
            f.stopAndResumeAfterRead(1)
            f.settle()
            val task = f.reads.single()
            f.coordinator.onAutoReadStopped(1)
            f.readText(task)
            f.candidates(task)
            f.parsed(task)
            assertEquals("恢复之后出发的照常出卡", 1, f.cards.size)
            f.assertFinished(task, "success")
        }

    /** 状态已经取定、停用紧接着发生：算停用之前出发的，不出卡。 */
    @Test
    fun aStopRightAfterTheStateIsCollectedStillDropsTheTask() =
        runTest {
            val f = fixture(config(flag = "true"))
            f.foreground()
            f.stopAndResumeAfterRead(2)
            f.settle()
            val task = f.reads.single()
            f.readText(task)
            assertEquals("不提取", 0, f.extractions.size)
            f.assertFinished(task, "expired")
        }

    @Test
    fun turningTheFlagBackOnRestoresTheNextForegroundAndKeepsTheUserChoice() =
        runTest {
            val f = fixture(config(flag = "false"))
            f.foreground()
            f.settle()
            assertEquals("停用期间不读", 0, f.reads.size)
            assertEquals("配置不改用户的选择", null, f.prefs.snapshot().enabled)
            f.background()
            f.environment = f.environment.copy(configData = config(flag = "true"))
            f.foreground()
            f.settle()
            assertEquals("恢复后下一次回前台照常读", 1, f.reads.size)
            assertEquals(null, f.prefs.snapshot().enabled)
        }

    @Test
    fun flagTrueNeverOverridesTheUserSwitchOrPrivacy() =
        runTest {
            val switchedOff = fixture(config(flag = "true", nested = "true"), enabled = false)
            switchedOff.foreground()
            switchedOff.settle()
            assertEquals("用户关了就不读", 0, switchedOff.reads.size)
            assertEquals(false, switchedOff.prefs.snapshot().enabled)

            val notAgreed = fixture(config(flag = "true", nested = "true"))
            notAgreed.environment = notAgreed.environment.copy(privacyAgreed = false)
            notAgreed.foreground()
            notAgreed.settle()
            assertEquals("没同意隐私政策不读", 0, notAgreed.reads.size)
        }

    @Test
    fun manualPasteIgnoresTheFlagForEveryPurpose() =
        runTest {
            for (config in listOf(
                config(flag = "false"),
                config(flag = null, nested = "false"),
                config(flag = "false", nested = "false"),
            )) {
                val lookup = fixture(config)
                lookup.coordinator.onPasteTap(ImportTask.PURPOSE_PRODUCT_LOOKUP)
                lookup.settle()
                val task = lookup.reads.single()
                lookup.readText(task)
                lookup.candidates(task)
                lookup.parsed(task)
                assertEquals("查返利照常出结果：$config", 1, lookup.cards.size)

                val fill = fixture(config)
                fill.coordinator.onPasteTap(ImportTask.PURPOSE_FILL_INPUT)
                fill.settle()
                fill.readText(fill.reads.single(), "填入的文字")
                assertEquals("填入输入框照常交付：$config", listOf("填入的文字"), fill.deliveries.map { it.second })
            }
        }

    @Test
    fun manualPasteInProgressSurvivesTheFlagTurningOff() =
        runTest {
            val f = fixture(config(flag = "true"), enabled = false)
            f.coordinator.onPasteTap(ImportTask.PURPOSE_PRODUCT_LOOKUP)
            f.settle()
            val task = f.reads.single()
            f.environment = f.environment.copy(configData = config(flag = "false"))
            f.readText(task)
            f.candidates(task)
            f.parsed(task)
            assertEquals(1, f.cards.size)
            assertTrue(f.finishes.map { it.second } == listOf("success"))
        }

    private companion object {
        const val FLAG = "clipboard.auto_read.android"

        /** 不是布尔的取值。 */
        val MALFORMED = listOf("null", "\"false\"", "\"off\"", "0", "{}", "[]", "[false]")
    }
}
