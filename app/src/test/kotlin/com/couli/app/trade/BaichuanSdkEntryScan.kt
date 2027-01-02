package com.couli.app.trade

/**
 * [BaichuanSdkEntryGuardTest] 用的源码扫描（TB-APP-AUTH-AND 提交 4b，D10-3799；提交 4c 加 init-callback-silent / init-sync，D10-3805）。
 * 纯函数，输入是「相对路径 → 文件内容」，真实源码与内存反例走同一套判定。规则说明见 [BaichuanSdkEntryGuardTest]。
 *
 * 每条违规写成 `<路径>[:<行>]: [<规则>] <说明>`，测试按方括号里的规则名核对。
 */
internal object BaichuanSdkEntryScan {
    const val SDK_SET = "app/src/baichuanSdk"
    const val SDK_KOTLIN = "app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan"

    /** 授权用的 6 个类（InitStrategy 是 AlibcTradeSDK 的内部类，只经 AlibcTradeSDK 写），加上打开淘宝用的 7 个。 */
    val ALLOWED_SDK_CLASSES =
        listOf(
            "com.baichuan.nb_trade.core.AlibcTradeSDK",
            "com.baichuan.nb_trade.callback.AlibcTradeInitCallback",
            "com.randy.alibcextend.auth.TopAuth",
            "com.randy.alibcextend.auth.AuthCallback",
            "com.alibaba.alibclogin.AlibcLogin",
            "com.alibaba.alibcprotocol.callback.AlibcLoginCallback",
            "com.baichuan.nb_trade.AlibcTrade",
            "com.alibaba.alibcprotocol.callback.AlibcTradeCallback",
            "com.alibaba.alibcprotocol.param.AlibcBizParams",
            "com.alibaba.alibcprotocol.param.AlibcDegradeType",
            "com.alibaba.alibcprotocol.param.AlibcShowParams",
            "com.alibaba.alibcprotocol.param.AlibcTaokeParams",
            "com.alibaba.alibcprotocol.param.OpenType",
        )

    /** 淘宝 App 的包名（查装没装用）：sdk-root 里只放行这一个完整的包名。 */
    private const val TAOBAO_PACKAGE = "com.taobao.taobao"

    /**
     * 「会进容器的入口」：按标识符整词认。openByUrl / openByCode 不在这里：它们是打开淘宝 App 的正式入口，由 member（只许经 AlibcTrade 调）、
     * open-native（只许拉起淘宝 App、不降级到 SDK 的网页容器）和 init-triver-off（不装小程序容器）三条一起管住。
     */
    val DENIED_NAMES =
        listOf(
            "openByCodeOld",
            "buildTradeContext",
            "AlibcContainerManager",
            "AlibcWebViewActivity",
            "AlibcInterceptCenter",
            "CommonListenerManager",
            "AlibcPluginManager",
            "HandlerCenter",
            "AlibcWebViewContainer",
            "AlibcCommonListenerImpl",
            "AlibcApplinkPlugin",
            "AlibcBaseContainer",
            "AlibcTRiverContainer",
            "AlibcTriverSDK",
            "TriverSDK",
            "TRiverSDK",
        )

    /** 按前缀认（右边不设边界：com.alibaba.triver 同时拦 com.alibaba.triver_base_tools 一类），点号或斜杠写法都认。 */
    val DENIED_NAMESPACES =
        listOf(
            "nb_trade.distribute",
            "com.alibaba.alibctriver",
            "com.alibaba.triver",
            "com.alibaba.ariver",
            "com.alipay.mobile.jsengine",
        )

    /** 类名 → 允许紧跟的写法（去空白后比，后面不能再接标识符字符）。三个回调接口只当类型用，不在这里。 */
    private val MEMBER_RULES =
        listOf(
            "AlibcTradeSDK" to listOf(".init(", ".InitStrategy.BEFORE_CALL_API"),
            "InitStrategy" to listOf(".BEFORE_CALL_API"),
            "TopAuth" to listOf(".showAuthDialog("),
            "AlibcLogin" to listOf(".getInstance().logout("),
            // 连第三 / 第四个实参一起定死：打开参数只能是 [NATIVE_ONLY] 那一份 show（传 null 会落到 SDK 缺省的打开方式）
            "AlibcTrade" to listOf(".openByUrl(host,target.url,show,", ".openByCode(host,DETAIL_SUITE,item,show,"),
            "OpenType" to listOf(".Native"),
            "AlibcDegradeType" to listOf(".NONE"),
        )

    /** open-native：每处 `AlibcShowParams(` 后面都要紧跟这一段（去空白后比）。 */
    private const val NATIVE_ONLY = ").apply{openType=OpenType.NativedegradeType=AlibcDegradeType.NONE}"
    private val SHOW_PARAMS = Regex("""(?<![$IDENT])AlibcShowParams\s*\(""")
    private val SHOW_DECLARED = Regex("""(?<![$IDENT])val\s+show\s*=\s*$""")

