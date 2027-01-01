package com.couli.app.trade

import com.couli.core.network.SessionIdentity

/**
 * 这次运行里已经知道买不了的商品（BR-PRICE-14、BR-PRICE-08）：只在内存里，不落盘；换账号、退出登录时清空。按平台 + product_key 认，记下服务端给的
 * 错误码。列表与详情读同一份。
 */
interface UnbuyableProducts {
    /** 此刻是哪一次登录（会员或游客）；暂时不知道是谁为 null。给要等一会儿才有结论的调用方先记下，再交给 [record]。 */
    fun session(): Any?

    /** [session]：这个结论是哪一次登录问来的；已经不是那一次就不记。 */
    fun record(
        platform: String,
        productKey: String,
        code: Int,
        session: Any? = session(),
    )

    /** 买不了时的错误码；没有记过为 null。 */
    fun code(
        platform: String,
        productKey: String,
    ): Int?

    fun clear()
}

/** 记录属于当时的会话：每次读写先对一遍 [identity]，账号或登录世代变了就清空；暂时不知道是谁时不读也不记。只在主线程用。 */
internal class SessionUnbuyableProducts(
    private val identity: () -> SessionIdentity,
) : UnbuyableProducts {
    private val codes = mutableMapOf<Pair<String, String>, Int>()
    private var owner: Pair<String?, Long>? = null

    override fun session(): Any? = if (mine()) owner else null

    override fun record(
        platform: String,
        productKey: String,
        code: Int,
        session: Any?,
    ) {
        if (mine() && owner == session) codes[platform to productKey] = code
    }

    override fun code(
        platform: String,
        productKey: String,
    ): Int? = if (codes.isNotEmpty() && mine()) codes[platform to productKey] else null // 列表每张卡都问，没记过就不去读身份

    override fun clear() = codes.clear()

    private fun mine(): Boolean {
        val now = identity()
        if (!now.known) return false
        val session = now.account to now.loginEpoch
        if (owner != session) {
            codes.clear()
            owner = session
        }
        return true
    }
}
