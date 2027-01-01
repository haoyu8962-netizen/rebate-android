#!/bin/bash
# Release 制品扫描（03 §3.6、§11；05 QA-09 的前身，完整版在 QA-09）。
#
# 用法：
#   tools/ci/release-scan.sh <release.apk>
#       解包后用 strings 扫 dex 与资源，命中任一即失败：
#         - 非 prod 环境的 .invalid 地址（local / test / staging）
#         - 真实 staging 主机 api-stg / stream-stg / h5-stg / l-stg / s-stg.couliapp.cn（FU-X-STAGING-HOSTS：五个主机各一条模式，
#           标签 staging_host；不带 https:// 前缀，深链主机在 dex 里是裸主机名）
#         - 调试面板标记 COULI_DEBUG_PANEL
#         - DebugRoutes 的唯一长标记（DebugRoutes.MARKER，取自生成物 DebugRoutes.kt）
#         - 快照 routes.json 里 debug_only 路由的名字
#         - 组件目录页的唯一长标记（COMPONENT_CATALOG_MARKER，取自 app/src/debugFeatures 的 ComponentCatalog.kt；DS-01）
#         - 版本检查调试假数据的唯一长标记（AppVersionCheckExample.MARKER，取自生成物 AppVersionCheckExample.kt；APP-02c）
#         - 桥一致性页入口的唯一长标记（BRIDGE_CONFORMANCE_MARKER，取自 app/src/debugFeatures 的 DebugConformance.kt；APP-04）
#         - Debug 本机假登录服务的标记 COULI_FAKE_LOGIN_SERVER_APP05A（app/src/debugFeatures 的 DebugFakeLoginServer.kt；APP-05a）
#         - Debug 本机假搜索服务的标记 COULI_FAKE_SEARCH_SERVER_APP06A（app/src/debugFeatures 的 DebugFakeSearch.kt；APP-06a）
#         - Debug 假微信适配器的标记 COULI_FAKE_WECHAT_ADAPTER_APP05B（app/src/debugFeatures 的 DebugWechatAdapter.kt；APP-05b）
#         - Debug 本机假购买服务的标记 COULI_FAKE_TRADE_SERVER_APP06B（app/src/debugFeatures 的 DebugFakeTrade.kt；APP-06b）
#         - Debug 本机假订单服务的标记 COULI_FAKE_ORDERS_SERVER_APP08（app/src/debugFeatures 的 DebugFakeOrders.kt；APP-08）
#         - Debug 本机假钱包服务的标记 COULI_FAKE_WALLET_SERVER_APP09（app/src/debugFeatures 的 DebugFakeWallet.kt；APP-09）
#         - Debug 本机假「我的」服务的标记 COULI_FAKE_ME_SERVER_APP12（app/src/debugFeatures 的 DebugFakeMe.kt；APP-12）
#         - Debug 本机假首页服务的标记 COULI_FAKE_HOME_SERVER_APP11（app/src/debugFeatures 的 DebugFakeHome.kt；APP-11）
#         - Debug 本机假 Agent 服务的标记 COULI_FAKE_AGENT_SERVER_APP10（app/src/debugFeatures/agent 的 AgentFakeStream.kt；APP-10；APP-10b 的
#           历史 / 反馈 / 举报 / 流式假实现 AgentFakeServer 同一标记）
#         - Agent 向量接线的测试探针标记 COULI_AGENT_VECTOR_PROBE_TESTONLY_APP10B（core/agent/src/test 的 TestAgentVectorWiring.kt；APP-10b
#           鸿蒙 R1-04：假端口、虚拟流、硬编码帧只许在测试源码集——debug / staging / release 制品都不得出现；--self-test 用合成制品做反向核对）
#         - Agent 流 fixture 文件（assets/agent-streams/*.ndjson；APP-10 A02：只挂 debug / staging 的 assets，Release 不得带）
#         - Debug 本机假账号服务的标记 COULI_FAKE_ACCOUNT_SERVER_APP13A（app/src/debugFeatures 的 DebugFakeAccount.kt；APP-13a）
#         - Debug 路由可用性覆盖开关的标记 COULI_ROUTE_OVERRIDE_APP13A（app/src/debugFeatures/routing 的 VariantRouteOverride.kt；APP-13a G01）
#         - Debug 本地热销榜预览标记 COULI_HOT_RANK_PREVIEW_APP16（APP-16，仅 TEST 环境）
#         - 首页草稿预览 HomePreview 的标记 COULI_HOME_PREVIEW_APP11（app/src/debugFeatures/home 的 HomePreviewPage.kt；APP-11，路由名另按 debug_only 检查）
#         - Debug 模拟安装状态 / 假授权码的外跳与授权端口 debug-web-code（app/src/debugFeatures 的 trade/VariantTrade.kt；APP-06b 共性第 42 条：
#           开关与执行分支都只在调试编译单元，Release 制品里不得出现）
#         - 一致性页的假登录账号（conformance-harness）、adb 入口 extra（couli.conformance）、替换配置用的示例域（example.test）；
#         - Debug 本机一致性测试源的地址 10.0.2.2 / 127.0.0.1 / http(s)://localhost（模拟器访问宿主机 loopback；APP-04「Debug 本机 loopback 例外」，只在 debug：
#           --self-test 要求 debug 命中、staging 与 release 都不命中）
#         - 百川 SDK（标签 baichuan_sdk；TB-APP-AUTH-AND 计划 §6「制品」、D10-3717）：SDK 只许进 staging，Release 制品里出现
#           BAICHUAN_SDK_PATTERNS 任何一条即失败（dex 类型描述符、安全图片名、安全组件 so 名、诊断日志标签；对 strings 输出与
#           解包文件名两处都查，图片、so 没有可打印字符串时也拦得住）
#       另用 aapt2 检查不可调试（badging 没有 application-debuggable，清单没有 android:debuggable=true）。
#   tools/ci/release-scan.sh --self-test [debug.apk] [release.apk] [staging.apk]
#       证明扫描有牙齿：debug、staging 制品必须命中（含 DebugRoutes 标记、staging_host；debug 还必须命中 debuggable），
#       release 制品必须不命中；以 release 为底合成的制品（加测试探针、fixture、五个 staging 主机、百川 SDK 标记）必须命中，
#       百川 SDK 的每一条模式都必须各自命中；debug 制品不得命中 baichuan_sdk（debug 永远是桩）；staging 不判这个标签（没有包时
#       staging 里也没有 SDK）。不给路径时用 app/build/outputs/apk 下的默认产物。
#   tools/ci/release-scan.sh --self-test-tools [release.apk]
#       证明工具失败会阻断：对非 ZIP 文件、PATH 里注入返回 127 的假 unzip / strings / aapt2 / python3 / grep
#       时，本脚本必须以 2 退出；不注入时对同一 release 制品必须以 0 退出。
#
# 退出码：0 扫描通过；1 检出违规；2 工具失败或用法错误（解包、strings、aapt2、读路由 / 标记、grep 出错）。
# 只有 grep 的「无匹配」（退出码 1）算正常；其余任何失败都不会被当成「通过」或「命中」。
# 兼容 macOS 自带 bash 3.2。
set -euo pipefail
# 按字节处理二进制内容（dex、arsc 里的非 UTF-8 字节不能让 sed / grep 出错或漏扫）
export LC_ALL=C

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SELF="$ROOT/tools/ci/release-scan.sh"
ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ROUTES="$ROOT/contracts/snapshot/contracts/routes.json"
DEBUG_ROUTES_KT="$ROOT/core/generated/src/debugFeatures/kotlin/com/couli/generated/DebugRoutes.kt"
CATALOG_KT="$ROOT/app/src/debugFeatures/kotlin/com/couli/app/catalog/ComponentCatalog.kt"
UPDATE_EXAMPLE_KT="$ROOT/core/generated/src/debugFeatures/kotlin/com/couli/generated/AppVersionCheckExample.kt"
CONFORMANCE_KT="$ROOT/app/src/debugFeatures/kotlin/com/couli/app/web/DebugConformance.kt"
# HTTP 回环（APP-04 三端共性第 2 条）：模拟器访问宿主机的 10.0.2.2、127.0.0.1、带 scheme 的 localhost（裸词 localhost 会命中 OkHttp
# 自带的公共后缀表，不用它）
LOOPBACK_PATTERN='10\.0\.2\.2|127\.0\.0\.1|https?://localhost'
# 百川 SDK（TB-APP-AUTH-AND 计划 §6「制品」，标签 baichuan_sdk）：SDK 的包名类型描述符、安全图片、安全组件 so、绑定层诊断日志标签。
# 只许进 staging（有包时）；Release 制品里任何一条命中即失败。--self-test 要求合成制品逐条命中
BAICHUAN_SDK_PATTERNS=('Lcom/baichuan/nb_trade/' 'Lcom/randy/alibcextend/' 'Lcom/alibaba/alibclogin/' 'Lcom/alibaba/alibclinkpartner/'
  'Lcom/alibaba/baichuan/trade/' 'Lmtopsdk/' 'Lcom/hzchengdun/securityguard/' 'yw_1222_baichuan' 'libosmss3rd' 'TBAPPAUTH')

