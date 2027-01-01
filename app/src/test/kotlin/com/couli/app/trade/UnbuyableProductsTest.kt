package com.couli.app.trade

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.search.BuyRulesHost
import com.couli.app.search.BuyRulesHost.Companion.item
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 这次运行里买不了的商品（BR-PRICE-14）：按平台与商品认，换账号、退出时清空。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36], qualifiers = "w390dp-h956dp-xhdpi")
class UnbuyableProductsTest {
    @get:Rule val rule = createComposeRule()
    private val host by lazy { BuyRulesHost(rule) }
    private val products get() = host.trade.unbuyable

    @After fun close() = host.close()

    private fun recorded() {
        host.api.items = listOf(item("jd:1"))
        host.search()
        rule.runOnIdle {
            products.record("jd", "jd:1", 30121)
            products.record("taobao", "tb:1", 30141)
            assertEquals(30121, products.code("jd", "jd:1"))
            assertEquals(30141, products.code("taobao", "tb:1"))
        }
    }

    @Test fun eachProductKeepsItsOwnCode() {
        recorded()
        rule.runOnIdle {
            assertNull("别的平台上同名的不算", products.code("pdd", "jd:1"))
            assertNull("没记过的不算", products.code("jd", "jd:2"))
            products.record("jd", "jd:1", 30141)
            assertEquals("以最近一次为准", 30141, products.code("jd", "jd:1"))
            products.clear()
            assertNull(products.code("jd", "jd:1"))
            assertNull(products.code("taobao", "tb:1"))
        }
    }

    @Test fun signingOutClearsEverything() {
        recorded()
        host.signOut()
        rule.runOnIdle {
            assertNull(products.code("jd", "jd:1"))
            assertNull(products.code("taobao", "tb:1"))
        }
    }

    @Test fun switchingTheEnvironmentClearsEverything() {
        recorded()
        rule.runOnIdle {
            host.trade.clearForEnvironmentSwitch()
            assertNull(products.code("jd", "jd:1"))
            assertNull(products.code("taobao", "tb:1"))
        }
    }

    @Test fun anotherAccountStartsEmpty() {
        recorded()
        host.switchTo("member-b")
        rule.runOnIdle {
            assertNull(products.code("jd", "jd:1"))
            products.record("jd", "jd:1", 30141)
            assertEquals("新账号自己的照常记", 30141, products.code("jd", "jd:1"))
        }
    }
}
