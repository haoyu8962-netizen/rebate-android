package com.couli.core.router

import kotlinx.serialization.json.JsonObject

/**
 * 已停用、改开别处的路由（旧路由名 → 新路由名）。负责人 2026-12-18 定不做找回订单（规划变更记录 20261218 §1「找回页」行）：FindOrder 一律改开
 * Help。契约 routes.json 仍登记 FindOrder（路由名不复用，01 §4.2），所以旧首页配置、推送、深链、JSBridge nav.open 与登记过的 pending_action
 * 都可能还带着它。与 iOS RoutePolicy.retiring 同一口径。
 */
object RetiredRoutes {
    val all: Map<String, String> = mapOf("FindOrder" to "Help")

    /**
     * 停用的路由换成新落点：参数丢弃、来源不变；其余原样返回。凡是用外部数据构造的请求（[Router.open]、恢复 pending_action、深链、推送回查、
     * 桥）都在校验旧参数与守卫判断之前先过这里，登记、执行、回给 H5 的结果都按新落点。
     */
    fun replace(request: RouteRequest): RouteRequest =
        all[request.route]?.let { RouteRequest(it, JsonObject(emptyMap()), request.source) } ?: request
}
