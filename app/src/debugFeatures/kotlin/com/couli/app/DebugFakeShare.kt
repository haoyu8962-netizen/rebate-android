// 假数据的金额、编号都是演示值，按值直接写
@file:Suppress("MagicNumber")

package com.couli.app

import android.content.Context
import com.couli.core.designsystem.CouliFormat
import com.couli.generated.DefaultTexts
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Debug 专用的本机假分享服务（APP-13s F7；src/debugFeatures，Release 不编译，标记 [FAKE_SHARE_SERVER_MARKER]）。与假登录服务同一个开关文件、同一道
 * 统一闸门（[DebugFakeLoginServer] 接管时才回答），全部在本机回答，不连任何地址。
 *
 * createShare（POST /v1/shares）按契约的幂等口径回答：同一个 Idempotency-Key 重放原物料（原 link_id），新键新建一条（link_id 递增）；同键仍在途时 40901。
 * 物料是淘宝样例的合成值：images = 两张测试图，顺序 [红底圆圈「1」, 蓝底三角「2」]（img.example.test/share-test/…，由 [image] 按地址回字节），
 * poster_url = null，tpwd 与 copy 按契约填，copy.parts 全部返回（含 link_line，默认不勾）；标题与价格取假搜索服务同一 product_key 的卡。
 *
 * 状态开关文件 files/[FAKE_SHARE_STATE_FILE]（每行 key=value，调试面板「Share fixture」也能切）：
 * - `drop_first_response=once|always|off`：服务端已建好（已存下这个键的物料）但这次回包丢掉（按断连结束）——once 只丢下一次新建的回包，always 每个新键
 *   的第一次都丢；用来验证同键重试拿回同一条 link。
 * - `delay_ms=<毫秒>`：新建后等这么久再回（期间同键再发 40901；页面离开则请求取消，服务端照样已建好）。
 * - `error=<错误码>`：一律回这个码（如 30101、50303、30141），不新建。
 * 每次新建 / 重放 / 丢回包都在 files/[FAKE_SHARE_LOG_FILE] 追加一行（`created` 行数 = 服务端记录数），供设备验收核对。
 */
