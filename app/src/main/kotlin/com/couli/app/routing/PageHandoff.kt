package com.couli.app.routing

/**
 * 交给马上要打开的那一页的东西（契约的路由参数里不带它，只在进程内经这里转手）。只给打开它的那一页；之后用户自己进同一种页面拿不到，换了登录也不再给。
 * 只在主线程用。
 */
class PageHandoff<T : Any> {
    private class Waiting<T>(
        val value: T,
        val loginEpoch: Long,
        var entryId: String? = null,
    )

    private var waiting: Waiting<T>? = null

    /** 马上要打开那一页；[loginEpoch] 是此刻的登录世代。 */
    fun put(
        value: T,
        loginEpoch: Long,
    ) {
        waiting = Waiting(value, loginEpoch)
    }

    /** 页面 [entryId] 认领给自己的东西：第一个来问的就是刚打开的那一页，之后只给它同一份（页面重建时再问一次）。 */
    fun claim(
        entryId: String?,
        loginEpoch: Long,
    ): T? {
        val mine = waiting?.takeIf { it.loginEpoch == loginEpoch } ?: return null
        if (mine.entryId == null) mine.entryId = entryId
        return mine.value.takeIf { entryId != null && mine.entryId == entryId }
    }
}
