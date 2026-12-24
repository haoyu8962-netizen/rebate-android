#!/usr/bin/env python3
"""正式包发布闸（首单闭环 A10）：只用于「要发出去的正式包」，不进日常 CI 对主干制品的判定（主干没有签名、公钥等材料，跑它必然失败）。

用法：
  python3 tools/ci/release-gate.py <release.apk> --last-version-code <上一版的 versionCode，第一次发填 0>
                                   --legal-versions <线上已发布的隐私政策版本>,<用户协议版本>
                                   --legal-online <线上协议现状，由 tools/legal/bundle.py online --env prod 刚导出的>

任一条不满足就以 1 退出，并把缺的一次列全：
  address        包里还有 .invalid 占位地址，或找不到正式的 api / stream 地址（规划/02 §3.4）
  sign-key       没有可用的生产验签公钥（BuildConfig.CONFIG_SIGN_KEYS 的 prod 项）
  legal-version  包内默认配置的协议版本与 --legal-versions（线上已发布的版本）不完全一致
  consent-version 包内默认配置的协议版本与登记文件 tools/codegen/legal-versions.json 不一致（首启同意、登录上报都取包内这份）；
                 从当前工作树读登记文件，所以要在打这个包的同一个提交上跑
  legal-text     包内协议副本（隐私政策、用户协议、两份清单）缺一份、正文与哈希不符，或版本、哈希与 --legal-online 不一致；
                 --legal-online 不是生产环境的、缺一份，或导出超过 24 小时，也不能发。本脚本自己不联网
  unsigned       没有签名、签名无效，或用的是调试证书
  version-code   versionCode 不大于上一版
  debug-residue  调试残留：tools/ci/release-scan.sh 命中、混进非生产验签公钥、版本名不是三段数字（每段最多 9 位）

退出码：0 可以发；1 不能发；2 工具失败或用法错误，不能当成任何结论（与 release-scan.sh 同口径）。
工具位置：AAPT2 / APKSIGNER 环境变量 > PATH > $ANDROID_HOME/build-tools/36.0.0。
"""
import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / 'tools/legal'))
import bundle as legal_bundle  # noqa: E402 资源格式只在导出工具里定义一处

RELEASE_SCAN = ROOT / 'tools/ci/release-scan.sh'
LEGAL_VERSIONS = ROOT / 'tools/codegen/legal-versions.json'
BUNDLED_CONFIG = 'default_config.json'
BUNDLED_LEGAL = f'assets/{legal_bundle.RESOURCE}'
ONLINE_MAX_AGE = timedelta(hours=24)
DEFAULT_JAVA_HOME = '/Applications/Android Studio.app/Contents/jbr/Contents/Home'

PLACEHOLDER = re.compile(rb'(?:https?://)?[A-Za-z0-9.-]*couli\.invalid|https?://[A-Za-z0-9.-]+\.invalid')
PROD_ADDRESSES = ('https://api.couliapp.com', 'https://h5.couliapp.com', 'https://stream.couliapp.com')
# 公钥项 `env:kid:<SPKI DER 十六进制>`（ConfigSignKeys.parse）；P-256 的 SPKI DER 恒为固定头 + 65 字节未压缩点
SIGN_KEY = re.compile(
    rb'(local|test|staging|prod):([^\s:,\0]+):(3059301306072a8648ce3d020106082a8648ce3d03010703420004[0-9a-f]{128})(?![0-9a-z])',
    re.IGNORECASE,
)
# 含「像生产公钥」内容的整串常量：按 App 自己的切法（ConfigSignKeys.parse：空白与逗号）拆开逐项验，不在字节里找子串——
# 分隔符写错时 App 会把整项丢掉，找子串却看不出来。dex 字符串前面是长度字节（这个长度下末字节是控制字符）、后面是 0 字节，都不会并进来。
PRINTABLE_RUN = re.compile(rb'[\t\n\r -~]{40,}')
PROD_KEY_LIKE = re.compile(rb'prod:[^\s:,\0]*:[0-9a-z]+', re.IGNORECASE)
P256_P = 2**256 - 2**224 + 2**192 + 2**96 - 1
P256_B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B


