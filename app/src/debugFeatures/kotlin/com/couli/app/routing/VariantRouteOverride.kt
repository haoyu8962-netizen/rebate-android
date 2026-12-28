package com.couli.app.routing

import android.content.Context
import com.couli.app.DebugMockGate
import com.couli.app.DebugRankPreview
import com.couli.app.discovery.HOT_RANK
import java.io.File

/**
 * debug / staging：路由可用性覆盖（APP-13a G01，编排者补充 1）。契约 since.android 已是 1.0.0，DeleteAccount 由 AppRouting 的本地发布闸关门
 * （FU-AND-DELETION-ENTRY-GATE，开门归 APP-13a-OPEN-android），Release 里注销入口全部隐藏；这里给冒烟、设计稿截图与集成测试一个只在非 Release 编译的开关：
 * 状态文件 files/[ROUTE_OVERRIDE_FILE] 每行一个路由名（如 `DeleteAccount`），**并且**统一闸门放行（开关 + MOCK_DATA + 环境就绪，F-X-02）时才生效。
 * 每次调用现读（不缓存）；读取出错按空集。release-scan 查 [ROUTE_OVERRIDE_MARKER]（Release 制品里不得出现）。
 */
internal fun variantRouteOverrides(context: Context): () -> Set<String> {
    val app = context.applicationContext
    val gate = DebugMockGate.of(app)
    return {
        runCatching {
            val preview = DebugRankPreview.current(app)
            if (!gate()) return@runCatching emptySet()
            val file = File(DebugMockGate.stateDir(app), ROUTE_OVERRIDE_FILE)
            val lines = if (file.isFile) file.readLines() else emptyList()
            val routes = lines.map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") && it != HOT_RANK }.toSet()
            if (preview != null) routes + HOT_RANK else routes
        }.getOrDefault(emptySet())
    }
}

/** 覆盖开关的状态文件名，也是 release-scan 查的标记（Release 制品里不得出现）。 */
internal const val ROUTE_OVERRIDE_FILE = "COULI_ROUTE_OVERRIDE_APP13A"

/** release-scan 标记（与 [ROUTE_OVERRIDE_FILE] 同值，便于扫描与自测）。 */
internal const val ROUTE_OVERRIDE_MARKER = ROUTE_OVERRIDE_FILE
