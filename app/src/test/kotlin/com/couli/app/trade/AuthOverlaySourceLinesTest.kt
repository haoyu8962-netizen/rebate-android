package com.couli.app.trade

import com.couli.core.tradejump.BaichuanSdkPort
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 评审 r4（R4-1–R4-3）：`app/src/baichuanSdk` 的整段钉，连**有含义的换行**一起核。AuthOverlayTimelineTest / AuthOverlaySourcePinTest
 * 的整段钉去掉全部空白，看不见 `return⏎revoked(pending)`、`done⏎(false)`（拆开后含义变了），也看不见 `?: return⏎when` 被并成一行。
 * [normalize] 把语句之间的换行（与分号）换成 [SEP]；排版上的换行（圆括号 / 方括号里，逗号、左括号、`=`、`->`、`:`、`?:`、`&&`、`||` 之后，
 * 右括号、`.`、`?.`、`?:`、`&&`、`||`、`=`、`:`、`else` 之前）和尾逗号都不算，所以格式化换行不会误红（n02 拿真实源码改排版核过）。
 * - n01–n02：[normalize] 自己；
 * - l01–l03：中转页、SDK 绑定的 import 与全部被钉的方法（含 showDialog）；
 * - v01（R4-1）：VariantBaichuan.kt 整个文件（SdkBaichuanAdapter 的实参、activity.listen、返回的就是它），任何一处套一层都对不上；
 * - v02：AppModule 把 variantBaichuanAdapter(…) 的结果直接交给 AppTrade；v03：产品源码里 BaichuanSdkPort 只有 AlibcSdkPort 一个实现、没有委托包装；
 * - c01（R4-3）：绑定层五个码与 CODE_NOT_LAUNCHED、CODE_NOT_PERMITTED 两两不同。
 */
class AuthOverlaySourceLinesTest {
    private val trampoline = normalize(read("$SDK_DIR/BaichuanAuthActivity.kt"))
    private val port = normalize(read("$SDK_DIR/AlibcSdkPort.kt"))

    // ---------------------------------------------------------------- 归一化自己

    @Test
    fun n01_meaningfulNewlinesAreKeptAndFormattingOnesAreNot() {
        val same =
            listOf(
                "f(\n    a,\n    b,\n)" to "f(a, b)",
                "x\n    .y()\n    ?.z()" to "x.y()?.z()",
                "val a =\n    b" to "val a = b",
                "fun f(): T =\n    g" to "fun f(): T = g",
                "a &&\n    b" to "a && b",
                "a\n    ?: return" to "a ?: return",
                "f { x ->\n    g(x)\n}" to "f { x -> g(x) }",
                "a // 注释\nb" to "a\n\n\nb",
                "a;\nb" to "a\nb",
            )
        for ((left, right) in same) assertEquals("只差排版：$left", normalize(right), normalize(left))
        val different =
            listOf(
                "return\nrevoked(pending)" to "return revoked(pending)",
                "return /*\n*/ revoked(pending)" to "return revoked(pending)",
                "return; revoked(pending)" to "return revoked(pending)",
                "done\n(false)" to "done(false)",
                "done // 注释\n(false)" to "done(false)",
                "{ return\nrevoked(pending) }" to "{ return revoked(pending) }",
                "f(g { done\n(false) })" to "f(g { done(false) })",
                "val p = r ?: return\nwhen (x) {}" to "val p = r ?: return when (x) {}",
                "a\n-b" to "a - b",
                "a\n[0]" to "a[0]",
            )
        for ((left, right) in different) assertNotEquals("含义不同：$left", normalize(right), normalize(left))
    }

    @Test
    fun n02_reformattingTheRealSourcesDoesNotChangeTheResult() {
        for (file in listOf("$SDK_DIR/BaichuanAuthActivity.kt", "$SDK_DIR/AlibcSdkPort.kt", "$SDK_DIR/VariantBaichuan.kt")) {
            val code = BaichuanSdkEntryScan.lex(read(file)).code
            val expected = normalize(code)
            assertEquals("$file：括号里、逗号与左花括号之后都换行", expected, normalize(outsideStrings(code, ::spread)))
            assertEquals("$file：换行加倍、缩进变深", expected, normalize(outsideStrings(code) { it.replace("\n", "\n\n        ") }))
            assertEquals("$file：括号里的换行收成一行", expected, normalize(joinInsideParens(code)))
        }
    }