    /** 打开方式、降级方式的写入口（属性与 setter）：整个源码集只许出现在 [NATIVE_ONLY] 那一段里，造好之后不许再改。 */
    private val SHOW_FIELDS = listOf("openType" to "setOpenType", "degradeType" to "setDegradeType")
    private val TRIVER_OFF = Regex("""(?<![$IDENT])INIT_TRIVER_KEYtofalse(?![$IDENT])""")
    private val TRIVER_KEY = Regex("""const\s+val\s+INIT_TRIVER_KEY\s*=\s*"initTriver"(?![$IDENT])""")

    private val ALLOWED_STRATEGIES = setOf("AlibcTradeSDK.InitStrategy.BEFORE_CALL_API", "InitStrategy.BEFORE_CALL_API")

    /**
     * BaichuanSdkPort.init 向适配层交回初始化结果的两个参数（core/tradejump 的 SdkBaichuanAdapter.kt，`fun init(onSuccess, onFailure)`；
     * e04 按真实接口源码核对）：先成功、后失败。
     */
    val PORT_INIT_RESULTS = listOf("onSuccess", "onFailure")

    /** 非百川的包（Android / Jetpack / Kotlin / Java / 凑狸）；android.taobao（WindVane）是 SDK 的，单独拒绝。 */
    private val APP_PREFIXES = listOf("android.", "androidx.", "kotlin.", "kotlinx.", "java.", "javax.", "com.couli.")
    private val DENIED_APP_PREFIXES = listOf("android.taobao.")

    /** 带 SDK 的 staging 包 dex 里出现的非 Android / Kotlin / Java 包名根（2026-11-28 本机 APK 只读核过），点号或斜杠写法都认。 */
    private val SDK_ROOTS =
        listOf(
            "com.baichuan",
            "com.randy",
            "com.alibaba",
            "com.alipay",
            "com.taobao",
            "com.ali",
            "com.ta",
            "com.uc",
            "com.ut",
            "com.amap",
            "com.desgemini",
            "com.hzchengdun",
            "com.network",
            "mtopsdk",
            "anetwork",
            "android.taobao",
            "org.chromium",
        )

    private const val IDENT = "A-Za-z0-9_$"
    private const val MEMBER_LOOKAHEAD = 80
    private const val MEMBER_SNIPPET = 24

    private val RESULT_NAME = Regex("""(?<![$IDENT])(?:${PORT_INIT_RESULTS.joinToString("|")})(?![$IDENT])""")
    private val INIT_FUN = Regex("""(?<![$IDENT])override\s+fun\s+init\s*\(""")
    private val PORT_INIT_FUN = Regex("""(?<![$IDENT])interface\s+BaichuanSdkPort\b[^{]*\{[^}]*?(?<![$IDENT])fun\s+init\s*\(""")
    private val BODY_OPEN = Regex("""^\s*(?::\s*Unit\s*)?\{""")
    private val GUARD_HEAD = Regex("""(?<![$IDENT])val\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*runCatching\s*\{\s*$""")
    private val GUARD_TAIL =
        Regex("""^\s*\}\s*\.\s*exceptionOrNull\s*\(\s*\)\s*if\s*\(\s*([A-Za-z_][A-Za-z0-9_]*)\s*(==|!=)\s*null\s*\)\s*\{""")
    private val ELSE_OPEN = Regex("""^\s*else\s*\{""")
    private val RETURN = Regex("""(?<![$IDENT])return(?![$IDENT])""")
    private val DECLARED = Regex("""(?<![$IDENT])fun\s+$""")

    /** 交回调用前面挂着的控制语句（`if (…)` / `else` 后面不带花括号）：那样交回就不一定执行。 */
    private val DANGLING = Regex("""(?:^|[\n;{}])\s*(?:if|while|for|when)\s*\(.*\)\s*$|(?<![$IDENT])(?:else|do|try)\s*$""")
    private val TYPE_HEAD = Regex("""(?<![$IDENT:])(?:object|class)(?![$IDENT])[^{]*\{""")
    private val PARENS = Regex("""\([^()]*\)""")
    private val INIT_CALLBACK_SUPERTYPE = Regex(""":[^{]*(?<![$IDENT])AlibcTradeInitCallback(?![$IDENT])""")
    private const val STATEMENT_TAIL = ")]}\"'{;"

