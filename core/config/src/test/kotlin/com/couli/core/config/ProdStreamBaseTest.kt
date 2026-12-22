package com.couli.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 生产地址（规划/02 §3.4 域名表）：api / h5 / stream 三个确切子域。Agent 接口只由 stream 入口提供，所以 PROD 从正式域名起设流式入口
 * （取代 FU-X-STAGING-HOSTS 时 prod 域名还是占位、暂不设的写法，D10-598 ①）；字段缺省仍为 null。main 源码集，release 构建同样成立。
 */
class ProdStreamBaseTest {
    @Test fun prodUsesTheOfficialSubdomains() {
        val prod = ProdEndpoints.endpoints
        assertEquals(AppEnvironment.PROD, prod.environment)
        assertEquals("https://api.couliapp.com", prod.apiBaseUrl)
        assertEquals("https://h5.couliapp.com", prod.h5BaseUrl)
        assertEquals("https://stream.couliapp.com", prod.streamBaseUrl)
    }

    @Test fun prodHasNoPlaceholderOrStagingAddress() {
        val prod = ProdEndpoints.endpoints
        listOfNotNull(prod.apiBaseUrl, prod.h5BaseUrl, prod.streamBaseUrl).forEach {
            assertFalse("PROD 不得再是 .invalid 占位：$it", it.contains(".invalid"))
            assertFalse("PROD 不得指向 couliapp.cn（staging 与分享页域名）：$it", it.contains("couliapp.cn"))
        }
    }

    @Test fun streamBaseDefaultsToNull() {
        assertNull(EnvironmentEndpoints(AppEnvironment.TEST, "https://api.example.test", "https://h5.example.test").streamBaseUrl)
    }
}
