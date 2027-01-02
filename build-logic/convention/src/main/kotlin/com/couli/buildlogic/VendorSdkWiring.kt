package com.couli.buildlogic

import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.BuiltArtifactsLoader
import com.android.build.api.variant.ManifestFiles
import com.android.build.api.variant.SourceDirectories
import com.android.build.api.variant.Variant
import java.io.File
import java.io.StringReader
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.register
import org.gradle.work.DisableCachingByDefault

// VendorSdk 的 Gradle / AGP 接线（couli.android.application 调用）；判定逻辑在 VendorSdk.kt，build-logic 单测测那边。

/** 工作树根目录的 local.properties（没有就是空的）。经 providers 读，兼容配置缓存。 */
internal fun Project.couliLocalProperties(): Properties {
    val text =
        providers
            .fileContents(rootProject.layout.projectDirectory.file("local.properties"))
            .asText
            .orNull
    return Properties().apply { text?.let { load(StringReader(it)) } }
}

/** 一个注入值：local.properties 优先，其次环境变量；空白当没写。 */
internal fun Project.couliInjected(
    local: Properties,
    property: String,
    environment: String,
): String? = VendorSdk.locate(local.getProperty(property), providers.environmentVariable(environment).orNull)

/** 找包、核包、打状态行；配了目录却对不上就让构建失败。 */
internal fun Project.resolveVendorSdk(
    spec: VendorSdkSpec,
    local: Properties,
): VendorPackage {
    val manifestText =
        providers
            .fileContents(rootProject.layout.projectDirectory.file(spec.manifestPath))
            .asText
            .orNull
    val pkg =
        VendorSdk.inspect(
            spec = spec,
            configuredDir = couliInjected(local, spec.dirProperty, spec.dirEnvironment),
            manifestText = manifestText,
            home = System.getProperty("user.home"),
            repoRoot = rootProject.layout.projectDirectory.asFile,
        )
    if (pkg is VendorPackage.Rejected) throw GradleException(VendorSdk.failureMessage(spec, pkg))
    logger.lifecycle(VendorSdk.statusLine(spec, pkg))
    return pkg
}

/** 有包时：aar 与 [VendorSdkSpec.stagingLibraries] 只进 stagingImplementation；debug、release 不引用。 */
internal fun Project.addVendorSdkDependencies(
    spec: VendorSdkSpec,
    pkg: VendorPackage,
) {
    if (pkg !is VendorPackage.Verified) return
    val configuration = "${CouliBuildTypes.STAGING}Implementation"
    dependencies.add(configuration, files(pkg.binaries))
    spec.stagingLibraries.forEach { alias -> dependencies.add(configuration, library(alias)) }
}

/**
 * 每个变体二选一：启用 SDK 的 staging 加 [VendorSdkSpec.sdkKotlinDir]、SDK 目录的资源、覆盖清单（各自存在时），并装上
 * [addVendorSdkPackagingGuards]（排除 + 构建期断言）；其余变体（debug、release、无包的 staging）只加 [VendorSdkSpec.stubKotlinDir]。
 */
internal fun Project.addVendorSdkSources(
    spec: VendorSdkSpec,
    pkg: VendorPackage,
    variant: Variant,
) {
    val kotlin: SourceDirectories.Flat? = variant.sources.kotlin
    val res: SourceDirectories.Layered? = variant.sources.res
    val manifests: ManifestFiles? = variant.sources.manifests
    if (VendorSdk.enabledFor(variant.buildType, pkg) && pkg is VendorPackage.Verified) {
        if (file(spec.sdkKotlinDir).isDirectory) kotlin?.addStaticSourceDirectory(spec.sdkKotlinDir)
        val sdkRes = File(pkg.dir, spec.sdkResSubdir)
        if (sdkRes.isDirectory) res?.addStaticSourceDirectory(sdkRes.absolutePath)
        if (file(spec.sdkManifestFile).isFile) manifests?.addStaticManifestFile(spec.sdkManifestFile)
        addVendorSdkPackagingGuards(spec, pkg, variant)
    } else if (file(spec.stubKotlinDir).isDirectory) {
        kotlin?.addStaticSourceDirectory(spec.stubKotlinDir)
    }
}

