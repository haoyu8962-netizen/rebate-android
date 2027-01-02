package com.couli.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.generated.DefaultTexts
import com.couli.generated.DesignTokens
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 标题前的平台文字标签（BR-TEXT-14 表 C `platform.tag.*`、BR-PROD-10）：四种实底，天猫只换字，认不出的平台退回描边。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w390dp-h914dp-xxhdpi")
class PlatformTitleTagTest {
    @get:Rule val rule = createComposeRule()

    @get:Rule val folder = TemporaryFolder()

    private val texts = ProductCardTexts { mapOf("platform.taobao" to "淘宝", "platform.jd" to "京东")[it].orEmpty() }

    private fun map(
        platform: String,
        shopType: String?,
    ): ProductCardData {
        val shop = shopType?.let { ""","shop_type":$it""" }.orEmpty()
        val raw = """{"platform":"$platform","title":"牛奶","price_fen":3990,"coupon_fen":0,"final_price_fen":3990$shop}"""
        return ProductCardMapper.map(Json.parseToJsonElement(raw).jsonObject, texts, nowMillis = 0L).data
    }

    @Test
    fun onlyATaobaoTmallShopIsLabelledTmallAndItsPlatformStaysTaobao() {
        listOf(
            Triple("taobao", "\"tmall\"", "天猫"),
            Triple("taobao", "\"taobao\"", "淘宝"),
            Triple("taobao", null, "淘宝"),
            Triple("taobao", "null", "淘宝"),
            Triple("taobao", "\"new_kind\"", "淘宝"),
            Triple("jd", "\"tmall\"", "京东"),
        ).forEach { (platform, shop, label) ->
            val data = map(platform, shop)
            assertEquals("$platform / $shop 标签", label, data.platformName)
            assertEquals("$platform / $shop 购买与图标用的平台编码不变", platform, data.platformCode)
        }
    }

    @Test
    fun whiteTextIsReadableOnEveryTagInBothThemes() {
        val white = Color.White.luminance() + CONTRAST_OFFSET
        listOf(DesignTokens.colors, DesignTokens.colorsDark).forEach { theme ->
            listOf("taobao", "tmall", "jd", "pdd").forEach { name ->
                val ratio = white / (parseHexColor(theme.getValue("platform.tag.$name")).luminance() + CONTRAST_OFFSET)
                assertTrue("$name 白字对比度 $ratio", ratio >= MIN_CONTRAST)
            }
        }
    }

    /** 「天猫」两个字可以在后台改（BR-TEXT-12）：新字和包内原来的字都用天猫的底色，不落到淘宝或描边。 */
    @Test
    fun theTmallColourFollowsBothTheDeliveredAndTheBundledName() {
        DefaultTexts.deliver(DefaultTexts.Delivered { key, _ -> "猫店".takeIf { key == ProductCardKeys.TAG_TMALL } })
        try {
            rule.setContent {
                CouliTheme {
                    Column {
                        Box(Modifier.testTag("delivered")) { BadgedTitle("猫店", "牛奶", platformCode = "taobao") }
                        Box(Modifier.testTag("bundled")) { BadgedTitle("天猫", "牛奶", platformCode = "taobao") }
                        Box(Modifier.testTag("taobao")) { BadgedTitle("淘宝", "牛奶", platformCode = "taobao") }
                    }
                }
            }
            val tmall = parseHexColor(DesignTokens.colors.getValue("platform.tag.tmall")).toArgb()
            val painted =
                listOf("delivered", "bundled", "taobao").associateWith { tag ->
                    val image = rule.fx05aPixels(tag, folder.root)
                    image.getRGB(0, 0, image.width, image.height, null, 0, image.width).any { it == tmall }
                }
            assertEquals(mapOf("delivered" to true, "bundled" to true, "taobao" to false), painted)
        } finally {
            DefaultTexts.deliver(null)
        }
    }

    @Test
    fun aMissingPlatformNameLeavesJustTheTitle() {
        rule.setContent { CouliTheme { BadgedTitle(platformName = "", title = "牛奶") } }
        rule.onNodeWithTag(TITLE_ELLIPSIS_TAG).assertContentDescriptionEquals("牛奶")
    }

    @Test
    fun light() = snapshot("light", dark = false)

    @Test
    fun dark() = snapshot("dark", dark = true)

    @Test
    @Config(fontScale = 2f)
    fun largeFont() = snapshot("font200", dark = false)

    private fun snapshot(
        name: String,
        dark: Boolean,
    ) {
        val long = "全脂纯牛奶 250ml × 24 盒 整箱装 早餐奶 学生奶"
        rule.setContent {
            CouliTheme(darkTheme = dark) {
                Column(
                    Modifier
                        .width(240.dp)
                        .background(CouliColors.backgroundSurface)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BadgedTitle("淘宝", long, platformCode = "taobao")
                    BadgedTitle("天猫", long, platformCode = "taobao")
                    BadgedTitle("京东", long, platformCode = "jd")
                    BadgedTitle("拼多多", long, platformCode = "pdd")
                    BadgedTitle("唯品会", long, platformCode = "vip")
                    BadgedTitle("新平台", long, platformCode = "new_platform")
                    // 旧调用只给名字，也认得出
                    BadgedTitle("天猫", long, style = CouliTextStyles.bodySemibold)
                }
            }
        }
        rule.onRoot().captureRoboImage("src/test/snapshots/PlatformTitleTag_$name.png")
    }

    private companion object {
        const val CONTRAST_OFFSET = 0.05f
        const val MIN_CONTRAST = 4.5f
    }
}