DEFAULT_DEBUG_APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
DEFAULT_RELEASE_APK="$ROOT/app/build/outputs/apk/release/app-release-unsigned.apk"
DEFAULT_STAGING_APK="$ROOT/app/build/outputs/apk/staging/app-staging.apk"

# 工具失败：退出 2（在扫描子 shell 里调用时只退出子 shell，由 run_scan 判为工具失败）
fail() {
  echo "release-scan: 工具失败：$*" >&2
  exit 2
}

# aapt2：AAPT2 环境变量 > PATH 里的 aapt2 > SDK build-tools/36.0.0
resolve_aapt2() {
  if [ -n "${AAPT2:-}" ]; then
    printf '%s\n' "$AAPT2"
  elif command -v aapt2 > /dev/null 2>&1; then
    command -v aapt2
  else
    printf '%s\n' "$ANDROID_HOME/build-tools/36.0.0/aapt2"
  fi
}

# grep_dump <扩展正则> <文件> <命中输出>：0 = 命中，1 = 无匹配；grep 出错即工具失败
grep_file() {
  local status=0
  grep -E -- "$1" "$2" > "$3" || status=$?
  case "$status" in
    0) return 0 ;;
    1) return 1 ;;
    *) fail "grep 失败（退出码 ${status}，模式 $1）" ;;
  esac
}