class ToolFailure(Exception):
    """工具失败：不能判定能不能发。"""


def tool(env, name):
    sdk = os.environ.get('ANDROID_HOME') or str(Path.home() / 'Library/Android/sdk')
    return os.environ.get(env) or shutil.which(name) or f'{sdk}/build-tools/36.0.0/{name}'


def run(*command):
    environment = dict(os.environ)
    if not environment.get('JAVA_HOME') and Path(DEFAULT_JAVA_HOME).is_dir():
        environment['JAVA_HOME'] = DEFAULT_JAVA_HOME
    try:
        result = subprocess.run(command, capture_output=True, env=environment)
    except OSError as error:
        raise ToolFailure(f'运行不了 {command[0]}：{error}') from error
    return result.returncode, (result.stdout + b'\n' + result.stderr).decode('utf-8', 'replace')


def check_address(contents, dex):
    found = sorted({m.group().decode() for content in contents.values() for m in PLACEHOLDER.finditer(content)})
    if found:
        yield 'address', f'包里还有占位地址，装上后连不到生产服务器：{"、".join(found[:5])}。要换成正式域名（core/config 的 ProdEndpoints）'
    missing = [a for a in PROD_ADDRESSES if not any(re.search(re.escape(a.encode()) + rb'(?![A-Za-z0-9.-])', d) for d in dex)]
    if missing:
        yield 'address', f'代码里找不到正式地址 {"、".join(missing)}。要核对 core/config 的 ProdEndpoints'


def usable_prod_key(entry):
    """App 能用的一项：环境名小写（App 按原文比对）、P-256 SPKI、点在曲线上。"""
    match = SIGN_KEY.fullmatch(entry)
    if not match or match.group(1) != b'prod':
        return False
    point = match.group(3)[-128:]
    x, y = int(point[:64], 16), int(point[64:], 16)
    return x < P256_P and y < P256_P and (y * y - (x * x * x - 3 * x + P256_B)) % P256_P == 0


def sign_key_items(dex):
    """公钥表里的每一项，切法与 App 相同。"""
    constants = {m.group() for d in dex for m in PRINTABLE_RUN.finditer(d) if PROD_KEY_LIKE.search(m.group())}
    return sorted({item for constant in constants for item in re.split(rb'[\s,]+', constant) if item})


def prod_kids(dex):
    return sorted({item.split(b':')[1].decode('utf-8', 'replace') for item in sign_key_items(dex) if usable_prod_key(item)})


def check_sign_key(dex):
    items = sign_key_items(dex)
    # 混进来的测试环境公钥由 debug-residue 报
    broken = [item for item in items if not usable_prod_key(item) and not SIGN_KEY.fullmatch(item)]
    broken += [item for item in items if SIGN_KEY.fullmatch(item) and item[:5].lower() == b'prod:' and not usable_prod_key(item)]
    if broken:
        names = '、'.join(item[:48].decode('utf-8', 'replace') for item in broken)
        yield 'sign-key', f'这些生产验签公钥用不了（写错、截断、分隔符不是空格或不是 P-256 公钥）：{names}。要核对 app/build.gradle.kts 的 configSignKeysProd'
    elif not items:
        yield 'sign-key', '没有可用的生产验签公钥，App 会不信任任何内嵌网页（帮助、消息等打不开）。要后端提供生产 kid 与公钥，填进 app/build.gradle.kts 的 configSignKeysProd'


def legal_versions(legal):
    """(隐私政策版本, 用户协议版本, 隐私政策最低版本)；取不到正整数的一项为 None。"""
    versions = []
    for kind, key in (('privacy', 'version'), ('agreement', 'version'), ('privacy', 'min_version')):
        node = legal.get(kind) if isinstance(legal, dict) else None
        value = node.get(key) if isinstance(node, dict) else None
        versions.append(value if type(value) is int and value >= 1 else None)
    return tuple(versions)


