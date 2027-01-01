package com.couli.app.trade.baichuan

// lint 违反样例（sdk-init-only-in-privacy-gate，D10-3717 Q2 甲）：文件名与放行文件相同，但在 app/src/main 而不在 app/src/baichuanSdk，
// 百川初始化照旧必须被拦（第 7 行）。放行只按完整路径，不按文件名。只是文本样例，不参与编译；tools/ci/verify.sh 证明它会被拦。
internal class AlibcSdkPort(private val application: Any) {
    fun init(callback: Any) {
        AlibcTradeSDK.init(application, hashMapOf<String, Any>(), callback, null)
    }
}