debug_route_names() {
  python3 - "$ROUTES" << 'PY'
import json, sys
routes = json.load(open(sys.argv[1], encoding="utf-8"))["routes"]
for name, spec in routes.items():
    if spec.get("debug_only") is True:
        print(name)
PY
}

# scan_apk <apk> <结果目录>：只在子 shell 里调用。工具都成功时写出 结果目录/hits（每行一个命中标签，可为空）
# 与 结果目录/done，退出 0；任何工具失败退出非零且不写 done。
scan_apk() {
  set -euo pipefail
  local apk="$1"
  local out="$2"
  [ -f "$apk" ] || fail "找不到 APK：$apk"
  [ -r "$apk" ] || fail "APK 不可读：$apk"
  [ -f "$ROUTES" ] || fail "找不到快照 $ROUTES"
  [ -f "$DEBUG_ROUTES_KT" ] || fail "找不到生成物 $DEBUG_ROUTES_KT"
  [ -f "$CATALOG_KT" ] || fail "找不到组件目录页源码 $CATALOG_KT"
  [ -f "$UPDATE_EXAMPLE_KT" ] || fail "找不到生成物 $UPDATE_EXAMPLE_KT"
  [ -f "$CONFORMANCE_KT" ] || fail "找不到一致性页入口源码 $CONFORMANCE_KT"

  local aapt2
  aapt2="$(resolve_aapt2)"
  [ -x "$aapt2" ] || fail "找不到 aapt2：${aapt2}（可用 AAPT2 环境变量指定）"

  # 读 debug_only 路由名与 DebugRoutes 标记（读不到即失败，不能当成「没有要查的东西」）
  local routes
  routes="$(debug_route_names)" || fail "读取 debug_only 路由失败（$ROUTES）"
  [ -n "$routes" ] || fail "routes.json 里没有 debug_only 路由，扫描规则失效"
  local marker
  marker="$(sed -n 's/^ *const val MARKER: kotlin\.String = "\([A-Za-z0-9_]*\)"$/\1/p' "$DEBUG_ROUTES_KT")" ||
    fail "读取 DebugRoutes 标记失败（$DEBUG_ROUTES_KT）"
  [ "${#marker}" -ge 24 ] || fail "DebugRoutes.kt 里没有足够长的 MARKER 常量（读到 '${marker}'）"
  local catalog_marker
  catalog_marker="$(sed -n 's/^const val COMPONENT_CATALOG_MARKER = "\([A-Za-z0-9_]*\)"$/\1/p' "$CATALOG_KT")" ||
    fail "读取组件目录页标记失败（$CATALOG_KT）"
  [ "${#catalog_marker}" -ge 24 ] || fail "ComponentCatalog.kt 里没有足够长的 COMPONENT_CATALOG_MARKER 常量（读到 '${catalog_marker}'）"
  local update_marker
  update_marker="$(sed -n 's/^ *const val MARKER: kotlin\.String = "\([A-Za-z0-9_]*\)"$/\1/p' "$UPDATE_EXAMPLE_KT")" ||
    fail "读取版本检查假数据标记失败（$UPDATE_EXAMPLE_KT）"
  [ "${#update_marker}" -ge 24 ] || fail "AppVersionCheckExample.kt 里没有足够长的 MARKER 常量（读到 '${update_marker}'）"
  local conformance_marker
  conformance_marker="$(sed -n 's/^const val BRIDGE_CONFORMANCE_MARKER = "\([A-Za-z0-9_]*\)"$/\1/p' "$CONFORMANCE_KT")" ||
    fail "读取一致性页标记失败（$CONFORMANCE_KT）"
  [ "${#conformance_marker}" -ge 24 ] || fail "DebugConformance.kt 里没有足够长的 BRIDGE_CONFORMANCE_MARKER 常量（读到 '${conformance_marker}'）"

  local tmp
  tmp="$(mktemp -d "${TMPDIR:-/tmp}/couli-scan.XXXXXX")" || fail "mktemp 失败"
  # shellcheck disable=SC2064
  trap "rm -rf '$tmp'" EXIT

  local status=0
  unzip -q -o "$apk" -d "$tmp/apk" || status=$?
  [ "$status" -eq 0 ] || fail "unzip 失败（退出码 ${status}）：无法解包 $apk（不是有效的 APK / ZIP，或 unzip 本身出错）"

  find "$tmp/apk" -type f -print0 > "$tmp/files.list" || fail "列出解包文件失败"
  ( cd "$tmp/apk" && find . -type f ) > "$tmp/files.names" || fail "列出解包文件名失败"
  local dump="$tmp/strings.txt"
  : > "$dump" || fail "无法写 $dump"
  local count=0 dex=0 file rel esc
  # dex 与全部资源（含 resources.arsc、二进制 XML、Java 资源）；从文件读列表（不用管道），strings 的失败能被看到
  while IFS= read -r -d '' file; do
    rel="${file#"$tmp"/apk/}"
    status=0
    strings -a < "$file" > "$tmp/one.txt" || status=$?
    [ "$status" -eq 0 ] || fail "strings 失败（退出码 ${status}，文件 ${rel}）"
    esc="$(printf '%s' "$rel" | sed 's/[\\|&]/\\&/g')" || fail "sed 失败"
    sed "s|^|${esc}: |" "$tmp/one.txt" >> "$dump" || fail "sed 失败（文件 ${rel}）"
    count=$((count + 1))
    case "$rel" in classes*.dex) dex=$((dex + 1)) ;; esac
  done < "$tmp/files.list"
  [ "$count" -gt 0 ] || fail "解包后没有任何文件"
  [ "$dex" -gt 0 ] || fail "解包后没有 classes*.dex"
  [ -s "$dump" ] || fail "strings 没有输出任何内容"

  : > "$out/hits"
  local pattern label
  for pattern in 'COULI_AGENT_VECTOR_PROBE_TESTONLY_APP10B' 'local\.couli\.invalid' 'test\.couli\.invalid' 'staging\.couli\.invalid' 'api-stg\.couliapp\.cn' 'stream-stg\.couliapp\.cn' 'h5-stg\.couliapp\.cn' 'l-stg\.couliapp\.cn' 's-stg\.couliapp\.cn' 'COULI_DEBUG_PANEL' "$marker" "$catalog_marker" "$update_marker" "$conformance_marker" "$LOOPBACK_PATTERN" 'conformance-harness' 'couli\.conformance' 'example\.test' 'COULI_FAKE_LOGIN_SERVER_APP05A' 'COULI_FAKE_SEARCH_SERVER_APP06A' 'COULI_FAKE_WECHAT_ADAPTER_APP05B' 'COULI_FAKE_TRADE_SERVER_APP06B' 'COULI_FAKE_ORDERS_SERVER_APP08' 'COULI_FAKE_WALLET_SERVER_APP09' 'COULI_FAKE_ME_SERVER_APP12' 'COULI_FAKE_HOME_SERVER_APP11' 'COULI_FAKE_AGENT_SERVER_APP10' 'COULI_FAKE_ACCOUNT_SERVER_APP13A' 'COULI_ROUTE_OVERRIDE_APP13A' 'COULI_HOT_RANK_PREVIEW_APP16' 'COULI_HOME_PREVIEW_APP11' 'debug-web-code'; do
    case "$pattern" in
      COULI_AGENT_VECTOR_PROBE_TESTONLY_APP10B) label="agent_test_probe" ;;
      'api-stg\.couliapp\.cn' | 'stream-stg\.couliapp\.cn' | 'h5-stg\.couliapp\.cn' | 'l-stg\.couliapp\.cn' | 's-stg\.couliapp\.cn') label="staging_host" ;;
      "$conformance_marker") label="bridge_conformance" ;;
      "$LOOPBACK_PATTERN") label="loopback_origin" ;;
      conformance-harness) label="test_login" ;;
      'couli\.conformance') label="conformance_entry" ;;
      'example\.test') label="config_override_sample" ;;
      COULI_FAKE_LOGIN_SERVER_APP05A) label="fake_login_server" ;;
      COULI_FAKE_SEARCH_SERVER_APP06A) label="fake_search_server" ;;
      COULI_FAKE_WECHAT_ADAPTER_APP05B) label="fake_wechat_adapter" ;;
      COULI_FAKE_TRADE_SERVER_APP06B) label="fake_trade_server" ;;
      COULI_FAKE_ORDERS_SERVER_APP08) label="fake_orders_server" ;;
      COULI_FAKE_WALLET_SERVER_APP09) label="fake_wallet_server" ;;
      COULI_FAKE_ME_SERVER_APP12) label="fake_me_server" ;;
      COULI_FAKE_HOME_SERVER_APP11) label="fake_home_server" ;;
      COULI_FAKE_AGENT_SERVER_APP10) label="fake_agent_server" ;;
      COULI_FAKE_ACCOUNT_SERVER_APP13A) label="fake_account_server" ;;
      COULI_ROUTE_OVERRIDE_APP13A) label="route_override" ;;
      COULI_HOT_RANK_PREVIEW_APP16) label="rank_preview" ;;
      COULI_HOME_PREVIEW_APP11) label="home_preview" ;;
      debug-web-code) label="fake_trade_ports" ;;
      "$marker") label="debug_routes_marker" ;;
      "$catalog_marker") label="component_catalog" ;;
      "$update_marker") label="update_check_example" ;;
      COULI_DEBUG_PANEL) label="debug_panel" ;;
      *) label="nonprod_url:${pattern%%\\*}" ;;
    esac
    if grep_file "$pattern" "$dump" "$tmp/hit.txt"; then
      echo "  命中 ${label} /${pattern}/：$(head -1 "$tmp/hit.txt")"
      echo "$label" >> "$out/hits"
    fi
  done
  # Agent 流 fixture（APP-10 A02、APP-10b §0 第 7 条）：Release 不得带 fixture 资源文件
  if grep_file '(^|/)agent-streams/[^/]+\.ndjson$' "$tmp/files.names" "$tmp/hit.txt"; then
    echo "  命中 agent_fixtures：$(head -1 "$tmp/hit.txt")"
    echo "agent_fixtures" >> "$out/hits"
  fi
  # 百川 SDK（标签 baichuan_sdk）：strings 输出与解包文件名两处都查；命中的模式逐条记进 结果目录/baichuan，供 --self-test 逐条核对
  : > "$out/baichuan"
  local sdk_pattern
  for sdk_pattern in "${BAICHUAN_SDK_PATTERNS[@]}"; do
    if grep_file "$sdk_pattern" "$dump" "$tmp/hit.txt" || grep_file "$sdk_pattern" "$tmp/files.names" "$tmp/hit.txt"; then
      echo "  命中 baichuan_sdk /${sdk_pattern}/：$(head -1 "$tmp/hit.txt")"
      echo "baichuan_sdk" >> "$out/hits"
      echo "$sdk_pattern" >> "$out/baichuan"
    fi
  done
  local route
  for route in $routes; do
    if grep_file "(^|[^A-Za-z0-9_])${route}([^A-Za-z0-9_]|\$)" "$dump" "$tmp/hit.txt"; then
      echo "  命中 debug_only 路由名 ${route}：$(head -1 "$tmp/hit.txt")"
      echo "route:${route}" >> "$out/hits"
    fi
  done

  # 先取完整输出再 grep（管道接 grep -q 会让 aapt2 收到 SIGPIPE，在 pipefail 下误判）
  status=0
  "$aapt2" dump badging "$apk" > "$tmp/badging.txt" 2> "$tmp/aapt2.err" || status=$?
  [ "$status" -eq 0 ] || fail "aapt2 dump badging 失败（退出码 ${status}）：$(head -3 "$tmp/aapt2.err")"
  grep_file "^package: name='" "$tmp/badging.txt" "$tmp/hit.txt" || fail "aapt2 dump badging 输出里没有 package 行"
  status=0
  "$aapt2" dump xmltree --file AndroidManifest.xml "$apk" > "$tmp/manifest.txt" 2> "$tmp/aapt2.err" || status=$?
  [ "$status" -eq 0 ] || fail "aapt2 dump xmltree 失败（退出码 ${status}）：$(head -3 "$tmp/aapt2.err")"
  grep_file "E: application" "$tmp/manifest.txt" "$tmp/hit.txt" || fail "aapt2 dump xmltree 输出里没有 application 元素"
  if grep_file '^application-debuggable' "$tmp/badging.txt" "$tmp/hit.txt" ||
    grep_file 'android:debuggable\([^)]*\)=true' "$tmp/manifest.txt" "$tmp/hit.txt"; then
    echo "  命中 debuggable：清单 android:debuggable=true"
    echo "debuggable" >> "$out/hits"
  fi
  : > "$out/done"
}

