package com.couli.app

import com.couli.core.router.DeepLinkConfig
import com.couli.generated.InboundCallbacks

/**
 * release：自有 scheme 取契约 apps.json 生成的清单（03 §4.4 深链的兜底写法 `<scheme>://r/<路由名>`），清单声明也由它生成；能从外部打开哪些页面只按入口
 * 矩阵（BR-ID-10），这里不另列。https 主机要等 App Links 能验证，现在一个都不认。
 */
internal fun variantDeepLinkConfig(): DeepLinkConfig =
    DeepLinkConfig(schemes = InboundCallbacks.ANDROID_CUSTOM_SCHEMES, hosts = emptyList())

/** 启动 Intent 清洗后保留的字符串 extra（R1-01）：release 一个都不保留。 */
internal fun variantLaunchExtraAllowlist(): Set<String> = emptySet()
