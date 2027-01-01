package com.couli.app.trade

import com.couli.app.trade.BaichuanSdkEntryScan.DENIED_NAMESPACES
import com.couli.app.trade.BaichuanSdkEntryScan.outsideViolations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 评审 r2 N5：baichuanSdk 之外的命名空间规则（D10-3889 F10，BaichuanSdkEntryGuardTest r15）也拦 JVM 描述符写法
 * `L<包路径>/<类>;`（outside 扫描按 ISO-8859-1 扫 .dex / .jar / .so，类引用在里面常以这种形式出现）。口径同 r12 的 `Lcom/baichuan/…;`：
 * - 每个 deny 命名空间的描述符写法（含数组描述符 `[L…;`）都拦；
 * - 左边界照旧：前面接着标识符字符的不拦（`xcom.alibaba.ariver`、`xLcom/alibaba/triver/…`）。
 * - 描述符里 `L` 前面紧跟基本类型的也拦（评审 r3 R3-5，n5_03；八种逐个核，r4 R4-4）；看起来像、其实不是描述符的不误拦（n5_04）；
 * - 那条规则对交替的 `B[B[…` 读字符的次数随长度线性增长（r4 R4-6，n5_05；数次数，不计时）。
 */
class BaichuanSdkEntryDescriptorTest {
    @Test
    fun n5_01_jvmDescriptorsOfTheDeniedNamespacesAreRejectedOutsideTheSdkSet() {
        for (namespace in DENIED_NAMESPACES) {
            val descriptor = "L${namespace.replace('.', '/')}/Entry;"
            assertTrue("$namespace 的描述符写法应当拦住：$descriptor", namespaceHits(descriptor).isNotEmpty())
        }
        assertTrue("评审 r2 N5 的原例", namespaceHits("Lcom/alibaba/triver/open/TriverSDK;").isNotEmpty())
        assertTrue("数组描述符", namespaceHits("[Lcom/alibaba/ariver/v8worker/V8Worker;").isNotEmpty())
        assertTrue("同 r12 的口径：Lcom/baichuan/… 照旧拦", outsideViolations(PATH, "Lcom/baichuan/nb_trade/AlibcTrade;").isNotEmpty())
    }

    @Test
    fun n5_02_theLeftBoundaryStillHoldsWithTheDescriptorPrefix() {
        val unrelated =
            listOf(
                "val b = \"xcom.alibaba.ariver\"",
                "val d = \"xLcom/alibaba/triver/open/TriverSDK;\"",
                "val e = \"LLcom/alipay/mobile/jsengine/A;\"",
            )
        for (text in unrelated) {
            assertEquals("左边接着标识符字符的不拦：$text", emptyList<String>(), outsideViolations(PATH, text))
        }
    }

    @Test
    fun n5_03_descriptorsAfterPrimitivesAreRejectedToo() {
        for (namespace in DENIED_NAMESPACES) {
            val type = "L${namespace.replace('.', '/')}/T;"
            for (descriptor in listOf("(I$type)V", "[I$type", "(Z$type)V", "(IJ[BD$type)V", "(Ljava/lang/String;I$type)V", "\"I$type\"")) {
                assertTrue("应当拦住：$descriptor", namespaceHits(descriptor).isNotEmpty())
            }
        }
        for (c in "BCDFIJSZ") {
            val type = "Lcom/alibaba/triver/T;"
            assertTrue("只有一个 $c 也要拦", namespaceHits("($c$type)V").isNotEmpty())
            assertTrue("连着的 $c 也要拦", namespaceHits("($c$c$type)V").isNotEmpty())
            assertTrue("数组之后的 $c 也要拦", namespaceHits("([B[$c$type)V").isNotEmpty())
        }
        assertTrue("泛型签名", namespaceHits("(ILcom/alibaba/triver/T<TX;>;)V").isNotEmpty())
        assertTrue("右边不设边界照旧", namespaceHits("(ILcom/alibaba/triver_base_tools/Entry;)V").isNotEmpty())
        assertTrue("只有基本类型、没有命名空间的不命中", outsideViolations(PATH, "(IJ[BD)V").isEmpty())
    }

    @Test
    fun n5_04_thePrimitivePrefixDoesNotSwallowOtherIdentifiers() {
        val unrelated =
            listOf(
                // 左边是别的标识符字符（不是一串基本类型）
                "\"xILcom/alibaba/triver/T;\"",
                "\"a_ILcom/alibaba/triver/T;\"",
                "\"VLcom/alibaba/triver/T;\"",
                "\"ILLcom/alibaba/triver/T;\"",
                "\"LLcom/alipay/mobile/jsengine/A;\"",
                "\"xLcom/alibaba/triver/open/TriverSDK;\"",
                // 不是描述符：点号写法、没有 ; 收尾
                "\"ILcom.alibaba.triver.T;\"",
                "\"ILcom.alibaba.triver;\"",
                "\"ILcom/alibaba/triver/T\"",
                "\"BIcom/alibaba/triver/T;\"",
            )
        for (text in unrelated) {
            assertEquals("不该拦：$text", emptyList<String>(), outsideViolations(PATH, text))
        }
    }

    /** 记录被读了多少次字符的文本：规则的代价看读的次数，不看墙钟。 */
    private class CountingText(
        private val text: String,
    ) : CharSequence {
        var reads = 0L
            private set
        override val length: Int get() = text.length

        override fun get(index: Int): Char {
            reads += 1
            return text[index]
        }

        override fun subSequence(
            startIndex: Int,
            endIndex: Int,
        ): CharSequence = text.subSequence(startIndex, endIndex)

        override fun toString(): String = text
    }

    @Test
    fun n5_05_theCostOfThePrimitiveRuleGrowsLinearly() {
        for (unit in listOf("B[", "BCDFIJSZ", "[", "B")) {
            val short = reads(unit.repeat(REPEATS))
            val long = reads(unit.repeat(REPEATS * 2))
            assertTrue("真的扫过：$unit", short >= REPEATS)
            assertTrue("$unit 长度加倍，读的次数至多约加倍（平方级会是四倍）：$short → $long", long <= short * 2 + short / 2)
        }
    }

    private fun reads(text: String): Long =
        BaichuanSdkEntryScan.primitiveDescriptorPatterns().sumOf { pattern ->
            val counted = CountingText(text)
            assertEquals("没有命名空间，不该命中", 0, pattern.findAll(counted).count())
            counted.reads
        }

    /** 只看 deny 命名空间规则的命中（排除 `com.alibaba.alibc` 等原有规则顺带拦住的）。 */
    private fun namespaceHits(text: String): List<String> =
        outsideViolations(PATH, text).filter { hit -> DENIED_NAMESPACES.any { hit.endsWith(it.replace('.', '/')) } }

    private companion object {
        const val PATH = "app/src/main/kotlin/X.kt"
        const val REPEATS = 1_000
    }
}
