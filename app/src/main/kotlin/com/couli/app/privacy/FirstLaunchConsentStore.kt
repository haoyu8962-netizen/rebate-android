package com.couli.app.privacy

import android.annotation.SuppressLint
import android.content.Context
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.PrivacyStore
import com.couli.generated.ConsentType
import java.util.UUID

/**
 * 一次首启同意里还没报成功的部分（BR-ID-12）。
 * @property id 这一次点击的编号：迟到的结果只认它，不会改到后来的另一次同意。
 * @property atMillis 点击时间，上报的 client_at（不是重试时间）。
 * @property versions 还没报成功的类型（[ConsentType.raw]）→ 点击时的版本；报成功一条去掉一条。
 * @property subject 记在谁名下：null 还没定（那一刻身份读不出，或点完就被杀，下次冷启动补定），空串为设备，其余为点击时已登录账号的标签（账号 id 的哈希）。
 */
data class FirstLaunchConsent(
    val id: String,
    val atMillis: Long,
    val versions: Map<String, Int>,
    val subject: String?,
)

/**
 * 首启同意的待上报标记：独立 SharedPreferences [NAME]，每次写入一次 commit 落盘。名字不以 `couli.` 开头——同隐私决定（couli_privacy），
 * 切换环境不清；撤回同意、进基本模式即清（[ConsentRecordingStore]、AppModule 的撤回清理名单）。
 * 撤回一确认就换成「撤回已确认」（[withdrawConfirmed]）：撤回没做完就被杀的，下次启动由 [ConsentRecordingStore] 接着做完；做完并落盘
 * 才去掉（[withdrawFinished]）。
 * 升级前就同意过的安装没有这个文件：不补编版本，不上报。
 */
@SuppressLint("ApplySharedPref", "UseKtx") // 必须 commit 并拿到返回值
class FirstLaunchConsentStore(
    context: Context,
) {
    /** 同名偏好在进程内是同一个实例，兼作各处共用的锁。 */
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun read(): FirstLaunchConsent? =
        synchronized(prefs) {
            val id = prefs.getString(KEY_ID, null)
            val versions = TYPES.filter(prefs::contains).associateWith { prefs.getInt(it, 0) }
            if (id == null || versions.isEmpty()) return null
            FirstLaunchConsent(id, prefs.getLong(KEY_AT, 0L), versions, prefs.getString(KEY_SUBJECT, null))
        }

    /** 记下新的一次同意（盖掉上一次没报完的）；写不进抛错，同意随之不成立（与隐私决定写不进一致）。 */
    fun record(
        atMillis: Long,
        privacy: Int,
        agreement: Int,
    ) = synchronized(prefs) {
        val saved =
            prefs
                .edit()
                .clear()
                .putString(KEY_ID, UUID.randomUUID().toString())
                .putLong(KEY_AT, atMillis)
                .putInt(ConsentType.PRIVACY.raw, privacy)
                .putInt(ConsentType.AGREEMENT.raw, agreement)
                .commit()
        check(saved) { "保存首启同意的待上报标记失败" }
    }

    /** 定下记在谁名下（只定一次）。 */
    fun bind(
        id: String,
        subject: String,
    ) = synchronized(prefs) {
        val now = read()
        if (now?.id == id && now.subject == null) prefs.edit().putString(KEY_SUBJECT, subject).commit()
    }

    /** 报成功一条；这次同意已经作废或换成新的一次时什么都不做。 */
    fun reported(
        id: String,
        type: String,
    ) = synchronized(prefs) {
        val now = read()
        if (now?.id == id) {
            if (now.versions.keys == setOf(type)) clear() else prefs.edit().remove(type).commit()
        }
    }

    /** 作废；返回是否已落盘（进程内立即生效）。 */
    fun clear(): Boolean = synchronized(prefs) { prefs.edit().clear().commit() }

    /** 只作废待上报标记，「撤回已确认」留着（撤回的清理名单用：那时撤回还没做完）。 */
    fun voidUnreported(): Boolean =
        synchronized(prefs) {
            val editor = prefs.edit()
            (TYPES + listOf(KEY_ID, KEY_AT, KEY_SUBJECT)).forEach(editor::remove)
            editor.commit()
        }

    /** 撤回已确认：作废待上报标记并记下来，撤回做完（[withdrawFinished]）、重新同意（[record]）或进基本模式才去掉。 */
    fun withdrawConfirmed(): Boolean =
        synchronized(prefs) {
            prefs
                .edit()
                .clear()
                .putBoolean(KEY_WITHDRAW, true)
                .commit()
        }

    /** 撤回做完并已落盘。没写成也不要紧：下次启动多提交一次撤回，结果一样。 */
    fun withdrawFinished() = synchronized(prefs) { prefs.edit().remove(KEY_WITHDRAW).commit() }

    /** 撤回确认过、还没做完。 */
    val withdrawUnfinished: Boolean get() = synchronized(prefs) { prefs.getBoolean(KEY_WITHDRAW, false) }

    companion object {
        const val NAME = "couli_consent_report"

        /** 上报的先后。 */
        private val TYPES = listOf(ConsentType.PRIVACY.raw, ConsentType.AGREEMENT.raw)
        private const val KEY_ID = "id"
        private const val KEY_AT = "at_millis"
        private const val KEY_SUBJECT = "subject"
        private const val KEY_WITHDRAW = "withdraw_confirmed"
    }
}

