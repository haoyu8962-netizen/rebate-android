package com.couli.app.gallery

import android.app.Application
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** 写系统相册：占位 → 写完 → 公开；没公开的一律删掉，不留半成品（规划/03 §4.5 RA-05）。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class MediaStoreAlbumTest {
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val store: FakeMediaStore = Robolectric.buildContentProvider(FakeMediaStore::class.java).create(MediaStore.AUTHORITY).get()
    private val album = MediaStoreAlbum(application.contentResolver, "凑狸")
    private val bytes = ByteArray(200_000) { it.toByte() }

    private suspend fun write(
        onSaved: () -> Unit = {},
        active: () -> Boolean = { true },
    ) = album.write(bytes, "image/png", active, onSaved)

    @Test
    fun aSavedImageIsPublishedWithTheSameBytesInTheAppAlbum() =
        runBlocking {
            var reported = 0
            assertTrue(write({ reported += 1 }))
            assertEquals(1, reported)
            val row = store.rows.values.single()
            assertFalse("写完才公开", row.pending)
            assertArrayEquals(bytes, row.file.readBytes())
            assertEquals("Pictures/凑狸", row.values.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
            assertEquals("image/png", row.values.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        }

    @Test
    fun itStaysPendingWhileBeingWritten() =
        runBlocking {
            var pending = false
            store.beforeOpen = {
                pending =
                    store.rows.values
                        .single()
                        .pending
            }
            assertTrue(write())
            assertTrue(pending)
        }

    @Test
    fun aFailedWriteLeavesNothingBehind() =
        runBlocking {
            store.refuseOpen = true
            assertFalse(write({ error("没有存成不能报") }))
            store.refuseOpen = false
            store.updated = 0
            assertFalse("公开不了也不算存成", write({ error("没有存成不能报") }))
            assertEquals(2, store.inserts)
            assertTrue("占位已删", store.rows.isEmpty())
        }

    @Test
    fun losingValidityWhileWritingLeavesNothingBehind() =
        runBlocking {
            var asked = 0
            // 第一块写了，第二块之前失效
            assertFalse(write({ error("失效后不能报存成") }) { ++asked < 2 })
            assertEquals(1, store.inserts)
            assertTrue(store.rows.isEmpty())
        }

    @Test
    fun cancellingWhileWritingLeavesNothingBehind() =
        runBlocking {
            var worker: Job? = null
            store.beforeOpen = { worker?.cancel() }
            val job =
                launch {
                    worker = coroutineContext.job
                    write({ error("取消后不能报存成") })
                }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(1, store.inserts)
            assertTrue(store.rows.isEmpty())
        }

    @Test
    fun onlyAndroid10AndLaterCanSaveWithoutAPermission() {
        val real = Build.VERSION.SDK_INT
        try {
            mapOf(26 to false, 28 to false, 29 to true, 36 to true).forEach { (version, supported) ->
                ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", version)
                assertEquals("API $version", supported, galleryAlbum(application) != null)
            }
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", real)
        }
    }
}
