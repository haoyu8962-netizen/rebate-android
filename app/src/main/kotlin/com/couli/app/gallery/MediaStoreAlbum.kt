package com.couli.app.gallery

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import com.couli.app.R
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 系统相册（Android 10 起的 MediaStore，写自己的图片不需要任何权限）：先建一条 IS_PENDING 的占位（其他应用看不到），写完才公开；
 * 取消、写失败时删掉占位。进程中途被杀留下的占位由系统到期清理。图片放在「图片 / 应用名」相册里。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class MediaStoreAlbum internal constructor(
    private val resolver: ContentResolver,
    private val folder: String,
) : GalleryAlbum {
    @Suppress("TooGenericExceptionCaught", "SwallowedException") // 系统相册服务会抛出各种运行时异常，一律算这张没存成
    override suspend fun write(
        bytes: ByteArray,
        mime: String,
        active: () -> Boolean,
        onSaved: () -> Unit,
    ): Boolean =
        withContext(Dispatchers.IO) {
            try {
                insert(bytes, mime, active, onSaved)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                false
            }
        }

    private fun CoroutineScope.insert(
        bytes: ByteArray,
        mime: String,
        active: () -> Boolean,
        onSaved: () -> Unit,
    ): Boolean {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, placeholder(mime)) ?: return false
        var saved = false
        try {
            copy(bytes, uri, active)
            ensureActive()
            saved = active() && resolver.update(uri, published(), null, null) == 1
        } finally {
            if (!saved) runCatching { resolver.delete(uri, null, null) }
        }
        if (saved) onSaved()
        return saved
    }

    /** 分块写，每块之前核对取消。 */
    private fun CoroutineScope.copy(
        bytes: ByteArray,
        uri: Uri,
        active: () -> Boolean,
    ) {
        val stream = resolver.openOutputStream(uri) ?: throw IOException("no stream")
        stream.use {
            for (offset in bytes.indices step CHUNK) {
                ensureActive()
                if (!active()) return
                it.write(bytes, offset, minOf(CHUNK, bytes.size - offset))
            }
        }
    }

    private fun placeholder(mime: String) =
        ContentValues().apply {
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            // 重名时系统自己加序号
            put(MediaStore.MediaColumns.DISPLAY_NAME, "couli_${System.currentTimeMillis()}" + extension?.let { ".$it" }.orEmpty())
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$folder")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

    private fun published() = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }

    private companion object {
        const val CHUNK = 64 * 1024
    }
}

/** 本机的相册写入口；Android 8、9 写相册要存储权限，本 App 没有声明，返回 null。 */
internal fun galleryAlbum(context: Context): GalleryAlbum? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStoreAlbum(context.contentResolver, context.getString(R.string.app_name))
    } else {
        null
    }