# run_scan <apk>：设置 SCAN_HITS（命中数）与 SCAN_LABELS（命中标签，换行分隔）；工具失败直接退出 2
run_scan() {
  local apk="$1"
  local out status=0
  out="$(mktemp -d "${TMPDIR:-/tmp}/couli-scan-result.XXXXXX")" || fail "mktemp 失败"
  # 不放在 || 左边：那样子 shell 里的 errexit 会被 bash 忽略；这里关掉外层 errexit，子 shell 里 scan_apk 自己再打开
  set +e
  (scan_apk "$apk" "$out")
  status=$?
  set -e
  if [ "$status" -ne 0 ] || [ ! -f "$out/done" ]; then
    rm -rf "$out"
    echo "release-scan: 扫描 $apk 时工具失败（退出码 ${status}），不能判定通过或命中" >&2
    exit 2
  fi
  SCAN_LABELS="$(cat "$out/hits")" || fail "读取命中结果失败"
  SCAN_BAICHUAN="$(cat "$out/baichuan")" || fail "读取百川 SDK 命中结果失败"
  rm -rf "$out"
  if [ -z "$SCAN_LABELS" ]; then
    SCAN_HITS=0
  else
    SCAN_HITS="$(printf '%s\n' "$SCAN_LABELS" | wc -l | tr -d ' ')"
  fi
}

