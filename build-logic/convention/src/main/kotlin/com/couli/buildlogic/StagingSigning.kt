package com.couli.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import java.io.File
import java.util.Properties
import org.gradle.api.GradleException
import org.gradle.api.Project

/**
 * staging 固定签名（TB-APP-AUTH-AND 第 1 步计划 §3；D10-3711 ①；Q9 已定）。
 *
 * 四个键由 ops 写进构建机工作树的 local.properties（或对应环境变量），keystore 文件、口令、别名都不进仓库；
 * 构建只看键齐不齐、storeFile 指的文件在不在，不读 keystore 内容，日志里也不打任何值。
 *
 * - 四项齐、文件存在 → staging 用 [CONFIG_NAME]；
 * - 不齐、SDK 启用 → 构建失败（Q9）；
 * - 不齐、SDK 没启用（桩）→ 保持 initWith(debug) 的默认签名，只告警。
 */
object StagingSigning {
    const val CONFIG_NAME = "stagingFixed"

    /** local.properties 的键 → 环境变量，按 storeFile、storePassword、keyAlias、keyPassword 的顺序。 */
    val KEYS: List<Pair<String, String>> =
        listOf(
            "couli.staging.signing.storeFile" to "COULI_STAGING_SIGNING_STORE_FILE",
            "couli.staging.signing.storePassword" to "COULI_STAGING_SIGNING_STORE_PASSWORD",
            "couli.staging.signing.keyAlias" to "COULI_STAGING_SIGNING_KEY_ALIAS",
            "couli.staging.signing.keyPassword" to "COULI_STAGING_SIGNING_KEY_PASSWORD",
        )

    private const val STORE_FILE = 0
    private const val STORE_PASSWORD = 1
    private const val KEY_ALIAS = 2
    private const val KEY_PASSWORD = 3

    /** 注入的签名。toString 不带任何值，免得进日志。 */
    class Injected(
        val storeFile: File,
        val storePassword: String,
        val keyAlias: String,
        val keyPassword: String,
    ) {
        override fun toString(): String = "StagingSigning.Injected(<redacted>)"
    }

    sealed interface Lookup {
        data class Complete(
            val signing: Injected,
        ) : Lookup

        /** [missing] 只放键名（和「文件不存在」这类说明），不放值。 */
        data class Incomplete(
            val missing: List<String>,
        ) : Lookup
    }

    sealed interface Decision {
        data class UseFixed(
            val signing: Injected,
        ) : Decision

        data class KeepDebug(
            val warning: String,
        ) : Decision

        data class Fail(
            val message: String,
        ) : Decision
    }

    /**
     * [value] 按（local.properties 键，环境变量名）取注入值，空白当没写；相对的 storeFile 按 [baseDir]（工作树根）解析，`~/` 按 [home] 展开。
     */
    fun resolve(
        value: (property: String, environment: String) -> String?,
        baseDir: File,
        home: String,
    ): Lookup {
        val values = KEYS.map { (property, environment) -> value(property, environment)?.takeIf { it.isNotBlank() } }
        val storeFile = values[STORE_FILE]?.let { storeFile(it, baseDir, home) }
        val missing =
            KEYS.indices.mapNotNull { index ->
                val property = KEYS[index].first
                when {
                    values[index] == null -> property
                    index == STORE_FILE && storeFile?.isFile != true -> "$property（指向的文件不存在）"
                    else -> null
                }
            }
        return if (missing.isEmpty() && storeFile != null) {
            Lookup.Complete(
                Injected(
                    storeFile = storeFile,
                    storePassword = values[STORE_PASSWORD].orEmpty(),
                    keyAlias = values[KEY_ALIAS].orEmpty(),
                    keyPassword = values[KEY_PASSWORD].orEmpty(),
                ),
            )
        } else {
            Lookup.Incomplete(missing)
        }
    }

    /** Q9：签名齐了就用；不齐时 SDK 启用则失败，SDK 没启用只告警。 */
    fun decide(
        lookup: Lookup,
        sdkEnabled: Boolean,
    ): Decision =
        when {
            lookup is Lookup.Complete -> {
                Decision.UseFixed(lookup.signing)
            }

            sdkEnabled -> {
                Decision.Fail(
                    "COULI staging 启用了供应商 SDK，但没有注入固定签名（缺 ${missingOf(lookup)}），构建失败（Q9）：" +
                        "随构建机变化的签名不能用于百川 / 拼多多登记。由 ops 在 local.properties 或环境变量里补齐四个键。",
                )
            }

            else -> {
                Decision.KeepDebug(
                    "COULI staging 未注入固定签名（缺 ${missingOf(lookup)}）：产物签名随构建机，不能用于百川 / 拼多多登记",
                )
            }
        }

    private fun missingOf(lookup: Lookup): String = (lookup as? Lookup.Incomplete)?.missing.orEmpty().joinToString("、")

    private fun storeFile(
        path: String,
        baseDir: File,
        home: String,
    ): File = File(VendorSdk.expandHome(path.trim(), home)).let { if (it.isAbsolute) it else File(baseDir, it.path) }
}

/** 读四个键、按 Q9 定行为：SDK 启用却没签名就让构建失败；没启用只告警；齐了打一行（不带任何值）。 */
internal fun Project.resolveStagingSigning(
    local: Properties,
    sdkEnabled: Boolean,
): StagingSigning.Decision {
    val lookup =
        StagingSigning.resolve(
            // 口令、别名原样取（不 trim）；local.properties 优先，其次环境变量
            value = { property, environment ->
                local.getProperty(property)?.takeIf { it.isNotBlank() } ?: providers.environmentVariable(environment).orNull
            },
            baseDir = rootDir,
            home = System.getProperty("user.home"),
        )
    val decision = StagingSigning.decide(lookup, sdkEnabled)
    when (decision) {
        is StagingSigning.Decision.Fail -> throw GradleException(decision.message)
        is StagingSigning.Decision.KeepDebug -> logger.warn(decision.warning)
        is StagingSigning.Decision.UseFixed -> logger.lifecycle("COULI staging 签名：${StagingSigning.CONFIG_NAME}（已注入）")
    }
    return decision
}

/** 注入了固定签名：建 [StagingSigning.CONFIG_NAME] 给 staging 用；没注入时 staging 保持 initWith(debug) 的默认签名。 */
internal fun ApplicationExtension.useStagingSigning(decision: StagingSigning.Decision) {
    val injected = (decision as? StagingSigning.Decision.UseFixed)?.signing ?: return
    val fixed = signingConfigs.create(StagingSigning.CONFIG_NAME)
    fixed.storeFile = injected.storeFile
    fixed.storePassword = injected.storePassword
    fixed.keyAlias = injected.keyAlias
    fixed.keyPassword = injected.keyPassword
    // 百川的安全组件只认 V1 签名（官方常见问题：高版本要在 build.gradle 里指定），minSdk ≥ 24 时 AGP 缺省不打
    fixed.enableV1Signing = true
    buildTypes.getByName(CouliBuildTypes.STAGING).signingConfig = fixed
}
