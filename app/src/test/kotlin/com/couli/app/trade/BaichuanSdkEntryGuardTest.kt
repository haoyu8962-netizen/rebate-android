package com.couli.app.trade

import com.couli.app.trade.BaichuanSdkEntryScan.ALLOWED_SDK_CLASSES
import com.couli.app.trade.BaichuanSdkEntryScan.DENIED_NAMES
import com.couli.app.trade.BaichuanSdkEntryScan.DENIED_NAMESPACES
import com.couli.app.trade.BaichuanSdkEntryScan.PORT_INIT_RESULTS
import com.couli.app.trade.BaichuanSdkEntryScan.SDK_KOTLIN
import com.couli.app.trade.BaichuanSdkEntryScan.SDK_SET
import com.couli.app.trade.BaichuanSdkEntryScan.imports
import com.couli.app.trade.BaichuanSdkEntryScan.lex
import com.couli.app.trade.BaichuanSdkEntryScan.memberUses
import com.couli.app.trade.BaichuanSdkEntryScan.outsideViolations
import com.couli.app.trade.BaichuanSdkEntryScan.portInitParams
import com.couli.app.trade.BaichuanSdkEntryScan.sdkSetViolations
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 提交 4b（D10-3793 / D10-3799 / D10-3805）。
 * 带 SDK 的 staging 包排除了 libjsengine 一族（build-logic VendorSdk），排除期间 app 不得走进会初始化 triver / jsengine 的入口。
 * CI 只跑 testDebugUnitTest，编不到 `app/src/baichuanSdk`，按源码核对（同 BaichuanVariantSourcesTest）；扫描在 [BaichuanSdkEntryScan]。
 *
 * baichuanSdk 源码集的规则（e01 真实源码全过；r01–r11、r13、r14 每条都有内存源码反例证明会拦）：
 * - scope：只许有 kotlin 目录里的 .kt、覆盖清单 AndroidManifest.xml、.gitkeep（扫描器只懂 Kotlin，别的语言不放行）；
 * - init-once：`AlibcTradeSDK.init(` 在整个源码集里恰好一处；
 * - init-strategy：那一处的最后一个实参是 `AlibcTradeSDK.InitStrategy.BEFORE_CALL_API`（或 `InitStrategy.BEFORE_CALL_API`）；
 * - init-triver-off：init 参数里要带 `INIT_TRIVER_KEY to false`（`"initTriver"`）：第一次打开淘宝会触发完整初始化，不关就会去装小程序容器；
 * - open-native：打开淘宝的参数只许 `OpenType.Native` + `AlibcDegradeType.NONE`（只拉起淘宝 App，不落到 SDK 自带的网页容器）；
 * - init-strategy-init：任何地方不得出现 `InitStrategy.INIT`；check-is-init：不得出现 `checkIsInit`；
 * - init-callback-silent（提交 4c，D10-3805：适配层不等 init 回调）：`AlibcTradeSDK.init(` 的实参里、AlibcTradeInitCallback 的实现里，
 *   不得出现 BaichuanSdkPort.init 交回结果的 onSuccess / onFailure（覆写声明 `fun onSuccess` 不算；接口的真名由 e04 核对）；
 * - init-sync（同上）：init 调用写在 `override fun init(onSuccess, onFailure)` 里，`runCatching { … }.exceptionOrNull()` 包住，
 *   紧跟 `if (t == null) { …; onSuccess() } else { …; onFailure(…) }`：没抛就同步交回成功，抛了就交回失败；别处不得转存、另外交回；
 * - import：import 只许是允许清单里的 13 个百川类（不许别名、不许星号），或 Android / Kotlin / Java / 凑狸自己的包；
 * - fq：代码和字符串里的全限定类名同样只许是这些类或上面那些包；
 * - sdk-root：代码和字符串里出现百川一族的包名根（点号或斜杠写法），必须是这些类的全限定名开头（拦反射拼包名），或淘宝 App 的完整包名；
 * - member：这几个类只许这样用——`AlibcTradeSDK.init(`、`AlibcTradeSDK.InitStrategy.BEFORE_CALL_API`、`TopAuth.showAuthDialog(`、
 *   `AlibcLogin.getInstance().logout(`、`AlibcTrade.openByUrl(` / `.openByCode(`、`OpenType.Native`、`AlibcDegradeType.NONE`；回调接口只当类型用；
 * - deny：「会进容器的入口」逐个点名，即使上面几条已经拦住也单独报；
 * - lex：注释去掉后再判（注释里写什么都行），字符串、模板、反引号照编译器的分法；没闭合算失败。
 * 源码集之外（e03 / r12）：app 除 baichuanSdk 与测试之外的源码集（main / debug / staging / release / debugFeatures / baichuanStub）和
 * core、feature 模块的非测试源码集，任何文件里都不得出现 `com.baichuan.`、`com.alibaba.alibc`、`com.taobao`（点号或斜杠写法，不去注释）；
 * 也不得出现 deny 的 5 个命名空间（triver / ariver / jsengine 等，D10-3889 F10，反例 r15）。
 * 覆盖清单不在这里扫：它只删组件、改属性，入站面由 tools/ci/manifest-surface.sh 守。
 */
