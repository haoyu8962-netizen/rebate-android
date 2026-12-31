package com.couli.feature.agent

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.couli.core.designsystem.CouliColors
import com.couli.core.designsystem.CouliTheme
import com.couli.core.designsystem.LocalProductImageLoader
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 第 4 批 AI 卡片：商品卡（标记、取价时间、券领完、口径）、六种引导、订单、登录与客服，各四种环境（浅、深、200% 字号、320 宽 200%）。数据全是合成的。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h2400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentCardB4SnapshotTest(
    private val env: String,
    private val dark: Boolean,
    private val font: Float,
    private val width: Int,
) {
    @get:Rule
    val rule = createComposeRule()

    private fun show(
        lines: List<List<String>>,
        lateMs: Long = 0,
    ) {
        val kit = AgentUiKit().apply { now += lateMs }
        val controller = kit.controller()
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, font),
                LocalProductImageLoader provides AgentUiKit.images,
            ) {
                CouliTheme(darkTheme = dark) {
                    Box(
                        Modifier.width(width.dp).fillMaxHeight().background(CouliColors.backgroundCanvas),
                    ) { AgentScreen(controller, kit.ui()) }
                }
            }
        }
        idle()
        lines.forEach {
            rule.runOnIdle { kit.playLines(controller, it, "帮我看看") }
            idle()
        }
    }

    private fun shot(name: String) = rule.onRoot().captureRoboImage("src/test/snapshots/c4-$name-$env.png")

    @Test
    fun products() {
        // 取价超过 60 秒：画面上要有「价格更新于」那一行
        val lines = AgentUiKit.constructed("coupon_gone").take(CARD_LINES).map { it.replace(AGE, "\"age_sec\":300") }
        assertTrue(lines.any { "\"age_sec\":300" in it })
        show(listOf(lines + DONE), lateMs = LATE_MS)
        shot("products")
    }

    @Test
    fun guides() {
        val routes = listOf("Wallet", "WithdrawRecords", "AuthManage", "OrderList", "InviteShare", "Messages")
        show(
            routes.map {
                AgentUiKit.cardLines("page_guide", """{"route":"$it","text_key":"agent.guide.$it"}""")
            },
        )
        shot("guides")
    }

    @Test
    fun access() {
        show(
            listOf(
                AgentUiKit.authCard("login", "agent.need_login"),
                AgentUiKit.authCard("bind_phone", "agent.need_phone"),
                AgentUiKit.authCard("login", "agent.earnings.need_login"),
                AgentUiKit.handoffCard(),
            ),
        )
        shot("access")
    }

    @Test
    fun orders() {
        show(listOf(AgentUiKit.orderCard(), AgentUiKit.orderCard(title = null, other = true)))
        shot("orders")
    }

    private fun idle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
    }

    companion object {
        /** normal 的前几行：meta、工具、正文与第一张商品卡。 */
        private const val CARD_LINES = 6
        private const val DONE = """{"event":"done","id":6,"data":{"finish_reason":"stop","quota_left":20}}"""
        private const val LATE_MS = 180_000L
        private val AGE = Regex("\"age_sec\":\\d+")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun environments(): List<Array<Any>> =
            listOf(
                arrayOf("light", false, 1f, 390),
                arrayOf("dark", true, 1f, 390),
                arrayOf("font200", false, 2f, 390),
                arrayOf("w320-font200", false, 2f, 320),
            )
    }
}
