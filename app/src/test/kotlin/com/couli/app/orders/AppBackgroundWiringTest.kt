package com.couli.app.orders

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 外跳登记只认真正离开过 App（BR-ATTR-21）：[AppOrders.onAppBackground] 的接线按源码核对，行为在 BuyRulesMemoryTest。 */
class AppBackgroundWiringTest {
    /** 进后台的通知由 MainActivity 给，旋转这类重建不算。 */
    @Test fun theActivityReportsGoingToTheBackground() {
        val source = File("src/main/kotlin/com/couli/app/MainActivity.kt").readText()
        val onStop = source.substringAfter("override fun onStop()").substringBefore("\n    }")
        assertTrue(onStop, "if (!isChangingConfigurations) search.orders?.onAppBackground()" in onStop)
    }
}
