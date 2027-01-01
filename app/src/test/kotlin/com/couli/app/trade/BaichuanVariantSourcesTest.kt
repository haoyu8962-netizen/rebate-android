package com.couli.app.trade

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 计划 §6「源码」一行、§4.3、§4.4、§7 第 3 行（源码扫描）。CI 只跑 testDebugUnitTest，编不到 `app/src/baichuanSdk`，按源码核对：
 * - 百川 SDK 的包（com.baichuan.、com.randy.、com.alibaba.alibc*、com.alibaba.baichuan.、mtopsdk.、com.hzchengdun.）只许出现在
 *   `app/src/baichuanSdk/` 下的全部文件；app 的 main / debug / staging / release / debugFeatures / baichuanStub 与全部 core、feature 模块的源码集里都没有；
 * - `app/src/baichuanSdk` 有 SDK 绑定 AlibcSdkPort（实现 BaichuanSdkPort），`baichuanStub` 与 `baichuanSdk` 各有一份签名相同的
 *   variantBaichuanAdapter，桩返回 UnavailableBaichuan()；
 * - 诊断日志（标签 TBAPPAUTH）只在 `app/src/baichuanSdk`，日志调用里不出现令牌、msg 一类的变量（模式扫描）。
 */
class BaichuanVariantSourcesTest {
    private val root: File by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
        generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
    }

    /** 去掉块注释与行注释（字符串字面量保留）。 */
    private fun stripComments(text: String) =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//[^\n]*"""), "")
            .replace(Regex("""\s//[^\n]*"""), "")

    private fun compact(text: String) = stripComments(text).replace(Regex("""\s+"""), "")

    private fun sources(dir: File): List<File> =
        if (dir.isDirectory) {
            dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        } else {
            emptyList()
        }

    private fun rel(file: File) = file.relativeTo(root).invariantSeparatorsPath

    /** app 除 baichuanSdk 之外的产品源码集，加上全部 core / feature 模块的非测试源码集。 */
    private fun productSourcesOutsideTheSdkSet(): List<File> {
        val app = APP_SETS.map { File(root, "app/src/$it") }
        val modules =
            listOf("core", "feature")
                .flatMap { group -> File(root, group).listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile } }
                .flatMap { module ->
                    File(module, "src")
                        .listFiles()
                        .orEmpty()
                        .filter { it.isDirectory && !it.name.startsWith("test") && it.name != "androidTest" }
                }
        return (app + modules).flatMap(::sources)
    }

    @Test
    fun v01_sdkPackagesAppearOnlyInTheBaichuanSdkSourceSet() {
        val files = productSourcesOutsideTheSdkSet()
        assertTrue("扫描范围不能为空", files.size > 100)
        val hits =
            files.flatMap { file ->
                val code = stripComments(file.readText())
                SDK_PACKAGES.filter { code.contains(it) }.map { "${rel(file)}: $it" }
            }
        assertEquals("这些源码引用了百川 SDK 的包（只许在 app/src/baichuanSdk）", emptyList<String>(), hits)
    }

    @Test
    fun v02_theSdkSourceSetHasTheBindingThatImplementsThePort() {
        val port = File(root, "$SDK_DIR/AlibcSdkPort.kt")
        assertTrue("缺 SDK 绑定：$port", port.isFile)
        val code = compact(port.readText())
        assertTrue("AlibcSdkPort 实现 BaichuanSdkPort", code.contains(":BaichuanSdkPort"))
        assertTrue("初始化只在 init 里调 AlibcTradeSDK.init(", code.contains("AlibcTradeSDK.init("))
        assertTrue("授权浮层用 TopAuth.showAuthDialog(", code.contains("TopAuth.showAuthDialog("))
        assertTrue("登出用 AlibcLogin", code.contains("AlibcLogin.getInstance().logout("))
    }

    @Test
    fun v03_stubAndSdkVariantsDeclareTheSameFactoryAndTheStubIsUnavailable() {
        val stub = File(root, "$STUB_DIR/VariantBaichuan.kt")
        val sdk = File(root, "$SDK_DIR/VariantBaichuan.kt")
        assertTrue("缺桩：$stub", stub.isFile)
        assertTrue("缺 SDK 版：$sdk", sdk.isFile)
        val stubCode = compact(stub.readText())
        val sdkCode = compact(sdk.readText())
        val stubSignature = SIGNATURE.find(stubCode)?.value
        val sdkSignature = SIGNATURE.find(sdkCode)?.value
        assertTrue("桩要有 internal fun variantBaichuanAdapter(…): BaichuanAdapter", stubSignature != null)
        assertEquals("两个源码集的 variantBaichuanAdapter 签名相同", stubSignature, sdkSignature)
        assertTrue(
            "桩返回 UnavailableBaichuan()",
            stubCode.contains("=UnavailableBaichuan()") || stubCode.contains("returnUnavailableBaichuan()"),
        )
        assertTrue(
            "SDK 版装的是 SdkBaichuanAdapter + AlibcSdkPort",
            sdkCode.contains("SdkBaichuanAdapter(") && sdkCode.contains("AlibcSdkPort("),
        )
        val stubFiles = sources(File(root, "app/src/baichuanStub"))
        assertEquals("桩目录只有这一份源码：${stubFiles.map(::rel)}", listOf(rel(stub)), stubFiles.map(::rel))
    }

    @Test
    fun v04_diagnosticsUseTheTbappauthTagOnlyInTheSdkSetAndNeverLogTokensOrMessages() {
        val outside = productSourcesOutsideTheSdkSet().filter { stripComments(it.readText()).contains(TAG) }.map(::rel)
        assertEquals("TBAPPAUTH 只在 app/src/baichuanSdk", emptyList<String>(), outside)
        val sdkFiles = sources(File(root, "app/src/baichuanSdk"))
        assertTrue("app/src/baichuanSdk 里要有 TBAPPAUTH 诊断日志", sdkFiles.any { stripComments(it.readText()).contains(TAG) })
        val leaks =
            sdkFiles.flatMap { file ->
                stripComments(file.readText())
                    .lines()
                    .withIndex()
                    .filter { (_, line) -> LOG_CALL.containsMatchIn(line) && SECRET.containsMatchIn(line) }
                    .map { (i, line) -> "${rel(file)}:${i + 1}: ${line.trim()}" }
            }
        assertEquals("日志调用里出现了令牌 / msg 变量", emptyList<String>(), leaks)
    }

    @Test
    fun v05_theSecretPatternCatchesTheObviousLeaks() {
        // 证明 v04 的模式不是摆设：这些写法都要被认出来
        for (line in listOf(
            """Log.i(TAG, "token=${'$'}token")""",
            """Log.d(TAG, "ok ${'$'}{accessToken}")""",
            """Log.w(TAG, "err " + msg)""",
            """Log.w(TAG, "err ${'$'}msg")""",
            """Log.i(TAG, "tok " + token.take(4))""",
        )) {
            assertTrue("应认出：$line", LOG_CALL.containsMatchIn(line) && SECRET.containsMatchIn(line))
        }
        for (line in listOf(
            """Log.i(TAG, "token_len=${'$'}{token.length}")""",
            """Log.w(TAG, "err code=${'$'}code msg_len=${'$'}{msg?.length ?: 0}")""",
            """Log.i(TAG, line)""",
        )) {
            assertTrue("长度不算泄露：$line", !(LOG_CALL.containsMatchIn(line) && SECRET.containsMatchIn(line)))
        }
    }

    private companion object {
        const val SDK_DIR = "app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan"
        const val STUB_DIR = "app/src/baichuanStub/kotlin/com/couli/app/trade/baichuan"
        const val TAG = "TBAPPAUTH"
        val APP_SETS = listOf("main", "debug", "staging", "release", "debugFeatures", "baichuanStub")

        // 拼出来，免得本文件自己出现这些包名
        val SDK_PACKAGES =
            listOf("com.baichuan", "com.randy", "com.alibaba.alibc", "com.alibaba.baichuan", "mtopsdk", "com.hzchengdun")
                .map { "$it." }
        val SIGNATURE = Regex("""internalfunvariantBaichuanAdapter\(.*?\):BaichuanAdapter""")
        val LOG_CALL = Regex("""\bLog\.[vdiwe]\(""")

        /** 令牌、msg 原文：`$token` / `${token}` / `+ token`（取 `.length` 的不算）。 */
        val SECRET =
            Regex("""(\$\{?|\+\s*)(token|accessToken|access_token|msg|message|expire)\b(?!\??\.length)""")
    }
}
