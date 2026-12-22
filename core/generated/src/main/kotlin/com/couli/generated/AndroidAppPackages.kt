// 生成物，禁止手改；来源 contract.lock（tools/codegen/gen.py 由 contracts/snapshot/ 生成）
package com.couli.generated

/**
 * 外跳目标 App 的 Android 包名（contracts/apps.json apps.<平台>.android.packages；BR-ATTR-27 ① 已装检测只认这张表）。
 * 只收 status 为 verified 的平台；candidate 的平台为空表（已装状态报 unknown，不臆造包名）。
 * 同一批包名写在 core:generated 的 AndroidManifest.xml `<queries>` 里（Android 11+ 包可见性），由 manifest merger 并入 App 清单。
 */
object AndroidAppPackages {
    val byPlatform: kotlin.collections.Map<kotlin.String, kotlin.collections.List<kotlin.String>> =
        linkedMapOf(
            "taobao" to listOf<kotlin.String>(),
            "jd" to listOf<kotlin.String>(),
            "pdd" to listOf<kotlin.String>("com.xunmeng.pinduoduo"),
        )
}
