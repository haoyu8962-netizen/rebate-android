package com.couli.app.routing

/**
 * 邀请链接带来的码要预填进哪一页「填写邀请码」。契约 InviteBackfill 的参数不带码，只在进程内经这里交给链接打开的那一页；之后用户自己进这一页是空的，
 * 换了登录也不再给。只在主线程用。
 */
class InvitePrefill {
    private class Waiting(
        val code: String,
        val loginEpoch: Long,
        var entryId: String? = null,
    )

    private var waiting: Waiting? = null

    /** 马上要为邀请链接打开「填写邀请码」；[loginEpoch] 是此刻的登录世代。 */
    fun put(
        code: String,
        loginEpoch: Long,
    ) {
        waiting = Waiting(code, loginEpoch)
    }

    /** 页面 [entryId] 认领自己的预填码：第一个来问的就是链接打开的那一页，之后只给它同一个码（页面重建时再问一次）。 */
    fun claim(
        entryId: String?,
        loginEpoch: Long,
    ): String? {
        val mine = waiting?.takeIf { it.loginEpoch == loginEpoch } ?: return null
        if (mine.entryId == null) mine.entryId = entryId
        return mine.code.takeIf { entryId != null && mine.entryId == entryId }
    }
}
