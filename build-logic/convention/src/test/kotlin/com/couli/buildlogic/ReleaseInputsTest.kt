package com.couli.buildlogic

import java.io.File
import java.nio.file.Files
import org.gradle.api.GradleException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 正式包的发布参数（首单闭环 A10）：版本号与签名材料从 gradle 属性 / 环境变量传入，非法或不齐时构建直接失败。 */
class ReleaseInputsTest {
    private val root: File = Files.createTempDirectory("couli-release-inputs").toFile()
    private val storeFile = File(root, "upload.p12").apply { writeText("test-only, not a keystore") }

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun version(vararg values: Pair<ReleaseInput, String>) = resolveReleaseVersion(values.toMap()::get, DEFAULT_CODE, DEFAULT_NAME)

    private fun signing(vararg values: Pair<ReleaseInput, String>) = resolveReleaseSigning(values.toMap()::get, root)

    private fun allSigning() =
        arrayOf(
            ReleaseInputs.STORE_FILE to storeFile.path,
            ReleaseInputs.STORE_PASSWORD to SECRET_STORE,
            ReleaseInputs.KEY_ALIAS to SECRET_ALIAS,
            ReleaseInputs.KEY_PASSWORD to SECRET_KEY,
        )

    // ---------------------------------------------------------------- 版本号

    @Test fun versionKeepsTheDefaultsWhenNothingIsGiven() {
        assertEquals(ReleaseVersion(DEFAULT_CODE, DEFAULT_NAME), version())
    }

    @Test fun versionTakesTheGivenValuesSeparately() {
        assertEquals(ReleaseVersion(7, DEFAULT_NAME), version(ReleaseInputs.VERSION_CODE to "7"))
        assertEquals(ReleaseVersion(DEFAULT_CODE, "1.2.0"), version(ReleaseInputs.VERSION_NAME to "1.2.0"))
        assertEquals(
            ReleaseVersion(MAX_CODE, "10.20.30"),
            version(ReleaseInputs.VERSION_CODE to "$MAX_CODE", ReleaseInputs.VERSION_NAME to "10.20.30"),
        )
        // 每段最多 9 位（路由的 AppVersion.parse 认得的上限）
        val longest = "999999999.999999999.999999999"
        assertEquals(ReleaseVersion(DEFAULT_CODE, longest), version(ReleaseInputs.VERSION_NAME to longest))
    }

    @Test fun illegalVersionCodeFailsTheBuild() {
        listOf("", " ", "0", "-1", "+1", "01", "1.0", "1a", "0x10", " 2", "2 ", "２", "2100000001", "99999999999999999999").forEach { bad ->
            val error = assertThrows("versionCode「$bad」", GradleException::class.java) { version(ReleaseInputs.VERSION_CODE to bad) }
            assertTrue(error.message, error.message!!.contains("COULI_VERSION_CODE"))
        }
    }

    /**
     * routes.json 的 since 从 1.0.0 起，且各处取 `-` 之前的三段做比较：低于 1.0.0 或带后缀的都会让路由判断出错；
     * 某一段超过 9 位（如日期型 1.2.2026122210）路由解析不了，所有路由都会走升级提示。
     */
    @Test fun illegalVersionNameFailsTheBuild() {
        val tooLow = listOf("0.9.9", "0.1.0")
        val badShape = listOf("", "1", "1.0", "1.0.0.0", "v1.0.0", "1.0.0-rc1", "1.0.x", "01.0.0", "1.00.0", " 1.0.0", "1.0.0\n")
        val tooLong = listOf("1.2.2026122210", "1.1000000000.0", "1000000000.0.0")
        (tooLow + badShape + tooLong).forEach { bad ->
            val error = assertThrows("versionName「$bad」", GradleException::class.java) { version(ReleaseInputs.VERSION_NAME to bad) }
            assertTrue(error.message, error.message!!.contains("COULI_VERSION_NAME"))
        }
    }

    // ---------------------------------------------------------------- 签名材料

    @Test fun signingIsOffWhenNothingIsGiven() {
        assertNull(signing())
        assertNull(
            "流水线把没配的变量传成空串也算没给",
            signing(*allSigning().map { it.first to "" }.toTypedArray()),
        )
    }

    @Test fun signingIsOnWhenAllFourAreGiven() {
        assertEquals(ReleaseSigning(storeFile, SECRET_STORE, SECRET_ALIAS, SECRET_KEY), signing(*allSigning()))
    }

    @Test fun anyMissingSigningItemFailsAndOnlyNamesWhatIsMissing() {
        val all = allSigning()
        // 四项的每个非空真子集都要失败
        (1 until (1 shl all.size) - 1).forEach { mask ->
            val given = all.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
            val missing = all.filterIndexed { i, _ -> mask and (1 shl i) == 0 }.map { it.first }
            val error = assertThrows("给了 ${given.map { it.first }}", GradleException::class.java) { signing(*given.toTypedArray()) }
            missing.forEach { assertTrue("要点名缺的 ${it.env}：${error.message}", error.message!!.contains(it.env)) }
            given.forEach { (item, _) -> assertFalse("不点名已给的 ${item.env}：${error.message}", error.message!!.contains(item.env)) }
            assertNoSecret(error.message!!)
        }
    }

    @Test fun missingStoreFileFailsWithoutEchoingAnyValue() {
        val error =
            assertThrows(GradleException::class.java) {
                signing(*allSigning(), ReleaseInputs.STORE_FILE to "$SECRET_STORE/nowhere.p12")
            }
        assertTrue(error.message, error.message!!.contains("COULI_SIGNING_STORE_FILE"))
        assertNoSecret(error.message!!)
    }

    @Test fun relativeStoreFileIsResolvedFromTheRepositoryRoot() {
        assertEquals(storeFile, signing(*allSigning(), ReleaseInputs.STORE_FILE to "upload.p12")!!.storeFile)
    }

    /** 口令不进日志：对象被打印时不带口令。 */
    @Test fun printingTheSigningDataShowsNoSecret() {
        assertNoSecret(signing(*allSigning()).toString())
    }

    private fun assertNoSecret(text: String) {
        listOf(SECRET_STORE, SECRET_ALIAS, SECRET_KEY).forEach { assertFalse("不得带出口令或别名：$text", text.contains(it)) }
    }

    private companion object {
        const val DEFAULT_CODE = 1
        const val DEFAULT_NAME = "1.0.0"
        const val MAX_CODE = 2_100_000_000
        const val SECRET_STORE = "store-pass-test-only"
        const val SECRET_ALIAS = "alias-test-only"
        const val SECRET_KEY = "key-pass-test-only"
    }
}
