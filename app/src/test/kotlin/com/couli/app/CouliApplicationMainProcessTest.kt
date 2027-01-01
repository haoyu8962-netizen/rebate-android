package com.couli.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 计划 §4.5、§7 第 5 行、R10：非主进程不跑 AppStartup（百川 SDK 的 `:channel`、`:wml1` 等子进程里不重复做设备注册与联盟初始化）。
 * - [isMainProcess]：进程名等于包名才是主进程；带 `:` 的子进程、别的进程名都不是；读不出进程名按主进程（保持现状）；
 * - CouliApplication.onCreate：先 super.onCreate()，再按 [isMainProcess] 判断，判断在 startup.onApplicationCreate() 之前，且这一调用只有一处。
 * CouliApplication 是 @HiltAndroidApp，单测起不了它的 onCreate，接线按源码核对（同 WebCodeAssemblySourceTest 的做法）。
 */
class CouliApplicationMainProcessTest {
    @Test
    fun p01_onlyTheProcessNamedLikeThePackageIsMain() {
        assertTrue("主进程", isMainProcess(PACKAGE, PACKAGE))
        for (name in listOf("$PACKAGE:channel", "$PACKAGE:wml1", "$PACKAGE:sandboxed_process0", "$PACKAGE:gpu_process")) {
            assertEquals("子进程 $name 不跑启动", false, isMainProcess(name, PACKAGE))
        }
        assertEquals("别的进程名不是主进程", false, isMainProcess("com.couli.app.other", PACKAGE))
        assertEquals("空进程名不是主进程", false, isMainProcess("", PACKAGE))
    }

    @Test
    fun p02_anUnknownProcessNameKeepsTheCurrentBehaviour() {
        assertTrue("读不出进程名：按主进程（不让主进程启动不了）", isMainProcess(null, PACKAGE))
    }

    @Test
    fun p03_onCreateRunsTheStartupOnlyBehindTheMainProcessCheck() {
        val code = code(File(root(), APPLICATION).readText())
        val marker = "overridefunonCreate(){"
        assertTrue("CouliApplication 有 onCreate", code.contains(marker))
        // onCreate 是类里最后一个成员：从它开始到文件末尾
        val onCreate = code.substringAfter(marker)
        assertTrue("先 super.onCreate()：$onCreate", onCreate.startsWith("super.onCreate()"))
        val check = onCreate.indexOf("isMainProcess(")
        val startup = onCreate.indexOf("startup.onApplicationCreate()")
        assertTrue("onCreate 里要按 isMainProcess 判断：$onCreate", check >= 0)
        assertTrue("判断在 startup.onApplicationCreate() 之前：$onCreate", startup > check)
        assertEquals("启动调用只有一处", 1, Regex("""startup\.onApplicationCreate\(\)""").findAll(code).count())
        assertEquals("包名取自 Application（不写死）", true, onCreate.contains("packageName"))
    }

    /**
     * D10-3889 F8：p03 只核「出现 isMainProcess(、在启动调用之前」，条件写反（`if (isMainProcess(…)) return`）或丢了 return 都照样绿。这里钉死：
     * - onCreate 的函数体恰好是 `super.onCreate()` → `if (!isMainProcess(currentProcessName(), packageName)) return` → 取启动流程 → 调启动；
     * - 启动流程以 Provider 注入、`.get()` 在判断之后，并且所有 @Inject 字段都是 Provider / dagger.Lazy：子进程里 super.onCreate() 的注入
     *   什么都不构造（不建环境闸门、配置、隐私、更新、Tracker 那张依赖图）。
     */
    @Test
    fun p04_theMainProcessCheckHasExactlyTheGuardShapeAndNothingIsBuiltInSubprocesses() {
        val code = code(File(root(), APPLICATION).readText())
        assertEquals("onCreate 的形状（onCreate 是类里最后一个成员）", ON_CREATE + "}}", code.substringAfter("overridefunonCreate(){", ""))
        assertTrue("启动流程以 Provider 注入", code.contains("@InjectlateinitvarappStartup:Provider<AppStartup>"))
        val injected = INJECTED.findAll(code).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertTrue("应找到注入字段：$code", injected.size >= 2)
        for ((name, type) in injected) {
            assertTrue("注入字段 $name 要是 Provider / Lazy（子进程不构造）：$type", type == "Provider" || type == "Lazy")
        }
    }

    private fun root(): File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
            .first { File(it, "contract.lock").isFile }

    /** 去掉块注释、行注释与全部空白。 */
    private fun code(text: String) =
        text
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""//[^\n]*"""), "")
            .replace(Regex("""\s+"""), "")

    private companion object {
        const val PACKAGE = "com.couli.app"
        const val APPLICATION = "app/src/main/kotlin/com/couli/app/CouliApplication.kt"
        const val ON_CREATE =
            "super.onCreate()if(!isMainProcess(currentProcessName(),packageName))return" +
                "valstartup=appStartup.get()startup.onApplicationCreate()"

        /** 去空白之后的 `@Inject lateinit var <名>: <类型头>`（类型头到 `<` 或下一个非标识符字符为止）。 */
        val INJECTED = Regex("""@Injectlateinitvar(\w+):(?:dagger\.)?(\w+)""")
    }
}
