package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.agent.AgentClipAction
import com.couli.core.agent.AgentClipItem
import com.couli.core.agent.AgentController
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** AI 助手页本机查返利结果块的快照：识别中、出卡、识别不了、几件一起（含没有返利、已下架）、断网。数据全是合成样例。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentClipSnapshotTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var frame by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var contentSet = false

    private fun capture(
        state: String,
        fill: (AgentController) -> Unit,
    ) {
        if (!contentSet) {
            contentSet = true
            composeRule.setContent { frame?.invoke() }
        }
        LOOKS.forEach { (name, look) ->
            val kit = AgentUiKit().apply { filing = "模型名称：演示模型\n登记编号：TEST-0001" }
            val base = kit.ui()
            composeRule.runOnIdle {
                val c = kit.controller()
                val ui = AgentPageUi(mapCard = base.mapCard, memory = base.memory, openOrderHelp = {})
                fill(c)
                frame = { key(c.serial) { Frame(c, ui, look) } }
            }
            repeat(ROUNDS) {
                shadowOf(Looper.getMainLooper()).idle()
                composeRule.waitForIdle()
            }
            composeRule.onRoot().captureRoboImage("src/test/snapshots/clip-$state-$name.png")
        }
    }

    @Composable
    private fun Frame(
        controller: AgentController,
        ui: AgentPageUi,
        look: Look,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, look.fontScale),
            LocalProductImageLoader provides AgentUiKit.images,
        ) {
            CouliTheme(darkTheme = look.dark) {
                Box(modifier = Modifier.width(look.widthDp.dp).fillMaxHeight().background(CouliColors.backgroundCanvas)) {
                    AgentScreen(controller, ui)
                }
            }
        }
    }

    private fun AgentController.show(vararg items: AgentClipItem) =
        showClip(checkNotNull(beginClip()), items.toList(), count = items.size, manual = true)

    @Test
    fun loading() = capture("loading") { it.beginClip() }

    @Test
    fun card() = capture("card") { it.show(AgentClipItem(product = CARD, open = {})) }

    @Test
    fun unrecognized() = capture("unrecognized") { it.show(AgentClipItem(text = "这个链接或口令暂时识别不了", action = AgentClipAction.SEARCH_BY_NAME)) }

    @Test
    fun offline() =
        capture("offline") {
            it.show(AgentClipItem(text = "网络不可用", detail = "请检查网络后重试", action = AgentClipAction.RETRY))
        }

    @Test
    fun several() =
        capture("several") {
            it.show(
                AgentClipItem(product = CARD, open = {}),
                AgentClipItem(title = "头戴式降噪耳机", text = "这件商品暂无返利", action = AgentClipAction.SEARCH_SIMILAR),
                AgentClipItem(title = "便携榨汁杯", text = "商品已下架", action = AgentClipAction.SEARCH_SIMILAR),
            )
        }

    private data class Look(
        val dark: Boolean = false,
        val fontScale: Float = 1f,
        val widthDp: Int = 390,
    )

    private companion object {
        const val ROUNDS = 4
        val LOOKS =
            listOf(
                "light" to Look(),
                "dark" to Look(dark = true),
                "font200" to Look(fontScale = 2f),
                "w320-font200" to Look(fontScale = 2f, widthDp = 320),
            )
        val CARD =
            Json.parseToJsonElement(
                """{"product_key":"tb:1","platform":"taobao","title":"儿童保温杯 316 不锈钢带吸管","price_fen":4990,"coupon_fen":2000,""" +
                    """"final_price_fen":2990,"rebate_min_fen":269,"rebate_max_fen":269,"rebate_basis":"normal",""" +
                    """"link_id":"0199a3b4-5c6d-7e8f-9a0b-1c2d3e4f5a70","availability":"ok","cta":{"text_key":"btn.buy.rebate"},""" +
                    """"disclaimer_keys":["price_basis","rebate_estimate"]}""",
            ) as JsonObject
    }
}
