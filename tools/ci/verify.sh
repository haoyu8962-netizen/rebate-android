#!/bin/bash
# 本机 CI 入口（APP-01；03 §11）。任一步失败即退出非零，最后打印各步结果汇总。
#
# 用法：
#   tools/ci/verify.sh          全部步骤
#   tools/ci/verify.sh --fast   只跑到生成物检查与一次 assembleDebug
#   tools/ci/verify.sh --ci-part=main | --ci-part=device
#                               只给 GitHub Actions 的两个配对作业用（D10-2857；本机拒绝）：device 只跑第 6b 步仪器测试，
#                               main 跑其余全部步骤、第 6b 步记「委托」；两个作业合起来覆盖全部步骤，对照表见 .github/workflows/ci.yml
#
# 步骤：
#   1. 快照与 contract.lock 一致：按锁定提交重建逐字节比较 + lock files 哈希（tools/contracts/sync.sh --check；
#      取不到 rebate-platform / couli 即失败，CT-LOCK-01）
#   2. python3 tools/codegen/gen.py --check（生成物无漂移）
#   3. ./gradlew ktlintCheck detekt lint（含自定义规则 couliRules；0 问题）
#   4. 源码规则扫描器单测（./gradlew -p build-logic :convention:test：字符串模板嵌套、原始字符串、字符字面量、注释）；
#      lint 违反样例必须报错（tools/ci/lint-fixtures/ 每条规则至少一个；含插值里的中文、插值里的 SDK 初始化、多美元符号插值、
#      扫不完整的文件与空扫描根——F-X-07 fail-closed；Java 块注释不嵌套——FU-AND-0715 R1-04；Java 单独回车结束行注释——R2-02，
#      运行前先核对样例里确实有单独回车字节；FU-AND-0717 F-X-07 补充 / 补充二：转义写的中文、块注释边界与反引号标识符里的 SDK 初始化、
#      Unicode 行终止符按扫不完整——运行前同样核对样例里确实有 U+2028 字节）；百川 SDK 绑定的单文件放行（D10-3717 Q2 甲）：
#      放行样例必须通过，同目录别的文件、别的目录里同名的 AlibcSdkPort.kt 必须被拦
#   5. ./gradlew assembleDebug assembleStaging assembleRelease assembleDebugAndroidTest
#   6. ./gradlew testDebugUnitTest -Proborazzi.test.verify=true（含 Robolectric、ContractConformanceTest、DS-01 格式向量 FormatVectorTest，
#      以及全部快照用例与入库基准图的比对）；
#      ./gradlew :core:designsystem:verifyRoborazziDebug :feature:home:verifyRoborazziDebug :feature:agent:verifyRoborazziDebug（DS-01 组件快照、APP-11 首页 golden 页、
#      APP-10 Agent 页 15 个流 fixture 与构造样例，与入库基准图 src/test/snapshots 比对）
#   6b. tools/ci/ui-tests.sh：feature:web 真实 WebView 仪器测试（installDebugAndroidTest + am instrument，以「OK (N tests)」为准），
#      含一致性页 ConformancePageTest（逐项断言 window.__RESULT__）；需要一台在线的设备或模拟器，没有即失败
#   7. python3 tools/codegen/test_gen.py（生成器命名规则；含用 Gradle 缓存里的 Kotlin 编译器真编译探针生成物，
#      所以放在构建之后，COULI_GEN_REQUIRE_KOTLINC=1：找不到编译器即失败，不跳过）
#   8. tools/ci/release-scan.sh <release apk>、--self-test（debug / staging 命中、release 不命中；含组件目录页标记）
#      与 --self-test-tools（非 ZIP、注入返回 127 的假 unzip / strings / aapt2 / python3 / grep 时必须以 2 退出）；
#      tools/ci/tests/test_release_scan_staging_hosts.py（五个 staging 主机的扫描规则，R5 合成制品必须真跑，FU-X-STAGING-HOSTS）；
#      tools/ci/tests/test_release_gate.py（正式包发布闸 release-gate.py 的自测；闸本身只对要发出去的包跑，不在这里跑）；
#      tools/ci/manifest-surface.sh 对 staging 与 release 两个 APK 的合并清单入站面（TB-APP-AUTH-AND 计划 §5，CSB-09 / CSB-11）
#      与 tools/ci/tests/test_manifest_surface.py；tools/ci/vendor-files-guard.py（git ls-files 里没有 SDK 原件、安全图片、.so，
#      tools/vendor 只有摘要清单）与 --self-test
# 兼容 macOS 自带 bash 3.2；路径加引号（仓库路径含中文）。
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT" || exit 1

