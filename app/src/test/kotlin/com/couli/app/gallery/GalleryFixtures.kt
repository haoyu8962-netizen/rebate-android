package com.couli.app.gallery

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException

/** 存图用例共用的样例图与替身。 */
internal object GalleryFixtures {
    fun png(
        color: Int = 0xFF3A7AFE.toInt(),
        size: Int = 48,
    ): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                Bitmap
                    .createBitmap(
                        size,
                        size,
                        Bitmap.Config.ARGB_8888,
                    ).apply { eraseColor(color) }
                    .compress(Bitmap.CompressFormat.PNG, 100, out)
            }.toByteArray()

    /** 文件头是 PNG、内容不是。 */
    val BROKEN_PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(64) { 7 }
    val NOT_AN_IMAGE = "<html>busy</html>".encodeToByteArray()
}

/** 只记账的相册：[fail] 为 true 时写不进去（空间不足等）。 */
internal class MemoryAlbum : GalleryAlbum {
    val saved = mutableListOf<Pair<ByteArray, String>>()
    var fail = false

    /** 每次写之前（用例在这里挂起或触发取消）。 */
    var before: suspend () -> Unit = {}

    override suspend fun write(
        bytes: ByteArray,
        mime: String,
        active: () -> Boolean,
        onSaved: () -> Unit,
    ): Boolean {
        before()
        if (fail || !active()) return false
        saved += bytes to mime
        onSaved()
        return true
    }
}

/** 系统相册的本机替身（authority 为 media）：每一条占位都有真实文件，能看到谁还在、是不是已公开。 */
internal class FakeMediaStore : ContentProvider() {
    class Row(
        val values: ContentValues,
        val file: File,
    ) {
        val pending: Boolean get() = values.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 1
    }

    val rows = linkedMapOf<Long, Row>()
    var inserts = 0
    var refuseOpen = false
    var updated = 1

    /** 公开那一步之前（用例在这里触发取消）。 */
    var beforeOpen: () -> Unit = {}

    override fun onCreate() = true

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        inserts += 1
        val id = inserts.toLong()
        rows[id] = Row(ContentValues(values), File.createTempFile("album", null))
        return Uri.withAppendedPath(uri, id.toString())
    }

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        beforeOpen()
        if (refuseOpen) throw FileNotFoundException("no space")
        return ParcelFileDescriptor.open(row(uri).file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int {
        if (updated == 1) row(uri).values.putAll(values)
        return updated
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = if (rows.remove(id(uri))?.file?.delete() == true) 1 else 0

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    private fun id(uri: Uri): Long = checkNotNull(uri.lastPathSegment).toLong()

    private fun row(uri: Uri): Row = rows.getValue(id(uri))
}
