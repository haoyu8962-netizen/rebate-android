package com.couli.app.trade.baichuan

// lint 违反样例（sdk-init-only-in-privacy-gate，D10-3717 Q2 甲）：和放行文件同一目录、不同文件名，百川初始化照旧必须被拦（第 9 行）。
// 放行只按完整路径，不按目录。只是文本样例，不参与编译；tools/ci/verify.sh 证明它会被拦。
internal object VariantBaichuan {
    fun early(
        application: Any,
        callback: Any,
    ) = AlibcTradeSDK.init(application, hashMapOf<String, Any>(), callback, null)
}