    // ---------------------------------------------------------------- 中转页、SDK 绑定

    @Test
    fun l01_theTrampolineLineByLine() {
        assertEquals("import（别名也会对不上）", TRAMPOLINE_IMPORTS, imports(trampoline))
        for ((head, expected) in TRAMPOLINE) assertEquals(head, expected, block(trampoline, head))
    }

    @Test
    fun l02_theSdkBindingLineByLine() {
        assertEquals("import（别名也会对不上）", PORT_IMPORTS, imports(port))
        for ((head, expected) in PORT) assertEquals(head, expected, block(port, head))
    }

    @Test
    fun l03_theExpressionBodiesOfTheSdkBinding() {
        for (text in PORT_EXPRESSIONS) assertEquals("$text 恰好一处", 1, port.windowed(text.length).count { it == text })
    }

    // ---------------------------------------------------------------- 装配（R4-1）

    @Test
    fun v01_theVariantWiresTheBareSdkPortAndReturnsTheBareAdapter() {
        assertEquals(VARIANT.joinToString(SEP), normalize(read("$SDK_DIR/VariantBaichuan.kt")).substringAfter(SEP))
    }

    @Test
    fun v02_appModuleHandsTheVariantAdapterStraightToAppTrade() {
        val module = normalize(read("app/src/main/kotlin/com/couli/app/AppModule.kt"))
        assertEquals("没有别名", 1, Regex("""import com\.couli\.app\.trade\.baichuan\.variantBaichuanAdapter$SEP""").findAll(module).count())
        assertEquals("整段实参、后面直接是下一个参数", 1, module.windowed(APP_MODULE_CALL.length).count { it == APP_MODULE_CALL })
        assertEquals("只有 import 与这一处", 2, Regex("variantBaichuanAdapter").findAll(module).count())
    }