FAST=0
CI_PART=""
for arg in "$@"; do
  case "$arg" in
    --fast) FAST=1 ;;
    --ci-part=main | --ci-part=device) CI_PART="${arg#--ci-part=}" ;;
    *)
      echo "verify.sh: 未知参数 ${arg}" >&2
      exit 2
      ;;
  esac
done

if [ -n "$CI_PART" ] && [ "${GITHUB_ACTIONS:-}" != "true" ]; then
  echo "verify.sh: --ci-part 只给 GitHub Actions 的两个配对作业用，本机请跑全部步骤" >&2
  exit 2
fi
if [ -n "$CI_PART" ] && [ "$FAST" -eq 1 ]; then
  echo "verify.sh: --ci-part 不能和 --fast 同用" >&2
  exit 2
fi

# 本机默认工具位置（已设置则沿用）
if [ -z "${JAVA_HOME:-}" ] && [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
# 不在 tools/codegen/ 里留下 __pycache__
export PYTHONDONTWRITEBYTECODE=1

GRADLE="./gradlew --console=plain"
LOG_DIR="$ROOT/build/verify"
mkdir -p "$LOG_DIR"
SUMMARY=""
FAILED=0

record() {
  SUMMARY="${SUMMARY}$1"$'\n'
}

finish() {
  echo
  echo "================ verify.sh 汇总 ================"
  printf '%s' "$SUMMARY"
  if [ "$FAILED" -ne 0 ]; then
    echo "结果：失败（日志在 build/verify/）"
    exit 1
  fi
  echo "结果：全部通过"
  exit 0
}

# step <名字> <命令...>：命令必须成功
step() {
  local name="$1"
  shift
  local log
  log="$LOG_DIR/$(echo "$name" | tr -c 'A-Za-z0-9' '_').log"
  echo
  echo "==> ${name}"
  if "$@" 2>&1 | tee "$log"; then
    record "  通过  ${name}"
  else
    record "  失败  ${name}"
    FAILED=1
    finish
  fi
}

# expect_failure <名字> <必须出现的规则标识> <命令...>：命令必须失败，且输出里有规则标识
expect_failure() {
  local name="$1"
  local marker="$2"
  shift 2
  local log
  log="$LOG_DIR/$(echo "$name" | tr -c 'A-Za-z0-9' '_').log"
  echo
  echo "==> ${name}（预期失败）"
  if "$@" > "$log" 2>&1; then
    echo "违反样例没有被拦：$*" >&2
    record "  失败  ${name}（违反样例没有被拦）"
    FAILED=1
    finish
  elif grep -q -- "$marker" "$log"; then
    echo "已被拦：$(grep -m1 -- "$marker" "$log")"
    record "  通过  ${name}（被拦，${marker}）"
  else
    tail -30 "$log" >&2
    record "  失败  ${name}（失败了，但不是因为 ${marker}）"
    FAILED=1
    finish
  fi
}

# CT-LOCK-01：contract.lock 与快照一致——必须按锁定提交重建、逐字节比较，并核对 lock files 哈希（tools/contracts/sync.sh --check）。
# 取不到上游仓库或其中没有锁定提交就失败，不退化成只比哈希（只比哈希用 tools/contracts/sync.sh --check-hashes-only 单独跑，
# 不算本步通过；与鸿蒙 CT-LOCK-01 R1-02 同口径）。上游仓库按顺序推导：
#   1. 环境变量 REBATE_PLATFORM_DIR / COULI_DIR（设了就只用它，不对则失败）；
#   2. lock 里的相对路径，相对本仓库根；
#   3. 同一相对路径，相对主检出（git worktree 的公共 .git 所在目录；worktree 下 2 不成立时用它）；
#   4. 本机固定位置 /Users/zhixing/我的项目/rebate-platform、/Users/zhixing/我的项目/couli。
lock_field() {
  python3 -c 'import json,sys
n=json.load(open(sys.argv[1],encoding="utf-8"))
for p in sys.argv[2].split("."): n=n[p]
print(n)' "$ROOT/contract.lock" "$1"
}

is_git_repo() {
  [ -n "$1" ] && [ -d "$1" ] && git -C "$1" rev-parse --git-dir >/dev/null 2>&1
}

# $1 环境变量值 $2 lock 相对路径 $3 本机固定位置；输出仓库绝对路径，取不到输出空串
resolve_upstream() {
  local override="$1" rel="$2" fixed="$3" main_root="" cand=""
  if [ -n "$override" ]; then
    if is_git_repo "$override"; then (cd "$override" && pwd); fi
    return 0
  fi
  main_root="$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)"
  main_root="${main_root%/.git}"
  for cand in "$ROOT/$rel" "${main_root:+$main_root/$rel}" "$fixed"; do
    if is_git_repo "$cand"; then
      (cd "$cand" && pwd)
      return 0
    fi
  done
  return 0
}

# 必须在父 shell 导出；step 的命令通过管道执行，在 check_lock 内 export 会丢失。
dt_dir="$(resolve_upstream "${COULI_DIR:-}" "$(lock_field design_tokens.repo)" "/Users/zhixing/我的项目/couli")"
export COULI_DIR="$dt_dir"

check_lock() {
  local rp_dir
  rp_dir="$(resolve_upstream "${REBATE_PLATFORM_DIR:-}" "$(lock_field rebate_platform.repo)" "/Users/zhixing/我的项目/rebate-platform")"
  if [ -z "$rp_dir" ] || [ -z "$dt_dir" ]; then
    echo "取不到上游仓库（rebate-platform：${rp_dir:-未找到}；couli：${dt_dir:-未找到}），无法按锁定提交核对快照。" >&2
    echo "请设置 REBATE_PLATFORM_DIR=/path/to/rebate-platform COULI_DIR=/path/to/couli 后重跑；" >&2
    echo "只想核对 lock files 哈希可单独运行 tools/contracts/sync.sh --check-hashes-only（不算完整一致性检查）。" >&2
    return 1
  fi
  echo "rebate-platform：$rp_dir"
  echo "couli：$dt_dir"
  REBATE_PLATFORM_DIR="$rp_dir" COULI_DIR="$dt_dir" "$ROOT/tools/contracts/sync.sh" --check | grep -v '^  ' || return 1
  echo "锁定提交 $(lock_field rebate_platform.commit | cut -c1-12) 重建逐字节相同、files 哈希相同"
}

# D10-2857：CI device 作业只跑第 6b 步（与下方同名步骤同一条命令）。这里的 step 行缩进，不计入本机分段工具的步骤名单。
if [ "$CI_PART" = "device" ]; then
  step "真实 WebView 仪器测试与一致性页（tools/ci/ui-tests.sh）" tools/ci/ui-tests.sh
  finish
fi

step "快照与 contract.lock 一致（按锁定提交重建核对）" check_lock
step "生成物无漂移（gen.py --check）" python3 tools/codegen/gen.py --check

if [ "$FAST" -eq 1 ]; then
  step "assembleDebug" $GRADLE assembleDebug
  finish
fi

step "ktlint + detekt + Android Lint + 自定义规则" $GRADLE ktlintCheck detekt lint couliRules
step "源码规则扫描器单测（build-logic KotlinSourceScannerTest）" $GRADLE -p build-logic :convention:test

FIXTURES="tools/ci/lint-fixtures"
expect_failure "违反样例：feature 字符串含中文" "no-cjk-string-in-feature" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/no-cjk-string-in-feature"
expect_failure "违反样例：feature 字符串插值里的中文" "no-cjk-string-in-feature" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/no-cjk-string-in-feature-interpolation"
expect_failure "违反样例：多美元符号插值字符串里的中文（F-AND-02）" "no-cjk-string-in-feature" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/no-cjk-string-in-feature-multi-dollar"
expect_failure "违反样例：扫不完整的文件（未闭合原始字符串，F-X-07 fail-closed）" "scan-incomplete" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/scan-incomplete"
expect_failure "违反样例：扫描根下没有源码（F-X-07 fail-closed）" "scan-incomplete" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/feature-to-feature-dependency"
expect_failure "违反样例：PrivacyGate 之外初始化 SDK" "sdk-init-only-in-privacy-gate" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate"
expect_failure "违反样例：字符串插值里初始化 SDK" "sdk-init-only-in-privacy-gate" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate-interpolation"
expect_failure "违反样例：Java 块注释不嵌套，注释结束后的 SDK 初始化（FU-AND-0715 R1-04）" "sdk-init-only-in-privacy-gate" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate-java-comment"
# R2-02：样例文件必须真的含单独回车（CR 后面不是 LF）；被换行转换改掉的话这条样例就测不到东西，按失败处理
lone_cr_fixture() {
  python3 - "$FIXTURES/sdk-init-only-in-privacy-gate-java-lone-cr/app/src/main/java/com/couli/app/LoneCrInit.java" <<'PY'
import re, sys
data = open(sys.argv[1], "rb").read()
count = len(re.findall(rb"\r(?!\n)", data))
print(f"单独回车 {count} 处")
sys.exit(0 if count > 0 else 1)
PY
}
step "违反样例含单独回车字节（R2-02）" lone_cr_fixture
expect_failure "违反样例：Java 行注释后单独回车，回车之后的 SDK 初始化（FU-AND-0715 R2-02）" "LoneCrInit.java:12: .sdk-init-only-in-privacy-gate" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate-java-lone-cr"
expect_failure "违反样例：Unicode 转义写的中文与字符字面量（FU-AND-0717 F-X-07 补充二）" "EscapedCjk.kt:7: .no-cjk-string-in-feature" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/no-cjk-string-in-feature-escaped"
expect_failure "违反样例：块注释边界与反引号标识符里的 SDK 初始化（FU-AND-0717 F-X-07 补充）" "CommentBoundaryInit.kt:11: .sdk-init-only-in-privacy-gate" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate-comment-boundary"
# FU-AND-0717：样例文件必须真的含 U+2028 字节（被编辑器改掉的话这条样例就测不到东西，按失败处理）
line_separator_fixture() {
  python3 - "$FIXTURES/scan-incomplete-unicode-line-terminator/feature/home/src/main/kotlin/com/couli/feature/home/LineSeparator.kt" <<'PY2'
import sys
data = open(sys.argv[1], "rb").read()
count = data.count("\u2028".encode("utf-8"))
print(f"U+2028 {count} 处")
sys.exit(0 if count > 0 else 1)
PY2
}
step "违反样例含 U+2028 字节（FU-AND-0717）" line_separator_fixture
expect_failure "违反样例：Unicode 行终止符（U+2028，FU-AND-0717 F-X-07 补充二）" "LineSeparator.kt:6: .scan-incomplete" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/scan-incomplete-unicode-line-terminator"
# D10-3717 Q2 甲：sdk-init 规则对百川 SDK 绑定按完整路径单文件放行（只放行 AlibcTradeSDK 的初始化）。放行样例整体必须通过；
# 和放行文件同目录的别的文件、别的目录里同名的 AlibcSdkPort.kt 都必须被拦（证明放行不按目录、不按文件名）
step "放行样例：百川 SDK 绑定 AlibcSdkPort.kt 的完整路径可以初始化百川 SDK（D10-3717 Q2 甲）" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate-baichuan-port-allowed"
expect_failure "违反样例：和百川 SDK 绑定同目录的别的文件初始化百川 SDK（D10-3717 Q2 甲）" "baichuan/VariantBaichuan.kt:9: .sdk-init-only-in-privacy-gate" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate-baichuan-other-file"
expect_failure "违反样例：别的目录里同名的 AlibcSdkPort.kt 初始化百川 SDK（D10-3717 Q2 甲）" "app/src/main/kotlin/com/couli/app/trade/baichuan/AlibcSdkPort.kt:7: .sdk-init-only-in-privacy-gate" \
  $GRADLE couliRules "-Pcouli.rules.root=$FIXTURES/sdk-init-only-in-privacy-gate-baichuan-same-name"
expect_failure "违反样例：feature 依赖另一个 feature" "feature-to-feature-dependency" \
  $GRADLE help "-Pcouli.fixture.featureDependency=$FIXTURES/feature-to-feature-dependency/feature-home-depends-on-search.gradle.kts"

step "DS-02 官方素材状态（未到位可见挂起）" python3 tools/ci/ds02/check_oauth_assets.py
step "DS-02 守卫违反样例（13 类系统控件只警告）" python3 tools/ci/ds02/check_guard.py
step "LINT-STYLE 写死样式规则与基线样例（违反样例失败、合法样例通过、按钮不出 G1 警告、基线生成稳定且计数增减都失败）" python3 tools/ci/tests/test_hardcoded_style_cli.py

step "构建 debug / staging / release 与 androidTest" \
  $GRADLE assembleDebug assembleStaging assembleRelease assembleDebugAndroidTest
# 带上快照比对：下面逐组点名的只是一部分快照用例，没点名的（搜索、分享、热销榜等）在这一步一起和入库基准图比
step "单元测试（testDebugUnitTest，含 Robolectric、格式向量与全部快照比对）" $GRADLE testDebugUnitTest -Proborazzi.test.verify=true
step "组件快照测试（Roborazzi verifyRoborazziDebug；含首页 golden 页 APP-11 G29、Agent 页流 fixture 快照 APP-10 G32）" $GRADLE :core:designsystem:verifyRoborazziDebug :feature:home:verifyRoborazziDebug :feature:agent:verifyRoborazziDebug
step "DS-02 目录组件浅 / 深快照（仅 golden 用例）" $GRADLE :app:verifyRoborazziDebug --tests "*Ds02CatalogSnapshotTest"
step "首页视觉整页浅 / 深快照（APP-11v：Main-v3 / HomeGuest-v3 / MainDark-v3 / 200% / 840；b：弹窗、剪贴板浮层、⑥独立展示 fixture）" $GRADLE :app:verifyRoborazziDebug --tests "*HomeVisualSnapshotTest" --tests "*HomePopupVisualSnapshotTest" --tests "*ClipboardVisualSnapshotTest" --tests "*ClipboardMaterialVisualSnapshotTest"
step "商品详情视觉整页浅 / 深快照（APP-06v-a：Product-v2 / ProductJd / ProductDark / ProductOffShelf-v3 / 无稿状态 / 200% / 840；b：购买浮层、确认框、授权 / 须知半屏、轻提示、未安装、待跟单）" $GRADLE :app:verifyRoborazziDebug --tests "*ProductVisualSnapshotTest" --tests "*PurchaseVisualSnapshotTest"
step "订单列表视觉整页浅 / 深快照（APP-08v-a：Orders-v2 / OrdersShare-v2 / 空态 / 置顶找回 / 金额隐藏 / 断网 / 搜索 / 半屏 / 无稿状态 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*OrderListVisualSnapshotTest"
step "钱包视觉整页浅 / 深快照（APP-09v-a：Wallet / WalletFrozen / WalletNegative-v2 / WalletRiskFrozen-v2 / WalletStates / WalletHidden / WalletDark / WalletNote* / 无稿状态 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*WalletVisualSnapshotTest"
step "订单详情视觉整页浅 / 深快照（APP-08v-b：OrderDetail* 14 态 / OrderDetailDark / ReasonStates 12 卡 / 无稿状态 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*OrderDetailVisualSnapshotTest"
step "提现记录视觉整页浅 / 深快照（APP-09v-b：WithdrawRecords-v2 / Pending / Paid / Failed / 自动判定 / 打款中 / 空态 / States-v2 与 More 证据稿局部 / 深色 / 骨架 / 翻页错误 / 定位异月 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*WithdrawRecordsVisualSnapshotTest"
step "我的视觉整页浅 / 深快照（APP-12v-a：Me / MeEarningsEntry / MeGuest / MeHidden / MeMinor / MeStates 版式 / MeDark / 无稿状态 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*MeVisualSnapshotTest"
step "「我的」资料卡头像截图浅 / 深快照（FU-AND-ME-AVATAR：有头像 / 兜底 × 浅深 × 100% / 200%）" $GRADLE :app:verifyRoborazziDebug --tests "*MeAvatarSnapshotTest"
step "设置一族视觉浅 / 深快照（APP-12w-a：Settings-v2 / 游客 / 基本模式 / 协议半屏 / 确认框 / 轻提示 / 昵称 / 通知 / 深色 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*SettingsVisualSnapshotTest"
step "隐私中心 / 关于 / 客服半屏视觉浅 / 深快照（APP-12w-b：PrivacyCenter / Basic-v2 / Withdraw / ForceUpdate / About-v2 / CsOpenFailed-v2 / CsWechatMissing-v2 / 深色 / 无稿 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*PrivacyVisualSnapshotTest"
step "账号状态 / 申诉视觉浅 / 深快照（APP-12w-c：RiskNotice / Appeal / 进度 / 结果 / 深色 / 无稿 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*RiskVisualSnapshotTest"
step "注销页视觉浅 / 深快照（APP-13v-a：DeleteAccount-v2 / Negative / 30412 / 风控来源 / 冷静期 / 待确认四态 / 放弃确认 / 轻提示 / 深色 / 无稿 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*AccountVisualSnapshotTest"
step "提现页视觉整页浅 / 深快照（APP-09v-c：Withdraw / 计算中 / 估算失败 / 说明半屏 / 实名引导 / PageStates 21 码与提交错误 / 提交中 / 44001 / 待确认三态 / 放弃确认 / 已放弃 / 已完成 / 深色 / 200% / 840；收款账号页共用件回归）" $GRADLE :app:verifyRoborazziDebug --tests "*WithdrawVisualSnapshotTest" --tests "*WithdrawVisualPayoutSnapshotTest"
step "二次验证半屏视觉浅 / 深快照（APP-09v-d：WithdrawStepUp-v2 / WithdrawStepUpDark / 空 / 错误 + 倒计时 / 提交中 / 可重新获取 / 200% w390 w320 短视口 / 840；四宿主回归：提现、收款账号、换手机号、注销）" $GRADLE :app:verifyRoborazziDebug --tests "*StepUpVisualSnapshotTest" --tests "*StepUpVisualAccountTest" --tests "*StepUpVisualR1FixTest"
step "收款账号 / 实名 / 劳务协议视觉整页浅 / 深快照（APP-09v-e：E 组画板 / 无稿状态 / 200% / 840；Resign 待 FU）" $GRADLE :app:verifyRoborazziDebug --tests "*PayoutIdentityVisualSnapshotTest"
step "授权管理视觉浅 / 深快照（APP-06w：AuthManage-v2 / Blocked-v2 / States / Dark / 无稿 / 200% / 840）" $GRADLE :app:verifyRoborazziDebug --tests "*AuthManageVisualSnapshotTest"
# APP-04（Android 第 2 轮评审 R2-05、共性第 44、55 条）：真实系统 WebView 仪器测试，含加载锁定 H5 一致性页、逐项断言
# window.__RESULT__ 的 ConformancePageTest。以 am instrument 输出的「OK (N tests)」为唯一成功判据；任何失败、没有在线的设备
# 或模拟器都让本步失败（不跳过）
if [ "$CI_PART" = "main" ]; then
  record "  委托  真实 WebView 仪器测试与一致性页（由 CI device 作业跑，本作业不判定）"
else
step "真实 WebView 仪器测试与一致性页（tools/ci/ui-tests.sh）" tools/ci/ui-tests.sh
fi

step "生成器命名规则测试（test_gen.py，含探针编译）" env COULI_GEN_REQUIRE_KOTLINC=1 python3 tools/codegen/test_gen.py -v

RELEASE_APK="app/build/outputs/apk/release/app-release-unsigned.apk"
DEBUG_APK="app/build/outputs/apk/debug/app-debug.apk"
STAGING_APK="app/build/outputs/apk/staging/app-staging.apk"
step "Release 制品扫描" tools/ci/release-scan.sh "$RELEASE_APK"
step "Release 制品扫描自检（debug / staging 命中、release 不命中）" \
  tools/ci/release-scan.sh --self-test "$DEBUG_APK" "$RELEASE_APK" "$STAGING_APK"
step "Release 制品扫描工具失败自检（工具失败必须退出 2）" tools/ci/release-scan.sh --self-test-tools "$RELEASE_APK"
# FU-X-STAGING-HOSTS（编排定）：release-scan 对五个 staging 主机的规则测试；R5 以 release 制品为底合成带 staging 主机的制品，
# 必须真跑（release 制品已在第 5 步构建）——任何用例跳过都算失败
release_scan_staging_hosts() {
  local out status=0
  out="$(python3 tools/ci/tests/test_release_scan_staging_hosts.py -v 2>&1)" || status=$?
  printf '%s\n' "$out"
  [ "$status" -eq 0 ] || return "$status"
  if printf '%s\n' "$out" | grep -q 'skipped'; then
    echo "有用例被跳过（R5 需要 release 制品与 aapt2），按失败处理" >&2
    return 1
  fi
}
step "Release 制品扫描 staging 主机规则测试（test_release_scan_staging_hosts.py，含 R5 合成制品）" release_scan_staging_hosts
# 正式包发布闸的自测（以 release 制品为底合成）：同样不许跳过
release_gate_self_test() {
  local out status=0
  out="$(python3 tools/ci/tests/test_release_gate.py -v 2>&1)" || status=$?
  printf '%s\n' "$out"
  [ "$status" -eq 0 ] || return "$status"
  if printf '%s\n' "$out" | grep -q 'skipped'; then
    echo "有用例被跳过（需要 release 制品），按失败处理" >&2
    return 1
  fi
}
step "正式包发布闸自测（test_release_gate.py：缺任一项都拦，工具失败退出 2）" release_gate_self_test
# TB-APP-AUTH-AND 计划 §5（CSB-09 / CSB-11、D10-3711）：合并清单的入站面必须正好等于基线；staging 带 SDK 时连 SDK 带进来的组件一起核，
# release 不得有 couli-dev 与 SDK 组件。两个 APK 都是第 5 步的产物，所以步骤名用「Release 制品扫描」开头（与上面几步同属第 8 步）
step "Release 制品扫描 · 清单入站面 staging（manifest-surface.sh --variant staging）" \
  tools/ci/manifest-surface.sh --variant staging "$STAGING_APK"
step "Release 制品扫描 · 清单入站面 release（manifest-surface.sh --variant release）" \
  tools/ci/manifest-surface.sh --variant release "$RELEASE_APK"
# 入站面脚本的合成清单正例与反例（多一个导出组件、tbopen、http filter、HCE 服务等都必须以 1 退出）；任何用例跳过都算失败
manifest_surface_tests() {
  local out status=0
  out="$(python3 -I tools/ci/tests/test_manifest_surface.py -v 2>&1)" || status=$?
  printf '%s\n' "$out"
  [ "$status" -eq 0 ] || return "$status"
  if printf '%s\n' "$out" | grep -q 'skipped'; then
    echo "有用例被跳过，按失败处理" >&2
    return 1
  fi
}
step "清单入站面脚本测试（test_manifest_surface.py，合成清单的正例与反例）" manifest_surface_tests
# 计划 §6、§7：SDK 二进制与安全图片不进仓库（.gitignore 挡不住 git add -f）。先自检（违规样本必须被拦），再查本仓库
step "供应商 SDK 文件守卫自检（vendor-files-guard.py --self-test：违规样本必须被拦）" python3 -I tools/ci/vendor-files-guard.py --self-test
step "仓库里没有供应商 SDK 原件与安全图片（vendor-files-guard.py：git ls-files）" python3 -I tools/ci/vendor-files-guard.py

finish