/**
 * 启用 SDK 的 staging（D10-3793 / D10-3799）：
 * - 排除：[VendorApkGuard.jniExcludesFor] 给出的 glob 加进这个变体的 `packaging.jniLibs.excludes`（只改这个变体，debug、release、无包的 staging 不加）；
 * - 构建期断言：[VendorApkGuard.apkCheckRequired] 成立时注册 [VendorApkCheckTask]，读这个变体最终的 APK 产物，命中
 *   [VendorSdkSpec.forbiddenApkFileNames] 或缺了 [VendorSdkSpec.requiredApkEntries] 就让构建失败。assemble 依赖它（assemble 成功就一定
 *   查过），package 以它收尾（只跑 package 或 install 也会查）。
 * 判定都在 [VendorApkGuard]，build-logic 单测测那边；这里只接线。
 */
internal fun Project.addVendorSdkPackagingGuards(
    spec: VendorSdkSpec,
    pkg: VendorPackage,
    variant: Variant,
) {
    val excludes = VendorApkGuard.jniExcludesFor(spec, variant.buildType, pkg)
    if (excludes.isNotEmpty()) {
        variant.packaging.jniLibs.excludes
            .addAll(excludes)
    }
    if (!VendorApkGuard.apkCheckRequired(spec, variant.buildType, pkg)) return
    val variantName = variant.name.replaceFirstChar { it.uppercase() }
    val labelName = spec.label.replaceFirstChar { it.uppercase() }
    val reportFile = layout.buildDirectory.file("couli/vendor-sdk-apk-check/${variant.name}.txt")
    val check =
        tasks.register<VendorApkCheckTask>("check$variantName${labelName}SdkApk") {
            group = "verification"
            description = "${spec.label} SDK：$variantName APK 里该有的都有、不该有的都没有（D10-3799）"
            label.set(spec.label)
            forbiddenFileNames.set(spec.forbiddenApkFileNames)
            requiredEntries.set(spec.requiredApkEntries)
            apkDirectory.set(variant.artifacts.get(SingleArtifact.APK))
            builtArtifactsLoader.set(variant.artifacts.getBuiltArtifactsLoader())
            report.set(reportFile)
        }
    val assembleName = "assemble$variantName"
    val packageName = "package$variantName"
    tasks.configureEach {
        when (name) {
            assembleName -> dependsOn(check)
            packageName -> finalizedBy(check)
        }
    }
}

/** 构建期断言（D10-3799）：判定见 [VendorApkGuard.apkCheckFailures]；通过时写一份报告（列出查过的 APK），命中或找不到 APK 就失败。 */
@DisableCachingByDefault(because = "构建期断言每次按 APK 产物判定，结果只有通过或失败")
abstract class VendorApkCheckTask : DefaultTask() {
    @get:Input
    abstract val label: Property<String>

    @get:Input
    abstract val forbiddenFileNames: ListProperty<String>

    @get:Input
    abstract val requiredEntries: MapProperty<String, String>

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val apkDirectory: DirectoryProperty

    @get:Internal
    abstract val builtArtifactsLoader: Property<BuiltArtifactsLoader>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val built = builtArtifactsLoader.get().load(apkDirectory.get())
        val apks = built?.elements?.map { File(it.outputFile) }.orEmpty()
        val forbidden = forbiddenFileNames.get()
        val failures = VendorApkGuard.apkCheckFailures(apks, forbidden, requiredEntries.get())
        if (failures.isNotEmpty()) {
            throw GradleException(
                buildString {
                    append("COULI ${label.get()} sdk: APK 构建期断言失败（D10-3799）：")
                    failures.forEach { append("\n  - ").append(it) }
                },
            )
        }
        report.get().asFile.writeText(apks.joinToString("\n", postfix = "\n") { "ok ${it.name}" })
    }
}
