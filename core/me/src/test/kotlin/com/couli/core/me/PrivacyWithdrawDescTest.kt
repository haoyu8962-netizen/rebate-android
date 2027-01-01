package com.couli.core.me

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 撤回同意卡片的说明与确认框说同一种后果：从强更页进来 → 没登录 → 已登录；卡片不提注销。 */
class PrivacyWithdrawDescTest {
    @Test
    fun theCardSaysTheSameConsequenceAsTheDialog() {
        for (forceUpdate in listOf(true, false)) {
            for (loggedIn in listOf(true, false)) {
                val card = MeDraftTexts.text(PrivacyCenterView.withdrawDescKey(forceUpdate, loggedIn))
                val dialog = MeDraftTexts.text(PrivacyCenterView.withdrawConfirmKey(forceUpdate, loggedIn, deletionEntry = false))
                assertTrue("强更=$forceUpdate，已登录=$loggedIn：确认框以卡片这一句开头", card.isNotBlank() && dialog.startsWith(card))
                assertFalse("卡片不提注销", "注销" in card)
            }
        }
    }

    @Test
    fun theDeletionEntryFollowsTheRouteTable() {
        assertTrue(PrivacyCenterView.hasDeletionEntry(setOf("Help", "DeleteAccount")))
        assertFalse(PrivacyCenterView.hasDeletionEntry(setOf("Help")))
        assertEquals(false, PrivacyCenterView.hasDeletionEntry(emptyList()))
    }
}
