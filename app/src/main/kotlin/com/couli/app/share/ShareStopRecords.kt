package com.couli.app.share

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.feature.trade.webCodeAccountTag
import java.util.UUID
import java.util.WeakHashMap

/**
 * 各账号、各平台最近一次得知返利停用（30153；BR-ID-17、BR-ATTR-10）的标识，App 进程重启之后还在。每次停用换一个随机标识；幂等键发出时把当时的标识
 * 记在旁边，恢复时和现在的一致才沿用。系统存下的页面状态可能比得知停用还早，所以不靠删掉页面里的键。
 * - 账号只存标签（用户 id 的哈希）。退出登录、换账号都不清：同一个人再登录，停用之前的键仍然不能用。
 * - 最多 [MAX_RECORDS] 条，超出的去掉最早的，只留下它的标识作共用标识 [SHARED]：没有自己记录的账号按它核对，所以被去掉的账号更早的键也不会放行；
 *   代价是从没停用过的账号恢复更早的页面时会换一次新键。
 * - 读不出来按停用过算（[current] 为 null，存着的键都不用）；写不进文件（返回失败或抛错）时这一次运行里以内存里那份为准（[Unsaved]），
 *   下一次写成功时一起写进去；一直没写成功，进程没了就不知道这次停用。
 * 切换环境时随命名空间清掉；撤回同意见 [forgetAccounts]。
 */
internal class ShareStopRecords(
    private val prefs: SharedPreferences?,
) {
    /** 没有给 [prefs] 时一直记在这里，只在这一次运行里有效。 */
    private val unsaved = if (prefs == null) Unsaved() else synchronized(pending) { pending.getOrPut(prefs, ::Unsaved) }

    /** 现在的标识；没有停用过为空串，读不出来为 null。 */
    fun current(
        platform: String,
        account: String?,
    ): String? = runCatching { read() }.getOrNull()?.let { it[slot(platform, account)] ?: it[SHARED].orEmpty() }

    /** 又得知一次停用：换新的标识，返回之前已经写进文件。 */
    fun renew(
        platform: String,
        account: String?,
    ) {
        val slot = slot(platform, account)
        val mark = newMark()
        runCatching {
            // 读、改、写是一步：同时来的另一次停用或撤回不会被盖掉
            synchronized(unsaved) {
                // 原来的读不出来：别的账号停用过没有也不知道了，都按停用过算
                val known = runCatching { read() }.getOrDefault(mapOf(SHARED to mark))
                val rows = (known - slot - SHARED + (slot to mark)).toList()
                val shared = rows.dropLast(MAX_RECORDS).lastOrNull()?.second ?: known[SHARED]
                write(listOfNotNull(shared?.let { SHARED to it }) + rows.takeLast(MAX_RECORDS))
            }
        }
    }

    /** 撤回同意（BR-ID-13）：各账号的记录都删掉，只留一个和账号无关的标识，撤回之前的键不会因此又能用。没写进文件就抛错，由隐私闸门再清。 */
    fun forgetAccounts() {
        val saved =
            synchronized(unsaved) {
                val nothing = runCatching { read().isEmpty() }.getOrDefault(false)
                nothing || write(listOf(SHARED to newMark()))
            }
        check(saved) { "分享页停用记录的清除未落盘" }
    }

    /** 平台与账号标签 → 标识，越晚停用的越靠后。 */
    private fun read(): Map<String, String> {
        val text = unsaved.text ?: prefs?.getString(KEY, null).orEmpty()
        return text.lines().filter(String::isNotEmpty).associate { it.substringBefore(' ') to it.substringAfter(' ') }
    }

    // 必须用 commit()：进程随时可能被收走，apply() 可能还没写完
    @SuppressLint("ApplySharedPref")
    private fun write(rows: List<Pair<String, String>>): Boolean {
        val text = rows.joinToString("\n") { (slot, mark) -> "$slot $mark" }
        unsaved.text = text
        if (prefs == null) return true
        val saved = prefs.edit().putString(KEY, text).commit()
        if (saved) unsaved.text = null
        return saved
    }

    private fun slot(
        platform: String,
        account: String?,
    ): String = "$platform:${webCodeAccountTag(account.orEmpty())}"

    private fun newMark(): String = UUID.randomUUID().toString()

    /** 该写进文件、还没写成功的全部记录；没有为 null，以文件为准。 */
    private class Unsaved {
        @Volatile var text: String? = null
    }

    private companion object {
        /** 同一份文件在一次运行里共用一份：撤回同意另建的实例也要看得到、清得掉。 */
        val pending = WeakHashMap<SharedPreferences, Unsaved>()

        const val KEY = "stops"
        const val SHARED = "shared"
        const val MAX_RECORDS = 32
    }
}

/** 分享商品页的停用记录存在哪里；切换环境时随 couli. 命名空间清理。 */
internal fun shareStopPreferences(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(CouliPreferenceNamespaces.SHARE_STOPS, Context.MODE_PRIVATE)
