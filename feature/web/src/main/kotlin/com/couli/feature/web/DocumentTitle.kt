package com.couli.feature.web

private const val BLANK_PAGE = "about:blank"
private const val SCHEME_END = "://"
private val WEB_ADDRESS = Regex("^https?://", RegexOption.IGNORE_CASE)

/**
 * 网页自己的标题；没有时为空串。网页没写 `<title>` 时系统会把地址（带或不带协议）当标题报上来，标题栏不显示网址。
 */
internal fun documentTitle(
    title: String,
    url: String?,
): String {
    val text = title.trim()
    val address = url.orEmpty().substringAfter(SCHEME_END)
    val host = address.takeWhile { it !in "/?#" }
    val isAddress =
        text.equals(BLANK_PAGE, ignoreCase = true) ||
            WEB_ADDRESS.containsMatchIn(text) ||
            (host.isNotEmpty() && text.startsWith(host, ignoreCase = true) && text.drop(host.length).firstOrNull() in ADDRESS_NEXT)
    return if (isAddress) "" else text
}

/** 主机名之后还属于地址的字符；null 为到此结束。 */
private val ADDRESS_NEXT = setOf(null, '/', '?', '#')
