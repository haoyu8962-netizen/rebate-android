package com.couli.core.me

import com.couli.generated.DefaultTexts
import org.junit.Assert.assertEquals
import org.junit.Test

/** 沿用旧键取字的句子都读契约字典里的正式键（BR-TEXT-12）。 */
class MeContractKeysTest {
    @Test
    fun everyMappedKeyReadsTheContractSentence() {
        MeDraftTexts.CONTRACT_KEYS.forEach { (key, contract) ->
            assertEquals("$key → $contract", DefaultTexts.text(contract), MeDraftTexts.textOrNull(key))
        }
        val missing = MeDraftTexts.CONTRACT_KEYS.filterValues { DefaultTexts.text(it) == null }
        assertEquals("正式键都在契约里", emptyMap<String, String>(), missing)
    }

    @Test
    fun mappedKeysAreNotKeptAsDrafts() {
        assertEquals(emptySet<String>(), MeDraftTexts.CONTRACT_KEYS.keys intersect MeDraftTexts.DRAFTS.keys)
    }
}