    private val INIT_CALL = Regex("""(?<![$IDENT])AlibcTradeSDK\s*\.\s*init\s*\(""")
    private val STRATEGY_INIT = Regex("""(?<![$IDENT])InitStrategy\s*\.\s*INIT(?![$IDENT])""")
    private val CHECK_IS_INIT = Regex("""(?<![$IDENT])checkIsInit(?![$IDENT])""")
    private val IMPORT_LINE = Regex("""^\s*import\b""")
    private val IMPORT = Regex("""^\s*import\s+([A-Za-z0-9_.*]+)(?:\s+as\s+([A-Za-z0-9_]+))?\s*;?\s*$""")
    private val HEADER_LINE = Regex("""^\s*(import|package)\b""")
    private val WHITESPACE = Regex("""\s+""")
    private val IDENT_CHAR = Regex("[$IDENT]")

    /** 不在两个标识符之间的空白：去掉它不会把相邻两句粘成一个词（`OpenType.Native` 换行后接 `degradeType`）。 */
    private val LOOSE_SPACE = Regex("""\s+(?![\s$IDENT])|(?<![\s$IDENT])\s+""")

    /** 全限定类名：小写开头的包段（点号或斜杠）+ 大写开头的类名。 */
    private val FQ_CLASS = Regex("""(?<![$IDENT./])([a-z][a-z0-9_]*(?:[./][a-z][a-z0-9_]*)+)[./]([A-Z][$IDENT]*)""")
    private val SDK_ROOT = Regex("""(?<![$IDENT./])(?:${SDK_ROOTS.joinToString("|") { dotOrSlash(it) }})(?![$IDENT])""")
    private val CHAIN = Regex("""[$IDENT./]+""")

    /**
     * baichuanSdk 之外：`com.baichuan.`、`com.alibaba.alibc`、`com.taobao`（点号或斜杠写法）；另加 [DENIED_NAMESPACES]（triver / ariver /
     * jsengine 等会进容器的命名空间，D10-3889 F10：baichuanSdk 之外的字符串也拦，同样点号或斜杠写法、右边不设边界）。命名空间规则左边要是边界，
     * 允许紧跟一个 JVM 描述符前缀 `L`（评审 r2 N5：`Lcom/alibaba/triver/open/TriverSDK;` 也拦，同 r12 里 `Lcom/baichuan/…;` 的口径）。
     * 描述符里 `L` 前面紧跟基本类型的另设一条（评审 r3 R3-5，[descriptorAfterPrimitives]）：`(ILcom/alibaba/triver/T;)V`、`[ILcom/…;`。
     */
    private val OUTSIDE_PATTERNS =
        listOf("""com[./]baichuan[./]""", """com[./]alibaba[./]alibc""", """com[./]taobao(?![A-Za-z0-9_])""").map(::Regex) +
            DENIED_NAMESPACES.map { Regex("""(?<![$IDENT])L?${dotOrSlash(it)}""") } +
            DENIED_NAMESPACES.map(::descriptorAfterPrimitives)

    /** [descriptorAfterPrimitives] 的全部规则（n5_05 按读字符的次数核它是线性的）。 */
    fun primitiveDescriptorPatterns(): List<Regex> = DENIED_NAMESPACES.map(::descriptorAfterPrimitives)

    /**
     * 描述符形式、前面紧跟一个以上基本类型（`BCDFIJSZ`）：整串基本类型的左边要是边界（括号、`[`、`;`、引号等），只认斜杠写法、以 `;` 或泛型的 `<`
     * 收尾。`xLcom/…;`、`LLcom/…;` 这类左边是别的标识符字符的照旧不拦。命中文本到命名空间为止（同上一条）。
     * 重复的那一类里不放 `[`（评审 r4 R4-6）：它不是标识符字符，`B[B[…` 里每个 B 都能重新起头，平方级；`[` 之后的那段自己就能命中，不少拦。
     */
    private fun descriptorAfterPrimitives(namespace: String) =
        Regex("""(?<![$IDENT])[BCDFIJSZ]+L${Regex.escape(namespace.replace('.', '/'))}(?=[$IDENT/\-]*[;<])""")

    private fun dotOrSlash(name: String) = name.split('.').joinToString("[./]") { Regex.escape(it) }

    /** 去掉注释后的两份文本（长度与原文相同，换行保留）。 */
    class Lexed(
        /** 注释换成空格，字符串原样，反引号换成空格。 */
        val code: String,
        /** 在 [code] 的基础上，字符串与字符字面量的内容也换成空格（引号保留）。 */
        val bare: String,
        val problems: List<String>,
    )

    class Import(
        val line: Int,
        val path: String,
        val alias: String?,
    )

    fun lex(text: String): Lexed = CommentLexer(text).run()

    private fun lineOf(
        text: String,
        index: Int,
    ) = text.substring(0, index).count { it == '\n' } + 1

