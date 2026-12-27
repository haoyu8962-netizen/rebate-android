package com.couli.app.texts

import com.couli.app.clipboard.ClipboardDraftTexts
import com.couli.app.discovery.DiscoveryDraftTexts
import com.couli.app.login.LoginDraftTexts
import com.couli.app.me.AppMeTexts
import com.couli.app.search.SearchDraftTexts
import com.couli.app.share.ShareDraftTexts
import com.couli.app.trade.TradeDraftTexts
import com.couli.core.agent.AgentDraftTexts
import com.couli.core.home.HomeDraftTexts
import com.couli.core.me.MeDraftTexts
import com.couli.core.me.account.AccountDraftTexts
import com.couli.core.orders.OrderDraftTexts
import com.couli.core.wallet.WalletDraftTexts
import com.couli.generated.DefaultTexts
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** 草稿文案表只放契约还没有的键：契约补键后草稿就不再生效，留着只会让人改错地方。 */
class DraftTextsOverlapGuardTest {
    private class Table(
        val file: String,
        val drafts: Map<String, String>,
        val text: (String) -> String,
        /** 没有变量文案的表不提供。 */
        val format: ((String, Map<String, String>) -> String)?,
    )

    private val tables =
        listOf(
            Table("ClipboardDraftTexts.kt", ClipboardDraftTexts.DRAFTS, ClipboardDraftTexts::text, ClipboardDraftTexts::format),
            Table("DiscoveryDraftTexts.kt", DiscoveryDraftTexts.DRAFTS, DiscoveryDraftTexts::text, null),
            Table("LoginDraftTexts.kt", LoginDraftTexts.DRAFTS, LoginDraftTexts::text, LoginDraftTexts::format),
            Table("SearchDraftTexts.kt", SearchDraftTexts.DRAFTS, SearchDraftTexts::text, SearchDraftTexts::format),
            Table("ShareDraftTexts.kt", ShareDraftTexts.DRAFTS, ShareDraftTexts::text, ShareDraftTexts::format),
            Table("TradeDraftTexts.kt", TradeDraftTexts.DRAFTS, TradeDraftTexts::text, TradeDraftTexts::format),
            Table("AgentDraftTexts.kt", AgentDraftTexts.DRAFTS, AgentDraftTexts::text, AgentDraftTexts::format),
            Table("HomeContract.kt", HomeDraftTexts.DRAFTS, HomeDraftTexts::text, HomeDraftTexts::format),
            Table("MeDraftTexts.kt", MeDraftTexts.DRAFTS, MeDraftTexts::text, MeDraftTexts::format),
            Table("AccountDraftTexts.kt", AccountDraftTexts.DRAFTS, AccountDraftTexts::text, AccountDraftTexts::format),
            Table("OrderTexts.kt", OrderDraftTexts.DRAFTS, OrderDraftTexts::text, OrderDraftTexts::format),
            Table("WalletTexts.kt", WalletDraftTexts.DRAFTS, WalletDraftTexts::text, WalletDraftTexts::format),
        )

    @Test
    fun draftTablesHoldNoKeyTheContractAlreadyHas() {
        val overlap =
            tables
                .associate { table -> table.file to table.drafts.keys.filterTo(sortedSetOf()) { DefaultTexts.text(it) != null } }
                .filterValues { it.isNotEmpty() }
        assertEquals("契约已有的键从草稿表删掉，直接用契约文案", mapOf("WalletTexts.kt" to WALLET_KEPT), overlap)
    }

    /** 新加的草稿表也要登记进 [tables]，否则上一条查不到它。 */
    @Test
    fun everyDraftTableInTheSourcesIsCovered() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "contract.lock").isFile }
        val found =
            listOf("app", "core", "feature")
                .flatMap { File(root, it).walkTopDown().onEnter { dir -> dir.name != "build" }.toList() }
                .filter { it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath && DRAFT_TABLE.containsMatchIn(it.readText()) }
                .map { it.name }
        assertEquals(tables.map { it.file }.sorted(), found.sorted())
    }

    /** 每张表取契约已有的键都得到契约原文，不受草稿表内容影响。 */
    @Test
    fun everyTableReadsContractKeysFromTheContract() {
        val lookups =
            tables.map { Triple(it.file, it.text, it.format) } + Triple("AppMeTexts.kt", AppMeTexts::text, AppMeTexts::format)
        lookups.forEach { (file, text, format) ->
            DefaultTexts.allKeys.forEach { key ->
                val contract = checkNotNull(DefaultTexts.text(key))
                val names = PLACEHOLDER.findAll(contract).map { it.groupValues[1] }.toList()
                if (names.isEmpty()) assertEquals("$file text $key", contract, text(key))
                if (format == null) return@forEach
                val filled = names.fold(contract) { acc, name -> acc.replace("{$name}", "7") }
                assertEquals("$file format $key", filled, format(key, names.associateWith { "7" }))
            }
        }
    }

    private companion object {
        /** 钱包表归资金守卫管，这几条暂时留着；只减不增。 */
        val WALLET_KEPT =
            sortedSetOf(
                "cs.appeal_entry",
                "login.code.countdown",
                "wallet.help.estimated",
                "wallet.help.fee_tax",
                "wallet.help.frozen",
                "wallet.help.pending_paused",
                "withdraw.risk_blocked.desc",
            )
        val DRAFT_TABLE = Regex("""\bval \w*DRAFTS\s*(?::\s*Map<String, String>|=\s*(?:mapOf|buildMap)\b)""", RegexOption.IGNORE_CASE)
        val PLACEHOLDER = Regex("\\{([a-z0-9_]+)\\}")
    }
}
