# rebate-android

凑狸 Android 原生壳。规则见 `AGENTS.md`。

## 本机环境

- JDK 21：`JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`
- Android SDK：`ANDROID_HOME=~/Library/Android/sdk`（compileSdk / targetSdk 36，minSdk 26）
- Gradle 一律用 `./gradlew`（wrapper 9.8.0）；依赖版本全在 `gradle/libs.versions.toml`

## 常用命令

| 用途 | 命令 |
| --- | --- |
| 本机 CI（全部） | `tools/ci/verify.sh` |
| 本机 CI（快速：生成物检查 + assembleDebug） | `tools/ci/verify.sh --fast` |
| 重建契约快照（换锁定版本时） | `REBATE_PLATFORM_DIR=… COULI_DIR=… tools/contracts/sync.sh` |
| 生成代码 / 查漂移 | `python3 tools/codegen/gen.py` / `python3 tools/codegen/gen.py --check` |
| 静态检查 | `./gradlew ktlintCheck detekt lint`（`detekt` 带自定义规则 `couliRules`） |
| 自动格式化 | `./gradlew ktlintFormat` |
| 单元测试 | `./gradlew testDebugUnitTest` |
| UI 冒烟（需模拟器） | `./gradlew connectedDebugAndroidTest` |
| Release 制品扫描 | `tools/ci/release-scan.sh app/build/outputs/apk/release/app-release-unsigned.apk`；`--self-test` 证明扫描有效 |
| 正式包发布闸（只对要发出去的包） | `python3 tools/ci/release-gate.py <apk> --last-version-code <上一版> --legal-versions <隐私政策版本>,<用户协议版本>`，见「怎么出正式包」 |

## 构建类型（03 §3.6）

| 构建类型 | 默认环境 | 调试能力 | 应用名 | 说明 |
| --- | --- | --- | --- | --- |
| `debug` | test（可切换） | 有（`src/debugFeatures`） | 凑狸 | 开发机 |
| `staging` | staging（可切换） | 有（`src/debugFeatures`） | 凑狸测试 | 不可调试；versionName 带 `-staging` |
| `release` | prod（不能切换） | 无 | 凑狸 | R8；没给签名材料时产出未签名包（见「怎么出正式包」） |

三套同一个 applicationId `com.couli.app`，覆盖安装。非 prod 地址、调试面板、`debug_only` 路由只在
`src/debugFeatures`（debug 与 staging 共用），release 制品里不存在，由 `tools/ci/release-scan.sh` 检查。

## 怎么出正式包

**1. 先凑齐这些**

| 需要什么 | 谁提供 | 放哪里 |
| --- | --- | --- |
| 正式签名证书、别名、两个口令 | 负责人（证书自己保管并备份：丢了就再也不能给已安装的用户升级） | 环境变量，见下；证书放仓库外面，不入库、不发聊天 |
| 生产验签公钥（当前一把 + 备用一把） | 后端 / 运维 | `app/build.gradle.kts` 的 `configSignKeysProd` |
| 线上已发布的隐私政策、用户协议版本号 | 后台「协议版本」 | `tools/codegen/legal-versions.json`（唯一登记处，含隐私政策最低版本；现填 1 / 1 / 1，待线上发布后核对）。改完运行 `python3 tools/codegen/gen.py`，首次同意记下的版本、登录上报的版本都跟着变 |
| 上一版的 versionCode | 上次发版的归档记录 | 发布闸的参数；第一次发填 0 |

**2. 构建**（在自己的终端里执行；口令用 `read -rs` 输入，不会显示，也不会留在命令历史里）

```bash
export COULI_VERSION_CODE=2          # 整数，每次发版都要比上一版大
export COULI_VERSION_NAME=1.0.1      # 三段数字，每段最多 9 位，不低于 1.0.0
export COULI_SIGNING_STORE_FILE=/仓库外的路径/证书文件
export COULI_SIGNING_KEY_ALIAS=别名
read -rs COULI_SIGNING_STORE_PASSWORD; export COULI_SIGNING_STORE_PASSWORD
read -rs COULI_SIGNING_KEY_PASSWORD; export COULI_SIGNING_KEY_PASSWORD
./gradlew :app:assembleRelease
```

- 版本号不传就用 `app/build.gradle.kts` 里的默认值；传了但不合法，构建直接失败。
- 签名四项给齐才签名，产物是 `app/build/outputs/apk/release/app-release.apk`；只给一部分，构建直接失败；都不给，产物是
  `app-release-unsigned.apk`（日常与 CI 用，手机装不上）。
- 也可以用 gradle 属性（`couli.version.code`、`couli.version.name`、`couli.signing.storeFile`、`couli.signing.storePassword`、
  `couli.signing.keyAlias`、`couli.signing.keyPassword`），两处都给时属性优先。口令不要用 `-P` 写在命令行上（会进命令历史和进程列表）。

**3. 过发布闸**（以 0 退出才能发；有一项要读仓库里的协议版本登记，所以要在打这个包的同一个提交上跑）

```bash
python3 tools/ci/release-gate.py app/build/outputs/apk/release/app-release.apk --last-version-code 1 --legal-versions 1,1
```

它检查生产地址、生产验签公钥、协议版本（线上、登记文件、包内三处要完全相同）、签名、版本号和调试残留，缺的一次列全。退出码：0 可以发，1 不能发，2 工具自己出错（不算结论）。
`--legal-versions` 必填，写线上已发布的「隐私政策版本,用户协议版本」（到后台「协议版本」核对，不要照抄登记文件）。
通过时会打印签名证书指纹，人工核对它就是登记的那一个。

**4. 归档**（每一版都要，和安装包放在一起，存仓库外）

- 安装包 `app-release.apk`；
- `app/build/outputs/mapping/release/mapping.txt`：正式包的代码名被压缩过，没有**同一次构建**的这份文件，线上崩溃记录就看不懂，事后也补不出来；
- 版本号、代码提交号、证书指纹。

## 模块

`app → feature/* → core/* → core:generated`；feature 之间不得互相依赖（构建期检查）。
convention 插件在 `build-logic/convention`：`couli.android.application`、`couli.android.library`、
`couli.android.compose`、`couli.kotlin.library`、`couli.lint`。