    /** 以 import 开头的行；写法看不懂的 path 为空（按违规报）。 */
    fun imports(code: String): List<Import> =
        code
            .lines()
            .withIndex()
            .filter { (_, line) -> IMPORT_LINE.containsMatchIn(line) }
            .map { (n, line) ->
                val m = IMPORT.find(line)
                Import(n + 1, m?.groupValues?.get(1).orEmpty(), m?.groupValues?.get(2)?.takeIf { it.isNotEmpty() })
            }

    /** 去掉 package / import 行之后的代码（行数不变）。 */
    private fun body(code: String): String = code.lines().joinToString("\n") { if (HEADER_LINE.containsMatchIn(it)) "" else it }

    private fun appPackage(pkg: String): Boolean =
        APP_PREFIXES.any { "$pkg.".startsWith(it) } && DENIED_APP_PREFIXES.none { "$pkg.".startsWith(it) }

    private fun allowedChain(chain: String) = chain == TAOBAO_PACKAGE || ALLOWED_SDK_CLASSES.any { chain == it || chain.startsWith("$it.") }

    /** open-native：打开参数只许「拉起淘宝 App、不降级」，写法固定，认不出的一律按违规。 */
    private fun nativeOnlyRules(
        path: String,
        code: String,
        out: MutableList<String>,
    ) {
        for (m in SHOW_PARAMS.findAll(code)) {
            val after = code.substring(m.range.last + 1).replace(WHITESPACE, "")
            if (!after.startsWith(NATIVE_ONLY) || !SHOW_DECLARED.containsMatchIn(code.substring(0, m.range.first))) {
                out += "$path:${lineOf(code, m.range.first)}: [open-native] 打开参数只许 val show，OpenType.Native + AlibcDegradeType.NONE"
            }
        }
        for ((field, setter) in SHOW_FIELDS) {
            val uses = Regex("""(?<![$IDENT])(?:$field|$setter)(?![$IDENT])""").findAll(code).toList()
            uses.drop(SHOW_PARAMS.findAll(code).count()).forEach {
                out += "$path:${lineOf(code, it.range.first)}: [open-native] $field 造好之后不许再改"
            }
        }
    }

    /** 成员用法：每处「类名 + 紧跟的写法」→ 是否允许（[MEMBER_RULES]）。不看 import / package 行。 */
    fun memberUses(code: String): Map<String, Boolean> {
        val text = body(code)
        val out = linkedMapOf<String, Boolean>()
        for ((name, allowed) in MEMBER_RULES) {
            for (m in Regex("""(?<![$IDENT])$name(?![$IDENT])""").findAll(text)) {
                val after = text.substring(m.range.last + 1).take(MEMBER_LOOKAHEAD).replace(LOOSE_SPACE, "")
                val hit = allowed.firstOrNull { continues(after, it) }
                val key = name + (hit ?: after.take(MEMBER_SNIPPET))
                out[key] = (out[key] ?: true) && hit != null
            }
        }
        return out
    }

    /** [after] 以 [allowed] 开头：以左括号、逗号结尾的写法后面就是实参；其余写法后面不能再接标识符字符（BEFORE_CALL_APIX 不算）。 */
    private fun continues(
        after: String,
        allowed: String,
    ) = after.startsWith(allowed) && (allowed.last() in "(," || !IDENT_CHAR.matches(after.removePrefix(allowed).take(1)))

    /** baichuanSdk 源码集的全部规则。[files] 的键是相对仓库根的路径。 */
    fun sdkSetViolations(files: Map<String, String>): List<String> {
        val out = mutableListOf<String>()
        files.keys
            .sorted()
            .filterNot(::inScope)
            .forEach { out += "$it: [scope] 只许有 kotlin/ 里的 .kt、AndroidManifest.xml、.gitkeep" }
        var initCalls = 0
        for ((path, text) in files.filterKeys { it.endsWith(".kt") }.toSortedMap()) {
            val lexed = lex(text)
            lexed.problems.forEach { out += "$path: [lex] $it，扫不完整按失败处理" }
            initCalls += initRules(path, lexed, out)
            initResultRules(path, lexed, out)
            importRules(path, lexed.code, out)
            referenceRules(path, lexed.code, out)
            nativeOnlyRules(path, lexed.code, out)
            denyRules(path, lexed.code, out)
        }
        if (initCalls != 1) out += "$SDK_SET: [init-once] AlibcTradeSDK.init( 要恰好一处，实际 $initCalls 处"
        return out
    }

    private fun inScope(path: String): Boolean =
        (path.startsWith("$SDK_SET/kotlin/") && path.endsWith(".kt")) ||
            path == "$SDK_SET/AndroidManifest.xml" ||
            path.substringAfterLast('/') == ".gitkeep"

