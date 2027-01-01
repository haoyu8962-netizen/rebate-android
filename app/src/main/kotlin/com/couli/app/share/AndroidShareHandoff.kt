package com.couli.app.share

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.core.content.FileProvider
import com.couli.app.clipboard.ShareReceiverActivity
import com.couli.feature.product.ShareHandoff
import com.couli.feature.product.SharePayload
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android 系统分享交接（APP-13s F6）：只在用户点【分享】时调用。
 * 1. 把本页显示的同一份图片字节按分享顺序写到应用缓存目录（cacheDir/[ShareFiles.DIR]/<本次>/01.png、02.jpg…），经 FileProvider 换成 content URI；
 * 2. 有图：`ACTION_SEND_MULTIPLE`，`EXTRA_STREAM` 与 `ClipData` 同序，`FLAG_GRANT_READ_URI_PERMISSION`，`EXTRA_TEXT` 带当前文案；没图：`ACTION_SEND` 纯文本；
 * 3. 经 `Intent.createChooser` 拉起系统分享面板（排除本 App 的文本接收入口，免得分享给自己）。
 * 返回已拉起；用户取消、关闭面板不回传（拉起不等于送达）。不复制文案、不改页面状态。
 */
class AndroidShareHandoff(
    private val context: Context,
    private val chooserTitle: String,
    private val current: () -> Boolean = { true },
) : ShareHandoff {
    internal suspend fun prepare(payload: SharePayload): Intent? {
        val uris =
            withContext(Dispatchers.IO) {
                runCatching {
                    ShareFiles.write(File(context.cacheDir, ShareFiles.DIR), payload.images, System.currentTimeMillis()).map { file ->
                        FileProvider.getUriForFile(context, ShareFiles.authority(context), file)
                    }
                }.getOrNull()
            } ?: return null
        val mime = ShareFiles.commonMime(payload.images)
        val send = ShareIntents.send(uris, mime, payload.text)
        val chooser = ShareIntents.chooser(send, chooserTitle, ComponentName(context, ShareReceiverActivity::class.java))
        if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return chooser
    }

    override suspend fun handOff(payload: SharePayload): Boolean {
        // 生成文件期间可能已换号、离页或撤回权限，交给系统前再次检查。
        val chooser = prepare(payload)?.takeIf { current() } ?: return false
        return try {
            context.startActivity(chooser)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}

/** 交给系统分享的 Intent（纯函数，单测核对顺序与标志）。 */
object ShareIntents {
    private const val TEXT_PLAIN = "text/plain"

    /**
     * 有图：ACTION_SEND_MULTIPLE，[uris] 原序进 EXTRA_STREAM 与 ClipData（接收方按任一读取都是同一顺序），授予读权限，EXTRA_TEXT 为文案；
     * 没图：ACTION_SEND，只交文字。
     */
    fun send(
        uris: List<Uri>,
        mime: String,
        text: String,
    ): Intent {
        if (uris.isEmpty()) {
            return Intent(Intent.ACTION_SEND).apply {
                type = TEXT_PLAIN
                putExtra(Intent.EXTRA_TEXT, text)
            }
        }
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            if (text.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, text)
            clipData =
                ClipData(CLIP_LABEL, arrayOf(mime), ClipData.Item(uris.first())).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** 系统选择器（读权限与 ClipData 随系统转给选中的应用）；[exclude] 不出现在面板里；用户选了应用时系统经 [onChosen] 告知。 */
    fun chooser(
        send: Intent,
        title: String,
        exclude: ComponentName?,
        onChosen: IntentSender? = null,
    ): Intent =
        Intent.createChooser(send, title, onChosen).apply {
            exclude?.let { putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(it)) }
            if ((send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    private const val CLIP_LABEL = "couli-share"
}

/** 交接用的临时文件（应用缓存目录，FileProvider 只暴露这一个子目录，见 res/xml/share_paths.xml）。 */
object ShareFiles {
    /** cacheDir 下的子目录名（与 share_paths.xml 的 cache-path 一致）。 */
    const val DIR = "share_handoff"

    /** 旧批次保留时长：超过的在下次交接时删掉（接收方读取通常在几秒内完成）。 */
    private const val STALE_MILLIS = 60L * 60L * 1000L

    fun authority(context: Context): String = context.packageName + AUTHORITY_SUFFIX

    private const val AUTHORITY_SUFFIX = ".shareprovider"

    /** 按顺序写出（01、02…，扩展名按字节判定），返回同序的文件；顺带删掉过期的旧批次。 */
    fun write(
        root: File,
        images: List<ByteArray>,
        now: Long,
    ): List<File> {
        if (images.isEmpty()) {
            dropStale(root, now)
            return emptyList()
        }
        val batch = newBatch(root, now)
        return images.mapIndexed { index, bytes -> add(batch, index, bytes) }
    }

    /** 新的一批（空目录），逐张用 [add] 写入；顺带删掉过期的旧批次。目录建不出来和写文件失败一样抛 [IOException]。 */
    fun newBatch(
        root: File,
        now: Long,
    ): File {
        dropStale(root, now)
        var batch = File(root, now.toString())
        var suffix = 0
        while (batch.exists()) {
            suffix += 1
            batch = File(root, "$now-$suffix")
        }
        if (!batch.mkdirs()) throw IOException("share batch dir")
        return batch
    }

    /** 把第 [index] 张（0 起）写进 [batch]。 */
    fun add(
        batch: File,
        index: Int,
        bytes: ByteArray,
    ): File = File(batch, "%02d.%s".format(index + 1, sniff(bytes).extension)).apply { writeBytes(bytes) }

    private fun dropStale(
        root: File,
        now: Long,
    ) {
        root.listFiles()?.filter { it.isDirectory && now - it.lastModified() > STALE_MILLIS }?.forEach { it.deleteRecursively() }
    }

    fun commonMime(images: List<ByteArray>): String = commonType(images.map(::mime))

    /** 全部同类型时用它，否则用通配的图片类型 [IMAGE_ANY]。 */
    fun commonType(mimes: List<String>): String = mimes.distinct().singleOrNull() ?: IMAGE_ANY

    fun mime(bytes: ByteArray): String = sniff(bytes).mime

    private enum class Kind(
        val mime: String,
        val extension: String,
    ) {
        PNG("image/png", "png"),
        JPEG("image/jpeg", "jpg"),
        GIF("image/gif", "gif"),
        WEBP("image/webp", "webp"),
        UNKNOWN(IMAGE_ANY, "img"),
    }

    @Suppress("MagicNumber") // 文件头的魔数
    private fun sniff(bytes: ByteArray): Kind =
        when {
            bytes.matches(0, 0x89, 0x50, 0x4E, 0x47) -> Kind.PNG
            bytes.matches(0, 0xFF, 0xD8, 0xFF) -> Kind.JPEG
            bytes.matches(0, 0x47, 0x49, 0x46) -> Kind.GIF
            bytes.matches(0, 0x52, 0x49, 0x46, 0x46) && bytes.matches(8, 0x57, 0x45, 0x42, 0x50) -> Kind.WEBP
            else -> Kind.UNKNOWN
        }

    /** 从 [offset] 起的字节依次等于 [values]（按无符号比较）。 */
    private fun ByteArray.matches(
        offset: Int,
        vararg values: Int,
    ): Boolean = size >= offset + values.size && values.indices.all { (this[offset + it].toInt() and BYTE_MASK) == values[it] }

    private const val BYTE_MASK = 0xFF

    internal const val IMAGE_ANY = "image/*"
}
