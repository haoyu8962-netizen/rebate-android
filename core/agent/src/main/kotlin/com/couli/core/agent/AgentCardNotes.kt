package com.couli.core.agent

import com.couli.core.designsystem.DisclaimerKeys
import com.couli.core.designsystem.ProductCardMapper
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

// AI 卡片上的标记、取价时间、口径说明与登录卡文字怎么选（向量 specs/agent-vectors.json 的 matchMark、quotedTime、disclaimers、authCard）。
// 只选「用哪个键、填什么」，取字与排版在页面；三端同一套。

/** 商品卡上唯一的条件标记（BR-AI-24）：[tag] 决定配色，[textKey] 取字，[spec] 填进「标题显示为 X」。 */
data class AgentMatchMark(
    val tag: String,
    val textKey: String,
    val spec: String? = null,
) {
    val text: String get() = AgentDraftTexts.format(textKey, spec?.let { mapOf("spec" to it) }.orEmpty())

    companion object {
        const val MATCHED = "matched"
        const val RELAXED = "relaxed"
        const val UNCONFIRMED = "spec_unconfirmed"
        private const val TITLE_SHOWS_KEY = "agent.match.title_shows"

        /** 放宽、规格待确认优先；条件符合时认出了规格就写规格，没有才写「符合条件」。没有标记或认不出的标记不画。 */
        fun of(product: JsonObject): AgentMatchMark? {
            val tag = AgentJson.stringOf(product["match_tag"])
            val spec = AgentJson.stringOf(product["spec_text"])?.takeIf(String::isNotBlank)
            return when {
                tag == MATCHED && spec != null -> AgentMatchMark(tag, TITLE_SHOWS_KEY, spec)
                tag == MATCHED || tag == RELAXED || tag == UNCONFIRMED -> AgentMatchMark(tag, "agent.match.$tag")
                else -> null
            }
        }
    }
}

/** 缓存取来的价格要写明取价时间（BR-AI-04 细则「搜索缓存」②）。 */
object AgentQuotedTime {
    private const val FRESH_SEC = 60L
    private val ZONE = ZoneId.of("Asia/Shanghai")
    private val FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /**
     * 出卡时已经取了超过 60 秒的价格 → 北京时间「HH:mm」，其余为 null。[ageSec] 用服务端随卡给的 age_sec，不拿手机时间去减（手机时钟会不准）；
     * 没有就不写：历史里重建的卡不传（X-54 未定），购买复核换成新报价的卡已去掉旧的 age_sec。
     */
    @Suppress("ReturnCount") // 没有年龄、还新鲜、时间认不出，逐条提前返回
    fun of(
        quotedAt: String?,
        ageSec: Long?,
    ): String? {
        if (quotedAt == null || ageSec == null || ageSec <= FRESH_SEC) return null
        val quoted = runCatching { OffsetDateTime.parse(quotedAt).toInstant() }.getOrNull() ?: return null
        return quoted.atZone(ZONE).format(FORMAT)
    }
}

/**
 * 商品卡的口径与佣金披露用哪几句（BR-AI-10 及细则、BR-PRICE-17），给文案键。[recommended]：AI 检索出来的推荐卡才披露佣金，用户粘贴链接查返利的卡不加。
 * 「登录查看返利」的卡不带返利那一句。
 */
object AgentDisclaimers {
    const val COMMISSION = "agent.disclaimer.commission"
    private const val LOGIN_REQUIRED = "login_required"
    private val REBATE_KEYS = setOf(DisclaimerKeys.REBATE_ESTIMATE, DisclaimerKeys.REBATE_COMPARE)

    /** 单卡 ⓘ 说明：这张卡下发的口径，推荐卡末尾加佣金披露。 */
    fun ofCard(
        product: JsonObject,
        recommended: Boolean,
    ): List<String> = (keysOf(product) - COMMISSION) + listOfNotNull(COMMISSION.takeIf { recommended })

    /** 整组卡片下面各一次：价格口径（有券、无券混排用通用句）、返利是预估、佣金披露。 */
    fun ofGroup(
        products: List<JsonObject>,
        recommended: Boolean,
    ): List<String> {
        if (products.isEmpty()) return emptyList()
        val keys = products.map(::keysOf)
        return listOfNotNull(
            DisclaimerKeys.listFooterPriceKey(keys),
            DisclaimerKeys.REBATE_ESTIMATE.takeIf { key -> keys.any { key in it } },
            COMMISSION.takeIf { recommended },
        )
    }

    /**
     * 服务端随卡给的键；点购买复核后卡上只换了金额、没有新的键，按此刻显示的状态对上（BR-PRICE-03、BR-PRICE-17）：
     * 券额变成未知就不能再说「券后价」，改用通用句；返利从看不到变成有金额就补上返利是预估的那一句。
     */
    private fun keysOf(product: JsonObject): List<String> {
        val guest = AgentJson.stringOf(product["rebate_basis"]) == LOGIN_REQUIRED
        val couponUnknown = product["coupon_fen"] is JsonNull
        val keys =
            AgentJson
                .arrayOf(product["disclaimer_keys"])
                .orEmpty()
                .mapNotNull { AgentJson.stringOf(it) }
                .map { if (couponUnknown && it == DisclaimerKeys.PRICE_BASIS) DisclaimerKeys.PRICE_BASIS_GENERAL else it }
                .distinct()
                .filterNot { guest && it in REBATE_KEYS }
        if (!ProductCardMapper.provisionalRebate(product) || keys.any { it in REBATE_KEYS }) return keys
        val price = keys.indexOfLast { it == DisclaimerKeys.PRICE_BASIS || it == DisclaimerKeys.PRICE_BASIS_GENERAL }
        return keys.take(price + 1) + DisclaimerKeys.REBATE_ESTIMATE + keys.drop(price + 1)
    }
}

/**
 * 登录卡、绑手机卡的标题与正文（BR-TEXT-14、BR-TEXT-22）。契约卡上没有「问的是什么」，只有服务端给的 fallback_text 说得准，正文用它；
 * 标题只起草了查订单的两句，正文不是查订单那一句时不出标题。
 */
data class AgentAuthCardText(
    val titleKey: String?,
    val body: String,
) {
    companion object {
        fun of(
            phone: Boolean,
            fallback: String,
        ): AgentAuthCardText {
            val orders = AgentDraftTexts.text(if (phone) "agent.need_phone" else "agent.need_login")
            val body = AgentDraftTexts.resolve(fallback).ifBlank { orders }
            val titleKey = if (phone) "agent.card.auth_required.title_bind_phone" else "agent.card.auth_required.title_login"
            return AgentAuthCardText(titleKey.takeIf { body == orders }, body)
        }
    }
}