/**
 * 隐私闸门的存储外面加一层（不改 PrivacyGate）：点【同意】时闸门依次写两份协议的版本、时间、决定，这里把版本与时间先留在内存，写决定时才按
 * 「待上报标记 → 版本 → 时间 → 决定」落盘。协议升级后重新同意时旧决定本来就是「已同意」，只比版本：标记没落盘之前不能让新版本先落盘，
 * 否则中途被杀就再也不弹、也没有可报的。标记单独存在不影响是否弹窗，再点一次会被盖掉。进基本模式即作废。
 *
 * 上次撤回已确认、没做完进程就没了：待上报标记那时已作废，同意不能再留着，构造时先提交撤回，清理由闸门冷启动照「待清理」重试。
 *
 * 早先的安装同意过、没存用户协议版本：那时发布过的只有第 1 版，构造时补记 1，否则会无故重弹；不能跟随包内版本，否则包内升级后不会重弹。
 */
class ConsentRecordingStore(
    private val base: PrivacyStore,
    private val report: FirstLaunchConsentStore,
) : PrivacyStore by base {
    private var pendingVersion: String? = null
    private var pendingAgreement: Int? = null
    private var pendingAtMillis: Long? = null

    init {
        if (report.withdrawUnfinished) base.commitWithdrawal()
        if (base.decisionRaw == PrivacyDecision.CONSENTED.raw && base.consentedAgreementVersion == null) {
            // 没写成不拦启动，下次启动再补
            runCatching { base.consentedAgreementVersion = UNRECORDED_AGREEMENT_VERSION }
        }
    }

    /** 先由隐私决定落盘「清理完成」，再去掉「撤回已确认」：前一步没写成时盘上可能还是已同意，要靠后者在下次启动把撤回做完。 */
    override var withdrawalCleanupPending: Boolean
        get() = base.withdrawalCleanupPending
        set(value) {
            base.withdrawalCleanupPending = value
            if (!value) report.withdrawFinished()
        }

    override var consentedVersion: String?
        get() = pendingVersion ?: base.consentedVersion
        set(value) {
            pendingVersion = value
            if (value == null) base.consentedVersion = null
        }

    override var consentedAgreementVersion: Int?
        get() = pendingAgreement ?: base.consentedAgreementVersion
        set(value) {
            pendingAgreement = value
            if (value == null) base.consentedAgreementVersion = null
        }

    override var consentedAtMillis: Long?
        get() = pendingAtMillis ?: base.consentedAtMillis
        set(value) {
            pendingAtMillis = value
            if (value == null) base.consentedAtMillis = null
        }

    override var decisionRaw: String
        get() = base.decisionRaw
        set(value) {
            val consented = value == PrivacyDecision.CONSENTED.raw
            val version = consentedVersion
            val agreement = consentedAgreementVersion
            val atMillis = consentedAtMillis
            pendingVersion = null
            pendingAgreement = null
            pendingAtMillis = null
            if (consented) {
                // 版本与时间取闸门刚写下的那一份，不另取一次
                val privacy = checkNotNull(version?.toIntOrNull()) { "同意时没有隐私政策版本" }
                report.record(
                    atMillis = checkNotNull(atMillis) { "同意时没有点击时间" },
                    privacy = privacy,
                    agreement = checkNotNull(agreement) { "同意时没有用户协议版本" },
                )
                base.consentedAgreementVersion = agreement
                base.consentedVersion = version
                base.consentedAtMillis = atMillis
            }
            base.decisionRaw = value
            if (!consented) report.clear()
        }

    private companion object {
        /** 没存用户协议版本的安装同意的是哪一版。 */
        const val UNRECORDED_AGREEMENT_VERSION = 1
    }
}