# require_label <apk 说明> <标签>：自检里要求某个命中标签出现
require_label() {
  case $'\n'"$SCAN_LABELS"$'\n' in
    *$'\n'"$2"$'\n'*) echo "  ${1} 命中 ${2}（预期）" ;;
    *)
      echo "release-scan --self-test：失败，${1} 没有命中 ${2}，扫描没有牙齿" >&2
      exit 1
      ;;
  esac
}

forbid_label() {
  case $'\n'"$SCAN_LABELS"$'\n' in
    *$'\n'"$2"$'\n'*)
      echo "release-scan --self-test：失败，${1} 不应命中 ${2}" >&2
      exit 1
      ;;
    *) echo "  ${1} 未命中 ${2}（预期）" ;;
  esac
}

# require_baichuan_pattern <apk 说明> <模式>：自检里要求百川 SDK 的某一条模式各自命中（不能靠别的模式凑出 baichuan_sdk 标签）
require_baichuan_pattern() {
  case $'\n'"$SCAN_BAICHUAN"$'\n' in
    *$'\n'"$2"$'\n'*) echo "  ${1} 命中 baichuan_sdk /${2}/（预期）" ;;
    *)
      echo "release-scan --self-test：失败，${1} 没有命中 baichuan_sdk 的模式 /${2}/，扫描没有牙齿" >&2
      exit 1
      ;;
  esac
}

