package com.couli.core.config

/**
 * 运行环境（02 §3.2、03 §3.6）。Release 只内置 [PROD] 的地址，不能切换；
 * local / test / staging 的地址只在 debug、staging 构建的 src/debugFeatures 里（[ProdEndpoints] 之外没有地址）。
 */
enum class AppEnvironment(
    val key: String,
) {
    LOCAL("local"),
    TEST("test"),
    STAGING("staging"),
    PROD("prod"),
    ;

    companion object {
        fun fromKey(key: String?): AppEnvironment? = entries.firstOrNull { it.key == key }
    }
}

/**
 * 一个环境的服务地址。[streamBaseUrl] 是流式（Agent SSE）入口；null 表示没有单独入口、缺省等于 [apiBaseUrl]
 * （agent-transport-vectors G15）。STAGING（debugFeatures 的环境表）与 PROD 有单独入口，LOCAL / TEST 没有。
 */
data class EnvironmentEndpoints(
    val environment: AppEnvironment,
    val apiBaseUrl: String,
    val h5BaseUrl: String,
    val streamBaseUrl: String? = null,
)

/**
 * 生产环境地址：规划/02 §3.4 域名表的正式子域（主域 couliapp.com）。Agent 接口只由 stream 子域提供，所以必须给 streamBaseUrl。
 * 深链 l. 子域不在这里：入站声明只由契约 apps.json 生成（CSB-11）；桥白名单与分享域名由 /v1/config 下发。
 */
object ProdEndpoints {
    val endpoints: EnvironmentEndpoints =
        EnvironmentEndpoints(
            environment = AppEnvironment.PROD,
            apiBaseUrl = "https://api.couliapp.com",
            h5BaseUrl = "https://h5.couliapp.com",
            streamBaseUrl = "https://stream.couliapp.com",
        )
}
