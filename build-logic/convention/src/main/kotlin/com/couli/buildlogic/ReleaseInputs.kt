package com.couli.buildlogic

import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.Project

/** 一项发布参数：gradle 属性 [property] 与环境变量 [env] 都给时取属性。 */
class ReleaseInput(
    val property: String,
    val env: String,
) {
    override fun toString(): String = "$env（或 gradle 属性 $property）"
}

/** 正式包的发布参数（首单闭环 A10；用法见 README「怎么出正式包」）。 */
object ReleaseInputs {
    val VERSION_CODE = ReleaseInput("couli.version.code", "COULI_VERSION_CODE")
    val VERSION_NAME = ReleaseInput("couli.version.name", "COULI_VERSION_NAME")
    val STORE_FILE = ReleaseInput("couli.signing.storeFile", "COULI_SIGNING_STORE_FILE")
    val STORE_PASSWORD = ReleaseInput("couli.signing.storePassword", "COULI_SIGNING_STORE_PASSWORD")
    val KEY_ALIAS = ReleaseInput("couli.signing.keyAlias", "COULI_SIGNING_KEY_ALIAS")
    val KEY_PASSWORD = ReleaseInput("couli.signing.keyPassword", "COULI_SIGNING_KEY_PASSWORD")
}

data class ReleaseVersion(
    val code: Int,
    val name: String,
)

/** release 的签名材料。[toString] 不带别名与口令：被打印进日志也不会泄露。 */
data class ReleaseSigning(
    val storeFile: File,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String,
) {
    override fun toString(): String = "ReleaseSigning(storeFile=${storeFile.name})"
}

/** versionCode 的上限（应用商店规定的 2100000000）。 */
private const val MAX_VERSION_CODE = 2_100_000_000
private val VERSION_CODE_SHAPE = Regex("[1-9][0-9]{0,9}")

/**
 * 三段数字、第一段至少为 1、每段最多 9 位：routes.json 的 since 从 1.0.0 起，更低的版本名会让所有路由走升级提示；
 * core/router 的 AppVersion 只认每段 1 到 9 位，更长的（如日期型 1.2.2026122210）比较不了，后果相同。
 * 最长 29 个字符，不超过契约 X-App-Version 的 32。
 */
private val VERSION_NAME_SHAPE = Regex("[1-9][0-9]{0,8}(\\.(0|[1-9][0-9]{0,8})){2}")

/** 版本号：没传的项取默认值；传了但不合法（含空串）直接失败，不悄悄退回默认值。 */
fun resolveReleaseVersion(
    value: (ReleaseInput) -> String?,
    defaultCode: Int,
    defaultName: String,
): ReleaseVersion {
    val code =
        value(ReleaseInputs.VERSION_CODE)?.let { given ->
            if (!VERSION_CODE_SHAPE.matches(given) || given.toLong() > MAX_VERSION_CODE) {
                throw GradleException("${ReleaseInputs.VERSION_CODE} 要填 1 到 $MAX_VERSION_CODE 的整数，现在是「$given」")
            }
            given.toInt()
        }
    val name =
        value(ReleaseInputs.VERSION_NAME)?.also { given ->
            if (!VERSION_NAME_SHAPE.matches(given)) {
                throw GradleException("${ReleaseInputs.VERSION_NAME} 要写成「1.2.0」这样的三段数字、每段最多 9 位、且不低于 1.0.0，现在是「$given」")
            }
        }
    return ReleaseVersion(code ?: defaultCode, name ?: defaultName)
}

/**
 * release 签名：四项都没给（空串也算没给，流水线会把没配的变量传成空串）返回 null，产出未签名包；给齐返回材料；只给一部分失败。
 * 报错只写参数名，不带任何取值。相对路径按仓库根 [root] 解析。
 */
fun resolveReleaseSigning(
    value: (ReleaseInput) -> String?,
    root: File,
): ReleaseSigning? {
    val items =
        listOf(ReleaseInputs.STORE_FILE, ReleaseInputs.STORE_PASSWORD, ReleaseInputs.KEY_ALIAS, ReleaseInputs.KEY_PASSWORD)
            .associateWith { value(it).orEmpty() }
    val missing = items.filterValues(String::isEmpty).keys
    if (missing.size == items.size) return null
    if (missing.isNotEmpty()) {
        throw GradleException("release 签名材料不齐，还缺：${missing.joinToString("、")}。四项要么都给，要么都不给（不给时产出未签名包）")
    }
    val storeFile = root.resolve(items.getValue(ReleaseInputs.STORE_FILE))
    if (!storeFile.isFile) throw GradleException("${ReleaseInputs.STORE_FILE} 指向的证书文件不存在")
    return ReleaseSigning(
        storeFile = storeFile,
        storePassword = items.getValue(ReleaseInputs.STORE_PASSWORD),
        keyAlias = items.getValue(ReleaseInputs.KEY_ALIAS),
        keyPassword = items.getValue(ReleaseInputs.KEY_PASSWORD),
    )
}

private fun Project.releaseInput(input: ReleaseInput): String? =
    providers.gradleProperty(input.property).orElse(providers.environmentVariable(input.env)).orNull

fun Project.releaseVersion(
    defaultCode: Int,
    defaultName: String,
): ReleaseVersion = resolveReleaseVersion(::releaseInput, defaultCode, defaultName)

fun Project.releaseSigning(): ReleaseSigning? = resolveReleaseSigning(::releaseInput, rootDir)
