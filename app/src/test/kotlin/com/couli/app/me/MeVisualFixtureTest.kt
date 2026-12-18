package com.couli.app.me

import com.couli.core.me.MeJson
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeVisualFixtureTest {
    @Test fun completeVisualReportsParseAndNeverInventWalletFields() {
        val profiles = MeVisualFixtures.visual.getValue("profiles").jsonObject
        assertEquals(8, profiles.size)
        profiles.forEach { (name, raw) ->
            assertNotNull(name, MeJson.me(raw))
            assertEquals(
                setOf("available_fen", "withdrawable_fen", "estimated_total_fen"),
                raw.jsonObject
                    .getValue("balance")
                    .jsonObject.keys,
            )
        }
        assertEquals(16, MeJson.me(MeVisualFixtures.profile("me_long"))!!.nickname.length)
        assertEquals(1234L, MeJson.me(MeVisualFixtures.profile("me_no_sum"))!!.withdrawableFen)
        assertEquals(5678L, MeJson.me(MeVisualFixtures.profile("me_no_sum"))!!.estimatedTotalFen)
    }

    @Test fun gm18ExecutorFirst192LinesAreExactlyFrozen() {
        val source = File(MeVisualFixtures.root, "feature/me/src/main/kotlin/com/couli/feature/me/MeTabController.kt").readText()
        val prefix = source.lineSequence().take(192).joinToString("\n") + "\n"
        assertEquals("7a9675eb882aba530c0da9bd7ce673c1feab758c73e30c37fcc178765af6381d", sha(prefix.toByteArray()))
    }

    @Test fun protectedRuntimeAndSharedWalletDefaultHaveZeroChanges() {
        val frozen =
            mapOf(
                "feature/me/src/main/kotlin/com/couli/feature/me/MeRepository.kt" to
                    "c2c17ef3ed3b96631eabcf5d09ea987f6262ff055ff18324fcdb56e023256d8d",
                "core/me/src/main/kotlin/com/couli/core/me/MePresentation.kt" to
                    "cfb7978effd7b6ecb3ec80b870eaa18115e586dcd4f5eb9309a5d93eac0e15f9",
                // modify_existing（#24）re-pin ruling D10-1670：FU-AND-STEPUP-SUMMARY Me 加 masked_phone（B1-02zzza）
                "core/me/src/main/kotlin/com/couli/core/me/MeJson.kt" to "af5f873d68b50ea3378abef0dd4860c47737e6756a28b4bf9033e1e76230009f",
                // 钉值随锁升级更新：FU-X-CTA-KEY-DRIFT 锁 a89c1ec3a（D10-857，#24）
                // modify_existing（#24）re-pin ruling D10-1670：锁 d47f660e5（FU-AND-STEPUP-SUMMARY）
                // modify_existing（#24）re-pin：锁 6c97062（FU-AND-CONTRACT-LOCK-6c97062，D10-2888；旧 0ef8f287…2b75）
                // modify_existing（#24）re-pin：令牌锁 c404003（FU-ANDROID-TOKENS-V053，D10-3141 / D10-3147；旧 cce3b365…427c）
                // re-pin：令牌锁 07d8543（v0.5.4，加首页叠卡底色 color.deck.*，负责人 2026-12-18 同意加进令牌；旧 2d3f8c2c…64b2）
                "contract.lock" to "42cc5f80aef77b1f9d78cf5f5f02b2b523ee2af2a7680ece7644b8d5f8b999cf",
                // 钉值随主干合法变更更新：APP-08v-b AmountGrid valueSizes（7db97ce）
                "core/designsystem/src/main/kotlin/com/couli/core/designsystem/WalletComponents.kt" to
                    "c05adc8af581f6f48ed367ebd7c3f5fd05e98a8760c4353eda510c952b77532b",
                // modify_existing（#24）re-pin ruling D10-1709：FU-AND-STEPUP-SUMMARY 身份未知补单，隐私撤回按请求体声明照发（03 §4.2）
                "app/src/main/kotlin/com/couli/app/me/AppMe.kt" to "bbdac05cca7bef138ca25988b0874ca0318c58b45f447e2cfda6549ac16deb72",
                "app/src/main/kotlin/com/couli/app/me/MeRoutes.kt" to "48b82188f8e1b71fffcda62e54f18baece2ed8b867517c2fd6a7bfbaa41e0fc2",
                "app/src/main/kotlin/com/couli/app/me/AndroidMeSystem.kt" to
                    "6cf6830ec9410d66088de9e8bc26c5dcab446845bab11e57bc1e6fdc85cef18d",
                "app/src/main/kotlin/com/couli/app/me/AppMeTexts.kt" to "b49f72964fd4e27a8a6ff3fab7dc578b65ecd0a9909cb2bbde88db25e6b0029b",
            )
        frozen.forEach { (path, expected) -> assertEquals(path, expected, sha(File(MeVisualFixtures.root, path).readBytes())) }
    }

    @Test fun m14EarningsUsesExistingBarChartIcon() {
        val dir = File(MeVisualFixtures.root, "feature/me/src/main/kotlin/com/couli/feature/me")
        val source = dir.listFiles()!!.filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertTrue("收益看板使用已有barChart", Regex("\"me\\.grid\\.earnings\"\\s*->\\s*CouliIcons\\.barChart").containsMatchIn(source))
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
