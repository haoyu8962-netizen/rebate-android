package com.couli.buildlogic

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 一个供应商 SDK 的注入口径（TB-APP-AUTH-AND 第 1 步计划 §2；D10-3709 / D10-3711 / D10-3717）。写成通用的，拼多多以后可以复用。
 *
 * SDK 二进制不进公开仓库：ops 放在构建机上仓库外的目录（[dirProperty] 或 [dirEnvironment] 指向它），
 * 仓库里只有清单 [manifestPath]（文件名 + SHA-256，公开元数据）。
 */
data class VendorSdkSpec(
    /** 日志与报错里的名字：`COULI <label> sdk: on / off`。 */
    val label: String,
    val version: String,
    /** 工作树 local.properties 的键（优先）。 */
    val dirProperty: String,
    /** 环境变量（local.properties 没写时用）。 */
    val dirEnvironment: String,
    /** 清单，相对仓库根。 */
    val manifestPath: String,
    /** 有包的 staging 才加的源码目录、覆盖清单（相对 app 模块）。 */
    val sdkKotlinDir: String,
    val sdkManifestFile: String,
    /** SDK 目录下的资源目录（有就加进有包的 staging）。 */
    val sdkResSubdir: String,
    /** 其余情况一律加的桩源码目录（相对 app 模块）。 */
    val stubKotlinDir: String,
    /** 有包的 staging 另加的 Maven 依赖（libs.versions.toml 的别名），只进 stagingImplementation。 */
    val stagingLibraries: List<String>,
    /** 有包的 staging 从 APK 里排除的原生库（AGP `packaging.jniLibs.excludes` 的 glob）；其余变体不加。 */
    val stagingJniExcludes: List<String> = emptyList(),
    /**
     * 有包的 staging 打完包后 APK 里不得出现的文件名（只认 `*` 通配，不分大小写，任何目录都算）；不为空时注册构建期断言，
     * 挂在 assemble / package 上，命中就让构建失败。
     */
    val forbiddenApkFileNames: List<String> = emptyList(),
    /** 有包的 staging 打完包后 APK 里必须有的条目（整个路径匹配的正则 → 缺了会怎样）；和上面同一个断言。 */
    val requiredApkEntries: Map<String, String> = emptyMap(),
)

/**
 * 百川 Android 5.0.2.6（计划 §1.1、§2.1、§2.2；Q3）。目录指向版本目录 `…/baichuan-sdk/android/5.0.2.6`，
 * 其下 `aar/` 放 13 个 aar、`res/drawable/yw_1222_baichuan.jpg` 由 ops 在负责人做完 A4 后放入。
 */
val BAICHUAN_ANDROID_SDK =
    VendorSdkSpec(
        label = "baichuan",
        version = "5.0.2.6",
        dirProperty = "couli.vendor.baichuanAndroidDir",
        dirEnvironment = "COULI_BAICHUAN_ANDROID_DIR",
        manifestPath = "tools/vendor/baichuan-android-5.0.2.6.sha256",
        sdkKotlinDir = "src/baichuanSdk/kotlin",
        sdkManifestFile = "src/baichuanSdk/AndroidManifest.xml",
        sdkResSubdir = "res",
        stubKotlinDir = "src/baichuanStub/kotlin",
        // Q3：fastjson（各 aar 引用、包里没有）与 Jetify 之后的 appcompat（Theme.AppCompat、AlertDialog）。
        // recyclerview / legacy-support-v4 只在锁内资源链接确实缺时再加（见 c1 交回）。
        stagingLibraries = listOf("fastjson", "androidx-appcompat"),
        // D10-3793 / D10-3799 / D10-3805：jsengine 一族（只在容器组件里）只在 SDK 启用的
        // staging 排除；初始化走 BEFORE_CALL_API、不进 triver，
        // app 不调进容器的入口由 app 单测 BaichuanSdkEntryGuardTest 守住。排除后再由构建期断言核对 APK 里确实没有。
        stagingJniExcludes = listOf(VendorApkGuard.JSENGINE_JNI_EXCLUDE),
        forbiddenApkFileNames = listOf(VendorApkGuard.JSENGINE_FILE_NAME),
        // 缺任何一项 SDK 都初始化失败、打不开淘宝，而构建和单测看不出来（真机逐项核过：缺 V1 签名报 125，图片被改名报 122）
        requiredApkEntries =
            mapOf(
                "res/drawable[^/]*/yw_1222_baichuan\\.jpg" to "安全图片要保持原路径（gradle.properties 的 android.enableResourceOptimizations）",
                "META-INF/[^/]+\\.(RSA|DSA|EC)" to "要有 V1 签名（StagingSigning 的 enableV1Signing）",
            ),
    )

