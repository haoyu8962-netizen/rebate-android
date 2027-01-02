package com.couli.core.clientcore

import com.couli.generated.DefaultTexts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 后台下发的文字（BR-TEXT-12）：先 /v1/config 的 texts，再 /v1/dict；都没有或都不能用时交回包内那一句。启动时接进 [DefaultTexts.deliver]。
 * 下发的句子只当纯文字。能替换包内那一句的条件（[replaces]）与后台保存时的校验相同：变量一个不多、一个不少，没有写坏的花括号；另外
 * 《协议名》一个不能少——登录页按它找出可点的协议。
 */
class DeliveredTexts(
    private val configTexts: () -> Map<String, String>,
    private val dictionary: () -> Map<String, String>,
) : DefaultTexts.Delivered {
    override fun text(
        key: String,
        bundled: String,
    ): String? = listOf(configTexts, dictionary).firstNotNullOfOrNull { source -> source()[key]?.takeIf { replaces(it, bundled) } }

    companion object {
        /** 契约 DictText 的长度上限。 */
        const val MAX_LENGTH = 2000
        private val DOCUMENT = Regex("《[^》]*》")

        fun replaces(
            text: String,
            bundled: String,
        ): Boolean =
            text.isNotBlank() && text.length <= MAX_LENGTH && text.none { it.isISOControl() && it != '\n' } &&
                !TextTemplate.hasStrayBrace(text) && TextTemplate.variables(text) == TextTemplate.variables(bundled) &&
                documents(text) == documents(bundled)

        private fun documents(text: String): Set<String> = DOCUMENT.findAll(text).map { it.value }.toSet()
    }
}

/**
 * /v1/dict 的本机缓存（BR-TEXT-12「字典带版本号，客户端按版本缓存」；契约 getDict）：
 * - [sync]：拿到 /v1/config 的 dict_version 后对一次。与缓存的版本不同才取；"0" 表示没有发布字典，不取，缓存也不再用；没同意隐私政策时不取（[allowed]）。
 * - 取不到、形状不对、太大：不用它，缓存照旧；没有缓存就用包内。
 * - 取到的版本不是此刻要的那一版（契约：version 等于 /v1/config 的 dict_version；发布切换时两个接口可能差一版）：同样不用，配置下次被确认时再对。
 * - 切换环境清空（[clear]），在途的结果作废。线程安全。
 */
class TextDictionary(
    private val readFile: () -> String?,
    private val writeFile: (String?) -> Unit,
    /** 入参是已缓存的版本（没有为 null）；回调给响应的 data（JSON 文本），没取到为 null。 */
    private val fetcher: (version: String?, completion: (String?) -> Unit) -> Unit,
    private val allowed: () -> Boolean,
) {
    private class Book(
        val version: String,
        val texts: Map<String, String>,
    )

    private val lock = Any()

    @Volatile private var book: Book? = null
    private var loaded = false
    private var wanted: String? = null

    /** 在途拉取的编号；没有为 null。[clear] 之后旧的编号对不上，结果丢弃。 */
    private var inFlight: Long? = null
    private var sequence = 0L

    /** 键（`<dict>.<code>`）→ 文字。 */
    val texts: Map<String, String> get() = book?.texts.orEmpty()

    val version: String? get() = book?.version

    /** 读本机缓存（只读一次，不联网）。 */
    fun loadLocal() =
        synchronized(lock) {
            if (loaded) return@synchronized
            loaded = true
            book = runCatching { readFile() }.getOrNull()?.let(::parse)
        }

    /** [dictVersion]：此刻生效的 /v1/config 的 dict_version；没有这一项时什么都不做。 */
    @Suppress("ReturnCount") // 没有版本、没有发布、不用取三个出口
    fun sync(dictVersion: String?) {
        if (dictVersion.isNullOrBlank()) return
        if (dictVersion == UNPUBLISHED) {
            if (book != null || synchronized(lock) { inFlight != null }) runCatching { clear() }
            return
        }
        // 在锁外问：隐私状态有自己的锁，它变化时又会反过来调到这里
        val permitted = allowed()
        val id: Long
        val cached: String?
        synchronized(lock) {
            wanted = dictVersion
            cached = version
            if (cached == dictVersion || inFlight != null || !permitted) return
            sequence += 1
            id = sequence
            inFlight = id
        }
        fetch(id, dictVersion, cached)
    }

    /** 清掉缓存与在途的结果。删不掉文件时内存照样清，错误抛给调用方（切换环境的清理据此重试）。 */
    fun clear() =
        synchronized(lock) {
            inFlight = null
            wanted = null
            book = null
            loaded = true
            writeFile(null)
        }

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // 拉取器同步抛错按没取到结算，不让在途标记卡住
    private fun fetch(
        id: Long,
        asked: String,
        cached: String?,
    ) {
        try {
            fetcher(cached) { complete(id, asked, it) }
        } catch (error: Exception) {
            complete(id, asked, null)
        }
    }

    private fun complete(
        id: Long,
        asked: String,
        body: String?,
    ) {
        val next: String?
        synchronized(lock) {
            if (inFlight != id) return
            inFlight = null
            val fresh = body?.let(::parse)?.takeIf { it.version == wanted }
            if (fresh != null) {
                book = fresh
                runCatching { writeFile(body) }
            }
            // 取的途中配置又换了版本：按新的版本再对一次
            next = wanted.takeIf { it != asked }
        }
        sync(next)
    }

    /** 整本判：任何一处形状不对都不用，不挑着用。键按第一个点拆开，没有点的键 code 是空串。 */
    @Suppress("ReturnCount") // 太大、不是对象、版本、items 逐项不合格即 null
    private fun parse(text: String): Book? {
        if (text.length > MAX_SIZE) return null
        val root = ConfigResolver.parseObject(text) ?: return null
        val version = root["version"].string()?.takeIf { it.isNotBlank() && it.length <= MAX_VERSION && it != UNPUBLISHED } ?: return null
        val items = root["items"] as? JsonObject ?: return null
        val texts = HashMap<String, String>()
        for ((dict, codes) in items) {
            for ((code, value) in codes as? JsonObject ?: return null) {
                texts[if (code.isEmpty()) dict else "$dict.$code"] = value.string() ?: return null
            }
        }
        return Book(version, texts)
    }

    private fun Any?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        /** dict_version 的哨兵值：没有发布字典。 */
        const val UNPUBLISHED = "0"

        /** 一本字典最多多少字（全部键都改一遍约十万字）；再大不用。 */
        const val MAX_SIZE = 1_000_000
        private const val MAX_VERSION = 32
    }
}
