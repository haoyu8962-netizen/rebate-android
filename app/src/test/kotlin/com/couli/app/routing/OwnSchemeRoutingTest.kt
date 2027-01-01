package com.couli.app.routing

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.router.GuardDecision
import com.couli.core.router.GuardKind
import com.couli.core.router.GuardReason
import com.couli.core.router.PrivacyState
import com.couli.core.router.RouteNavigator
import com.couli.core.router.RouteRequest
import com.couli.core.router.SessionState
import com.couli.core.router.SharedPreferencesPendingBackend
import com.couli.core.router.UpdateCheck
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 自有 scheme 的路由链接 `couli://r/<路由>`（03 §4.4「深链」的兜底写法）：用构建自带的深链配置，经真实 AppRouting、守卫。
 * - 只能打开入口矩阵（BR-ID-10 细则「路由入口矩阵」）声明了深链入口的页面；提现、授权管理等一律不打开，不登记待办，登录与实名都齐了也一样；
 * - 授权回跳 `couli://auth/…` 不是路由链接，不在这里打开任何页面；
 * - 隐私没有结论、基本模式、需要强更、版本没查清时按现有守卫。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@Suppress("TooManyFunctions")
class OwnSchemeRoutingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val navigator = Recorder()

    private class Recorder : RouteNavigator {
        val opened = mutableListOf<Pair<String, JsonObject>>()
        val upgrades = mutableListOf<String>()
        val consents = mutableListOf<String>()
        val names: List<String> get() = opened.map { it.first }

        override fun open(
            route: String,
            params: JsonObject,
            readonly: Boolean,
        ) {
            opened += route to params
        }

        override fun showUpgradePrompt(request: RouteRequest) {
            upgrades += request.route
        }

        override fun requestConsent(request: RouteRequest) {
            consents += request.route
        }

        override fun blocked(
            request: RouteRequest,
            decision: GuardDecision,
        ) = Unit
    }

    @Before
    fun clearPending() {
        SharedPreferencesPendingBackend(context).delete()
    }

    /** 已登录、已绑手机、已实名：挡下来的原因只能是入口，不是缺前置。 */
    private fun routing(
        privacy: PrivacyState = PrivacyState.CONSENTED,
        update: UpdateCheck = UpdateCheck.OK,
    ): AppRouting {
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        return AppRouting(context, environment, initialPrivacy = privacy, initialUpdate = update).also {
            it.realnameSource = { true }
            it.updateSession(SessionState.PHONE_BOUND, resumePending = false)
            it.attach(navigator)
            idle()
        }
    }

    private fun AppRouting.link(
        rest: String,
        coldStart: Boolean = false,
    ) {
        onLaunchIntent("couli://$rest", coldStart)
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun stored(): String? = SharedPreferencesPendingBackend(context).read()

    // ---------------------------------------------------------------- 允许从外部进的

    @Test
    fun pagesAllowedFromOutsideOpen() {
        val routing = routing()
        ALLOWED.forEach { (route, query) ->
            navigator.opened.clear()
            routing.link("r/$route$query")
            assertEquals("couli://r/$route 打开对应页面", listOf(route), navigator.names)
        }
    }

    /** 冷启动带进来的同样打开。 */
    @Test
    fun aColdStartLinkOpensToo() {
        routing().link("r/Help", coldStart = true)
        assertEquals(listOf("Help"), navigator.names)
    }

    /** 参数照路由的约定带过去，百分号编码还原。 */
    @Test
    fun parametersArriveDecoded() {
        routing().link("r/Search?q=%E7%BA%B8%E5%B7%BE")
        assertEquals(listOf("Search"), navigator.names)
        assertEquals(
            "纸巾",
            navigator.opened
                .single()
                .second
                .getValue("q")
                .jsonPrimitive.content,
        )
    }

    /** scheme 不分大小写（RFC 3986 §3.1）。 */
    @Test
    fun theSchemeIsCaseInsensitive() {
        val routing = routing()
        routing.onLaunchIntent("COULI://r/Help", coldStart = false)
        idle()
        assertEquals(listOf("Help"), navigator.names)
    }

    /** 邀请链接不是页面：只把邀请码交出去，不打开页面。 */
    @Test
    fun anInviteLinkOnlyHandsOverTheCode() {
        val routing = routing()
        val codes = mutableListOf<String>()
        routing.inviteLink = { codes += it }
        routing.link("r/InviteLink?code=K7M2QX")
        assertEquals(listOf("K7M2QX"), codes)
        assertTrue("不打开页面", navigator.opened.isEmpty())
    }

    /** 第三方页：网址在放行名单里才开，名单空着就不开。 */
    @Test
    fun anExternalPageNeedsAnAllowedHost() {
        val routing = routing()
        val link = "r/ExternalPage?url=https%3A%2F%2Fpartner.example.test%2Fa"
        routing.link(link)
        assertTrue("不在名单：不打开", navigator.opened.isEmpty())
        assertEquals(
            GuardReason.TARGET_NOT_ALLOWED,
            routing.router.lastOutcome.value
                ?.decision
                ?.reason,
        )
        routing.webTargets = { WebTargets(externalHosts = listOf("partner.example.test")) }
        routing.link(link)
        assertEquals("在名单：打开", listOf("ExternalPage"), navigator.names)
    }

    // ---------------------------------------------------------------- 不允许从外部进的

    /** 资金、授权、身份与其余只在 App 内进入的页面：前置都齐了也不打开，停在原处，不登记待办。 */
    @Test
    fun pagesNotAllowedFromOutsideStayClosed() {
        val routing = routing()
        BLOCKED.forEach { (route, query) ->
            routing.link("r/$route$query")
            assertEquals("$route 不打开任何页面", emptyList<String>(), navigator.names)
            val outcome = routing.router.lastOutcome.value
            assertEquals("$route 走到守卫", route, outcome?.request?.route)
            assertEquals("$route 被挡下", GuardKind.REJECT, outcome?.decision?.kind)
            assertEquals("$route 因入口不允许", GuardReason.ENTRY_NOT_ALLOWED, outcome?.decision?.reason)
            assertNull("$route 不登记待办", stored())
        }
    }

    /** 没登录时同样直接挡下，不把人带去登录页。 */
    @Test
    fun aGuestIsNotSentToLoginByABlockedLink() {
        val routing = routing()
        routing.updateSession(SessionState.GUEST, resumePending = false)
        listOf("Withdraw", "AuthManage", "Wallet", "RealName", "PayoutAccount").forEach { route ->
            routing.link("r/$route")
            assertEquals("$route 不跳登录、不打开", emptyList<String>(), navigator.names)
            assertEquals(
                GuardReason.ENTRY_NOT_ALLOWED,
                routing.router.lastOutcome.value
                    ?.decision
                    ?.reason,
            )
            assertNull(stored())
        }
    }

    /** 本端还没有的页面、不认识的路由名：给升级提示，不打开。 */
    @Test
    fun pagesThisVersionDoesNotHaveAskForAnUpgrade() {
        val routing = routing()
        listOf("LinkLanding?link_id=1", "HotRankList", "APageNobodyKnows").forEach { link ->
            navigator.upgrades.clear()
            routing.link("r/$link")
            assertEquals(link, listOf(link.substringBefore('?')), navigator.upgrades)
            assertTrue("$link 不打开", navigator.opened.isEmpty())
        }
    }

    /** 写法不对、带了没约定的参数：不当成路由链接。先用一条好的确认这条路是通的。 */
    @Test
    fun malformedLinksOpenNothing() {
        val routing = routing()
        routing.link("r/Help")
        assertEquals("先正：好的链接能开", listOf("Help"), navigator.names)
        navigator.opened.clear()
        listOf(
            "r",
            "r/",
            "r/Help/more",
            "r/Help#part",
            "r/Help?unknown=1",
            "r/ProductDetail",
            "r/Search?q=%ZZ",
            "r:443/Help",
            "user@r/Help",
            "x/Help",
            "Help",
        ).forEach { rest ->
            routing.link(rest)
            assertEquals("couli://$rest 不打开", emptyList<String>(), navigator.names)
            assertEquals("couli://$rest 不是路由链接", "parse_failed", routing.lastTrace.value?.reason)
        }
        listOf("coulix://r/Help", "http://r/Help", "https://r/Help").forEach { url ->
            routing.onLaunchIntent(url, coldStart = false)
            idle()
            assertEquals("$url 不打开", emptyList<String>(), navigator.names)
        }
    }

    /** 授权回跳交给收件箱（InboundSchemeActivityWiringTest），不当成路由链接。 */
    @Test
    fun theAuthCallbackIsNotARoute() {
        val routing = routing()
        routing.link("r/Help")
        assertEquals("先正：路由链接能开", listOf("Help"), navigator.names)
        navigator.opened.clear()
        listOf("auth/taobao?code=c-1&state=s-1", "auth/taobao?error=access_denied&state=s-1", "auth/r/Help").forEach { rest ->
            routing.link(rest)
            assertTrue("couli://$rest 不打开页面", navigator.opened.isEmpty())
            assertEquals("parse_failed", routing.lastTrace.value?.reason)
            assertNull(stored())
        }
    }

    // ---------------------------------------------------------------- 守卫照旧

    /** 隐私没有结论：冷启动的等着，同意之后才打开；运行中收到的丢掉。 */
    @Test
    fun withoutAPrivacyDecisionAColdLinkWaitsAndAHotOneIsDropped() {
        val routing = routing(privacy = PrivacyState.NOT_DECIDED)
        routing.link("r/Help", coldStart = true)
        routing.link("r/Rules", coldStart = false)
        assertTrue("没有结论前不打开", navigator.opened.isEmpty())
        routing.privacy.value = PrivacyState.CONSENTED
        idle()
        assertEquals("同意后只打开冷启动那一条", listOf("Help"), navigator.names)
    }

    /** 基本模式：只开可达的页面，其余丢掉，不弹隐私同意。 */
    @Test
    fun basicModeOpensOnlyWhatItCanReach() {
        val routing = routing(privacy = PrivacyState.BASIC_MODE)
        routing.link("r/Help")
        assertEquals(listOf("Help"), navigator.names)
        navigator.opened.clear()
        listOf("Rules", "Notice", "Withdraw", "AuthManage", "Settings").forEach { route ->
            routing.link("r/$route")
            assertTrue("$route 不打开", navigator.opened.isEmpty())
            assertTrue("$route 不弹隐私同意", navigator.consents.isEmpty())
            assertNull(stored())
        }
    }

    /** 低于最低版本：不打开目标页，停在强更页。 */
    @Test
    fun belowTheMinimumVersionTheTargetDoesNotOpen() {
        val routing = routing(update = UpdateCheck.BELOW_MIN)
        routing.link("r/Help", coldStart = true)
        assertEquals(
            GuardKind.FORCE_UPDATE,
            routing.router.lastOutcome.value
                ?.decision
                ?.kind,
        )
        assertFalse("目标页不打开", "Help" in navigator.names)
        routing.link("r/Rules", coldStart = false)
        assertFalse("运行中收到的也不打开", "Rules" in navigator.names)
    }

    /** 版本没查清：只开只读清单里的；提现仍不打开。 */
    @Test
    fun withTheVersionUnknownOnlyReadOnlyPagesOpen() {
        val routing = routing(update = UpdateCheck.UNKNOWN)
        routing.link("r/Help")
        assertEquals(listOf("Help"), navigator.names)
        navigator.opened.clear()
        listOf("Withdraw", "AuthManage", "Wallet", "ExternalPage?url=https%3A%2F%2Fpartner.example.test%2Fa").forEach { link ->
            routing.link("r/$link")
            assertTrue("$link 不打开", navigator.opened.isEmpty())
        }
    }

    // ---------------------------------------------------------------- 正式包

    /** 正式包的深链配置：scheme 取契约生成的清单（不手写第二份），https 主机还没验证，一个都不认。 */
    @Test
    fun theReleaseBuildRecognisesTheContractSchemesAndNoHosts() {
        val start = File(checkNotNull(System.getProperty("user.dir"))).canonicalFile
        val root = generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
        val source = File(root, RELEASE).readText()
        val config = source.substringAfter("fun variantDeepLinkConfig()", "").substringBefore("\n\n")
        assertTrue("先正：找到配置", "DeepLinkConfig(" in config)
        assertTrue("scheme 取契约生成的清单：$config", "InboundCallbacks.ANDROID_CUSTOM_SCHEMES" in config)
        assertTrue("不认任何 https 主机：$config", Regex("""hosts\s*=\s*emptyList\(\)""").containsMatchIn(config))
        assertFalse("不带调试 scheme", "couli-dev" in source)
    }

    private companion object {
        const val RELEASE = "app/src/release/kotlin/com/couli/app/VariantDeepLinks.kt"

        /** 入口矩阵里声明了深链入口、本端已有的页面。 */
        val ALLOWED =
            listOf(
                "Home" to "",
                "Search" to "?q=abc",
                "ProductDetail" to "?platform=taobao&product_key=p-1",
                "Rules" to "",
                "Help" to "",
                "Notice" to "",
                "Agreement" to "?type=privacy",
            )

        /** 入口矩阵里没有深链入口、本端已有的页面。 */
        val BLOCKED =
            listOf(
                "Withdraw" to "",
                "Withdraw" to "?amount=100",
                "AuthManage" to "",
                "AuthSheet" to "?platform=taobao",
                "Wallet" to "",
                "WithdrawRecords" to "",
                "Ledger" to "",
                "RealName" to "",
                "PayoutAccount" to "",
                "LaborAgreement" to "",
                "BindPhone" to "",
                "Login" to "",
                "Settings" to "",
                "PrivacyCenter" to "",
                "RiskNotice" to "",
                "Appeal" to "",
                "OrderList" to "",
                "OrderDetail" to "?order_id=1",
                "AgentChat" to "",
                "Me" to "",
                "Messages" to "",
                "InviteShare" to "",
                "About" to "",
                "ForceUpdate" to "",
                "WebPage" to "?url=https%3A%2F%2Fh5.example.test%2Fa",
            )
    }
}