/** 清单里的一项：相对 SDK 目录的路径与小写十六进制 SHA-256。 */
data class VendorFile(
    val path: String,
    val sha256: String,
)

/** 清单解析结果：能用的项，以及格式问题（有问题就不能算「有包」）。 */
data class VendorManifest(
    val entries: List<VendorFile>,
    val problems: List<String>,
)

/** 找包、核包的结果。 */
sealed interface VendorPackage {
    /** 没配 SDK 目录：无包，编桩。 */
    data class Absent(
        val reason: String,
    ) : VendorPackage

    /** 配了目录，清单里每个文件的名字和摘要都对上：有包。[binaries] 是要进 stagingImplementation 的 aar / jar。 */
    data class Verified(
        val dir: File,
        val binaries: List<File>,
        val manifestSha256: String,
    ) : VendorPackage

    /** 配了目录但对不上：构建失败，不退回桩。 */
    data class Rejected(
        val dir: String,
        val problems: List<String>,
    ) : VendorPackage
}

/** 纯逻辑部分（不碰 Gradle / AGP），build-logic 单测直接测它。 */
object VendorSdk {
    /** 清单里还没实算的摘要（ops 放好包后由本线锁内填）。 */
    const val PENDING_DIGEST = "pending"

    private val DIGEST = Regex("^[0-9a-f]{64}$")
    private val WHITESPACE = Regex("\\s+")
    private val BINARY_EXTENSIONS = setOf("aar", "jar")
    private const val SHORT_DIGEST = 12
    private const val BUFFER_SIZE = 64 * 1024

    /** 找目录的顺序：local.properties → 环境变量 → 都没有（null）。空白值当没写。 */
    fun locate(
        localProperty: String?,
        environment: String?,
    ): String? = localProperty?.trim()?.takeIf { it.isNotEmpty() } ?: environment?.trim()?.takeIf { it.isNotEmpty() }

    /** `~/` 开头的路径按 [home] 展开（local.properties 不展开 `~`）。 */
    fun expandHome(
        path: String,
        home: String,
    ): String = if (path == "~" || path.startsWith("~/")) home + path.removePrefix("~") else path

