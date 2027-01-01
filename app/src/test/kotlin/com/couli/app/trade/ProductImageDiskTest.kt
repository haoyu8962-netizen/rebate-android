package com.couli.app.trade

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okio.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 图标文件的写入（BR-TEXT-30 的下发图标）：写不成不留半张，几个任务同时写也只淘汰真正放不下的。 */
class ProductImageDiskTest {
    @get:Rule val folder = TemporaryFolder()

    private fun disk(write: (File, ByteArray) -> Unit = File::writeBytes) = ProductImageDisk(OkHttpClient(), { folder.root }, write)

    /** 图标目录里的文件名，含临时文件。 */
    private fun names(): Set<String> = File(folder.root, "$DIRECTORY/icons").list().orEmpty().toSet()

    @Test
    fun aWriteThatFailsHalfwayLeavesNothing() {
        disk().keepIcon("kept", byteArrayOf(1))
        listOf(IOException("disk full"), CancellationException("gone")).forEach { failure ->
            val disk =
                disk { file, bytes ->
                    file.writeBytes(bytes.copyOf(1))
                    throw failure
                }
            runCatching { disk.keepIcon("new", byteArrayOf(2, 3)) }
            assertEquals("$failure", setOf("kept"), names())
        }
        disk().keepIcon("new", byteArrayOf(2, 3))
        assertArrayEquals("之后照常能存", byteArrayOf(2, 3), disk().icon("new")?.bytes)
    }

    /** 同一张图标正在重写时又存了另一张：还没改名的那份不占总量，放得下的旧图标一张不少。 */
    @Test
    fun anUnfinishedWriteNeverPushesOutAnIconThatStillFits() {
        val slow = AtomicBoolean()
        val writing = CountDownLatch(1)
        val otherDone = CountDownLatch(1)
        val disk =
            disk { file, bytes ->
                file.writeBytes(bytes)
                if (slow.getAndSet(false)) {
                    writing.countDown()
                    // 写入是串行的话，另一张要等这一张写完，到点继续
                    otherDone.await(HOLD_MILLIS, TimeUnit.MILLISECONDS)
                }
            }
        disk.keepIcon("oldest", ByteArray(3 * MB))
        assertTrue(File(folder.root, "$DIRECTORY/icons/oldest").setLastModified(1_000))
        disk.keepIcon("again", ByteArray(3 * MB))

        slow.set(true)
        val rewrite = thread { disk.keepIcon("again", ByteArray(3 * MB)) }
        assertTrue(writing.await(WAIT_SECONDS, TimeUnit.SECONDS))
        disk.keepIcon("other", ByteArray(2 * MB))
        otherDone.countDown()
        rewrite.join()

        assertEquals("三张共 8 MB，没到上限", setOf("oldest", "again", "other"), names())
    }

    /** 真放不下时从最久没用的删起。 */
    @Test
    fun theOldestIconLeavesWhenTheyNoLongerFit() {
        val disk = disk()
        listOf("first" to 1_000L, "second" to 2_000L).forEach { (name, time) ->
            disk.keepIcon(name, ByteArray(4 * MB))
            assertTrue(File(folder.root, "$DIRECTORY/icons/$name").setLastModified(time))
        }
        disk.keepIcon("third", ByteArray(4 * MB))
        assertEquals(setOf("second", "third"), names())
    }

    /** 别人已经存好同名的一份：失效的任务不覆盖也不删它；读到坏的那份之后别人重存了，按先前读到的去删也不动它，内容一样也算另一份。 */
    @Test
    fun aNewerIconOfTheSameNameIsLeftAlone() {
        val disk = disk()
        assertTrue(disk.keepIcon("same", byteArrayOf(1)))
        assertFalse(disk.keepIcon("same", byteArrayOf(2)) { false })
        val earlier = checkNotNull(disk.icon("same"))
        assertTrue(disk.keepIcon("same", byteArrayOf(1)))
        disk.dropIcon("same", earlier)
        assertArrayEquals(byteArrayOf(1), disk.icon("same")?.bytes)
        disk.dropIcon("same", checkNotNull(disk.icon("same")))
        assertEquals(emptySet<String>(), names())
    }

    /** 改名之后归属才失效：刚写好的这份也收回。 */
    @Test
    fun anIconWhoseOwnerChangesRightAfterItIsStoredIsTakenBack() {
        val answers = ArrayDeque(listOf(true, false))
        assertFalse(disk().keepIcon("late", byteArrayOf(1)) { answers.removeFirst() })
        assertEquals(emptySet<String>(), names())
    }

    private companion object {
        const val DIRECTORY = ProductImageDisk.DIRECTORY
        const val MB = 1024 * 1024
        const val WAIT_SECONDS = 10L
        const val HOLD_MILLIS = 1_500L
    }
}
