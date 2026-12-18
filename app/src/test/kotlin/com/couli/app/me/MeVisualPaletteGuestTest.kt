package com.couli.app.me

import android.app.Application
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.product.commonLayout
import com.couli.app.product.outerBounds
import com.couli.app.product.productPixels
import com.couli.app.product.textLayout
import com.couli.core.me.MeLevel
import com.couli.feature.me.MeTags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h1032dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MeVisualPaletteGuestTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { MeVisualTestHost(rule) }

    @After fun close() = host.close()

    @Test fun m13GuestPaddingTitleAndButtonGapMatchDrawing() {
        host.env.identityFlow.value = host.env.identity().copy(level = MeLevel.GUEST, account = null)
        host.launch()
        // B4 定稿：游客卡改成居中的一列（头像、标题与说明、按钮），标题放大到 20/700（原 17/600），按钮收窄成胶囊并居中
        val title = rule.onNodeWithText("还没有登录", useUnmergedTree = true)
        assertEquals(
            20f,
            title
                .textLayout()
                .layoutInput.style.fontSize.value,
            0f,
        )
        assertEquals(
            700,
            title
                .textLayout()
                .layoutInput.style.fontWeight!!
                .weight,
        )
        val button = rule.meTag(MeTags.ME_LOGIN)
        val column = commonLayout(title.fetchSemanticsNode().layoutInfo, button.fetchSemanticsNode().layoutInfo)
        val avatar = outerBounds(column.meChildren()[0])
        val texts = outerBounds(column.meChildren()[1])
        val card = outerBounds(column)
        assertMeDp(24f, avatar.top - card.top, title.meDensity())
        assertMeDp(16f, texts.top - avatar.bottom, title.meDensity())
        assertMeDp(16f, button.meBounds().top - texts.bottom, title.meDensity())
        assertMeDp(0f, button.meBounds().center.x - card.center.x, title.meDensity())
        assertTrue("登录按钮最宽 256", button.meBounds().width / title.meDensity() <= 256.5f)
        host.assertReads(0)
    }

    @Test fun m19DarkHeroRetainsSolidAndInverseButtonAndTextTokens() {
        host.launch(dark = true)
        val hero = rule.meTag(MeTags.ME_BALANCE)
        val button = rule.meTag(MeTags.ME_WITHDRAW)
        val pixels = rule.productPixels()
        val d = hero.meDensity()
        val h = hero.meBounds()
        val b = button.meBounds()
        assertEquals(host.solid.toArgb(), pixels.getPixel(h.center.x.toInt(), (h.top + 4 * d).toInt()))
        assertEquals(android.graphics.Color.WHITE, pixels.getPixel((b.left + 16 * d).toInt(), (b.top + 8 * d).toInt()))
        assertEquals(
            host.primary,
            rule
                .meTag(MeTags.ME_NICKNAME)
                .textLayout()
                .layoutInput.style.color,
        )
        assertEquals(
            host.secondary,
            rule
                .meTag(MeTags.ME_INVITER)
                .textLayout()
                .layoutInput.style.color,
        )
        assertEquals(
            androidx.compose.ui.graphics.Color.White,
            rule
                .onNodeWithText("¥12.34", useUnmergedTree = true)
                .textLayout()
                .layoutInput.style.color,
        )
    }
}