def bundled_legal_versions(contents):
    try:
        config = json.loads(contents[BUNDLED_CONFIG])
    except (KeyError, ValueError):
        config = None
    return legal_versions(config.get('legal') if isinstance(config, dict) else None)


def registered_legal_versions():
    try:
        versions = legal_versions(json.loads(LEGAL_VERSIONS.read_text(encoding='utf-8')))
    except (OSError, ValueError) as error:
        raise ToolFailure(f'读不了协议版本登记文件 {LEGAL_VERSIONS}：{error}') from error
    if None in versions:
        raise ToolFailure(f'协议版本登记文件 {LEGAL_VERSIONS} 里三个版本要都是正整数')
    return versions


def check_legal_version(contents, published):
    bundled = bundled_legal_versions(contents)[:2]
    if None in bundled:
        missing = '、'.join(n for n, v in zip(('隐私政策', '用户协议'), bundled) if v is None)
        yield 'legal-version', f'包内默认配置（{BUNDLED_CONFIG}）里读不出{missing}的版本号'
    elif bundled != published:
        yield 'legal-version', (
            f'包内协议版本（隐私政策 {bundled[0]}、用户协议 {bundled[1]}）与线上已发布的（{published[0]}、{published[1]}）不一致。'
            '要改 tools/codegen/legal-versions.json、重新生成再打包'
        )


def check_consent_version(contents):
    registered = registered_legal_versions()
    bundled = bundled_legal_versions(contents)
    # 包内配置读不出版本时由 legal-version 报
    if None not in bundled[:2] and registered != bundled:
        names = ('隐私政策', '用户协议', '隐私政策最低版本')
        different = '、'.join(f'{n}登记 {r}、包内 {b}' for n, r, b in zip(names, registered, bundled) if r != b)
        yield 'consent-version', (
            f'包内默认配置的协议版本与登记的不一致（{different}），用户点「同意」和登录时报上去的版本会不对。'
            '要重新运行 python3 tools/codegen/gen.py，并在同一个提交上打包和跑发布闸'
        )


def legal_pages(document):
    """{类型: 一份}；不是导出工具写的格式就抛 ValueError。"""
    if not isinstance(document, dict) or document.get('schema') != legal_bundle.SCHEMA:
        raise ValueError('不是 tools/legal/bundle.py 导出的格式')
    pages = document.get('pages')
    if not isinstance(pages, list) or not all(isinstance(page, dict) and page.get('type') in legal_bundle.KINDS for page in pages):
        raise ValueError('pages 格式不对')
    by_kind = {page['type']: page for page in pages}
    if len(by_kind) != len(pages):
        raise ValueError('pages 里有重复的类型')
    for kind, page in by_kind.items():
        legal_bundle.check_pointer(kind, page)
    return by_kind


def read_legal_online(path):
    """(环境, 导出时间, {类型: 一份})；读不出来不能判定能不能发。"""
    try:
        document = json.loads(path.read_text(encoding='utf-8'))
        pages = legal_pages(document)
        exported_at = datetime.fromisoformat(document['exported_at'])
        if exported_at.tzinfo is None:
            raise ValueError('exported_at 没有时区')
        return document['env'], exported_at, pages
    except (OSError, ValueError, KeyError, TypeError) as error:
        raise ToolFailure(f'读不了 --legal-online 的文件 {path}：{error!r}') from error


def names_of(kinds):
    return '、'.join(legal_bundle.NAMES[kind] for kind in legal_bundle.KINDS if kind in kinds)


def online_problems(online, now):
    env, exported_at, pages = online
    if env != 'prod':
        yield f'--legal-online 是 {env} 环境的，要用 --env prod 重新导出'
    if not timedelta(minutes=-5) <= now - exported_at <= ONLINE_MAX_AGE:
        yield f'--legal-online 是 {exported_at.isoformat()} 导出的，不是最近 24 小时内的，要重新导出'
    missing = set(legal_bundle.KINDS) - set(pages)
    if missing:
        yield f'--legal-online 里没有{names_of(missing)}'


