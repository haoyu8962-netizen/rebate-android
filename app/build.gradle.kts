import com.couli.buildlogic.releaseVersion

// App：AppShell 入口（最小可运行）。三套构建类型见 build-logic 的 couli.android.application（03 §3.6）。
plugins {
    alias(libs.plugins.couli.android.application)
    alias(libs.plugins.couli.android.compose)
    // DS-02：真实目录样例的浅 / 深 Roborazzi 基准（仅测试设施）。
    alias(libs.plugins.roborazzi)
    // Navigation Compose 类型安全路由（APP-02a 的占位接线）
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.couli.app"

    defaultConfig {
        // 三套构建类型同一个包名，测试包与正式包覆盖安装（02 §3.2）。
        applicationId = "com.couli.app"
        // 出正式包时用 COULI_VERSION_CODE / COULI_VERSION_NAME（或同义的 gradle 属性，见 ReleaseInputs）传入，每次发版递增；不传用这里的默认值。
        // routes.json 的 since 从 1.0.0 起（APP-02a：Router 用它判断「since 高于当前版本」；0.1.0 会让所有路由走升级提示）。
        val version = releaseVersion(defaultCode = 1, defaultName = "1.0.0")
        versionCode = version.code
        versionName = version.name
    }

    buildFeatures {
        buildConfig = true
    }

    // APP-10：debug / staging 的本机假 Agent 流（src/debugFeatures 的 AgentFakeStream）回放锁定契约的 15 个流 fixture（contracts/snapshot，逐字节原样）；
    // 只加进这两个构建类型的 assets，Release 制品里没有
    sourceSets {
        listOf("debug", "staging").forEach { type ->
            getByName(type).assets.srcDir(rootProject.file("contracts/snapshot/contracts/fixtures"))
        }
    }

    // N-22（D10-2539）：bridge_origins 验签的随包公钥表 BuildConfig.CONFIG_SIGN_KEYS，空白分隔的若干项 `env:kid:<SPKI DER 十六进制>`
    // （AppConfig.bundledSignKeys 经 ConfigSignKeys.parse 读）。staging 钥只进 debug / staging；release 只放生产钥。
    // 格式 `prod:<kid>:<SPKI DER hex>`，每 env 随包 current + next 两把（契约 Key rotation）。
    // 生产：当前 config-prod-2026-12a（SPKI DER sha256 前 16 位 b3ea8331393995fb）+ 备用 config-prod-2026-12b（965e55158e64f986），2026-12-26 生成；只是公钥
    val configSignKeysProd =
        "prod:config-prod-2026-12a:" +
            "3059301306072a8648ce3d020106082a8648ce3d03010703420004f8fdd5c0432a1cc25fe79b742ca6dd931656b3d5e09ba8d634399d912a1fbc0778" +
            "2024466489efeedd678347c3f1cd8ce6dd0b61a23b9035c4be6aa182a68999 " +
            "prod:config-prod-2026-12b:" +
            "3059301306072a8648ce3d020106082a8648ce3d03010703420004dfc2a939f59b4fdecda06f7c925592dcf3f14f6a9cb8334154894e1f03f5097be3" +
            "52416afecac4112a51d4375519915c2e8a145893ceb1afe34f2c634dca108d"
    // staging：kid config-staging-2026-12c（2026-12-25 重建 staging 时新生成；旧的 2026-11b 私钥已失，不再随包）。SPKI DER，sha256 前 16 位 16b7b123eafed58f；只是公钥
    val configSignKeysStaging =
        "staging:config-staging-2026-12c:" +
            "3059301306072a8648ce3d020106082a8648ce3d03010703420004c2e4c2d9e5babdeed56bf8f797f3d8c6045a94c94401bb87bbb9049697d9b58f85" +
            "b930b930a666043b2819ba3a71e1ceed2e023b6ae49040785981d7d2c67ea7"
    val configSignKeysNonRelease = listOf(configSignKeysStaging, configSignKeysProd).filter { it.isNotBlank() }.joinToString(" ")

    buildTypes {
        getByName("debug") {
            buildConfigField("String", "BUILD_KIND", "\"debug\"")
            buildConfigField("String", "DEFAULT_ENVIRONMENT", "\"test\"")
            buildConfigField("boolean", "DEBUG_FEATURES", "true")
            buildConfigField("String", "CONFIG_SIGN_KEYS", "\"$configSignKeysNonRelease\"")
        }
        getByName("staging") {
            // 构建号带可识别的测试标记；应用名资源「凑狸测试」在 src/staging/res（03 §3.6）。
            versionNameSuffix = "-staging"
            buildConfigField("String", "BUILD_KIND", "\"staging\"")
            buildConfigField("String", "DEFAULT_ENVIRONMENT", "\"staging\"")
            buildConfigField("boolean", "DEBUG_FEATURES", "true")
            buildConfigField("String", "CONFIG_SIGN_KEYS", "\"$configSignKeysNonRelease\"")
        }
        getByName("release") {
            buildConfigField("String", "BUILD_KIND", "\"release\"")
            buildConfigField("String", "DEFAULT_ENVIRONMENT", "\"prod\"")
            buildConfigField("boolean", "DEBUG_FEATURES", "false")
            // 只放生产钥；不得出现任何非 prod 的 kid / 公钥（release-scan 口径）
            buildConfigField("String", "CONFIG_SIGN_KEYS", "\"$configSignKeysProd\"")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
}

dependencies {
    implementation(project(":core:generated"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:config"))
    implementation(project(":core:network"))
    implementation(project(":core:session"))
    implementation(project(":core:router"))
    implementation(project(":core:tradejump"))
    implementation(project(":core:bridge"))
    implementation(project(":core:privacy"))
    implementation(project(":core:tracker"))
    implementation(project(":core:clipboard"))
    implementation(project(":core:orders"))
    implementation(project(":core:push"))
    implementation(project(":core:storage"))
    implementation(project(":core:home"))
    implementation(project(":feature:home"))
    implementation(project(":feature:search"))
    implementation(project(":feature:product"))
    implementation(project(":feature:agent"))
    implementation(project(":feature:orders"))
    implementation(project(":feature:wallet"))
    implementation(project(":feature:me"))
    implementation(project(":feature:auth"))
    implementation(project(":feature:login"))
    implementation(project(":feature:web"))
    implementation(project(":feature:trade"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    // ApiClient 的 OkHttpClient 由 App 按构建类型给（debug / staging 带本机假登录服务，APP-05a）
    implementation(libs.okhttp)
    // 淘宝 web_code 授权页的 Custom Tab（FU-AND-TB-WEBCODE-A，D10-3568）
    implementation(libs.androidx.browser)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit4)
    // 桥调用截止时间走真实 ApiClient 的链路测试（APP-04 R2-01）
    testImplementation(libs.okhttp.mockwebserver)
    // RootScreen 阻断页的 Robolectric Compose 测试（R2-01）
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.compose.ui.test.junit4)
    // 首页设计稿比对截图（APP-11；只写到 build/home-shots，不入库、不比对）：复用已锁定的 Roborazzi
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    debugImplementation(libs.compose.ui.test.manifest)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.compose.ui.test.junit4)
}