    /** init-strategy / init-strategy-init / check-is-init；返回本文件 `AlibcTradeSDK.init(` 的处数（init-once 在外面合计）。 */
    private fun initRules(
        path: String,
        lexed: Lexed,
        out: MutableList<String>,
    ): Int {
        val calls = INIT_CALL.findAll(lexed.bare).toList()
        for (call in calls) {
            val strategy = callArguments(lexed, call.range.last)?.lastOrNull()?.replace(WHITESPACE, "")
            if (strategy !in ALLOWED_STRATEGIES) {
                out += "$path:${lineOf(lexed.bare, call.range.first)}: [init-strategy] 策略只能是 BEFORE_CALL_API，实际 $strategy（D10-3805）"
            }
            val params = callArguments(lexed, call.range.last).orEmpty().joinToString(",").replace(WHITESPACE, "")
            if (!TRIVER_OFF.containsMatchIn(params) || !TRIVER_KEY.containsMatchIn(lexed.code)) {
                out += "$path:${lineOf(lexed.bare, call.range.first)}: [init-triver-off] init 参数里要关掉小程序容器（initTriver = false）"
            }
        }
        STRATEGY_INIT.findAll(lexed.code).forEach { out += "$path:${lineOf(lexed.code, it.range.first)}: [init-strategy-init] 不得用 INIT 策略" }
        CHECK_IS_INIT.findAll(lexed.code).forEach { out += "$path:${lineOf(lexed.code, it.range.first)}: [check-is-init] 不得用 checkIsInit" }
        return calls.size
    }

    /** [open] 是调用左括号的下标；按括号配对（字符串已在 bare 里抹掉），返回非空的顶层实参（取自 code）。括号不配对返回 null。 */
    private fun callArguments(
        lexed: Lexed,
        open: Int,
    ): List<String>? {
        val args = mutableListOf<String>()
        var depth = 0
        var argStart = open + 1
        for (j in open until lexed.bare.length) {
            val c = lexed.bare[j]
            depth += bracketDelta(c)
            val boundary = (c == ',' && depth == 1) || depth == 0
            if (boundary) {
                args += lexed.code.substring(argStart, j)
                argStart = j + 1
            }
            if (depth == 0) return args.filter { it.isNotBlank() }
        }
        return null
    }

    private fun bracketDelta(c: Char): Int =
        when (c) {
            '(', '[', '{' -> 1
            ')', ']', '}' -> -1
            else -> 0
        }

    /** `override fun init(` 的参数名，和函数体花括号的下标范围。 */
    private class InitFun(
        val params: List<String>,
        val body: IntRange,
    )

    /** 认出来的同步交回写法的两个分支（花括号下标范围）：没抛异常（交回成功）、抛了（交回失败）。 */
    private class InitBranches(
        val succeeded: IntRange,
        val threw: IntRange,
    )

    /**
     * init-callback-silent / init-sync（D10-3805：适配层不等 init 回调）。每处 `AlibcTradeSDK.init(`：
     * - init-callback-silent：调用的实参里（含传给 SDK 的回调对象、lambda），和任何以 AlibcTradeInitCallback 为父类型的 object / class 里，
     *   不得出现 [PORT_INIT_RESULTS]（只有 `fun onSuccess` / `fun onFailure` 这种覆写声明不算）；
     * - init-sync：调用写在 `override fun init(onSuccess, onFailure)` 里，照 `val t = runCatching { AlibcTradeSDK.init(…) }.exceptionOrNull()`
     *   紧跟 `if (t == null) { …; onSuccess() } else { …; onFailure(…) }`（或 `!=` 反过来）写；两个分支各以自己的交回作最后一句、
     *   不带 return、不挂在 `if (…)` 后面、不包在 lambda 里；这两处之外，函数体里不得再出现 onSuccess / onFailure（不许转存、不许另外交回）。
     *   认不出的写法（try / catch、onFailure 链式等）一律按违规（只放行认得出的写法）。
     */
    private fun initResultRules(
        path: String,
        lexed: Lexed,
        out: MutableList<String>,
    ) {
        val bare = lexed.bare
        val calls = INIT_CALL.findAll(bare).mapNotNull { m -> closing(bare, m.range.last)?.let { m.range.first..it } }.toList()
        val silent = calls + initCallbackBodies(bare)
        val leaks = silent.flatMap { range -> resultNamesIn(bare, range) }.toSortedSet()
        leaks.filterNot { declared(bare, it) }.forEach {
            out += "$path:${lineOf(bare, it)}: [init-callback-silent] 传给 SDK 的初始化回调里不得交回结果（onSuccess / onFailure），结果由 init 同步交回"
        }
        for (call in calls) {
            initSyncProblems(lexed, call).forEach { out += "$path:${lineOf(bare, call.first)}: [init-sync] $it（D10-3805）" }
        }
    }

    /** [range] 里 [PORT_INIT_RESULTS] 出现的下标。 */
    private fun resultNamesIn(
        bare: String,
        range: IntRange,
    ): List<Int> = RESULT_NAME.findAll(bare.substring(range.first, range.last + 1)).map { range.first + it.range.first }.toList()