    @Test
    fun v03_alibcSdkPortIsTheOnlyPortAndNothingDelegatesToOne() {
        val files =
            listOf("app/src/main", "app/src/staging", "app/src/release", "app/src/debug", "app/src/baichuanSdk", "core/tradejump/src/main")
                .flatMap { File(root(), it).walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
        assertTrue("扫描范围不能为空", files.size > MIN_FILES)
        val code = files.associate { it.relativeTo(root()).invariantSeparatorsPath to normalize(it.readText()) }
        val implementers = code.filterValues { Regex(""":[^={(]*\bBaichuanSdkPort\b\s*(?:by\b|\{)""").containsMatchIn(it) }.keys
        assertEquals("BaichuanSdkPort 的实现只有 SDK 绑定", setOf("$SDK_DIR/AlibcSdkPort.kt"), implementers)
        val delegating = code.filterValues { Regex("""\b(?:BaichuanSdkPort|BaichuanAdapter) by\b""").containsMatchIn(it) }.keys
        assertEquals("没有委托包装", emptySet<String>(), delegating)
        val alias = Regex("""\b(?:BaichuanSdkPort|BaichuanAdapter|SdkBaichuanAdapter) as\b""")
        assertEquals("没有改名导入", emptySet<String>(), code.filterValues { alias.containsMatchIn(it) }.keys)
    }

    // ---------------------------------------------------------------- 码（R4-3）

    @Test
    fun c01_everyBindingCodeIsDistinct() {
        val literal = Regex("""const val (CODE_\w+)=(-\d+)""").findAll(port).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        val own = setOf("CODE_EMPTY_TOKEN", "CODE_NOT_NUMERIC", "CODE_OVERLAY_FAILED", "CODE_INIT_THREW", "CODE_NOT_INSTALLED")
        assertEquals("绑定层的五个码", own, literal.keys)
        assertEquals("都写成字面量", literal.size, Regex("""const val CODE_""").findAll(port).count())
        val all =
            literal +
                mapOf(
                    "CODE_NOT_LAUNCHED" to BaichuanSdkPort.CODE_NOT_LAUNCHED,
                    "CODE_NOT_PERMITTED" to BaichuanSdkPort.CODE_NOT_PERMITTED,
                )
        assertEquals("两两不同：$all", all.size, all.values.toSet().size)
    }

    // ---------------------------------------------------------------- 工具

    private fun imports(code: String) = code.split(SEP).filter { it.startsWith("import ") }.map { it.removePrefix("import ") }

    /** [code] 里 [head]（以左括号结尾，恰好一处）到与它配对的右括号之间的内容。 */
    private fun block(
        code: String,
        head: String,
    ): String {
        assertEquals("$head 恰好一处", 1, code.windowed(head.length).count { it == head })
        val open = head.last()
        val close = if (open == '{') '}' else ')'
        val start = code.indexOf(head) + head.length
        var depth = 1
        var i = start
        while (depth > 0) {
            if (code[i] == open) depth++
            if (code[i] == close) depth--
            i++
        }
        return code.substring(start, i - 1)
    }

    private fun root(): File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
            .first { File(it, "contract.lock").isFile }

    private fun read(path: String): String = File(root(), path).readText()

    /** 去注释（注释里的换行保留），再逐个记号拼起来：字符串原样，两个标识符之间留一个空格，语句之间的换行 / 分号是 [SEP]，排版换行与尾逗号去掉。 */
    private fun normalize(text: String): String {
        val lexed = BaichuanSdkEntryScan.lex(text)
        assertEquals("没有看不懂的写法", emptyList<String>(), lexed.problems)
        val joiner = Joiner()
        TOKEN.findAll(lexed.code).forEach { joiner.add(it.value) }
        return joiner.toString()
    }

    /** [normalize] 的拼接：一次一个记号。 */
    private class Joiner {
        private val out = StringBuilder()
        private val brackets = ArrayDeque<String>()

        /** 上一个记号之后见过换行或分号。 */
        private var breaks = false

        fun add(token: String) {
            when {
                token.isBlank() -> breaks = breaks || token.contains('\n')
                token == ";" -> breaks = true
                else -> append(token)
            }
        }

        override fun toString(): String = out.toString()

        private fun append(token: String) {
            if (token in CLOSERS) close()
            out.append(separator(token)).append(token)
            if (token in OPENERS) brackets.addLast(token)
            breaks = false
        }

        /** 右括号：去掉尾逗号，退一层。 */
        private fun close() {
            if (out.endsWith(",")) out.setLength(out.length - 1)
            brackets.removeLastOrNull()
        }

        private fun separator(token: String): String {
            val previous = out.lastOrNull()
            return when {
                previous == null -> ""
                breaks && startsStatement(token) -> SEP
                identifier(previous) && identifier(token.first()) -> " "
                else -> ""
            }
        }

        /** 换行之后的 [token] 另起一句：不在圆括号 / 方括号里，前后都不是「接着写」的记号。 */
        private fun startsStatement(token: String): Boolean =
            !insideParens() && CONTINUES_AFTER.none(out::endsWith) && token !in CONTINUES_BEFORE

        private fun insideParens() = brackets.lastOrNull() == "(" || brackets.lastOrNull() == "["

        private fun identifier(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'
    }

    /** 圆括号内外、逗号与左花括号之后、成员点之前都换行（ktlint 换行的极端情况）。 */
    private fun spread(code: String) =
        code
            .replace("(", "(\n    ")
            .replace(")", "\n)")
            .replace(",", ",\n    ")
            .replace("{", "{\n    ")
            .replace(Regex("""\?\.|(?<!\?)\."""), "\n    $0")

    /** 只改字符串与字符字面量之外的部分。 */
    private fun outsideStrings(
        code: String,
        change: (String) -> String,
    ): String {
        val literals = LITERAL.findAll(code).map { it.value }.toList()
        return LITERAL.split(code).mapIndexed { i, part -> change(part) + literals.getOrElse(i) { "" } }.joinToString("")
    }

    private fun joinInsideParens(code: String): String {
        val stack = ArrayDeque<Char>()
        val out = StringBuilder()
        for (m in TOKEN.findAll(code)) {
            val c = m.value.first()
            if (m.value in OPENERS) stack.addLast(c)
            if (m.value in CLOSERS) stack.removeLastOrNull()
            out.append(if (m.value.isBlank() && stack.lastOrNull() == '(') " " else m.value)
        }
        return out.toString()
    }

    private companion object {
        const val SDK_DIR = "app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan"
        const val MIN_FILES = 50

        /** 语句边界。 */
        const val SEP = "¶"
        val LITERAL = Regex(""""(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])'""")
        val TOKEN = Regex(""""(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])'|\s+|[\p{L}\p{N}_$]+|->|\?:|\?\.|::|&&|\|\||==|!=|.""")
        val OPENERS = setOf("(", "[", "{")
        val CLOSERS = setOf(")", "]", "}")
        val CONTINUES_AFTER = listOf("(", "[", "{", ",", "=", "->", ":", "&&", "||", ".")
        val CONTINUES_BEFORE = setOf(")", "]", "}", ".", "?.", "?:", "&&", "||", "=", ":", "->", "else")

        fun lines(vararg statements: String) = statements.joinToString(SEP)

        val TRAMPOLINE_IMPORTS =
            listOf(
                "android.app.Activity",
                "android.content.Intent",
                "android.os.Bundle",
                "android.os.Handler",
                "android.os.Looper",
                "android.view.WindowManager",
                "androidx.activity.ComponentActivity",
                "androidx.activity.enableEdgeToEdge",
                "com.couli.app.trade.AuthOverlayHandoff",
                "com.couli.app.trade.AuthOverlayTimeline",
            )
        val TRAMPOLINE =
            mapOf(
                "internal class AuthOverlayRequest(" to
                    lines(
                        "val show:(Activity)->Unit,val permitted:()->Boolean,val onShowFailed:(Throwable)->Unit," +
                            "val onNotPermitted:()->Unit,val onNotLaunched:()->Unit,val onGone:()->Unit",
                    ),
                "override fun onCreate(savedInstanceState:Bundle?){" to
                    lines(
                        "theme.applyStyle(androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar,false)",
                        "super.onCreate(savedInstanceState)",
                        "window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)",
                        "enableEdgeToEdge()",
                        "taken=if(savedInstanceState==null)handoff.take(onWatchdog=::onWatchdog)else null",
                        "request=taken?.request",
                        "if(request==null)finish()",
                    ),
                "override fun onWindowFocusChanged(hasFocus:Boolean){" to
                    lines(
                        "super.onWindowFocusChanged(hasFocus)",
                        "val pending=request?:return",
                        "when(timeline.onFocus(hasFocus)){AuthOverlayTimeline.Step.SHOW->showOverlay(pending)",
                        "AuthOverlayTimeline.Step.FINISH->finish()else->Unit}",
                    ),
                "override fun onPause(){" to
                    lines(
                        "super.onPause()",
                        "if(isFinishing)taken?.overlayGone()",
                    ),
                "override fun onStop(){" to
                    lines(
                        "super.onStop()",
                        "val pending=request?:return",
                        "if(!isChangingConfigurations&&timeline.onStop()==AuthOverlayTimeline.Step.REVOKED)revoked(pending)",
                    ),
                "override fun onDestroy(){" to
                    lines(
                        "taken?.overlayGone()",
                        "taken?.release()",
                        "taken=null",
                        "request=null",
                        "super.onDestroy()",
                    ),
                "private fun showOverlay(pending:AuthOverlayRequest){" to
                    lines(
                        "if(timeline.beforeShow(pending.permitted())==AuthOverlayTimeline.Step.REVOKED)return revoked(pending)",
                        "runCatching{pending.show(this)}.onFailure{error->timeline.onShowFailed()",
                        "pending.onShowFailed(error)",
                        "finish()}",
                    ),
                "private fun revoked(pending:AuthOverlayRequest){" to
                    lines(
                        "pending.onNotPermitted()",
                        "taken?.overlayGone()",
                        "taken?.release()",
                        "finish()",
                    ),
                "private fun onWatchdog(){" to
                    lines(
                        "val pending=request?:return",
                        "if(timeline.onWatchdog()==AuthOverlayTimeline.Step.GIVE_UP){pending.onNotLaunched()",
                        "finish()}",
                    ),
                "private val handoff=AuthOverlayHandoff<AuthOverlayRequest>(" to
                    lines(
                        "postDelayed={delayMillis,action->val watchdog=Runnable{action()}",
                        "handler.postDelayed(watchdog,delayMillis)",
                        "val cancel:()->Unit={handler.removeCallbacks(watchdog)}",
                        "cancel},notLaunched={it.onNotLaunched()},gone={it.onGone()}",
                    ),
                "internal fun launch(host:Activity,request:AuthOverlayRequest){" to
                    lines(
                        "handoff.launch(request)",
                        "val intent=Intent(host,BaichuanAuthActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)",
                        "val started=runCatching{host.startActivity(intent)}",
                        "if(started.isFailure)handoff.abort(request)",
                        "started.getOrThrow()",
                    ),
            )
        val PORT_IMPORTS =
            listOf(
                "android.app.Activity",
                "android.app.Application",
                "com.alibaba.alibclogin.AlibcLogin",
                "com.alibaba.alibcprotocol.callback.AlibcLoginCallback",
                "com.alibaba.alibcprotocol.callback.AlibcTradeCallback",
                "com.alibaba.alibcprotocol.param.AlibcBizParams",
                "com.alibaba.alibcprotocol.param.AlibcDegradeType",
                "com.alibaba.alibcprotocol.param.AlibcShowParams",
                "com.alibaba.alibcprotocol.param.AlibcTaokeParams",
                "com.alibaba.alibcprotocol.param.OpenType",
                "com.baichuan.nb_trade.AlibcTrade",
                "com.baichuan.nb_trade.callback.AlibcTradeInitCallback",
                "com.baichuan.nb_trade.core.AlibcTradeSDK",
                "com.couli.app.R",
                "com.couli.core.tradejump.BaichuanOpenTarget",
                "com.couli.core.tradejump.BaichuanSdkPort",
                "com.randy.alibcextend.auth.AuthCallback",
                "com.randy.alibcextend.auth.TopAuth",
            )
        const val SHOW_AUTH_HEAD =
            "override fun showAuth(activity:Any,appKey:String,permitted:()->Boolean," +
                "onSuccess:(token:String,expire:String?)->Unit,onError:(code:Int,msg:String?)->Unit){"
        const val CALLBACK_HEAD =
            "private fun authCallback(trampoline:Activity,succeeded:(token:String,expire:String?)->Unit," +
                "failed:(code:Int,msg:String?)->Unit):AuthCallback=object:AuthCallback{"
        const val OPEN_HEAD =
            "override fun open(activity:Any,target:BaichuanOpenTarget,onSuccess:(code:Int)->Unit,onFailure:(code:Int)->Unit){"
        val PORT =
            mapOf(
                OPEN_HEAD to
                    lines(
                        "val host=activity as?Activity?:return onFailure(BaichuanSdkPort.CODE_NOT_LAUNCHED)",
                        "if(application.packageManager.getLaunchIntentForPackage(TAOBAO_PACKAGE)==null)" +
                            "return onFailure(CODE_NOT_INSTALLED)",
                        "val succeeded=onSuccess",
                        "val failed=onFailure",
                        "val callback=object:AlibcTradeCallback{override fun onSuccess(code:Int,data:Any?)=succeeded(code)",
                        "override fun onFailure(code:Int,msg:String?)=failed(code)}",
                        "val show=AlibcShowParams().apply{openType=OpenType.Native",
                        "degradeType=AlibcDegradeType.NONE}",
                        "when(target){is BaichuanOpenTarget.Url->{AlibcTrade.openByUrl(host,target.url,show,null,hashMapOf(),callback)}",
                        "is BaichuanOpenTarget.Detail->{val item=AlibcBizParams().apply{id=target.itemId}",
                        "val taoke=AlibcTaokeParams(target.pid).apply{relationId=target.relationId}",
                        "AlibcTrade.openByCode(host,DETAIL_SUITE,item,show,taoke,hashMapOf(),callback)}}",
                    ),
                SHOW_AUTH_HEAD to
                    lines(
                        "val host=activity as?Activity",
                        "if(host==null){diagnostics(\"auth not an activity: not launched\")",
                        "onError(BaichuanSdkPort.CODE_NOT_LAUNCHED,null)",
                        "return}",
                        "BaichuanAuthActivity.launch(host,AuthOverlayRequest(show={trampoline->showDialog(trampoline,appKey," +
                            "authCallback(trampoline,onSuccess,onError))},permitted=permitted,onShowFailed={error->diagnostics(" +
                            "\"auth overlay threw=\${error.javaClass.simpleName}\")",
                        "onError(CODE_OVERLAY_FAILED,null)},onNotPermitted={diagnostics(\"auth overlay not shown: permit revoked\")",
                        "onError(BaichuanSdkPort.CODE_NOT_PERMITTED,null)},onNotLaunched={diagnostics(" +
                            "\"auth overlay watchdog: not shown, not launched\")",
                        "onError(BaichuanSdkPort.CODE_NOT_LAUNCHED,null)},onGone=onOverlayGone))",
                    ),
                "private fun showDialog(trampoline:Activity,appKey:String,callback:AuthCallback){" to
                    lines(
                        "TopAuth.showAuthDialog(trampoline,R.mipmap.ic_launcher,AUTH_APP_NAME,appKey,callback)",
                    ),
                CALLBACK_HEAD to
                    lines(
                        "override fun onSuccess(accessToken:String?,expireTime:String?){trampoline.finishOnMain()",
                        "if(accessToken.isNullOrEmpty())failed(CODE_EMPTY_TOKEN,null)else succeeded(accessToken,expireTime)}",
                        "override fun onError(code:String?,msg:String?){trampoline.finishOnMain()",
                        "val numeric=code?.trim()?.toIntOrNull()",
                        "if(numeric==null)diagnostics(\"auth onError raw_code=\${safeCode(code)}\")",
                        "failed(numeric?:CODE_NOT_NUMERIC,msg)}",
                    ),
                "override fun logout(onDone:(succeeded:Boolean)->Unit){" to
                    lines(
                        "val done=onDone",
                        "AlibcLogin.getInstance().logout(object:AlibcLoginCallback{override fun onSuccess(first:String?," +
                            "second:String?)=done(true)",
                        "override fun onFailure(code:Int,msg:String?){diagnostics(\"logout failure code=\$code\")",
                        "done(false)}})",
                    ),
            )
        val PORT_EXPRESSIONS =
            listOf(
                "override fun showAuth(activity:Any,appKey:String,onSuccess:(token:String,expire:String?)->Unit," +
                    "onError:(code:Int,msg:String?)->Unit)=showAuth(activity,appKey,permitted={true},onSuccess=onSuccess," +
                    "onError=onError)¶",
                "private fun Activity.finishOnMain()=runOnUiThread{if(!isFinishing)finish()}¶",
            )
        val VARIANT =
            listOf(
                "import android.app.Application",
                "import android.content.Context",
                "import android.util.Log",
                "import com.couli.app.trade.AuthActivityHolder",
                "import com.couli.core.tradejump.BaichuanAdapter",
                "import com.couli.core.tradejump.SdkBaichuanAdapter",
                "internal fun variantBaichuanAdapter(context:Context,activity:AuthActivityHolder,currentUserId:()" +
                    "->String?,onInitFailed:()->Unit):BaichuanAdapter{val diagnostics:(String)->Unit={line->Log.i(TAG," +
                    "line)}",
                "val adapter=SdkBaichuanAdapter(port=AlibcSdkPort(context.applicationContext as Application," +
                    "diagnostics,onOverlayGone=activity::overlayGone),activity=activity::current," +
                    "currentUserId=currentUserId,onInitFailed=onInitFailed,diagnostics=diagnostics)",
                "activity.listen(onOverlayGone=adapter::onOverlayGone,onPaused=adapter::onActivityPaused," +
                    "onResumed=adapter::onActivityResumed)",
                "return adapter}",
                "private const val TAG=\"TBAPPAUTH\"",
            )
        const val APP_MODULE_CALL =
            "baichuan=variantBaichuanAdapter(context,activity=authActivity," +
                "currentUserId={client.activeUserId()},onInitFailed={built?.onUnionSdkInitFailed()}),webCode="
    }
}
