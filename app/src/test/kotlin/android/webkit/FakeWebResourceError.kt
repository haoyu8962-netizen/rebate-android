package android.webkit

/** 断网错误的替身：[WebResourceError] 的构造函数在 SDK 里只对同包可见，所以放在这个包里。 */
class FakeWebResourceError : WebResourceError() {
    override fun getErrorCode(): Int = WebViewClient.ERROR_HOST_LOOKUP

    override fun getDescription(): CharSequence = "offline"
}