def bundled_text_problems(contents, online_pages):
    if BUNDLED_LEGAL not in contents:
        yield '包里没有协议正文，首次打开又没网时看不了协议'
        return
    try:
        document = json.loads(contents[BUNDLED_LEGAL])
        pages = legal_pages(document)
    except ValueError as error:
        yield f'包里的协议正文读不出来（{error}）'
        return
    if document.get('env') != 'prod':
        yield f'包里的协议正文是 {document.get("env")} 环境的'
    missing = set(legal_bundle.KINDS) - set(pages)
    if missing:
        yield f'包里没有{names_of(missing)}'
    for kind, page in pages.items():
        name = legal_bundle.NAMES[kind]
        body = page.get('body')
        if not isinstance(body, str) or legal_bundle.digest(body) != page['text_sha256']:
            yield f'包里{name}的正文与所记哈希不符'
        live = online_pages.get(kind)
        if live and any(page.get(key) != live.get(key) for key in legal_bundle.FIELDS):
            yield f'包里{name}（v{page["version"]}，{page["text_sha256"][:12]}）与线上当前的（v{live["version"]}，{live["text_sha256"][:12]}）不一致'


def check_legal_text(contents, online, now):
    problems = [*online_problems(online, now), *bundled_text_problems(contents, online[2])]
    # 首启同意与登录报的是包内默认配置的版本，要与正文同一版；读不出版本时由 legal-version 报
    bundled = bundled_legal_versions(contents)
    published = legal_versions(online[2])
    if None not in bundled and None not in published and bundled != published:
        problems.append('包内默认配置的协议版本与 --legal-online 的不一致')
    if problems:
        yield 'legal-text', (
            '；'.join(problems) + '。协议正文用 python3 tools/legal/bundle.py export --env prod 导出后重新打包（README「怎么出正式包」）'
        )


def check_signature(apk):
    """返回 (命中, 证书 SHA-256 指纹)。"""
    code, output = run(tool('APKSIGNER', 'apksigner'), 'verify', '--print-certs', str(apk))
    if code != 0:
        # apksigner 对「没签名 / 签名不对」和自身出错都是非 0，只有明说 DOES NOT VERIFY 才算结论
        if 'DOES NOT VERIFY' in output:
            return [('unsigned', '安装包没有签名或签名无效，手机装不上。要用正式证书签名（README「怎么出正式包」）')], []
        raise ToolFailure(f'apksigner 失败（退出码 {code}）：{output.strip()[:300]}')
    digests = re.findall(r'certificate SHA-256 digest: ([0-9a-f]{64})', output)
    if not digests:
        raise ToolFailure(f'apksigner 没有输出证书指纹：{output.strip()[:300]}')
    if 'CN=Android Debug' in output:
        return [('unsigned', '用的是开发机的调试证书，不是正式证书；发出去以后没法用正式证书覆盖升级')], digests
    return [], digests


def read_version(apk):
    code, output = run(tool('AAPT2', 'aapt2'), 'dump', 'badging', str(apk))
    match = re.search(r"^package: name='[^']*' versionCode='(\d+)' versionName='([^']*)'", output, flags=re.M)
    if code != 0 or not match:
        raise ToolFailure(f'aapt2 读不出版本号（退出码 {code}）：{output.strip()[:300]}')
    return int(match.group(1)), match.group(2)


def check_version_code(version_code, last):
    if version_code <= last:
        yield 'version-code', f'版本号 versionCode 是 {version_code}，不大于上一版的 {last}，手机不会当成升级。要用 COULI_VERSION_CODE 传更大的数'


