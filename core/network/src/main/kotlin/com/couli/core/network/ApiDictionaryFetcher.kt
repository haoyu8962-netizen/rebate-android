package com.couli.core.network

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.serialization.json.JsonObject

/**
 * 文字字典的拉取器（BR-TEXT-12；契约 getDict）：在后台线程调 `GET /v1/dict`，带上已缓存的版本（只是提示，服务端总是给整本）。
 * 接口 x-auth=none：不带令牌；设备号按 [RequestHeaderPolicy] 有才带。基本模式与同意前由 [RequestHeaderPolicy] 本地拒绝。
 * code=0 且 data 是对象时给出它的 JSON 文本，其余一律当没取到。
 */
class ApiDictionaryFetcher(
    private val client: () -> ApiClient,
    private val executor: Executor = Executors.newSingleThreadExecutor { Thread(it, "couli-dict-fetch").apply { isDaemon = true } },
) {
    fun fetch(
        version: String?,
        completion: (String?) -> Unit,
    ) {
        executor.execute { completion(fetchNow(version)) }
    }

    /** 阻塞拉取一次（不在主线程调用）。 */
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // 任何异常都当没取到，继续用缓存或包内文字
    fun fetchNow(version: String?): String? =
        try {
            val query = version?.takeIf(PLAIN_VERSION::matches)?.let { "version=$it" }
            ((client().execute(ApiCall(GET_DICT, query = query)) as? ApiResult.Success)?.data as? JsonObject)?.toString()
        } catch (error: Exception) {
            null
        }

    private companion object {
        const val GET_DICT = "getDict"

        /** 版本号是整数串；写不进查询串的怪值就不带。 */
        val PLAIN_VERSION = Regex("[0-9A-Za-z._-]{1,32}")
    }
}
