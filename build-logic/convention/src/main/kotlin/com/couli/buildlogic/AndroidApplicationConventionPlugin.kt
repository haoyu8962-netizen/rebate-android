package com.couli.buildlogic

import com.android.build.api.dsl.ApkSigningConfig
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType

/**
 * App 模块：三套构建类型 debug / staging / release（03 §3.6、02 §3.2），applicationId 三套相同。
 * staging 在 debug 基础上关可调试；不设 applicationIdSuffix（与正式包同包名、覆盖安装）。
 *
 * TB-APP-AUTH-AND（D10-3709 / D10-3711 / D10-3717）：
 * - 百川 SDK 注入见 [VendorSdk]：只有 staging、而且有包并通过校验才启用，debug、release 永远是桩；
 * - staging 固定签名见 [StagingSigning]：注入了就用，没注入时 SDK 启用则构建失败、SDK 没启用只告警（Q9）。
 */
class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.application")
            pluginManager.apply("couli.lint")

            val local = couliLocalProperties()
            val baichuan = resolveVendorSdk(BAICHUAN_ANDROID_SDK, local)
            val signing = resolveStagingSigning(local, sdkEnabled = VendorSdk.enabledFor(CouliBuildTypes.STAGING, baichuan))

            extensions.configure<ApplicationExtension> {
                compileSdk = intVersion("android-compileSdk")
                defaultConfig {
                    minSdk = intVersion("android-minSdk")
                    targetSdk = intVersion("android-targetSdk")
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }
                compileOptions {
                    sourceCompatibility = COULI_JAVA_VERSION
                    targetCompatibility = COULI_JAVA_VERSION
                }
                val releaseSigning = createReleaseSigning(target)
                buildTypes {
                    getByName(CouliBuildTypes.DEBUG) {
                        isDebuggable = true
                        isMinifyEnabled = false
                    }
                    create(CouliBuildTypes.STAGING) {
                        initWith(getByName(CouliBuildTypes.DEBUG))
                        isDebuggable = false
                        isMinifyEnabled = false
                        // 依赖库没有 staging 时按 debug 取
                        matchingFallbacks += listOf(CouliBuildTypes.DEBUG)
                    }
                    getByName(CouliBuildTypes.RELEASE) {
                        isDebuggable = false
                        isMinifyEnabled = true
                        isShrinkResources = true
                        // null 时 assembleRelease 产出未签名 APK（日常与 CI）；正式证书由负责人提供（../couli-runs/NATIVE/needs.md N-04）
                        signingConfig = releaseSigning
                    }
                }
                useStagingSigning(signing)
                testOptions {
                    unitTests.isIncludeAndroidResources = true
                    unitTests.all { test ->
                        test.jvmArgs(ROBOLECTRIC_JVM_ARGS)
                        // DS-02：目录组件浅 / 深快照与大字号检查共 2000 余个 Robolectric 原生绘制用例，默认 512M 堆在同一测试进程里会耗尽
                        test.maxHeapSize = ROBOLECTRIC_MAX_HEAP
                    }
                }
                configureAndroidLint(lint)
            }
            addVendorSdkDependencies(BAICHUAN_ANDROID_SDK, baichuan)

            extensions.getByType<ApplicationAndroidComponentsExtension>().apply {
                onVariants(selector().all()) { variant ->
                    addDebugFeatureSources(variant.buildType, variant.sources.kotlin, variant.sources.res)
                    addVendorSdkSources(BAICHUAN_ANDROID_SDK, baichuan, variant)
                }
            }
        }
    }
}

/** 签名材料只从环境变量 / gradle 属性取（ReleaseInputs），不入库；一项都没给时返回 null，release 保持未签名。 */
private fun ApplicationExtension.createReleaseSigning(project: Project): ApkSigningConfig? =
    project.releaseSigning()?.let { signing ->
        signingConfigs.create(CouliBuildTypes.RELEASE) {
            storeFile = signing.storeFile
            storePassword = signing.storePassword
            keyAlias = signing.keyAlias
            keyPassword = signing.keyPassword
        }
    }