def check_debug_residue(apk, dex, version_name):
    code, output = run('bash', str(RELEASE_SCAN), str(apk))
    hits = [line.strip() for line in output.splitlines() if line.startswith('  命中 ')]
    if code not in (0, 1) or (code == 1) != bool(hits):
        raise ToolFailure(f'release-scan.sh 没有给出结论（退出码 {code}）：{output.strip()[-300:]}')
    problems = [line[:160] for line in hits]
    problems += sorted({f'非生产验签公钥 {m.group(1).decode()}:{m.group(2).decode(errors="replace")}'
                        for d in dex for m in SIGN_KEY.finditer(d) if m.group(1).lower() != b'prod'})
    if not re.fullmatch(r'[1-9][0-9]{0,8}(\.(0|[1-9][0-9]{0,8})){2}', version_name):
        problems.append(f'版本名 {version_name} 不是「1.2.0」这样的三段数字（不低于 1.0.0、每段最多 9 位、不带前导零；否则页面会都走升级提示）')
    if problems:
        yield 'debug-residue', '包里混进了测试用的东西：' + '；'.join(problems)


def non_negative(text):
    if not re.fullmatch(r'[0-9]+', text):
        raise argparse.ArgumentTypeError('要填 0 或正整数')
    return int(text)


def version_pair(text):
    if not re.fullmatch(r'[1-9][0-9]*,[1-9][0-9]*', text):
        raise argparse.ArgumentTypeError('写法是「隐私政策版本,用户协议版本」，两个正整数')
    return tuple(int(part) for part in text.split(','))


def inspect(args):
    if not args.apk.is_file():
        raise ToolFailure(f'找不到安装包：{args.apk}')
    online = read_legal_online(args.legal_online)
    with zipfile.ZipFile(args.apk) as package:
        contents = {name: package.read(name) for name in package.namelist()}
    dex = [content for name, content in contents.items() if re.fullmatch(r'classes\d*\.dex', name)]
    if not dex:
        raise ToolFailure('安装包里没有 classes*.dex')
    version_code, version_name = read_version(args.apk)
    signature_hits, digests = check_signature(args.apk)
    hits = [
        *check_address(contents, dex),
        *check_sign_key(dex),
        *check_legal_version(contents, args.legal_versions),
        *check_consent_version(contents),
        *check_legal_text(contents, online, datetime.now(timezone.utc)),
        *signature_hits,
        *check_version_code(version_code, args.last_version_code),
        *check_debug_residue(args.apk, dex, version_name),
    ]
    return hits, f'versionName {version_name}，versionCode {version_code}，生产验签公钥 {"、".join(prod_kids(dex)) or "无"}，证书 SHA-256 {"、".join(digests) or "无"}'


def main():
    parser = argparse.ArgumentParser(description='正式包发布闸：缺一样就不让发（说明见文件头）')
    parser.add_argument('apk', type=Path)
    parser.add_argument('--last-version-code', type=non_negative, required=True, metavar='N', help='上一版的 versionCode；第一次发填 0')
    parser.add_argument('--legal-versions', type=version_pair, required=True, metavar='隐私,协议', help='线上已发布的协议版本（隐私政策,用户协议），如 1,1')
    parser.add_argument('--legal-online', type=Path, required=True, metavar='文件', help='tools/legal/bundle.py online --env prod 刚导出的线上协议现状')
    args = parser.parse_args()
    try:
        hits, summary = inspect(args)
    except Exception as error:  # noqa: BLE001 任何意外都不能落到 Python 默认的退出码 1（那是「不能发」的结论）
        print(f'release-gate：工具失败，不能判定能不能发：{error}', file=sys.stderr)
        return 2
    print(f'release-gate：{args.apk}（{summary}）')
    for code, message in hits:
        print(f'不能发 [{code}] {message}')
    if hits:
        print(f'release-gate：不能发，共 {len(hits)} 条', file=sys.stderr)
        return 1
    print('release-gate：通过。发之前请人工核对：证书指纹是登记的那一个；生产验签公钥有当前和备用两把；协议正文里的运营主体与应用商店、备案登记的一致（BR-ID-35）；App 还没接上包内协议正文，断网时打不开协议；并归档 mapping.txt')
    return 0


if __name__ == '__main__':
    sys.exit(main())
