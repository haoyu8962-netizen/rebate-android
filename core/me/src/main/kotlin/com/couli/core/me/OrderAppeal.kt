package com.couli.core.me

import com.couli.core.me.MeJson.bool
import com.couli.core.me.MeJson.string
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 被申诉的那笔订单（getOrder 里申诉页要用的几项）。[raw] 交给 App 层取状态与原因文案：订单的文案规则在 core:orders，这里不另写一份。 */
data class OrderAppealTarget(
    /** 服务端给的 order_no 或 masked_order_no，原样显示。 */
    val orderNo: String,
    val appealPending: Boolean,
    val raw: JsonObject,
)

/** listAppeals 的一页（新的在前）。 */
data class OrderAppealPage(
    val items: List<JsonObject>,
    val nextCursor: String?,
)

/**
 * 订单申诉（BR-ID-36，target_type=order）的规则。与账户申诉（[AppealView]、[AppealForm]）分开放：账户那套由三端共享向量钉住，两边互不影响。
 * 谁能申诉、还能不能再申诉都由服务端判，这里不计次数、不看账户风险状态。
 */
object OrderAppeal {
    private const val TARGET_ORDER = "order"
    private const val STATUS_UPHELD = "upheld"
    private const val STATUS_REVOKED = "revoked"
    private const val USED_UP = 30418
    private const val NOT_FOUND = 30701

    /** 找这笔订单的申诉最多翻几页（工程默认）：到上限仍没找到时按订单的 appeal_pending 判断，不当成没有。 */
    const val MAX_PAGES = 5

    /** getOrder 的 data；不是这笔订单、或要用的字段读不出时为 null（按加载失败处理：申诉中读不出就不能放出提交表单）。 */
    @Suppress("ReturnCount") // 逐个必填字段短路
    fun target(
        data: JsonElement?,
        orderId: String,
    ): OrderAppealTarget? {
        val order = (data as? JsonObject)?.takeIf { it.string("order_id") == orderId } ?: return null
        order.string("display_status") ?: return null
        val number = (order.string("order_no") ?: order.string("masked_order_no"))?.takeIf(String::isNotEmpty) ?: return null
        val pending = order.bool("appeal_pending") ?: return null
        return OrderAppealTarget(number, pending, order)
    }

    fun page(data: JsonElement?): OrderAppealPage? =
        MeJson.appealList(data)?.let { list ->
            OrderAppealPage(list.items, (data as? JsonObject)?.string("next_cursor")?.takeIf(String::isNotEmpty))
        }

    /** 这笔订单最新的一条（列表新的在前）；账户申诉与别的订单的都不算。 */
    fun latest(
        items: List<JsonObject>,
        orderId: String,
    ): JsonObject? = items.firstOrNull { it.string("target_type") == TARGET_ORDER && it.string("target_id") == orderId }

    /** 版式沿用 [AppealView] 的四个名字；不认识的状态按处理中。没找到记录而订单标着申诉中，也是处理中。 */
    fun layout(
        latest: JsonObject?,
        appealPending: Boolean,
    ): String =
        when {
            latest == null -> if (appealPending) AppealView.PROGRESS else AppealView.SUBMIT
            latest.string("status") == STATUS_UPHELD -> AppealView.RESULT_UPHELD
            latest.string("status") == STATUS_REVOKED -> AppealView.RESULT_LIFTED
            else -> AppealView.PROGRESS
        }

    /** 能否再次申诉只认服务端算好的 can_resubmit，缺字段按不能。 */
    fun canResubmit(latest: JsonObject?): Boolean = latest?.string("status") == STATUS_UPHELD && latest.bool("can_resubmit") == true

    /** 请求体；说明去首尾空白后为空时为 null（不可提交）。 */
    fun body(
        orderId: String,
        content: String,
    ): JsonObject? {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) return null
        return JsonObject(
            linkedMapOf(
                "target_type" to JsonPrimitive(TARGET_ORDER),
                "target_id" to JsonPrimitive(orderId),
                "content" to JsonPrimitive(trimmed),
            ),
        )
    }

    /** 提交被这两个码拒绝后再点也不会成功（次数用完、订单不存在或不是本人的）：收起提交与再次申诉。 */
    fun closes(code: Int?): Boolean = code == USED_UP || code == NOT_FOUND
}
