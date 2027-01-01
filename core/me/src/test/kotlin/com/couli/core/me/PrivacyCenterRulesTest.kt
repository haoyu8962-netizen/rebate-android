package com.couli.core.me

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 隐私中心的两条规则：
 * - 撤回同意确认框用哪一句（BR-TEXT-14 表 D「privacy.withdraw.confirm.*」）：从强更页进来 → 没登录 → 已登录且有注销入口 → 已登录没有注销入口，按这个先后取第一个符合的；
 * - 「系统权限」一节（BR-ID-13 细则）：本端没有要向用户申请的权限时整节不显示；有条目时游客与基本模式同样能看。
 */
class PrivacyCenterRulesTest {
    private val levels = listOf(MeLevel.BASIC, MeLevel.GUEST, MeLevel.MEMBER)

    // ---------------------------------------------------------------- 撤回确认框的句子

    @Test
    fun forceUpdateComesFirstWhateverElseIsTrue() {
        for (loggedIn in listOf(true, false)) {
            for (deletionEntry in listOf(true, false)) {
                assertEquals(
                    "从强更页进来（已登录=$loggedIn，注销入口=$deletionEntry）",
                    "$CONFIRM.body_update",
                    PrivacyCenterView.withdrawConfirmKey(forceUpdate = true, loggedIn = loggedIn, deletionEntry = deletionEntry),
                )
            }
        }
    }

    @Test
    fun guestComesBeforeTheDeletionEntry() {
        for (deletionEntry in listOf(true, false)) {
            assertEquals(
                "没登录（注销入口=$deletionEntry）",
                "$CONFIRM.body_guest",
                PrivacyCenterView.withdrawConfirmKey(forceUpdate = false, loggedIn = false, deletionEntry = deletionEntry),
            )
        }
    }

    @Test
    fun loggedInFollowsTheDeletionEntry() {
        assertEquals(
            "已登录、有注销入口",
            "$CONFIRM.body",
            PrivacyCenterView.withdrawConfirmKey(forceUpdate = false, loggedIn = true, deletionEntry = true),
        )
        assertEquals(
            "已登录、没有注销入口",
            "$CONFIRM.body_beta",
            PrivacyCenterView.withdrawConfirmKey(forceUpdate = false, loggedIn = true, deletionEntry = false),
        )
    }

    /** 契约字典还没收录的三句，界面上要显示的是规则里的整句。 */
    @Test
    fun sentencesReadAsTheRuleSays() {
        assertEquals("撤回后本机会进入基本模式，只能浏览", MeDraftTexts.text("$CONFIRM.body_guest"))
        assertEquals("撤回后本机会退出登录并进入基本模式，只能浏览。账号和数据不会删除", MeDraftTexts.text("$CONFIRM.body_beta"))
        assertEquals(
            "撤回后，更新完要重新同意隐私政策才能使用完整功能。已登录的会退出登录，账号和数据不会删除",
            MeDraftTexts.text("$CONFIRM.body_update"),
        )
    }

    // ---------------------------------------------------------------- 系统权限一节

    @Test
    fun noEntriesMeansNoSection() {
        levels.forEach { level ->
            val model = model(level, emptyList())
            assertFalse("$level：没有条目，整节不显示", model.permissionSection)
            assertTrue(model.permissionRows.isEmpty())
        }
    }

    /** 锁定契约里 Android 的条目都是安装即授予，没有要向用户申请的：整节不显示。 */
    @Test
    fun theLockedAndroidListHasNothingToAskForSoNoSection() {
        levels.forEach { level -> assertFalse("$level：整节不显示", model(level, snapshot()).permissionSection) }
    }

    /** 清单里有要向用户申请的权限：三种身份都显示这一节（AC-S1-135）。 */
    @Test
    fun anEntryToAskForKeepsTheSectionForEveryLevel() {
        levels.forEach { level ->
            val model = model(level, listOf(entry("push", MePlatform.ANDROID)))
            assertTrue("$level：显示这一节", model.permissionSection)
            assertEquals(listOf("push"), model.permissionRows.map { it.type })
        }
    }

    /** 只有别的端、不认识的类型、缺类型或缺平台的条目：等于没有。 */
    @Test
    fun unusableEntriesDoNotKeepTheSection() {
        val entries =
            listOf(
                entry("push", MePlatform.IOS),
                entry("a_type_nobody_knows", MePlatform.ANDROID),
                JsonObject(mapOf("platform" to JsonPrimitive(MePlatform.ANDROID))),
                JsonObject(mapOf("type" to JsonPrimitive("push"))),
                JsonObject(emptyMap()),
            )
        levels.forEach { level -> assertFalse("$level：整节不显示", model(level, entries).permissionSection) }
    }

    /** 从强更页进来时，有条目也不显示这一节（03 §4.1）。 */
    @Test
    fun forceUpdateHasNoSectionEvenWithAnEntry() {
        val entries = listOf(entry("push", MePlatform.ANDROID))
        levels.forEach { level ->
            val model = PrivacyCenterView.model(level, MePlatform.ANDROID, entries, emptyMap(), forceUpdate = true)
            assertFalse("$level：强更下不显示", model.permissionSection)
        }
    }

    /** 整节不显示不影响其他分节。 */
    @Test
    fun hidingTheSectionLeavesTheRestAlone() {
        val member = model(MeLevel.MEMBER, emptyList())
        assertTrue(member.personalizationSwitch)
        assertTrue(member.withdrawButton)
        assertFalse(member.enableFullButton)
        val basic = model(MeLevel.BASIC, emptyList())
        assertFalse(basic.personalizationSwitch)
        assertFalse(basic.withdrawButton)
        assertTrue(basic.enableFullButton)
    }

    private fun model(
        level: String,
        entries: List<JsonObject>,
    ) = PrivacyCenterView.model(level, MePlatform.ANDROID, entries, emptyMap())

    private fun entry(
        type: String,
        platform: String,
    ) = JsonObject(mapOf("type" to JsonPrimitive(type), "platform" to JsonPrimitive(platform)))

    private fun snapshot(): List<JsonObject> {
        val start = File(System.getProperty("user.dir") ?: throw AssertionError("找不到 user.dir")).canonicalFile
        val root = generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
        return Json
            .parseToJsonElement(File(root, "contracts/snapshot/specs/system-permissions.json").readText(Charsets.UTF_8))
            .jsonObject
            .getValue("permissions")
            .jsonArray
            .map { it.jsonObject }
    }

    private companion object {
        const val CONFIRM = "privacy.withdraw.confirm"
    }
}
