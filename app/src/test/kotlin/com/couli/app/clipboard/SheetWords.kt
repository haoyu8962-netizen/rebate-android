package com.couli.app.clipboard

/** 识别半屏里只有一件、又没出卡时的那一件；不是这种结果为 null。 */
internal fun ClipboardResult?.only(): LookupItem? = (this as? ClipboardResult.CardList)?.takeIf { it.rows.size == 1 }?.refused?.get(0)

/** 识别半屏里只有一句话时的那一句（文案键）。 */
internal fun ClipboardResult?.said(): String? = only()?.notice?.textKey

/** 识别半屏说这个链接或口令识别不了。 */
internal fun ClipboardResult?.unread(): Boolean = said() == "error.30132"