if [ "${1:-}" = "--self-test" ]; then
  debug_apk="${2:-$DEFAULT_DEBUG_APK}"
  release_apk="${3:-$DEFAULT_RELEASE_APK}"
  staging_apk="${4:-$DEFAULT_STAGING_APK}"

  echo "release-scan --self-test：debug 制品必须命中（${debug_apk}）"
  run_scan "$debug_apk"
  require_label "debug" "debug_routes_marker"
  require_label "debug" "debug_panel"
  require_label "debug" "component_catalog"
  require_label "debug" "update_check_example"
  require_label "debug" "bridge_conformance"
  require_label "debug" "loopback_origin"
  require_label "debug" "test_login"
  require_label "debug" "conformance_entry"
  require_label "debug" "config_override_sample"
  require_label "debug" "fake_login_server"
  require_label "debug" "fake_search_server"
  require_label "debug" "fake_wechat_adapter"
  require_label "debug" "fake_trade_server"
  require_label "debug" "fake_orders_server"
  require_label "debug" "fake_wallet_server"
  require_label "debug" "fake_me_server"
  require_label "debug" "fake_home_server"
  require_label "debug" "fake_agent_server"
  require_label "debug" "fake_account_server"
  require_label "debug" "route_override"
  require_label "debug" "rank_preview"
  require_label "debug" "home_preview"
  require_label "debug" "fake_trade_ports"
  require_label "debug" "agent_fixtures"
  require_label "debug" "debuggable"
  require_label "debug" "staging_host"
  forbid_label "debug" "agent_test_probe"
  forbid_label "debug" "baichuan_sdk"
  echo "  debug 共命中 $SCAN_HITS 项"

  echo "release-scan --self-test：staging 制品必须命中（${staging_apk}）"
  run_scan "$staging_apk"
  require_label "staging" "debug_routes_marker"
  require_label "staging" "debug_panel"
  require_label "staging" "component_catalog"
  require_label "staging" "update_check_example"
  require_label "staging" "bridge_conformance"
  require_label "staging" "test_login"
  require_label "staging" "conformance_entry"
  require_label "staging" "config_override_sample"
  require_label "staging" "fake_login_server"
  require_label "staging" "fake_search_server"
  require_label "staging" "fake_wechat_adapter"
  require_label "staging" "fake_trade_server"
  require_label "staging" "fake_orders_server"
  require_label "staging" "fake_wallet_server"
  require_label "staging" "fake_me_server"
  require_label "staging" "fake_home_server"
  require_label "staging" "fake_agent_server"
  require_label "staging" "fake_account_server"
  require_label "staging" "route_override"
  require_label "staging" "rank_preview"
  require_label "staging" "home_preview"
  require_label "staging" "fake_trade_ports"
  require_label "staging" "agent_fixtures"
  require_label "staging" "staging_host"
  forbid_label "staging" "agent_test_probe"
  forbid_label "staging" "loopback_origin"
  forbid_label "staging" "debuggable"
  # baichuan_sdk 在 staging 不判：有包时命中、没有包时不命中，两种都对（TB-APP-AUTH-AND 计划 §6）
  echo "  staging 共命中 $SCAN_HITS 项"

  echo "release-scan --self-test：release 制品必须不命中（${release_apk}）"
  run_scan "$release_apk"
  if [ "$SCAN_HITS" -ne 0 ]; then
    echo "release-scan --self-test：失败，release 制品命中 $SCAN_HITS 项：$(printf '%s' "$SCAN_LABELS" | tr '\n' ' ')" >&2
    exit 1
  fi
  # 反向核对（APP-10b，鸿蒙 R1-04）：测试源码集的探针标记与 fixture 一旦进了 Release 制品必须被拦。以 release 制品为底合成一个带探针标记、
  # 带 fixture 文件的制品（不签名、只给扫描用），扫描必须命中这两项
  synth_dir="$(mktemp -d "${TMPDIR:-/tmp}/couli-scan-synth.XXXXXX")" || fail "mktemp 失败"
  cp "$release_apk" "$synth_dir/synthetic.apk" || fail "复制 release 制品失败"
  mkdir -p "$synth_dir/add/assets/agent-streams" || fail "mkdir 失败"
  printf 'COULI_AGENT_VECTOR_PROBE_TESTONLY_APP10B\n' > "$synth_dir/add/assets/agent-probe.txt" || fail "写合成标记失败"
  printf '{"event":"meta"}\n' > "$synth_dir/add/assets/agent-streams/normal.ndjson" || fail "写合成 fixture 失败"
  # FU-X-STAGING-HOSTS：五个 staging 主机（裸主机名）一旦进了 Release 制品必须被拦
  printf '%s\n' api-stg.couliapp.cn stream-stg.couliapp.cn h5-stg.couliapp.cn l-stg.couliapp.cn s-stg.couliapp.cn > "$synth_dir/add/assets/staging-hosts.txt" || fail "写合成 staging 主机失败"
  # TB-APP-AUTH-AND 计划 §6：百川 SDK 一旦进了 Release 制品必须被拦。样本照 SDK 里的真实写法另写（不从 BAICHUAN_SDK_PATTERNS 生成，
  # 模式写错了这里会红）：dex 类型描述符与诊断日志标签放进一个文本资源；安全图片与安全组件 so 只放文件、内容没有可打印字符串，
  # 只能靠文件名命中
  printf '%s\n' 'Lcom/baichuan/nb_trade/AlibcDefaultActivity;' 'Lcom/randy/alibcextend/auth/TopAuth;' 'Lcom/alibaba/alibclogin/AlibcLogin;' \
    'Lcom/alibaba/alibclinkpartner/smartlink/ALPEntranceActivity;' 'Lcom/alibaba/baichuan/trade/common/AlibcBaseTradeCommon;' \
    'Lmtopsdk/mtop/intf/Mtop;' 'Lcom/hzchengdun/securityguard/SecExceptionCode;' 'TBAPPAUTH' > "$synth_dir/add/assets/baichuan-sdk.txt" ||
    fail "写合成百川 SDK 标记失败"
  mkdir -p "$synth_dir/add/res/drawable" "$synth_dir/add/lib/arm64-v8a" || fail "mkdir 失败"
  printf '\377\330\377\331' > "$synth_dir/add/res/drawable/yw_1222_baichuan.jpg" || fail "写合成安全图片失败"
  printf '\177\001\002\003' > "$synth_dir/add/lib/arm64-v8a/libosmss3rd-0.0.4.so" || fail "写合成安全组件 so 失败"
  status=0
  (cd "$synth_dir/add" && zip -q -r "$synth_dir/synthetic.apk" assets res lib) || status=$?
  [ "$status" -eq 0 ] || fail "zip 合成制品失败（退出码 ${status}）"
  echo "release-scan --self-test：合成制品（release + 测试探针标记 + fixture + staging 主机 + 百川 SDK 标记）必须命中"
  run_scan "$synth_dir/synthetic.apk"
  require_label "synthetic" "agent_test_probe"
  require_label "synthetic" "agent_fixtures"
  require_label "synthetic" "staging_host"
  require_label "synthetic" "baichuan_sdk"
  for sdk_pattern in "${BAICHUAN_SDK_PATTERNS[@]}"; do
    require_baichuan_pattern "synthetic" "$sdk_pattern"
  done
  rm -rf "$synth_dir"
  echo "release-scan --self-test：通过"
  exit 0
