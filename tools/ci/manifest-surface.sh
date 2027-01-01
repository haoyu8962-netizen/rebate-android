#!/bin/bash
# 合并清单的入站面核对（TB-APP-AUTH-AND 计划 §5、CSB-09 / CSB-11、D10-3711）。
#
# 用法：
#   tools/ci/manifest-surface.sh --variant <staging|release> <app.apk>
#       用 aapt2 dump xmltree --file AndroidManifest.xml 取合并后的清单（aapt2：AAPT2 环境变量 > PATH 里的 aapt2 > SDK build-tools/36.0.0）。
#   tools/ci/manifest-surface.sh --variant <staging|release> --xmltree <dump.txt>
#       直接读 aapt2 dump xmltree 的输出（脚本测试与离线核对用）。
#
# 规则（verify.sh 第 8 步对 staging 与 release 两个 APK 都跑，提交 4 接入）：
#   - 入站面 = 导出的（exported=true）、或者带 intent-filter 的 activity / activity-alias / service / receiver / provider；
#     它必须正好等于基线（组件类型、exported、permission、每个 intent-filter 的 action / category / data 逐项相同）：
#       MainActivity：MAIN + LAUNCHER；staging 另有 VIEW + DEFAULT + BROWSABLE + couli-dev://r（release 不得有）
#       clipboard.ShareReceiverActivity：SEND + DEFAULT + text/plain
#       inbound.InboundSchemeActivity：VIEW + DEFAULT + BROWSABLE + couli
#       androidx.profileinstaller.ProfileInstallReceiver：exported、permission=android.permission.DUMP、四个 profileinstaller action
#       只在 staging 可有：com.alibaba.alibclogin.listener.LoginBroadcastReceiver，必须 exported=false、只收 NOTIFY_LOGIN_* / NOTIFY_LOGOUT
#     多一个、少一个、filter 有变都失败；
#   - 不得出现 tbopen（任何组件、任何 data）、http / https 的 intent-filter、HOST_APDU_SERVICE；release 里不得出现 couli-dev。
#
# 退出码：0 通过；1 检出违规（逐条列出组件与原因）；2 用法错误或工具失败（文件不存在、aapt2 失败、读不出 application）。
set -euo pipefail

usage_error() {
  echo "manifest-surface: 用法错误：$*" >&2
  echo "用法：manifest-surface.sh --variant <staging|release> (<app.apk> | --xmltree <dump.txt>)" >&2
  exit 2
}

fail() {
  echo "manifest-surface: 工具失败：$*" >&2
  exit 2
}

# aapt2：AAPT2 环境变量 > PATH 里的 aapt2 > SDK build-tools/36.0.0（同 release-scan.sh）
resolve_aapt2() {
  if [ -n "${AAPT2:-}" ]; then
    printf '%s\n' "$AAPT2"
  elif command -v aapt2 > /dev/null 2>&1; then
    command -v aapt2
  else
    printf '%s\n' "${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools/36.0.0/aapt2"
  fi
}

variant=""
xmltree=""
apk=""
while [ $# -gt 0 ]; do
  case "$1" in
    --variant)
      [ $# -ge 2 ] || usage_error "--variant 缺值"
      variant="$2"
      shift 2
      ;;
    --xmltree)
      [ $# -ge 2 ] || usage_error "--xmltree 缺值"
      xmltree="$2"
      shift 2
      ;;
    -*)
      usage_error "不认识的参数 $1"
      ;;
    *)
      [ -z "$apk" ] || usage_error "多余的参数 $1"
      apk="$1"
      shift
      ;;
  esac
done

case "$variant" in
  staging | release) ;;
  "") usage_error "没写 --variant" ;;
  *) usage_error "变体只认 staging / release：${variant}" ;;
esac
if [ -n "$xmltree" ] && [ -n "$apk" ]; then usage_error "apk 与 --xmltree 只能给一个"; fi
if [ -z "$xmltree" ] && [ -z "$apk" ]; then usage_error "没给 apk 或 --xmltree"; fi
command -v python3 > /dev/null 2>&1 || fail "找不到 python3"

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

