package com.couli.feature.product

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 要存进系统相册的一张：[bytes] 是本页已经取到的原始字节，没取到为 null（由 App 去下载）。 */
class ShareSaveImage(
    val url: String,
    val bytes: ByteArray?,
)

/**
 * 存图到系统相册（App 给）。逐张有结果就调一次 onResult（下标、存成没有，可能在后台线程）；没有调到的是中途取消的，
 * 取消时已经存成的也都报过。本机存不了时 App 不给这一项，页面不显示【保存图片】。
 */
fun interface ShareImageSaver {
    suspend fun save(
        images: List<ShareSaveImage>,
        onResult: (index: Int, saved: Boolean) -> Unit,
    )
}

/** 一次保存的张数（埋点与提示用同一份）。 */
data class ShareSaveCount(
    val total: Int,
    val succeeded: Int,
    val failed: Int,
) {
    val cancelled: Int get() = total - succeeded - failed

    /** 按实际存成的张数提示（BR-TEXT-14 表 C）：0 张一律是失败，不说已保存。 */
    fun notice(): Pair<String, Map<String, String>> =
        when (succeeded) {
            0 -> ShareKeys.SAVE_FAILED to emptyMap()
            total -> ShareKeys.SAVED to mapOf("n" to total.toString())
            else -> ShareKeys.SAVE_PARTIAL to mapOf("succeeded" to succeeded.toString(), "total" to total.toString())
        }
}

/**
 * 【保存图片】的执行（F-SHARE-12，BR-TEXT-14 表 C share.save_images）：保存勾选的图，进行中的重复点击不算；这一次进页已经存成的不再存，
 * 全部存过时只提示；存失败的不算存过。离开页面即取消。[onFinished] 每次保存结束调一次（含取消）；取消的不出提示。只在主线程使用。
 */
class ShareSaveRunner(
    private val scope: CoroutineScope,
    private val saver: () -> ShareImageSaver?,
    private val bytes: (String) -> ByteArray?,
    private val notify: (key: String, vars: Map<String, String>) -> Unit,
    private val onFinished: (ShareSaveCount) -> Unit,
) {
    private val saved = mutableSetOf<String>()
    private var job: Job? = null
    private val mutableSaving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = mutableSaving.asStateFlow()

    /** [one]：大图里的【保存这张】，存过时说的是这一张。 */
    fun save(
        urls: List<String>,
        one: Boolean = false,
    ) {
        val target = saver()
        if (mutableSaving.value || target == null || urls.isEmpty()) return
        val fresh = urls.distinct().filter { it !in saved }
        if (fresh.isEmpty()) return notify(if (one) ShareKeys.SAVE_DEDUP_ONE else ShareKeys.SAVE_DEDUP_ALL, emptyMap())
        mutableSaving.value = true
        job = scope.launch { run(target, fresh) }
    }

    fun cancel() {
        job?.cancel()
    }

    private suspend fun run(
        target: ShareImageSaver,
        urls: List<String>,
    ) {
        val results = arrayOfNulls<Boolean>(urls.size)
        try {
            target.save(urls.map { ShareSaveImage(it, bytes(it)) }) { index, ok -> results[index] = ok }
        } finally {
            urls.filterIndexedTo(saved) { index, _ -> results[index] == true }
            mutableSaving.value = false
            onFinished(count(results))
        }
        val count = count(results)
        if (count.cancelled == 0) count.notice().let { (key, vars) -> notify(key, vars) }
    }

    private fun count(results: Array<Boolean?>) = ShareSaveCount(results.size, results.count { it == true }, results.count { it == false })
}
