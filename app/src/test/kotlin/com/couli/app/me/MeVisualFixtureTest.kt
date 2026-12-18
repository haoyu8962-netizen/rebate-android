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

    /**
     * 第 4 批（B4 第三部分）在执行器这一段加了 7 行，所以冻结范围从前 192 行顺延到前 199 行，截止位置还是原来那一行：
     * 两条 import、「更多服务」的读取件 moreServices（随身份新建，leave 时关闭）、view() 里把提现记录格排进宫格（app-me D-21）。
     * 其余各行没有变。旧值 7a9675eb…381d。
     */
    @Test fun gm18ExecutorFirst199LinesAreExactlyFrozen() {
        val source = File(MeVisualFixtures.root, "feature/me/src/main/kotlin/com/couli/feature/me/MeTabController.kt").readText()
        val prefix = source.lineSequence().take(199).joinToString("\n") + "\n"
        assertEquals("be1d2daae7b0325a392d3143e9d1471b8660cefe00f0d60b51c5441fef62e38e", sha(prefix.toByteArray()))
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
                // 第 4 批（B4 第三部分）：余额主卡加可选的弧线、分隔线和胶囊形【提现】（decorated，默认关）、宫格图标可选着色（iconTint，默认不着色）；
                // 钱包页等其他用处不传这两个参数，画面不变。旧值 c05adc8a…532b
                "core/designsystem/src/main/kotlin/com/couli/core/designsystem/WalletComponents.kt" to
                    "0a5cf65461983d23bcc05d56f253a558e1ca5a481abd220417a96feecfa56983",
                // modify_existing（#24）re-pin ruling D10-1709：FU-AND-STEPUP-SUMMARY 身份未知补单，隐私撤回按请求体声明照发（03 §4.2）
                // 第 4 批（B4 第三部分）：只加了一个端口 moreServicesEnabled（「更多服务」读运营配置的开关）。旧值 bbdac05c…eb72
                "app/src/main/kotlin/com/couli/app/me/AppMe.kt" to "5921b469a8d52d2e9d456b54751dddb4e65f1d30a4588294fe1680ce226699fb",
                "app/src/main/kotlin/com/couli/app/me/MeRoutes.kt" to "48b82188f8e1b71fffcda62e54f18baece2ed8b867517c2fd6a7bfbaa41e0fc2",
                "app/src/main/kotlin/com/couli/app/me/AndroidMeSystem.kt" to
                    "6cf6830ec9410d66088de9e8bc26c5dcab446845bab11e57bc1e6fdc85cef18d",
                "app/src/main/kotlin/com/couli/app/me/AppMeTexts.kt" to "b49f72964fd4e27a8a6ff3fab7dc578b65ecd0a9909cb2bbde88db25e6b0029b",
            )
        frozen.forEach { (path, expected) -> assertEquals(path, expected, sha(File(MeVisualFixtures.root, path).readBytes())) }
    }

    /** B4 定稿把收益看板的图标定成走势线（原来是柱状图）；仍然用组件库已有的图标，不新画。 */
    @Test fun m14EarningsUsesTheExistingTrendIcon() {
        val dir = File(MeVisualFixtures.root, "feature/me/src/main/kotlin/com/couli/feature/me")
        val source = dir.listFiles()!!.filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
        assertTrue("收益看板使用已有trend", Regex("\"me\\.grid\\.earnings\"\\s*->\\s*CouliIcons\\.trend").containsMatchIn(source))
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
