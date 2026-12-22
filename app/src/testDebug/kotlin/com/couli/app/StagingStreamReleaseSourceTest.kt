package com.couli.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FU-X-STAGING-HOSTS-android 测试 v3（实现 v2 变异 M6b 存活的补漏）；正式域名落地后 PROD 设流式入口（规划/02 §3.4）：
 * release 变体的 currentStreamBaseUrl 只能原样返回 ProdEndpoints 的值，不得自己兜底任何地址、也不得丢掉它；ProdEndpoints 的
 * streamBaseUrl 只能是正式的 stream 子域。testDebug 编不到 release 源码集，这里按源码核对。
 */
class StagingStreamReleaseSourceTest {
    private val root: File by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
        generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
    }

    private fun read(path: String) = File(root, path).readText()

    /** 去掉块注释、行注释与全部空白。 */
    private fun code(text: String) =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?<!:)//[^\n]*"""), "")
            .replace(Regex("""\s+"""), "")

    private val release = "app/src/release/kotlin/com/couli/app/VariantEnvironment.kt"

    private companion object {
        /** 去空白后的签名（尾逗号可有可无），后接表达式体。 */
        const val SIGNATURE = """internalfuncurrentStreamBaseUrl\(context:Context,cleaners:EnvironmentSwitchCleanerRegistry,?\):String\?="""
        const val BODY_UNTIL_NEXT_DECLARATION = """(.*?)(?=@Suppress|internalfun|privatefun|fun|$)"""
    }

    @Test fun r01ReleaseStreamBaseOnlyReturnsTheProdValue() {
        val compact = code(read(release))
        val body =
            Regex(SIGNATURE + BODY_UNTIL_NEXT_DECLARATION)
                .find(compact)
                ?.groupValues
                ?.get(1)
        assertTrue("release 须有表达式体的 currentStreamBaseUrl(context, cleaners): String? = …", body != null)
        assertEquals(
            "release 的 currentStreamBaseUrl 只能是 ProdEndpoints.endpoints.streamBaseUrl，不得兜底（?:、字面量、别的来源）",
            "ProdEndpoints.endpoints.streamBaseUrl",
            body,
        )
    }

    @Test fun r02ReleaseSourceSetHasOneDefinitionAndNoAddressLiteral() {
        val sources =
            File(root, "app/src/release")
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .toList()
        val definitions = sources.sumOf { Regex("""fun\s+currentStreamBaseUrl\s*\(""").findAll(it.readText()).count() }
        assertEquals("release 源码集只有一处 currentStreamBaseUrl", 1, definitions)
        val text = read(release)
        assertFalse("release 的 VariantEnvironment.kt 不得出现任何地址字面量", Regex(""""[^"\n]*://""").containsMatchIn(text))
        assertFalse("release 的 VariantEnvironment.kt 不得出现 stream / stg 主机", Regex("""stream\.|-stg\.""").containsMatchIn(code(text)))
    }

    @Test fun r03ProdEndpointsSetsTheOfficialStreamBaseOnce() {
        val compact = code(read("core/config/src/main/kotlin/com/couli/core/config/AppEnvironment.kt"))
        val prod = compact.substringAfter("objectProdEndpoints{", missingDelimiterValue = "")
        assertTrue("找到 ProdEndpoints", prod.isNotEmpty())
        assertEquals(
            "ProdEndpoints 只给 streamBaseUrl 赋一次值，且是正式 stream 子域",
            listOf("https://stream.couliapp.com"),
            Regex("""streamBaseUrl="([^"]*)"""").findAll(prod).map { it.groupValues[1] }.toList(),
        )
        assertTrue("streamBaseUrl 缺省为 null", compact.contains("valstreamBaseUrl:String?=null"))
    }
}
