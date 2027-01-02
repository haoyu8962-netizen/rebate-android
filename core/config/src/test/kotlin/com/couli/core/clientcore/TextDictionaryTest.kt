package com.couli.core.clientcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** /v1/dict 的版本缓存（BR-TEXT-12；契约 getDict）。 */
class TextDictionaryTest {
    private var file: String? = null
    private var consented = true
    private val asked = mutableListOf<String?>()
    private val replies = ArrayDeque<(String?) -> Unit>()

    private fun dictionary() =
        TextDictionary(
            readFile = { file },
            writeFile = { file = it },
            fetcher = { version, done ->
                asked += version
                replies.addLast(done)
            },
            allowed = { consented },
        ).also { it.loadLocal() }

    private fun book(version: String) =
        """{"version":"$version","items":{"state":{"retry":"第 $version 版"},"order":{"A.b":"二级"},"tip":{"":"没有点"}}}"""

    @Test
    fun aNewVersionIsFetchedOnceAndKeptForTheNextOpening() {
        val dictionary = dictionary()
        dictionary.sync("3")
        dictionary.sync("3")
        assertEquals("在途时不重复取", listOf<String?>(null), asked)
        replies.removeFirst()(book("3"))
        assertEquals(mapOf("state.retry" to "第 3 版", "order.A.b" to "二级", "tip" to "没有点"), dictionary.texts)
        dictionary.sync("3")
        val reopened = dictionary()
        reopened.sync("3")
        assertEquals("版本没变不取", 1, asked.size)
        assertEquals("第 3 版", reopened.texts["state.retry"])
        reopened.sync("4")
        assertEquals(listOf(null, "3"), asked)
        assertEquals("取到之前先用旧的", "第 3 版", reopened.texts["state.retry"])
        replies.removeFirst()(book("4"))
        assertEquals("第 4 版", reopened.texts["state.retry"])
    }

    @Test
    fun anUnpublishedDictionaryIsNotFetchedAndNotUsed() {
        val dictionary = dictionary()
        listOf("0", "", null).forEach(dictionary::sync)
        assertTrue(asked.isEmpty())
        dictionary.sync("3")
        replies.removeFirst()(book("3"))
        dictionary.sync("0")
        assertTrue(dictionary.texts.isEmpty())
        assertNull(file)
    }

    @Test
    fun nothingIsRequestedBeforeConsent() {
        consented = false
        val dictionary = dictionary()
        dictionary.sync("3")
        assertTrue(asked.isEmpty())
        consented = true
        dictionary.sync("3")
        assertEquals(1, asked.size)
    }

    @Test
    fun aBrokenDictionaryIsDroppedWhole() {
        val good = book("3")
        listOf(
            null,
            "不是 JSON",
            "[]",
            """{"items":{}}""",
            """{"version":4,"items":{}}""",
            """{"version":"0","items":{}}""",
            """{"version":"4"}""",
            """{"version":"4","items":{"state":"retry"}}""",
            """{"version":"4","items":{"state":{"retry":"好的"},"b":{"c":1}}}""",
            """{"version":"4","items":{"state":{"retry":"${"长".repeat(TextDictionary.MAX_SIZE)}"}}}""",
        ).forEach { broken ->
            file = broken
            assertTrue("本机那份坏了", dictionary().texts.isEmpty())
            file = good
            val dictionary = dictionary()
            dictionary.sync("4")
            replies.removeFirst()(broken)
            assertEquals("已存的不被坏的覆盖", "第 3 版", dictionary.texts["state.retry"])
            assertEquals(good, file)
            dictionary.sync("4")
            replies.removeFirst()(book("4"))
            assertEquals("下次对版本时再取", "4", dictionary.version)
        }
    }

    @Test
    fun aVersionThatMovesOnDuringTheRequestIsFetchedAfterIt() {
        val dictionary = dictionary()
        dictionary.sync("3")
        dictionary.sync("4")
        replies.removeFirst()(book("3"))
        assertTrue("晚到的旧版本不用", dictionary.texts.isEmpty())
        assertEquals(listOf<String?>(null, null), asked)
        replies.removeFirst()(book("4"))
        assertEquals("4", dictionary.version)
    }

    /** 契约：字典的 version 等于 /v1/config 的 dict_version。发布切换时两个接口差一版，对不上的那本不显示、不存。 */
    @Test
    fun aDictionaryOfAnotherVersionIsNotUsed() {
        val cached = book("3")
        file = cached
        listOf("5", "2").forEach { other ->
            val dictionary = dictionary()
            dictionary.sync("4")
            replies.removeFirst()(book(other))
            assertEquals("第 3 版", dictionary.texts["state.retry"])
            assertEquals(cached, file)
            assertTrue("等配置下次被确认，不连着取", replies.isEmpty())
            dictionary.sync("4")
            replies.removeFirst()(book("4"))
            assertEquals("第 4 版", dictionary.texts["state.retry"])
            file = cached
        }
    }

    @Test
    fun aReplyThatAlreadyMatchesTheNewerVersionIsUsedAtOnce() {
        val dictionary = dictionary()
        dictionary.sync("3")
        dictionary.sync("4")
        replies.removeFirst()(book("4"))
        assertEquals("4", dictionary.version)
        assertTrue("不用再取一次", replies.isEmpty())
    }

    @Test
    fun clearingDropsTheCacheAndTheLateReply() {
        file = book("3")
        val dictionary = dictionary()
        dictionary.sync("4")
        dictionary.clear()
        replies.removeFirst()(book("4"))
        assertTrue(dictionary.texts.isEmpty())
        assertNull(file)
    }
}
