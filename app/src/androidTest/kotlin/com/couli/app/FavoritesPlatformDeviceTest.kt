package com.couli.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.couli.app.discovery.AppProductFavorites
import com.couli.app.discovery.DiscoveryActions
import com.couli.app.discovery.DiscoveryItem
import com.couli.app.discovery.DiscoveryPhase
import com.couli.app.discovery.DiscoverySession
import com.couli.app.discovery.DiscoverySource
import com.couli.app.discovery.FAVORITES
import com.couli.app.discovery.FavoriteKey
import com.couli.app.discovery.FavoriteManager
import com.couli.app.discovery.FavoritesPage
import com.couli.app.discovery.savedStatus
import com.couli.app.routing.AppRouting
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.me.MeLevel
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiClient
import com.couli.core.network.ApiClientPageApi
import com.couli.core.network.ApiResult
import com.couli.core.network.ClientIdentity
import com.couli.core.network.DeviceCredentials
import com.couli.core.network.MemoryPendingKeyBackend
import com.couli.core.network.MemorySessionTokens
import com.couli.core.network.NetworkContext
import com.couli.core.network.PageApi
import com.couli.core.network.PendingKeyStore
import com.couli.core.network.PrivacyRaw
import com.couli.core.network.UpdateRaw
import com.couli.core.router.SessionState
import com.couli.feature.me.MeDeps
import com.couli.feature.me.MeGates
import com.couli.feature.me.MeIdentity
import com.couli.feature.product.ProductFavoriteControl
import com.couli.feature.product.ProductPhase
import com.couli.feature.product.ProductSnapshot
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AC-S1-139。只随测试 APK 编译。端口只能经 adb reverse 接到一次性平台测试库，不能输入域名或账号。
 * 登录态、设备凭据和路由均留在本用例内，不读应用的会员数据，不启用调试假登录服务。
 */
@RunWith(AndroidJUnit4::class)
class FavoritesPlatformDeviceTest {
    @get:Rule val rule = createComposeRule()

