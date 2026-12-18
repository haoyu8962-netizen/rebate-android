package com.couli.app.share

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.router.RouteAvailability
import com.couli.generated.Routes
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * APP-13s F6 / F1（App 层）：交给系统的 Intent 与临时文件——有图为 ACTION_SEND_MULTIPLE，EXTRA_STREAM 与 ClipData 同序、授予读权限、EXTRA_TEXT 为文案；
 * 没图为纯文本 ACTION_SEND；临时文件按分享顺序写出、字节原样；ProductShare 的入口只在 Router 能打开时出现（契约 since 为 null，没有覆盖即不可用）。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ShareHandoffIntentTest {
    private val root: File = Files.createTempDirectory("share-handoff").toFile()

    @After fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun imagesGoAsSendMultipleWithStreamAndClipDataInTheSameOrderAndReadGrant() {
        val uris = listOf(Uri.parse("content://p/02.png"), Uri.parse("content://p/01.png"))
        val send = ShareIntents.send(uris, "image/png", "文案")
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
        assertEquals("image/png", send.type)
        assertEquals(uris, streams(send))
        val clip = checkNotNull(send.clipData)
        assertEquals(uris, (0 until clip.itemCount).map { clip.getItemAt(it).uri })
        assertTrue((send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals("文案", send.getStringExtra(Intent.EXTRA_TEXT))
        val exclude = ComponentName("com.couli.app", "com.couli.app.clipboard.ShareReceiverActivity")
        val chooser = ShareIntents.chooser(send, "分享到", exclude)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertTrue((chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        val target = chooser.intentExtra(Intent.EXTRA_INTENT)
        assertEquals(uris, streams(checkNotNull(target)))
    }

    @Test
    fun noImagesIsATextOnlySend() {
        val send = ShareIntents.send(emptyList(), "image/png", "只有文字")
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals("只有文字", send.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(send.clipData)
        assertTrue(streams(send).isEmpty())
    }

    @Test
    fun tempFilesAreWrittenInShareOrderWithTheSameBytes() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2)
        val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 3)
        val files = ShareFiles.write(root, listOf(jpg, png), now = 1_000L)
        assertEquals(listOf("01.jpg", "02.png"), files.map { it.name })
        assertArrayEquals(jpg, files[0].readBytes())
        assertArrayEquals(png, files[1].readBytes())
        assertEquals("image/*", ShareFiles.commonMime(listOf(jpg, png)))
        assertEquals("image/png", ShareFiles.commonMime(listOf(png, png)))
        // 同一毫秒再交接一次：另起一批，不覆盖上一批
        val again = ShareFiles.write(root, listOf(png), now = 1_000L)
        assertFalse(again.single().parentFile == files.first().parentFile)
        assertTrue(ShareFiles.write(root, emptyList(), now = 2_000L).isEmpty())
    }

    @Test
    fun productShareIsUnavailableWithoutTheOverrideAndAvailableWithIt() {
        // 契约 since.android 为 null：Release / 内测（没有覆盖）不可用，详情不出【分享赚】；Debug 覆盖打开后可用
        assertNull(Routes.spec(AppShare.PRODUCT_SHARE_ROUTE)?.sinceAndroid)
        assertFalse(RouteAvailability.available(AppShare.PRODUCT_SHARE_ROUTE, "1.0.0"))
        assertTrue(RouteAvailability.available(AppShare.PRODUCT_SHARE_ROUTE, "1.0.0", setOf(AppShare.PRODUCT_SHARE_ROUTE)))
    }

    private fun streams(intent: Intent): List<Uri> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }

    private fun Intent.intentExtra(name: String): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(name, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(name)
        }
}
