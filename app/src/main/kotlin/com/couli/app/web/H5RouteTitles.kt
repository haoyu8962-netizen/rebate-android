package com.couli.app.web

import com.couli.generated.DefaultTexts

/** H5 路由的页面标题（BR-TEXT-14 表 C「H5 页面标题」）：H5 没发标题时标题栏显示它。 */
internal object H5RouteTitles {
    private val KEYS =
        mapOf(
            "FindOrder" to "find_order.title",
            "Ledger" to "ledger.title",
            "Messages" to "messages.title",
            "InviteShare" to "invite.title",
            "Rules" to "rules.title",
            "Help" to "help.title",
            "Notice" to "notice.title",
            "Agreement" to "agreement.title",
            "Earnings" to "earnings.title",
        )

    fun of(route: String): String? = KEYS[route]?.let(DefaultTexts::text)
}