fi

if [ "${1:-}" = "--self-test-tools" ]; then
  release_apk="${2:-$DEFAULT_RELEASE_APK}"
  [ -f "$release_apk" ] || fail "找不到 APK：$release_apk"
  work="$(mktemp -d "${TMPDIR:-/tmp}/couli-scan-tools.XXXXXX")" || fail "mktemp 失败"
  trap 'rm -rf "$work"' EXIT
  printf 'this is not a zip archive\n' > "$work/not-a-zip.apk"

  # expect_exit <期望退出码> <说明> <命令...>
  expect_exit() {
    local want="$1" what="$2" got=0
    shift 2
    "$@" > "$work/out.log" 2>&1 || got=$?
    if [ "$got" -ne "$want" ]; then
      echo "release-scan --self-test-tools：失败，${what} 时退出码 ${got}，应为 ${want}" >&2
      tail -5 "$work/out.log" >&2
      exit 1
    fi
    echo "  ${what}：退出 ${got}（预期）$(grep -m1 '工具失败' "$work/out.log" || true)"
  }

  echo "release-scan --self-test-tools：不注入故障时 release 制品应通过（${release_apk}）"
  expect_exit 0 "无故障" env -u AAPT2 "$SELF" "$release_apk"

  echo "release-scan --self-test-tools：工具失败必须以 2 退出"
  expect_exit 2 "输入不是 ZIP" env -u AAPT2 "$SELF" "$work/not-a-zip.apk"
  expect_exit 2 "--self-test 遇到非 ZIP 的 debug 制品" env -u AAPT2 "$SELF" --self-test "$work/not-a-zip.apk" "$release_apk" "$release_apk"
  for tool in unzip strings aapt2 python3 grep; do
    mkdir -p "$work/fake-$tool"
    printf '#!/bin/sh\necho "fake %s: injected failure" >&2\nexit 127\n' "$tool" > "$work/fake-$tool/$tool"
    chmod +x "$work/fake-$tool/$tool"
    expect_exit 2 "PATH 注入返回 127 的假 ${tool}" env -u AAPT2 PATH="$work/fake-$tool:$PATH" "$SELF" "$release_apk"
  done
  # 自检本身也不能把工具失败当成预期命中
  expect_exit 2 "--self-test 遇到返回 127 的假 strings" \
    env -u AAPT2 PATH="$work/fake-strings:$PATH" "$SELF" --self-test "$DEFAULT_DEBUG_APK" "$release_apk" "$DEFAULT_STAGING_APK"
  echo "release-scan --self-test-tools：通过"
  exit 0
fi

[ $# -eq 1 ] || {
  echo "用法：release-scan.sh <release.apk> | --self-test [debug.apk] [release.apk] [staging.apk] | --self-test-tools [release.apk]" >&2
  exit 2
}
echo "release-scan：扫描 $1"
run_scan "$1"
if [ "$SCAN_HITS" -ne 0 ]; then
  echo "release-scan：失败，命中 $SCAN_HITS 项（Release 制品里不得有测试 / staging 环境地址、调试面板、debug_only 路由、版本检查假数据、百川 SDK，且不可调试）" >&2
  exit 1
fi
echo "release-scan：通过"