if [ -n "$apk" ]; then
  [ -f "$apk" ] || fail "apk 不存在：${apk}"
  aapt2="$(resolve_aapt2)"
  [ -x "$aapt2" ] || fail "找不到 aapt2：${aapt2}（可用 AAPT2 环境变量指定）"
  status=0
  "$aapt2" dump xmltree --file AndroidManifest.xml "$apk" > "$tmp/manifest.txt" 2> "$tmp/aapt2.err" || status=$?
  [ "$status" -eq 0 ] || fail "aapt2 dump xmltree 失败（退出码 ${status}）：$(head -3 "$tmp/aapt2.err")"
  dump="$tmp/manifest.txt"
else
  [ -f "$xmltree" ] || fail "dump 文件不存在：${xmltree}"
  dump="$xmltree"
fi

status=0
python3 -I - "$variant" "$dump" << 'PY' || status=$?
import re
import sys

COMPONENT_TAGS = {'activity', 'activity-alias', 'service', 'receiver', 'provider'}
VIEW = 'android.intent.action.VIEW'
DEFAULT = 'android.intent.category.DEFAULT'
BROWSABLE = 'android.intent.category.BROWSABLE'
LOGIN_RECEIVER = 'com.alibaba.alibclogin.listener.LoginBroadcastReceiver'
LOGIN_ACTIONS = ['NOTIFY_LOGIN_SUCCESS', 'NOTIFY_LOGIN_FAILED', 'NOTIFY_LOGIN_CANCEL', 'NOTIFY_LOGOUT']
ATTR = re.compile(r'^A: (.*?)(?:\((0x[0-9a-fA-F]+)\))?=(.*)$')
QUOTED = re.compile(r'^"(.*?)"(?: \(Raw: .*\))?$')
TYPED = re.compile(r'^\(type 0x[0-9a-fA-F]+\)')


class Node:
    def __init__(self, tag, indent):
        self.tag = tag
        self.indent = indent
        self.attrs = {}
        self.children = []


def value_of(raw):
    m = QUOTED.match(raw)
    if m:
        return m.group(1)
    raw = TYPED.sub('', raw)
    if raw in ('true', '0xffffffff', '-1'):
        return 'true'
    if raw in ('false', '0x0', '0'):
        return 'false'
    return raw


def parse(text):
    roots, stack = [], []
    for line in text.split('\n'):
        stripped = line.strip()
        indent = len(line) - len(line.lstrip(' '))
        if stripped.startswith('E: '):
            tag = stripped[3:].split(' (line=')[0].strip()
            node = Node(tag, indent)
            while stack and stack[-1].indent >= indent:
                stack.pop()
            (stack[-1].children if stack else roots).append(node)
            stack.append(node)
        elif stripped.startswith('A: ') and stack:
            m = ATTR.match(stripped)
            if m:
                stack[-1].attrs[m.group(1).rsplit(':', 1)[-1]] = value_of(m.group(3))
    return roots


def walk(nodes):
    for node in nodes:
        yield node
        yield from walk(node.children)


def flt(actions=(), categories=(), data=()):
    return (tuple(sorted(actions)), tuple(sorted(categories)), tuple(sorted(tuple(sorted(d.items())) for d in data)))


def canonical_filter(node):
    actions = [c.attrs.get('name', '') for c in node.children if c.tag == 'action']
    categories = [c.attrs.get('name', '') for c in node.children if c.tag == 'category']
    data = [dict(c.attrs) for c in node.children if c.tag == 'data']
    return flt(actions, categories, data)


def describe_filter(f):
    actions, categories, data = f
    parts = ['action=' + ','.join(a.rsplit('.', 1)[-1] for a in actions)]
    if categories:
        parts.append('category=' + ','.join(c.rsplit('.', 1)[-1] for c in categories))
    for d in data:
        parts.append('data(' + ' '.join(f'{k}={v}' for k, v in d) + ')')
    return '[' + ' '.join(parts) + ']'


def spec(tag, exported, permission, filters):
    return (tag, exported, permission, tuple(sorted(filters)))


def describe(s):
    tag, exported, permission, filters = s
    head = f'{tag} exported={exported if exported is not None else "未写"}'
    if permission is not None:
        head += f' permission={permission or "空"}'
    return head + ' ' + (' '.join(describe_filter(f) for f in filters) or '无 intent-filter')