    private fun declared(
        bare: String,
        at: Int,
    ) = DECLARED.containsMatchIn(bare.substring(maxOf(0, at - MEMBER_LOOKAHEAD), at))

    /** 以 AlibcTradeInitCallback 为父类型的 object 表达式 / 类的类体（花括号下标范围）；主构造函数的括号先去掉再看父类型。 */
    private fun initCallbackBodies(bare: String): List<IntRange> =
        TYPE_HEAD
            .findAll(bare)
            .filter { m -> INIT_CALLBACK_SUPERTYPE.containsMatchIn(stripParens(m.value.dropLast(1))) }
            .mapNotNull { m -> closing(bare, m.range.last)?.let { m.range.last..it } }
            .toList()

    private fun stripParens(text: String): String =
        generateSequence(text) { it.replace(PARENS, "") }
            .zipWithNext()
            .first { (before, after) -> before == after }
            .first

    /** [open] 处括号配对的下标（字符串已在 bare 里抹掉）；不配对返回 null。 */
    private fun closing(
        bare: String,
        open: Int,
    ): Int? {
        var depth = 0
        for (j in open until bare.length) {
            depth += bracketDelta(bare[j])
            if (depth == 0) return j
        }
        return null
    }

    private fun initSyncProblems(
        lexed: Lexed,
        call: IntRange,
    ): List<String> {
        val bare = lexed.bare
        val fn = enclosingInitFun(lexed, call.first) ?: return listOf("AlibcTradeSDK.init( 要写在 override fun init( 的函数体里")
        val problems = mutableListOf<String>()
        if (fn.params != PORT_INIT_RESULTS) problems += "override fun init 的参数名要照 BaichuanSdkPort.init 写成 $PORT_INIT_RESULTS：${fn.params}"
        val branches = initBranches(bare, fn, call)
        if (branches == null) {
            problems += "认不出同步交回的写法：要写成 val t = runCatching { AlibcTradeSDK.init(…) }.exceptionOrNull() 紧跟 if (t == null) { … } else { … }"
        } else {
            problems += branchProblems(bare, branches.succeeded, PORT_INIT_RESULTS[0], "没抛异常的分支")
            problems += branchProblems(bare, branches.threw, PORT_INIT_RESULTS[1], "抛了异常的分支")
        }
        val handled = listOfNotNull(call, branches?.succeeded, branches?.threw)
        resultNamesIn(bare, fn.body).filter { at -> handled.none { at in it } }.forEach {
            problems += "第 ${lineOf(bare, it)} 行：init 函数体里 onSuccess / onFailure 只许在两个分支末尾各交回一次，不得转存、另外交回"
        }
        return problems
    }

    /** 包住 [at] 的那个 `override fun init(`：参数名取自 code（实参切分照 [callArguments]），函数体按 bare 配对。 */
    private fun enclosingInitFun(
        lexed: Lexed,
        at: Int,
    ): InitFun? {
        val bare = lexed.bare
        val head = INIT_FUN.findAll(bare).lastOrNull { it.range.first < at }
        val paramsClose = head?.let { closing(bare, it.range.last) }
        val bodyOpen = paramsClose?.let { c -> BODY_OPEN.find(bare.substring(c + 1))?.let { c + 1 + it.range.last } }
        return bodyOpen?.let { open ->
            closing(bare, open)?.takeIf { at in open..it }?.let { close ->
                InitFun(paramNames(lexed, checkNotNull(head).range.last), open..close)
            }
        }
    }

    /** [open] 处左括号里的形参名（冒号前最后一个词，去掉 vararg 一类修饰）。 */
    private fun paramNames(
        lexed: Lexed,
        open: Int,
    ): List<String> = callArguments(lexed, open).orEmpty().map { it.substringBefore(':').trim().substringAfterLast(' ') }

    /** BaichuanSdkPort 接口里 `fun init(` 的形参名（e04 用真实接口源码核对 [PORT_INIT_RESULTS]）。 */
    fun portInitParams(text: String): List<String> {
        val lexed = lex(text)
        return PORT_INIT_FUN.find(lexed.bare)?.let { paramNames(lexed, it.range.last) }.orEmpty()
    }

    /** 认 `val t = runCatching { <init 调用> }.exceptionOrNull()` + `if (t ==/!= null) { … } else { … }`；认不出返回 null。 */
    private fun initBranches(
        bare: String,
        fn: InitFun,
        call: IntRange,
    ): InitBranches? {
        val guard = GUARD_HEAD.find(bare.substring(fn.body.first + 1, call.first))?.groupValues?.get(1)
        return blockAfter(bare, call.last + 1, GUARD_TAIL)
            ?.takeIf { (m, _) -> guard != null && m.groupValues[1] == guard }
            ?.let { (m, first) ->
                blockAfter(bare, first.last + 1, ELSE_OPEN)?.let { (_, second) ->
                    if (m.groupValues[2] == "==") InitBranches(first, second) else InitBranches(second, first)
                }
            }
    }

