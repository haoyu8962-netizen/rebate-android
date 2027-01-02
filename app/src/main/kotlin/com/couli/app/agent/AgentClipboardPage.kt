package com.couli.app.agent

import com.couli.app.clipboard.ClipboardConversation
import com.couli.app.clipboard.ConversationItem
import com.couli.app.clipboard.ConversationResult
import com.couli.core.agent.AgentClipAction
import com.couli.core.agent.AgentClipItem
import com.couli.core.agent.AgentController
import com.couli.core.clipboard.ParseNoticeAction

/** 把剪贴板识别的结果放进此刻的对话（[controller]）。换了对话或控制器之后，之前发起的查询作废（[current]）。 */
internal class AgentClipboardPage(
    private val controller: () -> AgentController?,
) : ClipboardConversation {
    override fun current(): Any? = controller()?.currentPage

    override fun accepts(): Boolean = controller()?.acceptsClip() == true

    override fun begin(): Long? = controller()?.beginClip()

    override fun resume(block: Long): Boolean = controller()?.resumeClip(block) == true

    override fun show(
        block: Long,
        result: ConversationResult,
    ) {
        controller()?.showClip(block, result.items.map(::item), result.count, result.manual)
    }

    override fun cancel(block: Long) {
        controller()?.cancelClip(block)
    }

    private fun item(entry: ConversationItem): AgentClipItem {
        val notice =
            entry.item.notice ?: return AgentClipItem(
                product = entry.item.card,
                title = entry.item.title,
                open = entry.open,
                prefill = entry.item.prefill,
            )
        return AgentClipItem(
            title = entry.item.title,
            text = notice.text,
            detail = notice.detail,
            action =
                when (notice.action) {
                    ParseNoticeAction.SEARCH_BY_NAME -> AgentClipAction.SEARCH_BY_NAME
                    ParseNoticeAction.SEARCH_SIMILAR -> AgentClipAction.SEARCH_SIMILAR
                    ParseNoticeAction.RETRY -> AgentClipAction.RETRY
                    null -> null
                },
            act = entry.act,
        )
    }
}
