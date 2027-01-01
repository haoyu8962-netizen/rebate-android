package com.couli.app.update

import com.couli.core.update.UpdateCheckResult
import com.couli.core.update.UpdateState
import com.couli.core.update.UpdateStatus

/** 强更页与可关闭提示的界面状态（只给页面用例与截图用）。 */
internal object UpdatePagesKit {
    const val TITLE = "凑狸 2.1.0 来了"
    const val NOTES = "  订单页可以按平台筛选\n\n修复图片偶尔加载不出来的问题  "
    val lines = listOf("订单页可以按平台筛选", "修复图片偶尔加载不出来的问题")
    val actions = ForceUpdateActions(onGoStore = {}, onRetry = {}, onPrivacyPolicy = {}, onDeleteAccount = {})

    fun force(
        title: String? = null,
        notes: String? = null,
        unavailable: Boolean = false,
    ) = UpdateUi(
        state = UpdateState(UpdateStatus.BELOW_MIN.raw, showPrompt = false, targetVersion = "2.0.0"),
        result = result(title, notes, recommended = "2.0.0"),
        forceUnavailable = unavailable,
    )

    /** 接口返回 10405、版本检查还没有结果。 */
    fun forceWithoutResult() = force().copy(result = null)

    fun prompt(
        title: String? = null,
        notes: String? = null,
        recommended: String? = "2.0.0",
    ) = UpdateUi(
        state = UpdateState(UpdateStatus.BELOW_RECOMMENDED.raw, showPrompt = true, targetVersion = "2.1.0"),
        result = result(title, notes, recommended),
    )

    private fun result(
        title: String?,
        notes: String?,
        recommended: String?,
    ) = UpdateCheckResult(
        minSupported = "2.0.0",
        recommended = recommended,
        latest = "2.1.0",
        defaultStore = "huawei",
        stores = emptyList(),
        updateTitle = title,
        updateNotes = notes,
    )
}
