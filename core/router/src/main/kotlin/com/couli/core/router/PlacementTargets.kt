package com.couli.core.router

import com.couli.generated.RouteEntry
import com.couli.generated.Routes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 后台可配的运营位（「更多服务」、搜索结果页置顶位）能跳到哪里（BR-TEXT-28 / 30）。两处共用这一份，渲染前和点击时都按它判断。 */
object PlacementTargets {
    private val article = Regex("[A-Za-z0-9_-]{1,64}")

    /**
     * 不给后台配的去处：BR-TEXT-28「不可配清单」（订单、资金、设置、隐私与授权，以及整组「推广与邀请」，比 contracts/home-schema.json 的
     * core_route 多列了组里的分享商品、补填邀请码、邀请的好友和等级）、外部链接（BR-TEXT-30）；同属授权入口的平台授权半屏和 AI 服务同意；
     * 只由系统判断出现的强更页、基本模式页、账号说明和从它进的申诉；登录流程里的两页。
     */
    private val reserved =
        setOf(
            "OrderList",
            "OrderDetail",
            "FindOrder",
            "Wallet",
            "Earnings",
            "Ledger",
            "Withdraw",
            "WithdrawRecords",
            "PayoutAccount",
            "RealName",
            "Reverify",
            "ShareHub",
            "InviteShare",
            "InviteBackfill",
            "ProductShare",
            "InvitedFriends",
            "LevelUpgrade",
            "Settings",
            "PrivacyCenter",
            "DeleteAccount",
            "DataCopy",
            "AuthManage",
            "Agreement",
            "LaborAgreement",
            "AuthSheet",
            "AgentConsent",
            "ForceUpdate",
            "BasicMode",
            "RiskNotice",
            "Appeal",
            "Login",
            "BindPhone",
            RouteNames.EXTERNAL_PAGE,
        )

    /**
     * 本端已放行（[routes]）、登记的入口含 App 内、不是核心入口、参数符合路由表；站内网页另由 [webAllowed] 按可信来源核对
     * （[TargetAllowlist]，和 Router 点击时是同一份名单）。
     */
    fun opens(
        route: String,
        params: JsonObject,
        routes: Set<String>,
        webAllowed: (JsonObject) -> Boolean,
    ): Boolean {
        val spec = Routes.spec(route)?.takeIf { route in routes && route !in reserved && RouteEntry.IN_APP in it.entries }
        // 文章编号会拼进网页地址，只收字母、数字、下划线和短横线
        val id = params["article_id"]
        val articleOk = id == null || (id is JsonPrimitive && id.isString && article.matches(id.content))
        return spec != null && articleOk && RouteParams.isValid(spec, params) && (route != RouteNames.WEB_PAGE || webAllowed(params))
    }
}
