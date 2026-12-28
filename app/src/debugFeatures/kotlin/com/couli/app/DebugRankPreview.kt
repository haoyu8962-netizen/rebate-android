package com.couli.app

import android.content.Context
import com.couli.core.config.AppEnvironment
import com.couli.core.config.EnvironmentEndpointsCatalog
import com.couli.core.config.EnvironmentSwitchCleanerRegistry
import com.couli.core.config.EnvironmentSwitcher
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** 一次显式预览只在当前进程有效，不能通过通用路由覆盖文件或旧配置启用。 */
internal object DebugRankPreview {
    private val active = AtomicReference<DebugRankFixture?>()

    fun allowed(context: Context): Boolean =
        runCatching {
            val app = context.applicationContext
            DebugMockGate.of(app)() &&
                EnvironmentSwitcher(app, buildDefaultEnvironment(), EnvironmentSwitchCleanerRegistry()).current == AppEnvironment.TEST
        }.getOrDefault(false)

    fun start(
        context: Context,
        scene: RankScene,
    ): Boolean {
        val fixture = DebugRankFixture(scene).takeIf { allowed(context) }
        active.set(fixture)
        return fixture != null
    }

    fun stop() {
        active.set(null)
    }

    fun current(context: Context): RankScene? = fixture(context)?.scene

    fun fixture(context: Context): DebugRankFixture? {
        val existing = active.get() ?: return null
        return if (allowed(context)) {
            existing
        } else {
            active.compareAndSet(existing, null)
            null
        }
    }
}

/** 只接管 TEST 地址下的榜单请求。组包前后都确认本次选择仍然有效。 */
internal class DebugRankInterceptor(
    context: Context,
) : Interceptor {
    private val app = context.applicationContext
    private val endpoint = EnvironmentEndpointsCatalog.endpoints(AppEnvironment.TEST).apiBaseUrl.toHttpUrl()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val rank = request.method == "GET" && url.encodedPath == "/v1/rank/hot"
        val test = url.scheme == endpoint.scheme && url.host == endpoint.host && url.port == endpoint.port
        val fixture = if (rank && test) DebugRankPreview.fixture(app) else null
        if (fixture == null) return chain.proceed(request)
        val reply = fixture.answer(url)
        val envelope =
            buildJsonObject {
                put("code", reply.code)
                put("data", reply.data)
                put("msg", "")
                put("trace_id", RANK_PREVIEW_MARKER)
            }
        val response =
            Response
                .Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(reply.status())
                .message("Local preview")
                .apply { reply.retryAfterSeconds?.let { header("Retry-After", it.toString()) } }
                .body(envelope.toString().toResponseBody("application/json".toMediaType()))
                .build()
        if (chain.call().isCanceled() || DebugRankPreview.fixture(app) !== fixture) {
            response.close()
            throw IOException("Rank preview ended")
        }
        return response
    }

    @Suppress("MagicNumber")
    private fun RankReply.status(): Int =
        when (code) {
            50304 -> 503
            42901 -> 429
            20001 -> 400
            else -> 200
        }
}

internal const val RANK_PREVIEW_MARKER = "COULI_HOT_RANK_PREVIEW_APP16"