    /** 从 [from] 起紧接着是 [head]（以左花括号结尾）：返回匹配和这对花括号的下标范围。 */
    private fun blockAfter(
        bare: String,
        from: Int,
        head: Regex,
    ): Pair<MatchResult, IntRange>? =
        head.find(bare.substring(from))?.let { m ->
            val open = from + m.range.last
            closing(bare, open)?.let { m to open..it }
        }

    /** 一个分支：onSuccess / onFailure 只出现一处，就是 [name]，并且是这个分支的最后一句；分支里没有 return。 */
    private fun branchProblems(
        bare: String,
        block: IntRange,
        name: String,
        what: String,
    ): List<String> {
        val inner = bare.substring(block.first + 1, block.last)
        val names = resultNamesIn(bare, block.first + 1 until block.last)
        val last = names.singleOrNull()
        val ok = last != null && bare.startsWith(name, last) && lastStatementCall(bare, block, last, name.length)
        return listOfNotNull(
            "${what}要以 $name(…) 作最后一句同步交回（分支里 onSuccess / onFailure 只许这一处）".takeUnless { ok },
            "${what}里不得 return（交回会被跳过）".takeIf { RETURN.containsMatchIn(inner) },
        )
    }

    /** [at] 处的名字是一句直接调用：不在嵌套括号 / lambda 里，前面不挂控制语句、不接运算符，调用的右括号之后到分支结束只有空白。 */
    private fun lastStatementCall(
        bare: String,
        block: IntRange,
        at: Int,
        length: Int,
    ): Boolean {
        val before = bare.substring(block.first + 1, at)
        val prev = before.trimEnd().lastOrNull()
        val prevOk = prev == null || prev in STATEMENT_TAIL || IDENT_CHAR.matches(prev.toString())
        val startsStatement = prevOk && !DANGLING.containsMatchIn(before)
        val paren = at + length + bare.substring(at + length).let { it.length - it.trimStart().length }
        val close = if (bare.getOrNull(paren) == '(') closing(bare, paren) else null
        val endsBlock = close != null && bare.substring(close + 1, block.last).isBlank()
        return startsStatement && endsBlock && before.sumOf(::bracketDelta) == 0
    }

    private fun importRules(
        path: String,
        code: String,
        out: MutableList<String>,
    ) {
        for (imp in imports(code)) {
            val exact = imp.path in ALLOWED_SDK_CLASSES || (!imp.path.endsWith("*") && appPackage(imp.path))
            val starOfApp = imp.path.endsWith(".*") && appPackage(imp.path.removeSuffix(".*"))
            val ok = imp.alias == null && imp.path.isNotEmpty() && (exact || starOfApp)
            if (!ok) {
                val shown = imp.path.ifEmpty { "（看不懂的 import）" } + imp.alias?.let { " as $it" }.orEmpty()
                out += "$path:${imp.line}: [import] 不在允许清单：$shown"
            }
        }
    }

    /** fq / sdk-root / member：不看 import 与 package 行（import 由 [importRules] 管）；字符串照看（拦反射）。 */
    private fun referenceRules(
        path: String,
        code: String,
        out: MutableList<String>,
    ) {
        val text = body(code)
        for (m in FQ_CLASS.findAll(text)) {
            val pkg = m.groupValues[1].replace('/', '.')
            val fqn = pkg + "." + m.groupValues[2]
            if (fqn !in ALLOWED_SDK_CLASSES && !appPackage(pkg)) out += "$path:${lineOf(text, m.range.first)}: [fq] 全限定名不在允许清单：$fqn"
        }
        for (m in SDK_ROOT.findAll(text)) {
            val chain =
                CHAIN
                    .find(text, m.range.first)
                    ?.value
                    .orEmpty()
                    .replace('/', '.')
                    .trimEnd('.')
            if (!allowedChain(chain)) out += "$path:${lineOf(text, m.range.first)}: [sdk-root] 百川包名只许作为允许类的全限定名出现：$chain"
        }
        memberUses(code).filterValues { !it }.keys.forEach { out += "$path: [member] 不在允许符号里的用法：$it" }
    }

    /** deny：上面的入口逐个点名，import 行也看。 */
    private fun denyRules(
        path: String,
        code: String,
        out: MutableList<String>,
    ) {
        val patterns =
            DENIED_NAMES.map { it to Regex("""(?<![$IDENT])$it(?![$IDENT])""") } +
                DENIED_NAMESPACES.map { it to Regex("""(?<![$IDENT])${dotOrSlash(it)}""") }
        for ((name, pattern) in patterns) {
            pattern.findAll(code).forEach { out += "$path:${lineOf(code, it.range.first)}: [deny:$name] 会进容器的入口" }
        }
    }

