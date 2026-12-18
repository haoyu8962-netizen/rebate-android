package com.couli.app.share

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.couli.app.DebugFakeShare
import com.couli.app.DebugMockGate
import com.couli.app.FAKE_SHARE_STATE_FILE
import com.couli.app.routing.ROUTE_OVERRIDE_FILE
import java.io.File

/**
 * 调试面板的分享页开关（APP-13s F1 / F7；src/debugFeatures，Release 不编译）。开发字样，用英文。
 * - 「ProductShare route override」：在路由可用性覆盖文件 files/[ROUTE_OVERRIDE_FILE] 里加 / 删一行 `ProductShare`（与 DeleteAccount 同一个覆盖机制，
 *   APP-13a G01）；统一闸门放行（假服务开关 + 当前环境允许 MOCK_DATA + 环境就绪）时 EntryGuard 把 ProductShare 当作本端可用，详情底栏出现【分享赚】。
 * - 「Share fixture: drop first response」：假分享服务的「服务端已建好、回包丢掉」开关（off → once → always 循环，写 files/[FAKE_SHARE_STATE_FILE]）。
 */
@Composable
internal fun DebugShareSection() {
    val context = LocalContext.current
    var routeOn by remember { mutableStateOf(DebugShareSwitches.routeOverride(context)) }
    TextButton(
        onClick = { routeOn = DebugShareSwitches.setRouteOverride(context, !routeOn) },
        modifier = Modifier.testTag(DEBUG_SHARE_ROUTE_TAG),
    ) {
        Text(text = "Share, Favorites + InviteBackfill preview: " + if (routeOn) "on" else "off")
    }
    var drop by remember { mutableStateOf(DebugShareSwitches.dropMode(context)) }
    TextButton(onClick = { drop = DebugShareSwitches.cycleDrop(context) }, modifier = Modifier.testTag(DEBUG_SHARE_DROP_TAG)) {
        Text(text = "Share fixture: drop first response = $drop")
    }
}

/** 两个开关文件的读写（只给调试面板；替身是否生效另看统一闸门）。 */
internal object DebugShareSwitches {
    private const val ROUTE = AppShare.PRODUCT_SHARE_ROUTE
    private val promotionRoutes = listOf(ROUTE, "ShareHub", "Favorites", "InviteBackfill")
    private val DROP_MODES = listOf("off", "once", "always")

    private fun overrideFile(context: Context): File = File(DebugMockGate.stateDir(context), ROUTE_OVERRIDE_FILE)

    private fun stateFile(context: Context): File = File(DebugMockGate.stateDir(context), FAKE_SHARE_STATE_FILE)

    fun routeOverride(context: Context): Boolean = lines(overrideFile(context)).any { it.trim() == ROUTE }

    /** 打开 / 关闭 ProductShare 的覆盖（保留文件里的其他路由行），返回之后的状态。 */
    fun setRouteOverride(
        context: Context,
        on: Boolean,
    ): Boolean {
        val file = overrideFile(context)
        val others = lines(file).filter { it.trim() !in promotionRoutes && it.isNotBlank() }
        runCatching { file.writeText((if (on) others + promotionRoutes else others).joinToString("\n", postfix = "\n")) }
        return routeOverride(context)
    }

    fun dropMode(context: Context): String =
        lines(stateFile(context))
            .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 } }
            .firstOrNull { it[0].trim() == DebugFakeShare.DROP }
            ?.get(1)
            ?.trim()
            ?.takeIf { it in DROP_MODES } ?: DROP_MODES.first()

    /** off → once → always → off；保留文件里的其他键。返回之后的模式。 */
    fun cycleDrop(context: Context): String {
        val next = DROP_MODES[(DROP_MODES.indexOf(dropMode(context)) + 1) % DROP_MODES.size]
        val file = stateFile(context)
        val others = lines(file).filter { it.isNotBlank() && it.substringBefore('=').trim() != DebugFakeShare.DROP }
        runCatching { file.writeText((others + "${DebugFakeShare.DROP}=$next").joinToString("\n", postfix = "\n")) }
        return dropMode(context)
    }

    private fun lines(file: File): List<String> =
        runCatching { if (file.isFile) file.readLines() else emptyList() }.getOrDefault(emptyList())
}

internal const val DEBUG_SHARE_ROUTE_TAG = "debug_share_route_override"
internal const val DEBUG_SHARE_DROP_TAG = "debug_share_drop_first"
