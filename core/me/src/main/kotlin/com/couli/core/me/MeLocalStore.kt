package com.couli.core.me

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.couli.core.network.RequestSigner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 本任务新增的设备级本机偏好（G03、G28、G29）：SharedPreferences [NAMESPACE]（`couli_me_prefs`），按设备、不按账号。
 * - 通知引导条最近一次关闭的时刻（G28）；
 * - 个性化推荐开关与最近一次切换时刻（G03，缺省打开）。
 *
 * 以上两项只在撤回同意时随 CredentialCleanerRegistry 清空（[clearAll]，AppModule 生产注册）；退出、换账号、会话失效、切换环境、回后台都不清（[MeLocalData]）。
 * 名字故意不以 `couli.` 开头，切换环境的命名空间清理不会抹掉它，也不登记进 preservedAcrossEnvironmentSwitch（brief §3）。
 *
 * 另存一份「更多服务」上次成功的整页（[services]，BR-TEXT-28）：下发内容按人群筛选，所以只留一份、写明属于哪个环境、哪个账号的哪一次登录（只存摘要），
 * 归属对不上就读不出；退出、换账号、会话失效、切换环境时由 App 调 [clearServices]，撤回同意随 [clearAll]。它的「待清理」单独记，补清理时不动
 * 上面两项设备级偏好。
 *
 * 删除要确认落盘（commit 返回 true）；失败时在独立的 [PENDING_NAMESPACE] 里记「待清理」并抛错（撤回清理名单据此保留待清理、下次重试，
 * APP-03a 第 33、38 条，APP-08 第 28、40 条）；有「待清理」时先重试删除，删不掉一律按缺省值读（不读回旧数据）。写入一律 commit。
 */
