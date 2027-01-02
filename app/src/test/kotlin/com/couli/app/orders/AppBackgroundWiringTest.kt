package com.couli.app.orders

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 真正离开 App 时的通知，接线按源码核对：外跳登记（BR-ATTR-21，[AppOrders.onAppBackground]，行为在 BuyRulesMemoryTest）、停掉配置的自动重拉
 * （行为在 ConfigRetryTest）。
 */
class AppBackgroundWiringTest {
    /** 进后台的通知由 MainActivity 给，旋转这类重建不算。 */
    @Test fun theActivityReportsGoingToTheBackground() {
        val source = File("src/main/kotlin/com/couli/app/MainActivity.kt").readText()
        val onStop = source.substringAfter("override fun onStop()").substringBefore("\n    }")
        assertTrue(onStop, "if (!isChangingConfigurations) search.orders?.onAppBackground()" in onStop)
        assertTrue(onStop, "if (!isChangingConfigurations) config.onBackground()" in onStop)
    }
}
