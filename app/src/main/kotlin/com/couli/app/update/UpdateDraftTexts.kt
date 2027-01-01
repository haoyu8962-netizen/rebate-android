package com.couli.app.update

/**
 * 强更页的草稿文字：契约 texts.default.json 里还没有键的一处（needs.md N-16），照设计稿 ForceUpdate 逐字放在这里。
 * 有键的（app_update.*、error.10405）一律读 DefaultTexts，不放这里。
 *
 * TODO(N-16) 待契约补「更新内容」标题的键后整文件删除，改读 DefaultTexts；提审前（QA-07）必须替换。
 */
internal object UpdateDraftTexts {
    // TODO(N-16) 不得提审：更新内容卡片标题（ForceUpdate「更新内容」）
    const val NOTES_TITLE = "更新内容"
}