    fun parseManifest(text: String): VendorManifest {
        val entries = mutableListOf<VendorFile>()
        val problems = mutableListOf<String>()
        text.lines().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val parts = line.split(WHITESPACE, limit = 2)
            val digest = parts[0]
            val path = parts.getOrNull(1)?.trim().orEmpty()
            val problem =
                when {
                    path.isEmpty() -> "清单第 ${index + 1} 行格式不对（应为「<sha256>  <相对路径>」）"
                    !safeRelative(path) -> "清单第 ${index + 1} 行路径不合法：$path（只能是 SDK 目录下的相对路径）"
                    entries.any { it.path == path } -> "清单里 $path 重复"
                    digest == PENDING_DIGEST -> "清单里 $path 的摘要还没填（pending：ops 放好包后锁内实算填入）"
                    !DIGEST.matches(digest) -> "清单里 $path 的摘要不是 64 位小写十六进制"
                    else -> null
                }
            if (problem == null) entries += VendorFile(path, digest) else problems += problem
        }
        if (entries.isEmpty() && problems.isEmpty()) problems += "清单里没有任何文件"
        return VendorManifest(entries, problems)
    }

    /**
     * 配了目录（[configuredDir] 非 null）就逐个核：清单格式、每个文件在不在、摘要对不对、二进制目录里有没有清单外的文件。
     * [manifestText] 为 null 表示仓库里缺清单；[repoRoot] 是仓库根，SDK 必须放在它外面（[insideRepo]）。
     */
    fun inspect(
        spec: VendorSdkSpec,
        configuredDir: String?,
        manifestText: String?,
        home: String,
        repoRoot: File? = null,
    ): VendorPackage =
        if (configuredDir == null) {
            VendorPackage.Absent("没有配置 SDK 目录（local.properties 的 ${spec.dirProperty} 或环境变量 ${spec.dirEnvironment}）")
        } else {
            verify(File(expandHome(configuredDir, home)), manifestText, repoRoot)
        }

    fun verify(
        dir: File,
        manifestText: String?,
        repoRoot: File? = null,
    ): VendorPackage {
        val problems = mutableListOf<String>()
        val manifest = manifestText?.let { parseManifest(it) }
        when {
            manifest == null -> {
                problems += "仓库里缺清单文件"
            }

            !dir.isDirectory -> {
                problems += "SDK 目录不存在或不是目录"
            }

            else -> {
                problems += manifest.problems
                problems += manifest.entries.mapNotNull { checkFile(dir, it) }
                problems += unlisted(dir, manifest.entries)
                problems += insideRepo(dir, manifest.entries, repoRoot)
            }
        }
        // 常见配错：指到了 aar/ 本身
        if (problems.isNotEmpty() && dir.name == "aar") problems += "目录应指向版本目录，也就是 aar/ 的上一级；清单里的路径带 aar/ 前缀"
        val manifestSha256 = manifestText?.let { sha256(it.toByteArray(Charsets.UTF_8)) }
        return if (problems.isEmpty() && manifest != null && manifestSha256 != null) {
            VendorPackage.Verified(
                dir = dir,
                binaries = manifest.entries.filter { it.path.substringAfterLast('.') in BINARY_EXTENSIONS }.map { File(dir, it.path) },
                manifestSha256 = manifestSha256,
            )
        } else {
            VendorPackage.Rejected(dir.path, problems)
        }
    }

    /** 只有 staging、而且有包并通过校验，才启用真实现；debug、release 与包无关。 */
    fun enabledFor(
        buildType: String?,
        pkg: VendorPackage,
    ): Boolean = buildType == CouliBuildTypes.STAGING && pkg is VendorPackage.Verified

    /** 构建日志里的那一行（Q8 必看项）。 */
    fun statusLine(
        spec: VendorSdkSpec,
        pkg: VendorPackage,
    ): String =
        when (pkg) {
            is VendorPackage.Verified -> {
                "COULI ${spec.label} sdk: on (${spec.version}, manifest ${pkg.manifestSha256.take(SHORT_DIGEST)}; 只用于 staging)"
            }

            is VendorPackage.Absent -> {
                "COULI ${spec.label} sdk: off (${pkg.reason}；所有构建类型编桩)"
            }

            is VendorPackage.Rejected -> {
                "COULI ${spec.label} sdk: rejected (${pkg.dir})"
            }
        }

    fun failureMessage(
        spec: VendorSdkSpec,
        pkg: VendorPackage.Rejected,
    ): String =
        buildString {
            append("COULI ${spec.label} sdk: 配置了 SDK 目录 ${pkg.dir}，但和仓库清单 ${spec.manifestPath} 对不上，构建失败（不退回桩）：")
            pkg.problems.forEach { append("\n  - ").append(it) }
            append("\n要编桩就去掉 local.properties 的 ${spec.dirProperty} 和环境变量 ${spec.dirEnvironment}。")
        }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return hex(digest.digest())
    }
}

/**
 * 供应商 SDK 的 APK 打包守卫（TB-APP-AUTH-AND 提交 4b；D10-3793 / D10-3799）：启用 SDK 的 staging 要排除哪些原生库、要不要注册构建期断言、
 * 断言怎么判。纯逻辑（不碰 Gradle / AGP），build-logic 单测直接测它；接线在 VendorSdkWiring.kt。
 */
object VendorApkGuard {
    /** 百川 staging 排除 jsengine 一族用的 jniLibs glob（D10-3793）。 */
    const val JSENGINE_JNI_EXCLUDE = "**/libjsengine*.so"

    /** 构建期断言认的文件名（与上面的 glob 同一族；断言不分大小写、不看目录，比排除更宽）。 */
    const val JSENGINE_FILE_NAME = "libjsengine*.so"

    /** 这个变体要加的 jniLibs 排除：只有 SDK 启用的 staging 才是 [VendorSdkSpec.stagingJniExcludes]，其余一律为空。 */
    fun jniExcludesFor(
        spec: VendorSdkSpec,
        buildType: String?,
        pkg: VendorPackage,
    ): List<String> = if (VendorSdk.enabledFor(buildType, pkg)) spec.stagingJniExcludes else emptyList()

