package com.couli.app

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.couli.app.debug.DebugPanelEntryPoint
import com.couli.app.discovery.HOT_RANK
import com.couli.core.router.RouteRequest
import com.couli.core.router.RouteSource
import dagger.hilt.android.EntryPointAccessors
import kotlinx.serialization.json.JsonObject

/** 调试菜单只选场景，打开仍走应用内路由和原有隐私、版本守卫。 */
@Composable
internal fun DebugRankSection(enabled: Boolean) {
    val context = LocalContext.current
    var selected by remember(enabled) { mutableStateOf(DebugRankPreview.current(context)) }
    var expanded by remember(enabled) { mutableStateOf(false) }
    val allowed = enabled && DebugRankPreview.allowed(context)
    Box {
        TextButton(
            enabled = allowed,
            onClick = { expanded = true },
            modifier = Modifier.testTag("debug_rank_scene"),
        ) {
            val label = if (allowed) selected?.label ?: "off" else "requires TEST + fake server"
            Text("Hot rank preview: $label")
        }
        DropdownMenu(expanded = allowed && expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Off") },
                onClick = {
                    expanded = false
                    DebugRankPreview.stop()
                    selected = null
                },
            )
            RankScene.entries.forEach { scene ->
                DropdownMenuItem(
                    text = { Text(scene.label) },
                    onClick = {
                        expanded = false
                        selected = scene.takeIf { DebugRankPreview.start(context, scene) }
                    },
                )
            }
        }
    }
    if (allowed && selected != null) {
        TextButton(
            onClick = {
                val scene = DebugRankPreview.current(context)
                if (scene != null && DebugRankPreview.start(context, scene)) {
                    EntryPointAccessors
                        .fromApplication(context.applicationContext, DebugPanelEntryPoint::class.java)
                        .appRouting()
                        .router
                        .open(RouteRequest(HOT_RANK, JsonObject(emptyMap()), RouteSource.IN_APP))
                }
                selected = DebugRankPreview.current(context)
            },
            modifier = Modifier.testTag("debug_rank_open"),
        ) {
            Text("Open HotRankList")
        }
    }
}
