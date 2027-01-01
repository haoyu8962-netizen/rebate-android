// core:tradejump —— 外跳：apps.json、联盟 SDK。百川只放接口、不可用实现与不引用 SDK 的逻辑层（SdkBaichuanAdapter，TB-APP-AUTH-AND）；
// SDK 绑定在 app/src/baichuanSdk，只在启用了 SDK 的 staging 编译。
plugins {
    alias(libs.plugins.couli.android.library)
}

android {
    namespace = "com.couli.core.tradejump"
}

dependencies {
    // SdkBaichuanAdapter：挂起等 SDK 回调、切回主线程、取消判定的计时
    implementation(libs.kotlinx.coroutines.android)

    // SdkBaichuanAdapterTest：虚拟时钟（8 秒取消判定）与测试调度器当主线程
    testImplementation(libs.kotlinx.coroutines.test)
}