    /** 这个变体要不要注册 APK 构建期断言：只有 SDK 启用的 staging，而且写了不得有或必须有的条目。 */
    fun apkCheckRequired(
        spec: VendorSdkSpec,
        buildType: String?,
        pkg: VendorPackage,
    ): Boolean = VendorSdk.enabledFor(buildType, pkg) && (spec.forbiddenApkFileNames.isNotEmpty() || spec.requiredApkEntries.isNotEmpty())

    /** APK（zip）条目名里，文件名命中 [forbidden] 的那些（排好序）。目录不限，不分大小写。 */
    fun forbiddenEntries(
        entryNames: Collection<String>,
        forbidden: List<String>,
    ): List<String> {
        val patterns = forbidden.map(::fileNamePattern)
        return entryNames.filter { entry -> patterns.any { it.matches(entry.substringAfterLast('/')) } }.sorted()
    }

    /** 读一个 APK 的全部条目名；打不开就抛异常（构建失败，不当作通过）。 */
    fun apkEntryNames(apk: File): List<String> =
        ZipFile(apk).use { zip ->
            zip
                .entries()
                .asSequence()
                .map { it.name }
                .toList()
        }

    /**
     * 构建期断言的判定：[apks] 是这个变体打出来的全部 APK。一个都没有算失败（fail-closed）；[required] 里没找到的、命中 [forbidden] 的条目各报一行。
     * 返回空表示通过。
     */
    fun apkCheckFailures(
        apks: List<File>,
        forbidden: List<String>,
        required: Map<String, String> = emptyMap(),
    ): List<String> {
        if (apks.isEmpty()) return listOf("没有找到要检查的 APK")
        return apks.flatMap { apk ->
            if (!apk.isFile) {
                listOf("APK 不存在：${apk.path}")
            } else {
                val names = apkEntryNames(apk)
                val missing = required.filterKeys { pattern -> names.none(Regex(pattern)::matches) }
                forbiddenEntries(names, forbidden).map { "${apk.name} 里有不允许的原生库 $it" } +
                    missing.map { "${apk.name} 里没有 ${it.key}：${it.value}" }
            }
        }
    }

    /** 文件名通配（只认 `*`，其余字符按字面）→ 整名匹配、不分大小写的正则。 */
    private fun fileNamePattern(glob: String): Regex =
        Regex(glob.split('*').joinToString(".*") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
}

private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

private fun safeRelative(path: String): Boolean =
    !path.startsWith("/") && !path.contains('\\') && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

private fun checkFile(
    dir: File,
    entry: VendorFile,
): String? {
    val file = File(dir, entry.path)
    return when {
        !file.isFile -> "缺文件 ${entry.path}"
        VendorSdk.sha256(file) != entry.sha256 -> "${entry.path} 的 SHA-256 和清单不符"
        else -> null
    }
}

/** SDK 不许放在仓库里（哪怕是被忽略的目录），也不许用链接绕回仓库：都按真实路径判。 */
private fun insideRepo(
    dir: File,
    entries: List<VendorFile>,
    repoRoot: File?,
): List<String> {
    val repo = repoRoot?.canonicalFile ?: return emptyList()
    return if (dir.canonicalFile.startsWith(repo)) {
        listOf("SDK 目录在仓库里，必须放在仓库外面")
    } else {
        entries.filter { File(dir, it.path).canonicalFile.startsWith(repo) }.map { "${it.path} 指回了仓库里，必须放在仓库外面" }
    }
}

/** 清单里二进制所在的各个目录（如 aar/）下，不在清单里的文件也算不对（多放、放错版本都要报出来）。 */
private fun unlisted(
    dir: File,
    entries: List<VendorFile>,
): List<String> {
    val listed = entries.map { it.path }.toSet()
    val subdirs = entries.map { it.path.substringBeforeLast('/', missingDelimiterValue = "") }.distinct().filter { it.isNotEmpty() }
    val extra =
        subdirs.flatMap { sub ->
            File(dir, sub)
                .listFiles()
                .orEmpty()
                .filter { it.isFile && "$sub/${it.name}" !in listed }
                .map { "清单外的文件 $sub/${it.name}" }
        }
    return extra.sorted()
}