    /** baichuanSdk 之外的产品源码集：不去注释，按原文找（二进制按 ISO-8859-1 读）。 */
    fun outsideViolations(
        path: String,
        text: String,
    ): List<String> =
        OUTSIDE_PATTERNS.flatMap { pattern ->
            pattern.findAll(text).map { "$path:${lineOf(text, it.range.first)}: [outside] ${it.value}" }.toList()
        }

    /**
     * 只为去注释的 Kotlin 词法：行注释、可嵌套的块注释、普通 / 原始字符串（含模板，模板里是代码）、字符字面量、反引号。
     * 没闭合的字符串 / 模板 / 块注释 / 字符字面量记进 problems。
     */
    private class CommentLexer(
        private val s: String,
    ) {
        private val code = StringBuilder(s.length)
        private val bare = StringBuilder(s.length)
        private val problems = mutableListOf<String>()
        private var i = 0

        fun run(): Lexed {
            codeUntil(insideTemplate = false)
            return Lexed(code.toString(), bare.toString(), problems)
        }

        private fun more() = i < s.length

        private fun at(token: String) = s.startsWith(token, i)

        private fun unclosed(
            what: String,
            start: Int,
        ) = "第 ${s.substring(0, start).count { it == '\n' } + 1} 行起的${what}没有闭合"

        private fun put(
            c: Char,
            d: Char,
        ) {
            code.append(c)
            bare.append(d)
            i++
        }

        private fun keep() = put(s[i], s[i])

        private fun blank() = (if (s[i] == '\n') '\n' else ' ').let { put(it, it) }

        private fun literal() = put(s[i], if (s[i] == '\n') '\n' else ' ')

        private fun templateEnd(
            insideTemplate: Boolean,
            depth: Int,
        ) = insideTemplate && depth == 0 && s[i] == '}'

        /** 代码；在模板里时停在配对的右花括号上（不吃掉它）。 */
        private fun codeUntil(insideTemplate: Boolean) {
            val start = i
            var depth = 0
            while (more() && !templateEnd(insideTemplate, depth)) depth += codeToken()
            if (insideTemplate && !more()) problems += unclosed("字符串模板", start)
        }

        /** 读一个代码单元，返回它对花括号深度的影响。 */
        private fun codeToken(): Int {
            var delta = 0
            when {
                at("//") -> {
                    while (more() && s[i] != '\n') blank()
                }

                at("/*") -> {
                    blockComment()
                }

                at("\"\"\"") -> {
                    rawString()
                }

                s[i] == '"' -> {
                    plainString()
                }

                s[i] == '\'' -> {
                    charLiteral()
                }

                s[i] == '`' -> {
                    put(' ', ' ')
                }

                else -> {
                    delta =
                        if (s[i] == '{') {
                            1
                        } else if (s[i] == '}') {
                            -1
                        } else {
                            0
                        }
                    keep()
                }
            }
            return delta
        }

        private fun blockComment() {
            val start = i
            var depth = 0
            do {
                val step =
                    if (at("/*")) {
                        1
                    } else if (at("*/")) {
                        -1
                    } else {
                        0
                    }
                depth += step
                repeat(if (step == 0) 1 else 2) { blank() }
            } while (depth > 0 && more())
            if (depth > 0) problems += unclosed("块注释", start)
        }

        private fun template() {
            repeat(2) { keep() }
            codeUntil(insideTemplate = true)
            if (more()) keep()
        }

        private fun plainString() {
            val start = i
            keep()
            while (more() && s[i] != '"' && s[i] != '\n') {
                when {
                    s[i] == '\\' -> repeat(if (i + 1 < s.length && s[i + 1] != '\n') 2 else 1) { literal() }
                    at("\${") -> template()
                    else -> literal()
                }
            }
            if (more() && s[i] == '"') keep() else problems += unclosed("字符串", start)
        }

        private fun rawString() {
            val start = i
            repeat(RAW_QUOTES) { keep() }
            while (more() && !(at("\"\"\"") && !at("\"\"\"\""))) {
                if (at("\${")) template() else literal()
            }
            if (more()) repeat(RAW_QUOTES) { keep() } else problems += unclosed("原始字符串", start)
        }

        private fun charLiteral() {
            val start = i
            keep()
            while (more() && s[i] != '\'' && s[i] != '\n') {
                repeat(if (s[i] == '\\' && i + 1 < s.length) 2 else 1) { literal() }
            }
            if (more() && s[i] == '\'') keep() else problems += unclosed("字符字面量", start)
        }

        private companion object {
            const val RAW_QUOTES = 3
        }
    }
}