class BaichuanSdkEntryGuardTest {
    private val root: File by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
        generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
    }

    private fun rel(file: File) = file.relativeTo(root).invariantSeparatorsPath

    private fun sdkSetFiles(): Map<String, String> =
        File(root, SDK_SET)
            .walkTopDown()
            .filter { it.isFile }
            .associate { rel(it) to it.readText() }

    /** 产品源码集（测试源码集与 baichuanSdk 除外）：app 的各源码集，加上 core / feature 各模块的源码集。 */
    private fun outsideSets(): List<File> {
        val app = File(root, "app/src").listFiles().orEmpty().filter { it.isDirectory && it.name != "baichuanSdk" }
        val modules =
            listOf("core", "feature")
                .flatMap { group -> File(root, group).listFiles().orEmpty().filter { File(it, "build.gradle.kts").isFile } }
                .flatMap { module -> File(module, "src").listFiles().orEmpty().filter { it.isDirectory } }
        return (app + modules).filter { !it.name.startsWith("test") && it.name != "androidTest" }
    }

    private fun ruleIds(violations: List<String>): Set<String> = violations.mapNotNull { RULE_ID.find(it)?.groupValues?.get(1) }.toSet()

    /** 一个最小的、合规的 baichuanSdk 源码集；反例在它上面改一处。 */
    private fun sample(extra: String = ""): Map<String, String> =
        mapOf(
            "$SDK_KOTLIN/AlibcSdkPort.kt" to PORT_SAMPLE + extra,
            "$SDK_SET/AndroidManifest.xml" to "<manifest/>",
            "$SDK_SET/kotlin/.gitkeep" to "",
        )

    /** 把 [PORT_SAMPLE] 里的 [from] 换成 [to]（换不到算样本写错）。 */
    private fun replaced(
        from: String,
        to: String,
    ): Map<String, String> {
        assertTrue("样本里要有：$from", PORT_SAMPLE.contains(from))
        return sample() + ("$SDK_KOTLIN/AlibcSdkPort.kt" to PORT_SAMPLE.replace(from, to))
    }

    private fun withImport(line: String) = replaced(IMPORT_ANCHOR, "$IMPORT_ANCHOR\n$line")

    private fun assertCaught(
        rule: String,
        files: Map<String, String>,
    ) {
        val violations = sdkSetViolations(files)
        assertTrue("应当被 [$rule] 拦住，实际：$violations", rule in ruleIds(violations))
    }

    private fun assertCaughtWith(
        rule: String,
        extra: String,
    ) = assertCaught(rule, sample(extra))

    // ---------------------------------------------------------------- 真实源码

    @Test
    fun e01_theRealSdkSourceSetPassesEveryRule() {
        val files = sdkSetFiles()
        assertTrue("扫描范围要包含 AlibcSdkPort.kt：${files.keys}", "$SDK_KOTLIN/AlibcSdkPort.kt" in files)
        assertTrue("至少 3 个 .kt：${files.keys}", files.keys.count { it.endsWith(".kt") } >= 3)
        assertEquals("app/src/baichuanSdk 违反了入口守卫", emptyList<String>(), sdkSetViolations(files))
    }

    @Test
    fun e02_theScannerSeesEveryAllowedSymbolInTheRealPort() {
        // 证明扫描不是空转：真实 AlibcSdkPort 里认出了全部允许的 import，和每个类的允许用法（InitStrategy 那处算两个类各一次）
        val port = lex(sdkSetFiles().getValue("$SDK_KOTLIN/AlibcSdkPort.kt"))
        assertEquals(emptyList<String>(), port.problems)
        assertEquals(ALLOWED_SDK_CLASSES.toSet(), imports(port.code).map { it.path }.filter { it in ALLOWED_SDK_CLASSES }.toSet())
        assertEquals(
            mapOf(
                "AlibcTradeSDK.init(" to true,
                "AlibcTradeSDK.InitStrategy.BEFORE_CALL_API" to true,
                "InitStrategy.BEFORE_CALL_API" to true,
                "TopAuth.showAuthDialog(" to true,
                "AlibcLogin.getInstance().logout(" to true,
                "AlibcTrade.openByUrl(host,target.url,show," to true,
                "AlibcTrade.openByCode(host,DETAIL_SUITE,item,show," to true,
                "OpenType.Native" to true,
                "AlibcDegradeType.NONE" to true,
            ),
            memberUses(port.code),
        )
        for (type in listOf("AlibcTradeInitCallback", "AuthCallback", "AlibcLoginCallback", "AlibcTradeCallback")) {
            assertTrue("$type 当类型用", Regex("""(?<![A-Za-z0-9_$])$type(?![A-Za-z0-9_$])""").containsMatchIn(port.code))
        }
    }

    @Test
    fun e03_productSourceSetsOutsideTheSdkSetHaveNoBaichuanReferences() {
        val sets = outsideSets()
        val appSets = sets.filter { it.parentFile == File(root, "app/src") }.map { it.name }.toSet()
        assertTrue("要扫到 main / debugFeatures / release / baichuanStub：$appSets", appSets.containsAll(OUTSIDE_APP_SETS))
        assertTrue("不扫 baichuanSdk 和测试源码集：$appSets", appSets.none { it == "baichuanSdk" || it.startsWith("test") })
        val files = sets.flatMap { set -> set.walkTopDown().filter { it.isFile }.toList() }
        assertTrue("扫描范围不能为空", files.size > 100)
        val hits = files.flatMap { outsideViolations(rel(it), String(it.readBytes(), Charsets.ISO_8859_1)) }
        assertEquals("产品源码集里出现了百川引用（只许在 app/src/baichuanSdk）", emptyList<String>(), hits)
    }

    @Test
    fun e04_thePortInterfaceHandsTheInitResultBackThroughOnSuccessAndOnFailure() {
        // init-callback-silent / init-sync 认的名字照 core/tradejump 里 BaichuanSdkPort.init 的真实形参名
        val port = File(root, "core/tradejump/src/main/kotlin/com/couli/core/tradejump/SdkBaichuanAdapter.kt").readText()
        assertEquals("BaichuanSdkPort.init 的形参名变了，扫描要跟着改", PORT_INIT_RESULTS, portInitParams(port))
    }

    // ---------------------------------------------------------------- 反例：每条规则都要拦得住

    @Test
    fun r00_theCompliantSampleFullyQualifiedAllowedSymbolsAndCommentsPass() {
        assertEquals(emptyList<String>(), sdkSetViolations(sample()))
        assertEquals("全限定写法的允许符号放行，注释不判", emptyList<String>(), sdkSetViolations(sample(FQ_AND_COMMENTS)))
    }

    @Test
    fun r01_scopeRejectsOtherLanguagesAndFilesOutsideTheKotlinDirectory() {
        assertCaught("scope", sample() + ("$SDK_KOTLIN/Entry.java" to "class Entry {}"))
        assertCaught("scope", sample() + ("$SDK_SET/java/com/couli/Entry.kt" to "class Entry"))
        assertCaught("scope", sample() + ("$SDK_SET/res/values/strings.xml" to "<resources/>"))
    }

    @Test
    fun r02_initMustAppearExactlyOnce() {
        val second = "AlibcTradeSDK.init(a, b, c, AlibcTradeSDK.InitStrategy.BEFORE_CALL_API)"
        assertCaughtWith("init-once", "\nfun again() { $second }\n")
        assertCaughtWith("init-once", "\nfun again() { AlibcTradeSDK . `init` (a, b, c, AlibcTradeSDK.InitStrategy.BEFORE_CALL_API) }\n")
        assertCaught("init-once", sample() + ("$SDK_KOTLIN/Second.kt" to "fun x() = $second\n"))
        assertCaught("init-once", replaced("AlibcTradeSDK.init(", "AlibcTradeSDK.init2("))
    }

    @Test
    fun r03_theStrategyMustBeBeforeCallApi() {
        for (strategy in listOf(
            "AlibcTradeSDK.InitStrategy.INIT",
            "strategy",
            "AlibcTradeSDK.InitStrategy.valueOf(\"INIT\")",
            "initStrategy = AlibcTradeSDK.InitStrategy.INIT",
        )) {
            assertCaught("init-strategy", replaced(STRATEGY_ANCHOR, "$strategy,"))
        }
    }

    @Test
    fun r04_initStrategyInitAndCheckIsInitAreRejectedAnywhere() {
        assertCaughtWith("init-strategy-init", "\nval s = AlibcTradeSDK.InitStrategy.INIT\n")
        assertCaughtWith("init-strategy-init", "\nval s = InitStrategy . INIT\n")
        assertCaughtWith("init-strategy-init", "\nval s = \"InitStrategy.INIT\"\n")
        assertCaughtWith("check-is-init", "\nfun c(cb: AlibcTradeInitCallback) = AlibcTradeSDK.checkIsInit(cb)\n")
        assertCaughtWith("check-is-init", "\nval f = AlibcTradeSDK::checkIsInit\n")
    }

    @Test
    fun r05_importsAreAllowListed() {
        for (line in listOf(
            "import com.baichuan.nb_trade.core.AlibcTradeBiz",
            "import com.alibaba.alibcprotocol.param.*",
            "import com.alibaba.alibclogin.AlibcLogin as Login",
            "import com.randy.alibcextend.auth.*",
            "import com.baichuan.nb_trade.core.AlibcTradeSDK.InitStrategy.INIT",
            "import android.taobao.windvane.jsbridge.WVPluginManager",
            "import com.alibaba.alibcprotocol.route.proxy.IAlibcLoginProxy",
            "import mtopsdk.mtop.intf.Mtop",
            "import org.json.JSONObject",
            "import com.`baichuan`.nb_trade.AlibcTrade",
        )) {
            assertCaught("import", withImport(line))
        }
    }

    @Test
    fun r06_fullyQualifiedReferencesAreAllowListedToo() {
        assertCaughtWith("fq", "\nfun o() = com.baichuan.nb_trade.core.AlibcTradeBiz.turnOnDebug()\n")
        assertCaughtWith("fq", "\nval c = anetwork.channel.config.NetworkConfigCenter.isSpdyEnabled()\n")
        assertCaughtWith("fq", "\nval c = Class.forName(\"org.chromium.base.ContextUtils\")\n")
        assertCaughtWith("fq", "\nval c = com.alibaba.alibcprotocol.route.proxy.AlibcProxy.get(Any::class.java)\n")
    }

    @Test
    fun r07_sdkPackageRootsInStringsOrCodeMustStartAnAllowedClass() {
        assertCaughtWith("sdk-root", "\nval p = Class.forName(\"com.baichuan.nb_trade\" + \".AlibcTrade\")\n")
        assertCaughtWith("sdk-root", "\nval p = \"com/alibaba/alibcprotocol/container\"\n")
        assertCaughtWith("sdk-root", "\nval p = \"mtopsdk.mtop\"\n")
        assertCaughtWith("sdk-root", "\nval p = \"com.taobao.\" + name\n")
        assertCaughtWith("sdk-root", "\nval p = \"com.taobao.taobao.Main\"\n")
        assertEquals("淘宝 App 的包名放行", emptyList<String>(), sdkSetViolations(sample("\nval p = \"com.taobao.taobao\"\n")))
        assertCaughtWith("sdk-root", "\nval p = \"com.alibaba.alibclogin.AlibcLoginX\"\n")
    }

    @Test
    fun r08_theSdkClassesMayOnlyBeUsedThroughTheListedSymbols() {
        for (use in listOf(
            "AlibcLogin.getInstance().init(cb)",
            "AlibcLogin.getInstance()",
            "TopAuth::class.java",
            "AlibcTradeSDK::init",
            "AlibcTradeSDK.InitStrategy.BEFORE_CALL_APIX",
            "enumValueOf<AlibcTradeSDK.InitStrategy>(\"BEFORE_CALL_API\")",
            "with(TopAuth) { showAuthDialog(a, 0, \"n\", \"k\", cb) }",
            "Class.forName(\"com.alibaba.alibclogin.AlibcLogin\")",
            "AlibcTrade::openByUrl",
            "with(AlibcTrade) { openByUrl(a, u, s, t, m, c) }",
            "OpenType.Auto",
            "OpenType.valueOf(\"Auto\")",
            "AlibcDegradeType.H5",
            "AlibcDegradeType.Download",
        )) {
            assertCaughtWith("member", "\nfun m(cb: AuthCallback) { val x = $use }\n")
        }
        assertCaughtWith("member", "\nfun m(): Any { return AlibcLogin.getInstance() }\n")
    }

    @Test
    fun r09_everyContainerEntryOfSection75IsNamedAndRejected() {
        assertEquals("点名的入口都有反例", (DENIED_NAMES + DENIED_NAMESPACES).toSet(), DENIED_USES.keys)
        for ((name, use) in DENIED_USES) {
            assertCaughtWith("deny:$name", "\nfun d() { val x = $use }\n")
        }
        // 写成 import 同样拦
        assertCaught("deny:AlibcContainerManager", withImport("import com.alibaba.alibcprotocol.container.AlibcContainerManager"))
        assertCaught("deny:com.alipay.mobile.jsengine", withImport("import com.alipay.mobile.jsengine.JSEngine2"))
    }

    @Test
    fun r10_codeHiddenBehindStringsThatLookLikeCommentsIsStillSeen() {
        for (line in listOf(
            "val u = \"https://x\"; val y = AlibcTrade.openByCodeOld(a, u)",
            "val u = \"/*\"; val y = AlibcTrade.openByCodeOld(a, u) // \"*/\"",
            "val u = \"${'$'}{\"//\"}\" + AlibcTrade.openByCodeOld(a, u)",
            "val u = \"\"\"a // b\"\"\" + AlibcTrade.openByCodeOld(a, u)",
            "val q = '\"'; val y = AlibcTrade.openByCodeOld(a, u)",
            "val y = AlibcTrade.`openByCodeOld`(a, u)",
        )) {
            assertCaughtWith("deny:openByCodeOld", "\n$line\n")
        }
    }

    @Test
    fun r16_openingTaobaoNeverFallsIntoTheSdkContainers() {
        assertEquals("样本本身合规", emptyList<String>(), sdkSetViolations(sample()))
        // 缺省的打开方式 / 降级方式会落到 SDK 自带的网页容器；写法认不出的同样拦
        assertCaught("open-native", replaced("openType = OpenType.Native\n", "\n"))
        assertCaught("open-native", replaced("degradeType = AlibcDegradeType.NONE\n", "\n"))
        assertCaught("open-native", replaced("degradeType = AlibcDegradeType.NONE\n", "degradeType = other\n"))
        assertCaughtWith("open-native", "\nval show = AlibcShowParams()\n")
        assertCaughtWith("open-native", "\nval show = AlibcShowParams().also { it.openType = OpenType.Native }\n")
        // 造好之后再改、改用别的参数打开，也拦
        for (tail in listOf(
            "\nfun f() { show.openType = show.openType.javaClass.enumConstants.first() }\n",
            "\nfun f() { show.setOpenType(other) }\n",
            "\nfun f() { with(show) { degradeType = other } }\n",
        )) {
            assertCaughtWith("open-native", tail)
        }
        assertCaught("open-native", replaced("val show =", "val other ="))
        assertCaught("member", replaced("target.url, show, null", "target.url, null, null"))
        assertCaughtWith("member", "\nfun f() { AlibcTrade.openByCode(host, DETAIL_SUITE, item, null, taoke, hashMapOf(), done) }\n")
        // 小程序容器必须关
        assertCaught("init-triver-off", replaced(", INIT_TRIVER_KEY to false", ""))
        assertCaught("init-triver-off", replaced("INIT_TRIVER_KEY to false", "INIT_TRIVER_KEY to true"))
        assertCaught("init-triver-off", replaced("INIT_TRIVER_KEY = \"initTriver\"", "INIT_TRIVER_KEY = \"initTriverX\""))
    }

    @Test
    fun r11_unterminatedLexingFailsClosed() {
        for (tail in listOf("val s = \"unterminated", "/* never closed", "val s = \"\"\"never closed", "val s = \"${'$'}{ never closed")) {
            assertCaughtWith("lex", "\n$tail\n")
        }
    }

    @Test
    fun r12_outsideTheSdkSetAnyBaichuanReferenceIsRejected() {
        for (text in listOf(
            "import com.baichuan.nb_trade.core.AlibcTradeSDK",
            "val c = Class.forName(\"com.alibaba.alibclogin.AlibcLogin\")",
            "<activity android:name=\"com.alibaba.alibcwebview.container.AlibcWebViewActivity\" />",
            "<package android:name=\"com.taobao.taobao\" />",
            "// 注释里也不行：com.taobao.tao.TBMainActivity",
            "Lcom/baichuan/nb_trade/AlibcTrade;",
            "val p = \"com/alibaba/alibcprotocol\"",
            "val p = \"com/taobao\"",
        )) {
            assertTrue("应当拦住：$text", outsideViolations("app/src/main/kotlin/X.kt", text).isNotEmpty())
        }
        val unrelated = "val t = \"taobao\"; val a = \"com.alibaba.android\""
        assertEquals("不相干的写法不拦", emptyList<String>(), outsideViolations("app/src/main/kotlin/X.kt", unrelated))
    }

    @Test
    fun r15_outsideTheSdkSetTheContainerNamespacesAreRejectedToo() {
        // D10-3889 F10：例如 app/src/main 里反射拉 TriverSDK，debug 编得过，到 SDK staging 里就是一条进容器的路（jsengine 已排除）
        for ((namespace, text) in OUTSIDE_DENIED_USES) {
            val hits = outsideViolations("app/src/main/kotlin/X.kt", text)
            assertTrue("$namespace 应当拦住：$text → $hits", hits.isNotEmpty())
        }
        assertEquals("deny 的命名空间都有 baichuanSdk 之外的反例", DENIED_NAMESPACES.toSet(), OUTSIDE_DENIED_USES.map { it.first }.toSet())
        // 前缀写法：右边不设边界（同 deny），左边要是边界
        val unrelated = "val a = \"org.example.com.alibaba.triverx\"; val b = \"xcom.alibaba.ariver\""
        assertEquals("右边不设边界（triverx 也拦），左边接着标识符的（xcom）不拦", 1, outsideViolations("app/src/main/kotlin/X.kt", unrelated).size)
    }

    @Test
    fun r13_theSdkInitCallbackMustNotHandTheResultBack() {
        assertCaught("init-callback-silent", replaced("override fun onSuccess() = Unit", "override fun onSuccess() = onSuccess()"))
        assertCaught("init-callback-silent", replaced("override fun onSuccess() = Unit", "override fun onSuccess() = onSuccess.invoke()"))
        assertCaught("init-callback-silent", replaced("msg: String?) = Unit", "msg: String?) = onFailure(code, msg)"))
        assertCaught("init-callback-silent", replaced("\"timeout\" to 5000", "\"cb\" to { onSuccess() }"))
        // 回调对象写在别处（另一个类、多个父类型、带主构造函数）同样拦
        assertCaughtWith("init-callback-silent", "\nclass Relay(val onSuccess: () -> Unit) : AlibcTradeInitCallback {$RELAY_BODY}\n")
        assertCaughtWith("init-callback-silent", "\nval cb = object : Any(), AlibcTradeInitCallback {$RELAY_BODY}\n")
    }

    /** `if (threw == null) { <ok> } else { <failed> }`（[ok] / [failed] 每句一行；传 null 就不写 else）。 */
    private fun ifNull(
        ok: List<String>,
        failed: List<String>?,
    ): String {
        val head = "if (threw == null) {\n" + ok.joinToString("") { "            $it\n" } + "        }"
        return head + failed?.let { " else {\n" + it.joinToString("") { line -> "            $line\n" } + "        }" }.orEmpty()
    }

    @Test
    fun r14_initMustHandTheResultBackSynchronouslyOnBothBranches() {
        assertEquals("样本的分支照 ifNull 拼", BRANCHES, ifNull(listOf(OK), listOf(FAIL)))
        val flipped = ifNull(listOf(FAIL), listOf(OK)).replace("threw == null", "threw != null")
        assertEquals("!= null 反过来写也认", emptyList<String>(), sdkSetViolations(replaced(BRANCHES, flipped)))
        for (branches in listOf(
            ifNull(emptyList(), listOf(FAIL)),
            ifNull(listOf("android.os.Handler(android.os.Looper.getMainLooper()).post { $OK }"), listOf(FAIL)),
            ifNull(listOf("if (app.isRestricted) $OK"), listOf(FAIL)),
            ifNull(listOf("if (app.isRestricted)", OK), listOf(FAIL)),
            ifNull(listOf("return", OK), listOf(FAIL)),
            ifNull(listOf(OK), emptyList()),
            ifNull(listOf(OK), listOf("app.mainLooper ?:", FAIL)),
            ifNull(listOf(FAIL), listOf(OK)),
            ifNull(listOf(OK, FAIL), listOf(FAIL)),
            ifNull(listOf(OK), null),
            "Thread { $OK }.start()\n        $BRANCHES",
        )) {
            assertCaught("init-sync", replaced(BRANCHES, branches))
        }
        for ((from, to) in listOf(
            ".exceptionOrNull()" to ".getOrNull()",
            "runCatching {" to "run {",
            "val threw =" to "val ok = onSuccess\n        val threw =",
            "onSuccess: () -> Unit," to "done: () -> Unit,",
            "override fun init(" to "fun start(",
        )) {
            assertCaught("init-sync", replaced(from, to))
        }
    }

    private companion object {
        val RULE_ID = Regex("""\[([A-Za-z0-9_.:\-]+)]""")
        val OUTSIDE_APP_SETS = listOf("main", "debugFeatures", "release", "baichuanStub")
        const val IMPORT_ANCHOR = "import com.randy.alibcextend.auth.TopAuth"
        const val STRATEGY_ANCHOR = "AlibcTradeSDK.InitStrategy.BEFORE_CALL_API,"

        /** 合规样本里 init 之后的两个分支（提交 4c：没抛就同步交回成功，抛了交回失败）。 */
        const val OK = "onSuccess()"
        const val FAIL = "onFailure(-105, null)"
        const val BRANCHES = "if (threw == null) {\n            $OK\n        } else {\n            $FAIL\n        }"

        /** 在 SDK 回调里交回结果的类体（r13）。 */
        const val RELAY_BODY = "\n    override fun onSuccess() = onSuccess()\n    override fun onFailure(code: Int, msg: String?) = Unit\n"

        /** 合规样本：照真实 AlibcSdkPort 的形状，每类符号至少用一次（提交 4c 起 init 照真实写法同步交回，满足 init-sync）。 */
        val PORT_SAMPLE =
            """
            |package com.couli.app.trade.baichuan
            |
            |import android.app.Activity
            |import android.app.Application
            |import com.alibaba.alibclogin.AlibcLogin
            |import com.alibaba.alibcprotocol.callback.AlibcLoginCallback
            |import com.alibaba.alibcprotocol.callback.AlibcTradeCallback
            |import com.alibaba.alibcprotocol.param.AlibcDegradeType
            |import com.alibaba.alibcprotocol.param.AlibcShowParams
            |import com.alibaba.alibcprotocol.param.OpenType
            |import com.baichuan.nb_trade.AlibcTrade
            |import com.baichuan.nb_trade.callback.AlibcTradeInitCallback
            |import com.baichuan.nb_trade.core.AlibcTradeSDK
            |import com.randy.alibcextend.auth.AuthCallback
            |import com.randy.alibcextend.auth.TopAuth
            |
            |internal class Port(private val app: Application) {
            |    override fun init(
            |        onSuccess: () -> Unit,
            |        onFailure: (code: Int, msg: String?) -> Unit,
            |    ) {
            |        val threw =
            |            runCatching {
            |                AlibcTradeSDK.init(
            |                    app,
            |                    hashMapOf<String, Any>("timeout" to 5000, INIT_TRIVER_KEY to false),
            |                    object : AlibcTradeInitCallback {
            |                        override fun onSuccess() = Unit
            |
            |                        override fun onFailure(code: Int, msg: String?) = Unit
            |                    },
            |                    AlibcTradeSDK.InitStrategy.BEFORE_CALL_API,
            |                )
            |            }.exceptionOrNull()
            |        $BRANCHES
            |    }
            |
            |    fun show(a: Activity, auth: AuthCallback) = TopAuth.showAuthDialog(a, 0, "凑狸", "key", auth)
            |
            |    fun logout(done: AlibcLoginCallback) = AlibcLogin.getInstance().logout(done)
            |
            |    fun open(host: Activity, target: BaichuanOpenTarget.Url, done: AlibcTradeCallback) {
            |        val show =
            |            AlibcShowParams().apply {
            |                openType = OpenType.Native
            |                degradeType = AlibcDegradeType.NONE
            |            }
            |        AlibcTrade.openByUrl(host, target.url, show, null, hashMapOf(), done)
            |    }
            |
            |    private companion object {
            |        const val INIT_TRIVER_KEY = "initTriver"
            |    }
            |}
            |
            """.trimMargin()

        /** 全限定写法的允许符号、Jetpack 的全限定 R，和写在注释里的禁用名（都应放行）。 */
        val FQ_AND_COMMENTS =
            """
            |
            |internal fun fq(a: android.app.Activity, cb: com.randy.alibcextend.auth.AuthCallback) {
            |    com.randy.alibcextend.auth.TopAuth.showAuthDialog(a, 0, "n", "k", cb)
            |    com.alibaba.alibclogin.AlibcLogin.getInstance().logout(null)
            |    val r = androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar
            |}
            |// 注释里随便写：AlibcTrade.openByCodeOld、checkIsInit、InitStrategy.INIT、com.alibaba.triver
            |/* 块注释 /* 嵌套 */ AlibcContainerManager.loadUrl */
            |
            """.trimMargin()

        /** baichuanSdk 之外的反例（F10）：每个 deny 命名空间至少一条，反射字符串、斜杠写法、清单、import 都有。 */
        val OUTSIDE_DENIED_USES =
            listOf(
                "com.alibaba.triver" to "val c = Class.forName(\"com.alibaba.triver.open.TriverSDK\")",
                "com.alibaba.triver" to "<activity android:name=\"com.alibaba.triver.container.TriverMainActivity\" />",
                "com.alibaba.ariver" to "val p = \"com/alibaba/ariver/v8worker/V8Worker\"",
                "com.alipay.mobile.jsengine" to "import com.alipay.mobile.jsengine.JSEngine2",
                "com.alipay.mobile.jsengine" to "// 注释里也不行：com.alipay.mobile.jsengine",
                "com.alibaba.alibctriver" to "val c = \"com.alibaba.alibctriver.AlibcTriverSDK\"",
                "nb_trade.distribute" to "val c = \"nb_trade/distribute/Entry\"",
            )

        /** 每个入口一条用法（类 / 方法按代码写，命名空间按反射字符串写，ariver 用斜杠写法）。 */
        val DENIED_USES =
            mapOf(
                "openByCodeOld" to "AlibcTrade.openByCodeOld(a, c)",
                "buildTradeContext" to "AlibcTrade.buildTradeContext(a)",
                "AlibcContainerManager" to "AlibcContainerManager.loadUrl(r, a, b, c)",
                "AlibcWebViewActivity" to "Intent(a, AlibcWebViewActivity::class.java)",
                "AlibcInterceptCenter" to "AlibcInterceptCenter.shouldOverrideLoading(a)",
                "CommonListenerManager" to "CommonListenerManager.getListenerMap()",
                "AlibcPluginManager" to "AlibcPluginManager.registerPlugin(a, b)",
                "HandlerCenter" to "HandlerCenter.getInstance()",
                "AlibcWebViewContainer" to "AlibcWebViewContainer()",
                "AlibcCommonListenerImpl" to "AlibcCommonListenerImpl()",
                "AlibcApplinkPlugin" to "AlibcApplinkPlugin()",
                "AlibcBaseContainer" to "a as AlibcBaseContainer",
                "AlibcTRiverContainer" to "AlibcTRiverContainer().runTask(r, a, b)",
                "AlibcTriverSDK" to "AlibcTriverSDK.openApp(a, u, b, c)",
                "TriverSDK" to "TriverSDK.openApp(a, u, b, c)",
                "TRiverSDK" to "TRiverSDK.init(a)",
                "nb_trade.distribute" to "\"com.baichuan.nb_trade.distribute.a\"",
                "com.alibaba.alibctriver" to "\"com.alibaba.alibctriver.AlibcTriverSDK\"",
                "com.alibaba.triver" to "\"com.alibaba.triver.open.TriverSDK\"",
                "com.alibaba.ariver" to "\"com/alibaba/ariver/v8worker/n\"",
                "com.alipay.mobile.jsengine" to "\"com.alipay.mobile.jsengine.JSEngine2\"",
            )
    }
}
