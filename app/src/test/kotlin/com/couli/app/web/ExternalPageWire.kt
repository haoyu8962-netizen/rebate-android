package com.couli.app.web

import com.couli.app.clipboard.ClipboardReviewLogin0724Wire
import com.couli.feature.web.ExternalWebViewController
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** 第三方页用例的网络出口：识别接口按用例给的结果回（可以先扣住），登录等其余接口交给已有的替身。 */
@Implements(className = "com.couli.app.DebugFakeLoginServer", isInAndroidSdk = false)
class ExternalPageWire {
    private val others = ClipboardReviewLogin0724Wire()

    @Implementation
    fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.encodedPath != PARSE_PATH) return others.intercept(chain)
        val text = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val answer = reply
        sent += Sent(Json.parseToJsonElement(text).jsonObject, request.header("Authorization"))
        answer.gate.await(HOLD_S, TimeUnit.SECONDS)
        val body = answer.body ?: throw IOException("offline")
        val response =
            Response
                .Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(answer.http)
                .message("reply")
                .body(body.toResponseBody(null))
        answer.retryAfter?.let { response.header("Retry-After", it) }
        return response.build()
    }

    /** 一次识别请求：[body] 是请求体，[authorization] 是带的令牌（游客为 null）。 */
    class Sent(
        val body: JsonObject,
        val authorization: String?,
    )

    /** 一次回答；[body] 为 null 表示断网。[held] 的要等 [release] 才回。 */
    class Reply(
        val body: String?,
        val http: Int = 200,
        val retryAfter: String? = null,
        held: Boolean = false,
    ) {
        val gate = CountDownLatch(if (held) 1 else 0)

        fun release() = gate.countDown()
    }

    companion object {
        const val PARSE_PATH = "/v1/inputs/parse"
        private const val HOLD_S = 20L

        val sent: MutableList<Sent> = Collections.synchronizedList(mutableListOf())

        @Volatile
        var reply: Reply = offline()

        fun reset() {
            sent.clear()
            reply = offline()
        }

        fun offline(held: Boolean = false) = Reply(null, held = held)

        fun results(
            rows: String,
            held: Boolean = false,
        ) = Reply("""{"code":0,"msg":"","data":{"results":[$rows]},"trace_id":"fixture-external"}""", held = held)

        fun error(
            code: Int,
            http: Int,
            retryAfter: String? = null,
            held: Boolean = false,
        ) = Reply("""{"code":$code,"msg":"x","data":null,"trace_id":"fixture-external"}""", http, retryAfter, held)
    }
}

/** 本机没有真正的 WebView：把第三方页的隔离配置文件当作可用，其余（判定、拦截、加载）都走生产代码。 */
@Implements(value = ExternalWebViewController.Companion::class, isInAndroidSdk = false)
class ExternalPageIsolation {
    @Implementation
    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant") // 签名与被替换的函数一致
    fun isolateCookies(webView: android.webkit.WebView): Boolean = true
}
