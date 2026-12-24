package com.couli.app.shell

/** 外壳里契约还没有键的文字，待补键后改读 DefaultTexts。 */
internal object ShellDraftTexts {
    // TODO(N-16) 待法务定稿，不得提审：协议链接（书名号与名称照设计稿；契约只有 app_update.privacy_policy「隐私政策」不带书名号）
    const val LINK_PRIVACY_POLICY = "《隐私政策》"

    // TODO(N-16) 待法务定稿，不得提审
    const val LINK_USER_AGREEMENT = "《用户协议》"

    // TODO(N-16) 待法务定稿，不得提审：底部 Tab 名称（HomeGuest / BasicMode）
    const val TAB_HOME = "首页"

    // TODO(N-16) 待法务定稿，不得提审
    const val TAB_AGENT = "AI 助手"

    // TODO(N-38) 代拟：agent.entry.visible=false 时底部 AI 助手 Tab 换成「搜索」（BR-AI-12，APP-10b G32）
    const val TAB_SEARCH = "搜索"

    // TODO(N-16) 待法务定稿，不得提审
    const val TAB_ORDERS = "订单"

    // TODO(N-16) 待法务定稿，不得提审
    const val TAB_ME = "我的"

    // TODO(N-16) 待法务定稿，不得提审：基本模式页【设置】图标按钮的读屏名称（BasicMode aria-label）
    const val SETTINGS_LABEL = "设置"

    // TODO(N-16) 待补契约键：协议版本、更新日期与补同意提交状态
    const val RENEWAL_VERSION = "版本 {version}"
    const val AGREEMENT_UPDATED_DATE = "更新日期 {date}"
    const val RENEWAL_SUBMITTING = "提交中"
    const val RENEWAL_SUBMIT_FAILED = "提交失败，请重试"
    const val RENEWAL_VERSION_CHANGED = "隐私政策已更新，请重试"
}
