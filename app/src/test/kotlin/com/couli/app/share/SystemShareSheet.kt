package com.couli.app.share

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.os.Parcel
import android.service.chooser.ChooserResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull

/** 系统分享面板发给 App 的回调；[chooser] 是 App 交给系统的那个选择器。 */
internal class SystemShareSheet(
    private val context: Context,
    private val chooser: Intent,
) {
    /** 用户选了一个应用。 */
    fun choose() = answer(Intent().putExtra(Intent.EXTRA_CHOSEN_COMPONENT, CHAT).putExtra(Intent.EXTRA_CHOOSER_RESULT, selected()))

    /** Android 15 起带类型的结果：[type] 见 [ChooserResult]，只有选中应用时才带 [app]。 */
    fun answer(
        type: Int,
        app: ComponentName? = null,
    ) = answer(Intent().putExtra(Intent.EXTRA_CHOOSER_RESULT, result(type, app)))

    /** Android 15 起 [Intent.createChooser] 登记的是带结果类型的那一种，两种都认。 */
    private fun answer(result: Intent) {
        val sender =
            listOf(Intent.EXTRA_CHOOSER_RESULT_INTENT_SENDER, Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER)
                .firstNotNullOfOrNull { chooser.getParcelableExtra(it, IntentSender::class.java) }
        assertNotNull("登记了「选了哪个应用」的回调", sender)
        // 面板已经作废时系统照样会发，发不出去也不算错
        runCatching { sender?.sendIntent(context, 0, result, null, null) }
    }

    private fun selected() = result(ChooserResult.CHOOSER_RESULT_SELECTED_COMPONENT, CHAT)

    /** 构造函数不对应用公开，按 Parcelable 的字段顺序造。 */
    private fun result(
        type: Int,
        app: ComponentName?,
    ): ChooserResult {
        val parcel = Parcel.obtain()
        parcel.writeInt(type)
        ComponentName.writeToParcel(app, parcel)
        parcel.writeBoolean(false)
        parcel.setDataPosition(0)
        return ChooserResult.CREATOR.createFromParcel(parcel).also {
            parcel.recycle()
            assertEquals("前提：结果造对了", type to app, it.type to it.selectedComponent)
        }
    }

    companion object {
        val CHAT = ComponentName("com.example.chat", "com.example.chat.Main")
    }
}
