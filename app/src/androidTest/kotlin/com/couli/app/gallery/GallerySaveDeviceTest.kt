package com.couli.app.gallery

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.trade.OriginalImage
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 真实写入系统相册（MediaStore）：不申请任何权限，写完公开、字节原样；取消不留占位。只写自己专用的相册目录，跑完全部删掉。 */
@RunWith(AndroidJUnit4::class)
class GallerySaveDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val resolver get() = context.contentResolver
    private val collection get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val folder = "couli-device-test-${System.nanoTime()}"

    private val png: ByteArray =
        ByteArrayOutputStream()
            .also { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
            .toByteArray()

    @Before
    fun onlyWhereNoPermissionIsNeeded() {
        assumeTrue("Android 10 起才有", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
    }

    @After
    fun cleanUp() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        rows().forEach { (id, _) -> resolver.delete(ContentUris.withAppendedId(collection, id), null, null) }
        assertTrue("测试写入的图片已删", rows().isEmpty())
    }

    /** 本次目录里的图片：id → 是否还是占位（自己写的占位也查得到）。 */
    @Suppress("DEPRECATION") // setIncludePending 在 Android 10 上只有这一种写法
    private fun rows(): List<Pair<Long, Boolean>> {
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_PENDING)
        val where = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        return resolver
            .query(MediaStore.setIncludePending(collection), columns, where, arrayOf("Pictures/$folder%"), null)
            ?.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to (cursor.getInt(1) == 1)) } }
            .orEmpty()
    }

    @Test
    fun savesTwoImagesAndSkipsTheBadOne() {
        val album = MediaStoreAlbum(resolver, folder)
        val saver = GallerySaver(album, { _, _ -> OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE) })
        val images =
            listOf(
                GalleryImage("https://img.example.test/1.png", png),
                GalleryImage(BAD),
                GalleryImage("https://img.example.test/2.png", png),
            )
        val results = mutableMapOf<Int, GallerySave>()
        runBlocking { saver.save(images) { index, result -> results[index] = result } }
        assertEquals(
            mapOf(0 to GallerySave.Saved, 1 to GallerySave.Failed(GalleryFailure.DOWNLOAD_FAILED), 2 to GallerySave.Saved),
            results,
        )
        val rows = rows()
        assertEquals("两张都已公开", listOf(false, false), rows.map { it.second })
        val stored = resolver.openInputStream(ContentUris.withAppendedId(collection, rows.first().first))?.use { it.readBytes() }
        assertArrayEquals(png, stored)
    }

    @Test
    fun cancellingLeavesNoPendingRow() {
        val album = MediaStoreAlbum(resolver, folder)
        var saved = 0
        runBlocking {
            val scope = CoroutineScope(Dispatchers.Default)
            lateinit var stop: () -> Unit
            var chunks = 0
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    // 写到第二块时取消自己
                    val active = {
                        if (++chunks == 2) stop()
                        true
                    }
                    album.write(ByteArray(BIG), "image/png", active) { saved += 1 }
                }
            stop = { job.cancel() }
            job.start()
            job.join()
            assertTrue(job.isCancelled)
        }
        assertEquals(0, saved)
        assertTrue("占位已删", rows().isEmpty())
    }

    private companion object {
        const val BAD = "https://img.example.test/bad.png"
        const val BIG = 512 * 1024
    }
}