    @Test fun favoritesRoundTripThroughPlatformAndPostgres() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("couliFavoritesLocal") == "1")
        runBlocking(Dispatchers.Main) {
            withTimeout(RUN_MS) {
                val fixture = step("start")
                val keys = (fixture.getValue("keys") as JsonArray).map { FavoriteKey("taobao", it.jsonPrimitive.content) }
                val phones = fixture.getValue("phones") as JsonArray
                val first = LocalMember(this)
                first.register()
                val detail = first.open(keys.first())
                detail.toggle()
                assertTrue(first.routing.router.hasPendingAction)
                val second = LocalMember(this)
                assertFalse(second.routing.router.hasPendingAction)
                first.login(phones.first().jsonPrimitive.content, "sms-a")
                step("empty")
                repeat(2) { first.routing.router.resumePending() }
                assertTrue(detail.notices.first().success)
                assertTrue(detail.state.value.saved)
                assertFalse(first.routing.router.hasPendingAction)
                step("once")
                checkCapacityAndManagement(first, detail, keys)
                second.register()
                second.login(phones.last().jsonPrimitive.content, "sms-b")
                assertNotEquals(first.account, second.account)
                second.folder().run {
                    assertTrue(state.items.isEmpty())
                    close()
                }
                val independent = second.open(keys.first())
                independent.change(true)
                step("isolated")
                checkPaging(first, keys)
                step("cleanup")
                first.folder().run {
                    assertTrue(state.items.isEmpty())
                    close()
                }
                second.folder().run {
                    assertEquals(listOf(keys.first()), state.products.map { it.favoriteKey })
                    close()
                }
                independent.leave()
                step("done")
                Unit
            }
        }
    }

    private suspend fun checkCapacityAndManagement(
        member: LocalMember,
        detail: ProductFavoriteControl,
        keys: List<FavoriteKey>,
    ) {
        detail.change(false)
        assertEquals(false, member.product(keys.first()).savedStatus())
        step("removed")
        detail.change(true)
        val second = member.open(keys[1]).apply { change(true) }
        val hidden = member.open(keys[2]).apply { change(true) }
        member.open(keys[3]).run {
            toggle()
            assertEquals("error.20001.favorites_full", notices.first().key)
            assertFalse(state.value.saved)
            leave()
        }
        step("cap")
        val folder = member.folder()
        val manager = requireNotNull(folder.favorites)
        assertEquals(setOf(keys[2]), folder.state.unavailable)
        assertTrue(folder.state.items.any { it is DiscoveryItem.Invalid && it.favoriteKey == keys[2] })
        showFolder(folder)
        assertFalse(manager.edit.value.locked)
        step("hide")
        manager.confirmOnScreen(setOf(keys[2]), unavailable = true)
        assertFalse(hidden.state.value.saved)
        assertTrue(folder.state.unavailable.isEmpty())
        step("confirmed")
        manager.confirmOnScreen(setOf(keys.first(), keys[1]), unavailable = false)
        assertFalse(detail.state.value.saved)
        assertFalse(second.state.value.saved)
        assertTrue(folder.state.items.isEmpty())
        assertEquals(false, member.product(keys.first()).savedStatus())
        step("batch")
        folder.close()
        listOf(detail, second, hidden).forEach { it.leave() }
    }

    /** 真实页面点击走原确认框与异步提交。测试线程负责界面同步，不阻塞主线程上的网络回调。 */
    private suspend fun showFolder(folder: DiscoverySession) =
        withContext(Dispatchers.Default) {
            val actions =
                DiscoveryActions(
                    onBack = { error("Unexpected navigation") },
                    onLoad = folder::load,
                    onDetail = { error("Unexpected detail") },
                    purchaseStatus = { "on" },
                    amountHidden = false,
                    manager = folder.favorites,
                )
            rule.setContent {
                CouliTheme {
                    Box(Modifier.fillMaxSize().background(CouliColors.backgroundCanvas).testTag("qa_folder")) {
                        FavoritesPage(folder.state, actions)
                    }
                }
            }
            rule.onNodeWithText("有 1 件收藏的商品暂时看不到").assertIsDisplayed()
            capture("list")
            rule.onNodeWithText("清除").performScrollTo().performClick()
            rule.onNodeWithText("从收藏夹删除选中的 1 件商品？").assertIsDisplayed()
            Espresso.pressBack()
            rule.onNodeWithText("从收藏夹删除选中的 1 件商品？").assertDoesNotExist()
        }

    private suspend fun FavoriteManager.confirmOnScreen(
        expected: Set<FavoriteKey>,
        unavailable: Boolean,
    ) {
        withContext(Dispatchers.Default) {
            if (unavailable) {
                rule.onNodeWithText("清除").performScrollTo().performClick()
            } else {
                rule.onNodeWithText("清除").assertDoesNotExist()
                rule.onNodeWithText("管理").performClick()
                rule.onNodeWithText("全选").performClick()
                capture("selected")
                rule.onNodeWithText("删除（2）").performClick()
            }
            rule.onNodeWithText("从收藏夹删除选中的 ${expected.size} 件商品？").assertIsDisplayed()
            assertEquals(expected, edit.value.confirmation?.keys)
            rule.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
        }
        edit.first { !it.locked }
        assertFalse(edit.value.managing)
        assertTrue(edit.value.selected.isEmpty())
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("couliEvidence") != "1") return
        // 让上一步的操作提示消失，截图只留列表本身。
        rule.mainClock.advanceTimeBy(2_500L)
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = rule.onNodeWithTag("qa_folder").captureToImage().asAndroidBitmap()
        try {
            val output = File(instrumentation.targetContext.cacheDir, "favorites-$name.png")
            output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun checkPaging(
        member: LocalMember,
        keys: List<FavoriteKey>,
    ) {
        val folder = member.folder()
        val manager = requireNotNull(folder.favorites)
        assertEquals(keys.take(PAGE_SIZE), folder.state.items.map { it.favoriteKey })
        assertNotNull(folder.state.nextCursor)
        manager.manage(true)
        manager.toggle(keys.first())
        folder.load(folder.state)
        folder.fetch()
        assertEquals(DiscoveryPhase.READY, folder.state.phase)
        assertEquals(keys.take(PAGE_SIZE + 1), folder.state.items.map { it.favoriteKey })
        assertEquals(null, folder.state.nextCursor)
        manager.toggle(keys[PAGE_SIZE])
        step("pages")
        member.api.replayNextBatch = true
        manager.delete(setOf(keys.first(), keys[PAGE_SIZE]))
        assertEquals(keys.subList(1, PAGE_SIZE), folder.state.items.map { it.favoriteKey })
        step("replay")
        folder.close()
    }

    private suspend fun ProductFavoriteControl.change(saved: Boolean) {
        assertEquals(!saved, state.value.saved)
        toggle()
        val notice = notices.first()
        assertTrue(notice.key, notice.success)
        assertEquals(saved, state.value.saved)
    }

    private suspend fun FavoriteManager.delete(keys: Set<FavoriteKey>) {
        ask()
        val confirmation = requireNotNull(edit.value.confirmation)
        assertEquals(keys, confirmation.keys)
        confirm(confirmation)
        edit.first { !it.deleting }
        assertFalse(edit.value.managing)
        assertTrue(edit.value.selected.isEmpty())
    }
}