@SuppressLint("ApplySharedPref", "UseKtx") // 必须 commit 并拿到返回值确认写入（KTX 的 edit(commit = true) 丢掉返回值）
@Suppress("TooManyFunctions") // 每一项读、写、清各一个函数
class MeLocalStore(
    private val prefs: SharedPreferences,
    private val pending: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(NAMESPACE, Context.MODE_PRIVATE),
        context.applicationContext.getSharedPreferences(PENDING_NAMESPACE, Context.MODE_PRIVATE),
    )

    private val mutableOn = MutableStateFlow(readPersonalization())

    /** 个性化推荐开关（缺省打开）。网络线程经 [personalizationOffNow] 读。 */
    val personalizationOn: StateFlow<Boolean> = mutableOn.asStateFlow()

    @Volatile
    private var offNow: Boolean = !mutableOn.value

    /** 网络层每个请求读（线程安全，不碰磁盘）。 */
    fun personalizationOffNow(): Boolean = offNow

    /** 有「待清理」时先重试；仍删不掉为 false（按缺省值读）。 */
    private fun readable(): Boolean = !pending.getBoolean(KEY_PENDING, false) || runCatching { clearAll() }.isSuccess

    fun guideClosedAt(): Long? = if (readable() && prefs.contains(KEY_GUIDE_CLOSED)) prefs.getLong(KEY_GUIDE_CLOSED, 0L) else null

    /** 记下关闭引导条的时刻；写不进返回 false（本次照样收起，下次按没关过）。 */
    fun markGuideClosed(now: Long): Boolean = readable() && prefs.edit().putLong(KEY_GUIDE_CLOSED, now).commit()

    private fun readPersonalization(): Boolean = !readable() || prefs.getBoolean(KEY_PERSONALIZATION, true)

    fun personalizationChangedAt(): Long? =
        if (readable() && prefs.contains(KEY_PERSONALIZATION_AT)) prefs.getLong(KEY_PERSONALIZATION_AT, 0L) else null

    /** 切换个性化（本机先保存，用户意愿优先，brief §2.5）；返回是否落盘。内存与网络头按新值生效（落盘失败也生效，本进程内）。 */
    fun setPersonalization(
        on: Boolean,
        now: Long,
    ): Boolean {
        mutableOn.value = on
        offNow = !on
        return readable() &&
            prefs
                .edit()
                .putBoolean(KEY_PERSONALIZATION, on)
                .putLong(KEY_PERSONALIZATION_AT, now)
                .commit()
    }

    /** 「更多服务」有「待清理」时先补删；仍删不掉为 false（不读旧内容，也不存新的）。 */
    private fun servicesReadable(): Boolean =
        readable() && (!pending.getBoolean(KEY_SERVICES_PENDING, false) || runCatching { clearServices() }.isSuccess)

    /** [owner]（环境 + 账号 + 登录世代）上次成功取到的「更多服务」整页；没有、属于别人都是 null。读出来的内容要重新校验。 */
    fun services(owner: String): String? =
        prefs.takeIf { servicesReadable() && it.getString(KEY_SERVICES_OWNER, null) == digest(owner) }?.getString(KEY_SERVICES, null)

    /** 存着的那一页从服务端取到的时刻（毫秒）；没有记下为 null，有效期无从算起。 */
    fun servicesFetchedAt(): Long? =
        prefs.takeIf { servicesReadable() && it.contains(KEY_SERVICES_FETCHED) }?.getLong(KEY_SERVICES_FETCHED, 0L)

    /** 换成 [owner] 在 [fetchedAt]（毫秒）从服务端取到的 [page]。太大的不存，旧的也不留。 */
    fun saveServices(
        owner: String,
        page: String,
        fetchedAt: Long? = null,
    ) {
        if (page.length > MAX_SERVICES) return clearServices()
        if (!servicesReadable()) return
        val edit = prefs.edit().putString(KEY_SERVICES_OWNER, digest(owner)).putString(KEY_SERVICES, page)
        if (fetchedAt == null) edit.remove(KEY_SERVICES_FETCHED) else edit.putLong(KEY_SERVICES_FETCHED, fetchedAt)
        edit.commit()
    }

    /** 删除「更多服务」并确认落盘；失败记「待清理」并抛错。设备级偏好不动。 */
    fun clearServices() {
        if (SERVICES_KEYS.none(prefs::contains) && !pending.contains(KEY_SERVICES_PENDING)) return
        val edit = prefs.edit()
        SERVICES_KEYS.forEach(edit::remove)
        if (!edit.commit()) {
            pending.edit().putBoolean(KEY_SERVICES_PENDING, true).commit()
            error("more services not cleared")
        }
        unmark(KEY_SERVICES_PENDING)
    }

    /** 清理做完，去掉「待清理」。 */
    private fun unmark(vararg keys: String) {
        val marked = keys.filter(pending::contains)
        if (marked.isEmpty()) return
        val edit = pending.edit()
        marked.forEach(edit::remove)
        check(edit.commit()) { "couli_me_prefs pending flag not cleared" }
    }

    private fun digest(owner: String): String = RequestSigner.sha256Hex(owner.toByteArray())

    /** 撤回同意：全部删除并确认落盘；失败记「待清理」并抛错。内存值立即回到缺省（开）。 */
    fun clearAll() {
        mutableOn.value = true
        offNow = false
        val cleared = prefs.edit().clear().commit()
        if (!cleared) {
            pending.edit().putBoolean(KEY_PENDING, true).commit()
            error("couli_me_prefs not cleared")
        }
        unmark(KEY_PENDING, KEY_SERVICES_PENDING)
    }

    companion object {
        const val NAMESPACE = "couli_me_prefs"
        const val PENDING_NAMESPACE = "couli_me_prefs_pending"
        const val KEY_GUIDE_CLOSED = "guide_bar_closed_at"
        const val KEY_PERSONALIZATION = "personalization_on"
        const val KEY_PERSONALIZATION_AT = "personalization_at"
        private const val KEY_SERVICES_OWNER = "more_services_owner"
        private const val KEY_SERVICES = "more_services_page"
        private const val KEY_SERVICES_FETCHED = "more_services_fetched_at"
        private val SERVICES_KEYS = listOf(KEY_SERVICES_OWNER, KEY_SERVICES, KEY_SERVICES_FETCHED)

        /** 12 格的整页只有几 KB，偏好文件不放大东西。 */
        private const val MAX_SERVICES = 64 * 1024
        private const val KEY_PENDING = "pending_clear"
        private const val KEY_SERVICES_PENDING = "pending_clear_services"

        /** 撤回清理名单里的名字（AppModule 生产注册）。 */
        const val CLEANER = "me_local_prefs"
    }
}
