package com.couli.core.agent

import com.couli.generated.DefaultTexts
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 契约已登记的句子不留草稿：契约改字时页面要跟着变（ORD-54）。 */
class AgentDraftTextsTest {
    private val sources: String by lazy {
        val start = File(System.getProperty("user.dir") ?: error("缺少 user.dir")).canonicalFile
        val root = generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
        listOf("core/agent", "feature/agent")
            .flatMap { File(root, "$it/src/main").walk().filter { f -> f.extension == "kt" } }
            .joinToString("\n") { it.readText() }
    }
    private val used by lazy {
        Regex(""""(agent\.[a-z][A-Za-z0-9_.]*[A-Za-z0-9_])"""").findAll(sources).map { it.groupValues[1] }.toSortedSet()
    }

    @Test
    fun draftsWithAContractKeyOfTheSameNameAreGone() {
        assertTrue("扫到了键", used.size > MIN_KEYS)
        val registered = used.filter { it.startsWith(DRAFT) && DefaultTexts.text("agent." + it.removePrefix(DRAFT)) != null }
        assertEquals("契约已有同名键，改读契约并删掉草稿", emptyList<String>(), registered)
    }

    @Test
    fun everyKeyInTheAgentCodeHasText() {
        assertEquals(emptyList<String>(), used.filter { AgentDraftTexts.text(it).isEmpty() })
    }

    private companion object {
        const val DRAFT = "agent.draft."
        const val MIN_KEYS = 60
    }
}
