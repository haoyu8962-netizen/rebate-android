package com.couli.buildlogic

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 提交 4（D10-3717 Q2 甲、D10-3772）：sdk-init-only-in-privacy-gate 对百川 SDK 绑定的单文件放行。
 * - 放行：完整相对路径 `app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan/AlibcSdkPort.kt` 里的 `AlibcTradeSDK.init(` 不报；
 * - 反例：同目录别的文件、别的目录里同名的 AlibcSdkPort.kt、路径只是以放行路径结尾（多一层前缀目录）都照旧报；
 * - 收紧：放行文件里别的 SDK 初始化照旧报（只放行百川那一条入口）；PrivacyGate.kt 的原有放行不变。
 * 同一段源码在不同路径上结果不同，证明放行只按完整路径，不按文件名、目录或内容。lint-fixtures 里对应三条样例由 verify.sh 第 4 步跑。
 */
class CouliSourceRulesBaichuanPortTest {
    private val root: File = Files.createTempDirectory("tb-app-auth-and-c4-rules").toFile()

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun write(
        relative: String,
        text: String,
    ): File =
        File(root, relative).apply {
            parentFile.mkdirs()
            writeText(text)
        }

    private fun check(): List<String> = CouliSourceRules.check(root, scanningRepository = false)

    @Test
    fun theFullBaichuanPortPathMayInitializeTheAlibcTradeSdk() {
        write(PORT, PORT_SOURCE)
        assertEquals(emptyList<String>(), check())
    }

    @Test
    fun anotherFileInTheSameDirectoryIsStillReported() {
        write(PORT, PORT_SOURCE)
        write(SIBLING, PORT_SOURCE)
        val result = check()
        assertEquals(result.toString(), 1, result.size)
        assertTrue(result.single(), result.single().startsWith("$SIBLING:$INIT_LINE: [sdk-init-only-in-privacy-gate]"))
    }

    @Test
    fun theSameFileNameInAnotherDirectoryIsStillReported() {
        write(PORT, PORT_SOURCE)
        write(SAME_NAME_ELSEWHERE, PORT_SOURCE)
        val result = check()
        assertEquals(result.toString(), 1, result.size)
        assertTrue(result.single(), result.single().startsWith("$SAME_NAME_ELSEWHERE:$INIT_LINE: [sdk-init-only-in-privacy-gate]"))
    }

    @Test
    fun aPathThatOnlyEndsWithThePortPathIsStillReported() {
        val nested = "vendor/$PORT"
        write(nested, PORT_SOURCE)
        val result = check()
        assertEquals(result.toString(), 1, result.size)
        assertTrue(result.single(), result.single().startsWith("$nested:$INIT_LINE: [sdk-init-only-in-privacy-gate]"))
    }

    @Test
    fun otherSdkInitializersInThePortFileAreStillReported() {
        write(PORT, PORT_SOURCE + "\nfun early(c: Any) {\n    MobSDK.init(c)\n    SentryAndroid.init(c)\n}\n")
        val result = check()
        assertTrue(result.toString(), result.all { "[sdk-init-only-in-privacy-gate]" in it })
        val calls = result.map { it.substringAfter('`').substringBefore('`') }
        assertEquals(result.toString(), listOf("MobSDK.init(", "SentryAndroid.init("), calls)
        assertTrue(result.toString(), result.none { "AlibcTradeSDK" in it })
    }

    @Test
    fun thePrivacyGateAllowanceIsUnchanged() {
        write("app/src/main/kotlin/com/couli/app/privacy/PrivacyGate.kt", PORT_SOURCE + "\nfun mob(c: Any) = MobSDK.init(c)\n")
        assertEquals(emptyList<String>(), check())
    }

    private companion object {
        const val DIR = "app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan"
        const val PORT = "$DIR/AlibcSdkPort.kt"
        const val SIBLING = "$DIR/VariantBaichuan.kt"
        const val SAME_NAME_ELSEWHERE = "app/src/main/kotlin/com/couli/app/trade/baichuan/AlibcSdkPort.kt"
        const val INIT_LINE = 5
        const val PORT_SOURCE =
            "package com.couli.app.trade.baichuan\n\n" +
                "internal class AlibcSdkPort(private val application: Any) {\n" +
                "    fun init(cb: Any) {\n" +
                "        AlibcTradeSDK.init(application, hashMapOf<String, Any>(), cb, null)\n" +
                "    }\n" +
                "}\n"
    }
}