@Suppress("TooManyFunctions") // 应答、物料、状态、记录与 JSON 小工具各一个
internal class DebugFakeShare(
    private val stateFile: File,
    private val logFile: File,
    private val user: () -> String = { "fixture" },
) {
    private val stored = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val links = AtomicInteger(0)
    private val droppedOnce = AtomicBoolean(false)
    private val favoriteStores = ConcurrentHashMap<String, DebugFavoriteStore>()
    val favorites: DebugFavoriteStore get() = favoriteStores.computeIfAbsent(user()) { DebugFavoriteStore() }

    /** 收藏夹和分享选品共用本地样例；其他路径让给后续服务。分享已存物料后可模拟丢回包。 */
    @Suppress("ReturnCount", "LongParameterList") // 未登录、缺键、注入错误、重放、在途、新建逐项；方法、路径、请求体、请求头、登录态与取消逐项
    fun answer(
        method: String,
        path: String,
        body: JsonObject,
        headers: Map<String, String>,
        loggedIn: Boolean,
        canceled: () -> Boolean,
    ): Triple<Int, String, Map<String, String>>? {
        favoriteAnswer(method, path, body, headers, loggedIn)?.let { return it }
        if (path != SHARES_PATH || method != "POST") return null
        if (!loggedIn) return fail(LOGIN_REQUIRED)
        val key = headers.entries.firstOrNull { it.key.equals(IDEMPOTENCY_KEY, ignoreCase = true) }?.value ?: return fail(PARAM_INVALID)
        val state = state()
        state[ERROR]?.toIntOrNull()?.let { return fail(it) }
        stored[key]?.let { materials ->
            log("replayed", key, materials)
            return ok(materials)
        }
        if (!inFlight.add(key)) return fail(IN_FLIGHT)
        try {
            val materials = materials(body, links.incrementAndGet())
            stored[key] = materials
            log("created", key, materials)
            waitCancellable(state[DELAY]?.toLongOrNull() ?: 0L, canceled)
            if (drop(state[DROP])) {
                log("dropped", key, materials)
                throw IOException(DROPPED)
            }
            return ok(materials)
        } finally {
            inFlight.remove(key)
        }
    }

    private fun favoriteAnswer(
        method: String,
        path: String,
        body: JsonObject,
        headers: Map<String, String>,
        loggedIn: Boolean,
    ): Triple<Int, String, Map<String, String>>? {
        // 未带会话的静态走查仍交给 DebugFakeSearch 的原始样例，不能看到本次会话的编辑结果。
        val list = loggedIn && path == FAVORITES && method == "GET"
        val delete = path == "$FAVORITES/batch-delete" && method == "POST"
        val single = singleRequest(path, method)
        if (!list && !delete && !single) return null
        val keyed = headers.hasIdempotencyKey()
        return when {
            !loggedIn -> fail(LOGIN_REQUIRED)
            list -> ok(favorites.page())
            !keyed -> fail(PARAM_INVALID)
            single -> singleFavorite(path, method == "PUT")?.let(::ok) ?: fail(PARAM_INVALID)
            favorites.remove(body) -> ok("{}")
            else -> fail(PARAM_INVALID)
        }
    }

    private fun Map<String, String>.hasIdempotencyKey() = any { it.key.equals(IDEMPOTENCY_KEY, ignoreCase = true) && it.value.isNotBlank() }

    private fun singleRequest(
        path: String,
        method: String,
    ) = method in setOf("PUT", "DELETE") && path.startsWith("$FAVORITES/")

    private fun singleFavorite(
        path: String,
        add: Boolean,
    ): String? {
        val ref = path.removePrefix("$FAVORITES/").split('/')
        if (ref.size != 2) return null
        val productKey = URLDecoder.decode(ref.last(), "UTF-8")
        return favorites.update(ref.first(), productKey, if (add) card(productKey) else null, add)
    }

    private fun drop(mode: String?): Boolean =
        when (mode) {
            "always" -> true
            "once" -> droppedOnce.compareAndSet(false, true)
            else -> false
        }

    @Suppress("LongMethod", "CyclomaticComplexMethod") // 合成物料逐字段，卡片字段缺省逐项回落
    private fun materials(
        body: JsonObject,
        serial: Int,
    ): String {
        val platform = body.text("platform") ?: "taobao"
        val productKey = body.text("product_key").orEmpty()
        val card = card(productKey)
        val title = card?.text("title") ?: "分享测试商品 纯牛奶 250ml × 24 盒"
        val finalFen = card?.fen("final_price_fen") ?: 4678L
        val priceFen = card?.fen("price_fen") ?: 5678L
        val couponFen = card?.fen("coupon_fen") ?: 1000L
        val coupon = couponFen > 0
        val taobao = platform == "taobao"
        val tpwd = if (taobao) "￥FAKE%04dShr￥".format(serial) else null
        val shareUrl = "https://s.click.example.test/t?e=fakeshare%04d".format(serial)
        val parts =
            linkedMapOf<String, String>().apply {
                put("title", title)
                put("price_line", (if (coupon) "券后 " else "售价 ") + CouliFormat.money(finalFen) + " · 12-01 取价")
                if (coupon) {
                    put("pre_coupon_line", "券前价 " + CouliFormat.money(priceFen))
                    put("coupon_line", "券面额 " + CouliFormat.money(couponFen))
                }
                tpwd?.let { put("tpwd_line", "复制 $it 打开淘宝") }
                put("link_line", "下单链接 $shareUrl")
            }
        // 淘宝默认不勾下单链接（口令已在）；京东、拼多多没有口令，默认勾链接
        val include = parts.keys.filter { !(taobao && it == "link_line") }
        val basis = DefaultTexts.text(if (coupon) "price_basis" else "price_basis.general").orEmpty()
        val defaultText = (include.mapNotNull(parts::get) + basis).joinToString("\n")
        val fields =
            linkedMapOf<String, JsonElement>(
                "link_id" to JsonPrimitive("0199f0a5-0000-7000-8000-%012d".format(serial)),
                "share_url" to JsonPrimitive(shareUrl),
                "tpwd" to (tpwd?.let(::JsonPrimitive) ?: JsonNull),
                "poster_url" to JsonNull,
                "images" to JsonArray(IMAGE_URLS.map { JsonObject(mapOf("url" to JsonPrimitive(it))) }),
                "copy" to
                    JsonObject(
                        mapOf(
                            "default_text" to JsonPrimitive(defaultText),
                            "parts" to JsonObject(parts.mapValues { JsonPrimitive(it.value) }),
                            "include_default" to JsonArray(include.map(::JsonPrimitive)),
                        ),
                    ),
                "est_promo" to
                    JsonObject(
                        mapOf(
                            "rebate_min_fen" to JsonPrimitive(card?.fen("rebate_min_fen") ?: 180L),
                            "rebate_max_fen" to JsonPrimitive(card?.fen("rebate_max_fen") ?: 180L),
                            "rebate_basis" to JsonPrimitive("normal"),
                        ),
                    ),
                "quoted_at" to JsonPrimitive("2026-12-01T09:30:00+08:00"),
            )
        return JsonObject(fields).toString()
    }

    /** 假搜索服务同一 product_key 的卡（标题、价格、返利）；没有为 null。 */
    private fun card(productKey: String): JsonObject? =
        productKey
            .takeIf(String::isNotEmpty)
            ?.let { DebugFakeSearch.answer(PRODUCT_PREFIX + URLEncoder.encode(it, "UTF-8"), null) { false } }
            ?.takeIf { (code, _, _) -> code == 0 }
            ?.let { (_, data, _) -> runCatching { Json.parseToJsonElement(data) as? JsonObject }.getOrNull() }

    private fun state(): Map<String, String> =
        runCatching {
            stateFile
                .takeIf { it.exists() }
                ?.readLines()
                ?.mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
                ?.toMap()
        }.getOrNull().orEmpty()

    private fun log(
        event: String,
        key: String,
        materials: String,
    ) {
        val linkId = runCatching { (Json.parseToJsonElement(materials) as JsonObject).text("link_id") }.getOrNull()
        runCatching { logFile.appendText("${OffsetDateTime.now()} $event key=$key link_id=$linkId\n") }
    }

    /** 等待（分段，请求被取消时立即结束：服务端已建好，回包没送达）。 */
    private fun waitCancellable(
        millis: Long,
        canceled: () -> Boolean,
    ) {
        var waited = 0L
        while (waited < millis) {
            if (canceled()) throw IOException(CANCELED)
            Thread.sleep(STEP_MILLIS)
            waited += STEP_MILLIS
        }
    }

    private fun ok(data: String) = Triple(0, data, mapOf(MARKER_HEADER to FAKE_SHARE_SERVER_MARKER))

    private fun fail(code: Int) = Triple(code, "null", mapOf(MARKER_HEADER to FAKE_SHARE_SERVER_MARKER))

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.fen(key: String): Long? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    companion object {
        private const val FAVORITES = "/v1/me/favorites"
        private const val SHARES_PATH = "/v1/shares"
        private const val PRODUCT_PREFIX = "/v1/products/"
        private const val IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val ERROR = "error"
        private const val DELAY = "delay_ms"
        const val DROP = "drop_first_response"
        private const val DROPPED = "debug fake share: the server stored the share but the response was dropped"
        private const val CANCELED = "Canceled"
        private const val STEP_MILLIS = 100L
        private const val LOGIN_REQUIRED = 10001
        private const val PARAM_INVALID = 20001
        private const val IN_FLIGHT = 40901
        private const val MARKER_HEADER = "X-Couli-Debug-Fake"
        private const val IMAGE_PREFIX = "/share-test/"
        private const val IMAGE_BASE = "https://" + DebugFakeTrade.IMAGE_HOST + IMAGE_PREFIX

        /**
         * 两张测试图：地址里的文件名 → debugFeatures/res/raw 资源（顺序即 images 的顺序；原样拷自 couli-runs/NATIVE/APP-13s/fixtures，
         * sha256 前 12 位 eb04c4cab21a、527eae3d4701，raw 资源不经压缩处理）。
         */
        private val SHARE_IMAGES =
            listOf(
                "share-test-1-red-circle.png" to R.raw.share_test_1_red_circle,
                "share-test-2-blue-triangle.png" to R.raw.share_test_2_blue_triangle,
            )

        /** 两张测试图的地址，顺序同 [SHARE_IMAGES]；假详情的 images 也用它们。 */
        val IMAGE_URLS: List<String> = SHARE_IMAGES.map { IMAGE_BASE + it.first }

        /** 测试图（img.example.test/share-test/<文件名>）：从 debugFeatures 的 raw 资源原样读出字节；不是测试图为 null。 */
        fun image(
            context: Context,
            path: String,
        ): ByteArray? {
            val id = SHARE_IMAGES.firstOrNull { IMAGE_PREFIX + it.first == path }?.second ?: return null
            return runCatching { context.resources.openRawResource(id).use { it.readBytes() } }.getOrNull()
        }
    }
}

/** 假分享服务的唯一标记（Release 制品里不得出现；tools/ci/release-scan.sh 尚未登记，见交回 FU）。 */
internal const val FAKE_SHARE_SERVER_MARKER = "COULI_FAKE_SHARE_SERVER_APP13S_4e7a20"

/** 假分享服务的状态开关文件名（files/ 下，每行 key=value）。 */
internal const val FAKE_SHARE_STATE_FILE = "couli_fake_share_state.txt"

/** 假分享服务的记录文件（files/ 下，每次新建 / 重放 / 丢回包一行）。 */
internal const val FAKE_SHARE_LOG_FILE = "couli_fake_share_log.txt"
