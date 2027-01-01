package com.couli.buildlogic

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TB-APP-AUTH-AND 提交 1（D10-3711 ①、Q9）：staging 固定签名四个键齐 / 不齐 × SDK 启用 / 没启用，四种组合的行为；
 * 外加：storeFile 指的文件不存在算不齐、相对路径按工作树根解析、提示里只有键名不带值。
 */
class StagingSigningTest {
    private val root: File = Files.createTempDirectory("tb-app-auth-signing").toFile()
    private val home = "/home/builder"
    private val keystore = File(root, "keys/staging.keystore").apply { parentFile.mkdirs() }.also { it.writeText("not-a-real-keystore") }

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun lookup(values: Map<String, String>): StagingSigning.Lookup =
        StagingSigning.resolve(value = { property, _ -> values[property] }, baseDir = root, home = home)

    private val complete =
        mapOf(
            "couli.staging.signing.storeFile" to keystore.path,
            "couli.staging.signing.storePassword" to "aaaa-store",
            "couli.staging.signing.keyAlias" to "alias-value",
            "couli.staging.signing.keyPassword" to "aaaa-key",
        )

    @Test
    fun completeSigningWithSdkOnUsesTheFixedConfig() {
        val decision = StagingSigning.decide(lookup(complete), sdkEnabled = true)
        assertTrue(decision is StagingSigning.Decision.UseFixed)
        val signing = (decision as StagingSigning.Decision.UseFixed).signing
        assertEquals(keystore, signing.storeFile)
        assertEquals("aaaa-store", signing.storePassword)
        assertEquals("alias-value", signing.keyAlias)
        assertEquals("aaaa-key", signing.keyPassword)
        assertFalse("toString 不得带值", signing.toString().contains("aaaa-") || signing.toString().contains("alias-value"))
    }

    @Test
    fun completeSigningWithSdkOffStillUsesTheFixedConfig() {
        assertTrue(StagingSigning.decide(lookup(complete), sdkEnabled = false) is StagingSigning.Decision.UseFixed)
    }

    @Test
    fun missingSigningWithSdkOnFailsTheBuild() {
        val decision = StagingSigning.decide(lookup(complete - "couli.staging.signing.keyPassword"), sdkEnabled = true)
        assertTrue(decision is StagingSigning.Decision.Fail)
        val message = (decision as StagingSigning.Decision.Fail).message
        assertTrue(message, message.contains("couli.staging.signing.keyPassword") && message.contains("Q9"))
        assertFalse("报错只写键名，不写值：$message", message.contains("aaaa-") || message.contains("alias-value"))
    }

    @Test
    fun missingSigningWithSdkOffKeepsDebugSigningAndWarns() {
        val decision = StagingSigning.decide(lookup(emptyMap()), sdkEnabled = false)
        assertTrue(decision is StagingSigning.Decision.KeepDebug)
        val warning = (decision as StagingSigning.Decision.KeepDebug).warning
        assertTrue(warning, warning.startsWith("COULI staging 未注入固定签名"))
        StagingSigning.KEYS.forEach { (property, _) -> assertTrue(warning, warning.contains(property)) }
    }

    @Test
    fun storeFileThatDoesNotExistIsIncomplete() {
        val values = complete + ("couli.staging.signing.storeFile" to File(root, "missing.keystore").path)
        val result = lookup(values)
        assertEquals(StagingSigning.Lookup.Incomplete(listOf("couli.staging.signing.storeFile（指向的文件不存在）")), result)
        assertTrue(StagingSigning.decide(result, sdkEnabled = true) is StagingSigning.Decision.Fail)
    }

    @Test
    fun blankValuesCountAsMissing() {
        val result = lookup(complete + ("couli.staging.signing.storePassword" to "  "))
        assertEquals(StagingSigning.Lookup.Incomplete(listOf("couli.staging.signing.storePassword")), result)
    }

    @Test
    fun relativeStoreFileResolvesAgainstTheWorkTreeRoot() {
        val result = lookup(complete + ("couli.staging.signing.storeFile" to "keys/staging.keystore"))
        assertTrue(result is StagingSigning.Lookup.Complete)
        assertEquals(keystore.canonicalFile, (result as StagingSigning.Lookup.Complete).signing.storeFile.canonicalFile)
    }

    @Test
    fun environmentVariableNamesMatchThePlan() {
        assertEquals(
            listOf(
                "COULI_STAGING_SIGNING_STORE_FILE",
                "COULI_STAGING_SIGNING_STORE_PASSWORD",
                "COULI_STAGING_SIGNING_KEY_ALIAS",
                "COULI_STAGING_SIGNING_KEY_PASSWORD",
            ),
            StagingSigning.KEYS.map { it.second },
        )
    }
}