private class LocalMember(
    private val scope: CoroutineScope,
) : DeviceCredentials {
    override var deviceId: String? = null
    override var installSecret: String? = null
    private val tokens = MemorySessionTokens()
    private val client =
        ApiClient(
            identity = ClientIdentity("couli", "android", "1.0.0", "1", "official"),
            baseUrl = { "http://127.0.0.1:18631/" },
            context = { NetworkContext(PrivacyRaw.FULL, true, true, UpdateRaw.SUPPORTED) },
            device = this,
            tokens = tokens,
            pendingKeys = PendingKeyStore(MemoryPendingKeyBackend(), System::currentTimeMillis),
        )
    val account: String get() = requireNotNull(client.sessionIdentity().account)
    val api = ReplayApi(ApiClientPageApi(client))
    val routing =
        AppRouting(
            FixtureRouteContext(scope),
            EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() },
        ).apply { availabilityOverrides = { setOf(FAVORITES) } }
    private val favorites = AppProductFavorites(client, routing, { tokens.loginEpoch }, api, scope)

    suspend fun register() {
        val hash = List(2) { UUID.randomUUID().toString().replace("-", "") }.joinToString("")
        val body = """{"device_hash":"$hash","id_source":"android_id"}"""
        val device = call(ApiCall("registerDevice", body = body))
        deviceId = device.getValue("device_id").jsonPrimitive.content
        installSecret = device.getValue("install_secret").jsonPrimitive.content
    }

    suspend fun login(
        phone: String,
        inbox: String,
    ) {
        call(ApiCall("sendSmsCode", body = """{"phone":"$phone","purpose":"login"}"""))
        val code = step(inbox).getValue("code").jsonPrimitive.content
        val body = """{"phone":"$phone","code":"$code","legal_versions":{"privacy":7,"agreement":4},"consent_at":"${Instant.now()}"}"""
        call(ApiCall("loginBySms", body = body))
        assertEquals("full", client.activeSessionScope())
        routing.session.value = SessionState.LOGGED_IN
    }

    suspend fun product(key: FavoriteKey): JsonObject = call(ApiCall("getProduct", pathParams = mapOf("product_key" to key.productKey)))

    suspend fun open(key: FavoriteKey): ProductFavoriteControl =
        favorites.page(key, null).also { it.sync(ProductSnapshot(ProductPhase.CONTENT, product(key))) }

    suspend fun folder(): DiscoverySession {
        val identity = MeIdentity(MeLevel.MEMBER, account, tokens.loginEpoch, api.epochs())
        val env = DeviceFavoritesEnv().apply { identityFlow.value = identity }
        val deps = MeDeps(api, env, MeGates(scope), service = scope)
        val session = DiscoverySession(deps, identity, emptyList(), DiscoverySource.Favorites, details = favorites)
        session.fetch()
        assertEquals(DiscoveryPhase.READY, session.state.phase)
        return session
    }

    private suspend fun call(request: ApiCall): JsonObject {
        val result = api.send(request)
        val failure = result as? ApiResult.Failure
        check(result is ApiResult.Success) {
            "${request.operationId} ${result.javaClass.simpleName} ${failure?.code} ${failure?.data?.get("fields")}"
        }
        return result.data as? JsonObject ?: JsonObject(emptyMap())
    }
}

/** 仅为临时会员创建路由待办空间。中途断言失败也不能覆盖目标应用的待办。 */
private class FixtureRouteContext(
    scope: CoroutineScope,
) : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
    private val file = "favorites-test-" + UUID.randomUUID()

    init {
        scope.coroutineContext.job.invokeOnCompletion { baseContext.deleteSharedPreferences(file) }
    }

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(
        name: String,
        mode: Int,
    ): SharedPreferences {
        require(name == CouliPreferenceNamespaces.ROUTER)
        return baseContext.getSharedPreferences(file, MODE_PRIVATE)
    }
}

private class ReplayApi(
    private val api: PageApi,
) : PageApi by api {
    var replayNextBatch = false

    override suspend fun send(call: ApiCall): ApiResult {
        val result = api.send(call)
        if (!replayNextBatch || call.operationId != "batchDeleteFavorites") return result
        replayNextBatch = false
        assertTrue(result is ApiResult.Success)
        assertNotNull(call.idempotencyKey)
        return api.send(call)
    }
}

private suspend fun step(name: String): JsonObject =
    withContext(Dispatchers.IO) {
        val connection = URL("http://127.0.0.1:18632/$name").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = REQUEST_MS
            connection.readTimeout = REQUEST_MS
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            check(connection.responseCode == HttpURLConnection.HTTP_OK) { "Failed fixture step $name" }
            val raw = connection.inputStream.bufferedReader().use { it.readText() }
            Json.parseToJsonElement(raw) as JsonObject
        } finally {
            connection.disconnect()
        }
    }

private const val REQUEST_MS = 15_000
private const val RUN_MS = 180_000L
private const val PAGE_SIZE = 20