def baseline(variant):
    main_filters = [flt(['android.intent.action.MAIN'], ['android.intent.category.LAUNCHER'])]
    if variant == 'staging':
        main_filters.append(flt([VIEW], [DEFAULT, BROWSABLE], [{'scheme': 'couli-dev', 'host': 'r'}]))
    required = {
        'com.couli.app.MainActivity': spec('activity', 'true', None, main_filters),
        'com.couli.app.clipboard.ShareReceiverActivity': spec(
            'activity', 'true', None, [flt(['android.intent.action.SEND'], [DEFAULT], [{'mimeType': 'text/plain'}])]),
        'com.couli.app.inbound.InboundSchemeActivity': spec(
            'activity', 'true', None, [flt([VIEW], [DEFAULT, BROWSABLE], [{'scheme': 'couli'}])]),
        'androidx.profileinstaller.ProfileInstallReceiver': spec(
            'receiver', 'true', 'android.permission.DUMP',
            [flt([f'androidx.profileinstaller.action.{a}'])
             for a in ['INSTALL_PROFILE', 'SKIP_FILE', 'SAVE_PROFILE', 'BENCHMARK_OPERATION']]),
    }
    optional = {}
    if variant == 'staging':
        optional[LOGIN_RECEIVER] = spec('receiver', 'false', None, [flt(LOGIN_ACTIONS)])
    return required, optional


def main():
    variant, path = sys.argv[1], sys.argv[2]
    with open(path, encoding='utf-8', errors='replace') as f:
        text = f.read()
    nodes = list(walk(parse(text)))
    application = next((n for n in nodes if n.tag == 'application'), None)
    if application is None:
        print('manifest-surface: 工具失败：读不出 application 元素（不是 aapt2 dump xmltree 的输出？）', file=sys.stderr)
        return 2

    violations = []
    surface = {}
    for c in application.children:
        if c.tag not in COMPONENT_TAGS:
            continue
        name = c.attrs.get('name', '<没有 name>')
        filters = [canonical_filter(f) for f in c.children if f.tag == 'intent-filter']
        values = [v for n in walk([c]) for v in n.attrs.values()]
        if any('tbopen' in v.lower() for v in values):
            violations.append(f'{name}：出现 tbopen（D10-3711：SDK 的回端入口必须去掉）')
        for f in c.children:
            if f.tag != 'intent-filter':
                continue
            for d in f.children:
                scheme = d.attrs.get('scheme', '') if d.tag == 'data' else ''
                if scheme.lower() in ('http', 'https'):
                    violations.append(f'{name}：出现 {scheme} 的 intent-filter（scheme={scheme}，CSB-11）')
                if d.tag == 'action' and 'HOST_APDU_SERVICE' in d.attrs.get('name', ''):
                    violations.append(f'{name}：出现 HOST_APDU_SERVICE（NFC HCE 服务不许进包）')
        if c.attrs.get('exported') == 'true' or filters:
            surface[name] = spec(c.tag, c.attrs.get('exported'), c.attrs.get('permission'), filters)

    lowered = text.lower()
    if 'tbopen' in lowered and not any('tbopen' in v for v in violations):
        violations.append('清单里出现 tbopen（D10-3711）')
    if 'host_apdu_service' in lowered and not any('HOST_APDU_SERVICE' in v for v in violations):
        violations.append('清单里出现 HOST_APDU_SERVICE')
    if variant == 'release' and 'couli-dev' in text:
        violations.append('release 里出现 couli-dev（测试 scheme 只许在 debug / staging）')

    required, optional = baseline(variant)
    expected = dict(required, **optional)
    for name, actual in sorted(surface.items()):
        want = expected.get(name)
        if want is None:
            violations.append(f'{name}：不在 {variant} 入站基线里的入站组件（{describe(actual)}）')
        elif actual != want:
            violations.append(f'{name}：与 {variant} 入站基线不符：实际 {describe(actual)}；基线 {describe(want)}')
    for name in sorted(required):
        if name not in surface:
            violations.append(f'{name}：{variant} 入站基线组件缺失（没有导出、也没有 intent-filter，或整个组件不在清单里）')

    if violations:
        print(f'manifest-surface: {variant} 检出 {len(violations)} 处违规：')
        for v in violations:
            print(f'  - {v}')
        return 1
    print(f'manifest-surface: {variant} 通过（入站面 {len(surface)} 个组件，与基线一致）')
    return 0


try:
    sys.exit(main())
except SystemExit:
    raise
except Exception as error:  # 解析出错不能当通过，也不能当违规
    print(f'manifest-surface: 工具失败：{type(error).__name__}: {error}', file=sys.stderr)
    sys.exit(2)
PY
case "$status" in
  0 | 1 | 2) exit "$status" ;;
  *) fail "python3 退出码 ${status}" ;;
esac
