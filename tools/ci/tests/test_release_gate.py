#!/usr/bin/env python3
"""release-gate.py（正式包发布闸，首单闭环 A10）的自测：每一条都会拦，工具失败与拦截用不同退出码。

运行：python3 tools/ci/tests/test_release_gate.py（先 ./gradlew assembleRelease，没有制品时整个用例组跳过；verify.sh 把跳过当失败）
做法：以本机刚构建的未签名 release 制品为底，合成一个「什么都齐」的包（真地址在 dex 里、补生产公钥、协议版本与虚构的协议正文、签名结论用假 apksigner），
先证明它能过；再每次只弄坏一处，要求以 1 退出且只命中对应的那一条。不生成证书，合成包只在临时目录里。
"""
from concurrent.futures import ThreadPoolExecutor
import copy
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[3]
GATE = ROOT / 'tools/ci/release-gate.py'
RELEASE = ROOT / 'app/build/outputs/apk/release/app-release-unsigned.apk'
REGISTERED = ROOT / 'tools/codegen/legal-versions.json'
LEGAL_RESOURCE = 'assets/legal_pages_v1.json'
BUNDLE_TEST = ROOT / 'tools/legal/test_bundle.py'
LEGAL_NAMES = ('隐私政策', '用户协议', '第三方 SDK 共享清单', '个人信息收集清单')
# 发布闸没有「换一份登记来读」的开关（那会变成绕过的口子）；自测在子进程里载入它、只换掉协议版本登记文件的路径再跑 main
GATE_WITH_REGISTRATION = '''
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location('release_gate', sys.argv.pop(1))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)
gate.LEGAL_VERSIONS = pathlib.Path(sys.argv.pop(1))
sys.exit(gate.main())
'''


def curve_point():
    """P-256 曲线上随便一个点（x 从 1 往上找）：现算，不在仓库里放长得像密钥的常数。"""
    p = 2**256 - 2**224 + 2**192 + 2**96 - 1
    b = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
    for x in range(1, 100):
        rhs = (x**3 - 3 * x + b) % p
        y = pow(rhs, (p + 1) // 4, p)
        if y * y % p == rhs:
            return f'{x:064x}{y:064x}'
    raise AssertionError('没有找到曲线上的点')


SPKI_HEAD = '3059301306072a8648ce3d020106082a8648ce3d030107034200' + '04'
SPKI = SPKI_HEAD + curve_point()
PROD_KEY = f'prod:config-prod-test:{SPKI}'
CERT = 'Signer #1 certificate DN: CN=Couli Test Only\nSigner #1 certificate SHA-256 digest: ' + 'c0' * 32
# 底包自带的生产公钥（负责人与运维给到之后就会有）先抹掉，用例只看自己放进去的那把
BUNDLED_PROD_KEY = re.compile(rb'prod:[^\s:,\0]+:3059[0-9a-fA-F]+')
DEBUG_CERT = CERT.replace('CN=Couli Test Only', 'C=US, O=Android, CN=Android Debug')


@unittest.skipUnless(RELEASE.is_file(), '没有 release 制品（先跑 ./gradlew assembleRelease）')
class ReleaseGateTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='couli-release-gate-')
        self.addCleanup(temporary.cleanup)
        self.dir = Path(temporary.name)
        self.legal = (13, 12)  # 随便一组两项不同的版本；最低版本与隐私政策版本相同
        self.live_pages = self.legal_pages(*self.legal)  # 「线上当前的」四份，默认与最近合成的包相同
        metadata = json.loads((RELEASE.parent / 'output-metadata.json').read_text(encoding='utf-8'))
        self.version_code = metadata['elements'][0]['versionCode']

    # ---------------------------------------------------------------- 合成制品与假工具

    @staticmethod
    def legal_pages(privacy, agreement, minimum=None):
        """四份虚构的协议正文，两份清单的版本随便给。"""
        pages = []
        for kind, version, least in (('privacy', privacy, minimum or privacy), ('agreement', agreement, agreement), ('sdk_list', 5, 5), ('collect_list', 6, 6)):
            body = json.dumps({'type': 'doc', 'content': [{'type': 'paragraph', 'content': [{'type': 'text', 'text': f'测试正文 {kind} {version}'}]}]}, ensure_ascii=False)
            pages.append({
                'type': kind, 'version': version, 'min_version': least, 'article_id': f'article-{kind}', 'article_version': 1,
                'text_sha256': hashlib.sha256(body.encode()).hexdigest(), 'published_at': '2026-12-01T09:00:00+08:00', 'title': kind, 'body': body,
            })
        return pages

    def package(self, *, legal='real', dex=(PROD_KEY,), assets=(), drop_config=False, dex_replace=None, legal_text='match'):
        """legal 为 (隐私, 用户协议) 或 (隐私, 用户协议, 最低版本)，'real' 是 self.legal；dex / assets 是额外放进去的字符串。
        legal_text 是包内协议资源的原文，None 不放；缺省放与版本相符的四份，并把「线上当前的」也设成它们。"""
        privacy, agreement, *minimum = self.legal if legal == 'real' else legal
        if legal_text == 'match':
            usable = all(type(v) is int and v > 0 for v in (privacy, agreement))
            self.live_pages = self.legal_pages(privacy, agreement, *minimum) if usable else self.legal_pages(*self.legal)
            legal_text = self.legal_json(self.live_pages)
        target = self.dir / 'synthetic.apk'
        with zipfile.ZipFile(RELEASE) as source, zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED) as out:
            for name in source.namelist():
                content = source.read(name)
                if name == LEGAL_RESOURCE:
                    continue
                if name == 'default_config.json':
                    if drop_config:
                        continue
                    config = json.loads(content)
                    config['legal']['privacy'] = {'version': privacy, 'min_version': minimum[0] if minimum else privacy}
                    config['legal']['agreement'] = {'version': agreement}
                    content = json.dumps(config).encode()
                if name.endswith('.dex'):
                    content = BUNDLED_PROD_KEY.sub(lambda m: b'0' * len(m.group()), content)
                    if dex_replace:
                        old, new = dex_replace
                        self.assertEqual(len(old), len(new))
                        content = content.replace(old, new)
                out.writestr(name, content)
            if dex:
                out.writestr('classes99.dex', b'\0' + b'\0'.join(s.encode() for s in dex) + b'\0')
            for index, text in enumerate(assets):
                out.writestr(f'assets/extra-{index}.txt', text + '\n')
            if legal_text is not None:
                out.writestr(LEGAL_RESOURCE, legal_text)
        return target

    @staticmethod
    def legal_json(pages, env='prod', **extra):
        return json.dumps({'schema': 1, 'env': env, **extra, 'pages': pages}, ensure_ascii=False)

    def online(self, text=None, *, pages=None, env='prod', age=timedelta(minutes=1)):
        """tools/legal/bundle.py online 写的那份线上现状（没有正文）。"""
        live = [{k: v for k, v in page.items() if k != 'body'} for page in (self.live_pages if pages is None else pages)]
        target = self.dir / 'online.json'
        exported_at = (datetime.now(timezone.utc) - age).isoformat()
        target.write_text(self.legal_json(live, env, exported_at=exported_at) if text is None else text, encoding='utf-8')
        return target

    def tool(self, name, code, out=''):
        directory = self.dir / f'fake-{name}-{code}'
        directory.mkdir(exist_ok=True)
        path = directory / name
        path.write_text(f"#!/bin/sh\ncat <<'OUT'\n{out}\nOUT\nexit {code}\n", encoding='utf-8')
        path.chmod(0o755)
        return path

    def badging_tool(self, badging):
        """假 aapt2：dump badging 给定输出，dump xmltree 给一份不可调试的最小清单。"""
        path = self.dir / 'fake-aapt2'
        path.write_text(f"#!/bin/sh\nif [ \"$2\" = badging ]; then echo \"{badging}\"; else echo '  E: application (line=1)'; fi\n", encoding='utf-8')
        path.chmod(0o755)
        return path

    def registration(self, text=None, *, legal=None):
        """假的协议版本登记文件：默认与合成包一致。"""
        privacy, agreement, *minimum = legal or self.legal
        content = {'privacy': {'version': privacy, 'min_version': minimum[0] if minimum else privacy}, 'agreement': {'version': agreement}}
        target = self.dir / 'legal-versions.json'
        target.write_text(json.dumps(content) if text is None else text, encoding='utf-8')
        return target

    def gate(self, apk, *args, last='0', legal='real', apksigner='signed', path=None, registration=None, online='match', **env):
        """legal 是「线上已发布的版本」（None 不传）；registration 不给时用与合成包一致的假登记，给 'real' 时原样运行发布闸；
        online 是线上现状文件（None 不传），缺省与最近合成的包一致。"""
        environment = {k: v for k, v in os.environ.items() if k not in ('APKSIGNER', 'AAPT2')}
        if apksigner == 'signed':
            environment['APKSIGNER'] = str(self.tool('apksigner', 0, CERT))
        elif apksigner is not None:
            environment['APKSIGNER'] = str(apksigner)
        if path:
            environment['PATH'] = f"{path}:{environment['PATH']}"
        environment.update(env)
        if registration == 'real':
            command = ['python3', str(GATE), str(apk), *args]
        else:
            command = ['python3', '-c', GATE_WITH_REGISTRATION, str(GATE), str(registration or self.registration()), str(apk), *args]
        if last is not None:
            command += ['--last-version-code', last]
        if legal is not None:
            published = self.legal if legal == 'real' else legal
            command += ['--legal-versions', published if isinstance(published, str) else ','.join(map(str, published))]
        if online is not None:
            command += ['--legal-online', str(self.online() if online == 'match' else online)]
        return subprocess.run(command, capture_output=True, text=True, env=environment)

    def assert_blocked(self, result, *codes):
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        hit = [line.split(']', 1)[0].removeprefix('不能发 [') for line in result.stdout.splitlines() if line.startswith('不能发 [')]
        self.assertEqual(sorted(codes), sorted(hit), result.stdout + result.stderr)

    def assert_tool_failure(self, result):
        self.assertEqual(2, result.returncode, result.stdout + result.stderr)

    # ---------------------------------------------------------------- 通过与当前制品

    def test_a_complete_package_passes(self):
        result = self.gate(self.package())
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn('c0' * 32, result.stdout, '通过时打印签名证书指纹，供人工核对')

    def test_two_keys_separated_the_way_the_app_reads_them_pass(self):
        for separator in (' ', ',', '\n'):
            with self.subTest(separator):
                result = self.gate(self.package(dex=(f'{PROD_KEY}{separator}prod:config-prod-next:{SPKI}',)))
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                self.assertIn('config-prod-next、config-prod-test', result.stdout, '打印每把公钥的名字，供人工核对够不够两把')

    def test_every_gap_is_listed_at_once(self):
        """真实工具、不注入：缺项一次列全，不是遇到第一条就停。"""
        bare = self.package(legal=(3, 2), dex=('https://api.prod.couli.invalid',), assets=('COULI_DEBUG_PANEL',), legal_text=None)
        self.assert_blocked(
            self.gate(bare, last=str(self.version_code), apksigner=None),
            'address', 'sign-key', 'legal-version', 'consent-version', 'legal-text', 'unsigned', 'version-code', 'debug-residue',
        )

    def test_the_everyday_unsigned_build_cannot_be_sent(self):
        result = self.gate(RELEASE, apksigner=None, registration='real')
        self.assertEqual(1, result.returncode, result.stdout + result.stderr)
        self.assertIn('不能发 [unsigned]', result.stdout)

    # ---------------------------------------------------------------- 每次只坏一处

    def test_placeholder_address_is_blocked(self):
        for address in ('h5.prod.couli.invalid', 'https://stream.other.invalid', 'https://api.prod.couli.invalid'):
            with self.subTest(address):
                self.assert_blocked(self.gate(self.package(dex=(address, PROD_KEY))), 'address')

    def test_missing_production_address_is_blocked(self):
        for host in (b'https://api.couliapp.com', b'https://h5.couliapp.com', b'https://stream.couliapp.com'):
            with self.subTest(host):
                broken = self.package(dex_replace=(host, host.replace(b'couliapp', b'elsewher')))
                self.assert_blocked(self.gate(broken), 'address')

    def test_missing_or_broken_production_sign_key_is_blocked(self):
        cases = {
            '没有': (),
            '截断': (PROD_KEY[:-2],),
            '不是十六进制': (PROD_KEY[:-1] + 'z',),
            '没有 kid': (f'prod::{SPKI}',),
            '环境名大写（App 按原文比对，认不出）': (PROD_KEY.replace('prod:', 'PROD:', 1),),
            '点不在曲线上': (f'prod:config-prod-test:{SPKI_HEAD}' + 'ab' * 64,),
            '两把之间用分号（App 整项丢掉）': (f'{PROD_KEY};prod:config-prod-next:{SPKI}',),
            '末尾多一个分号': (f'{PROD_KEY};',),
            '环境名多了字': (f'x{PROD_KEY}',),
            '第一把好、第二把截断': (PROD_KEY, f'prod:config-prod-next:{SPKI[:-2]}'),
        }
        for name, dex in cases.items():
            with self.subTest(name):
                self.assert_blocked(self.gate(self.package(dex=dex)), 'sign-key')
        with self.subTest('只出现在资源文件里，代码读不到'):
            self.assert_blocked(self.gate(self.package(dex=(), assets=(PROD_KEY,))), 'sign-key')

    def test_unreadable_legal_versions_are_blocked(self):
        self.assert_blocked(self.gate(self.package(drop_config=True)), 'legal-version')
        for legal in (('4', 4), (0, 4), (True, 4), (None, 4)):
            with self.subTest(legal):
                self.assert_blocked(self.gate(self.package(legal=legal)), 'legal-version')

    def test_declared_legal_versions_must_match_exactly(self):
        """线上已发布的版本必填，三处（线上、登记、包内）要完全相等。"""
        package = self.package()
        self.assertEqual(0, self.gate(package).returncode)
        self.assert_tool_failure(self.gate(package, legal=None))
        privacy, agreement = self.legal
        for published in ((privacy, agreement + 1), (privacy + 1, agreement), (agreement, privacy)):
            with self.subTest(published):
                self.assert_blocked(self.gate(package, legal=published), 'legal-version')

    def test_registered_versions_must_match_the_bundled_ones(self):
        """登记文件改了却没重新生成（或手改了生成物）：首启同意与登录报的就不是登记的那一版。"""
        package = self.package()
        privacy, agreement = self.legal
        for registered in ((privacy + 1, agreement), (privacy, agreement + 1), (privacy, agreement, privacy - 1)):
            with self.subTest(registered):
                self.assert_blocked(self.gate(package, registration=self.registration(legal=registered)), 'consent-version')
        with self.subTest('登记与线上一致、只有包内是旧的'):
            fresh = (privacy + 1, agreement)
            self.assert_blocked(self.gate(package, legal=fresh, registration=self.registration(legal=fresh)), 'legal-version', 'consent-version')

    def test_unreadable_registration_is_a_tool_failure(self):
        package = self.package()
        cases = {
            '不是 JSON': '{',
            '不是对象': '[]',
            '缺用户协议': '{"privacy": {"version": 13, "min_version": 13}}',
            '缺最低版本': '{"privacy": {"version": 13}, "agreement": {"version": 12}}',
            '写成文字': '{"privacy": {"version": "13", "min_version": 13}, "agreement": {"version": 12}}',
            '是 0': '{"privacy": {"version": 13, "min_version": 13}, "agreement": {"version": 0}}',
        }
        for name, text in cases.items():
            with self.subTest(name):
                self.assert_tool_failure(self.gate(package, registration=self.registration(text)))
        with self.subTest('没有这个文件'):
            self.assert_tool_failure(self.gate(package, registration=self.dir / 'nowhere.json'))

    def test_the_gate_reads_the_repository_registration(self):
        """不换路径：仓库里真正的登记读得出来，包内与它相同就过、不同就拦。"""
        registered = json.loads(REGISTERED.read_text(encoding='utf-8'))
        real = (registered['privacy']['version'], registered['agreement']['version'], registered['privacy']['min_version'])
        same = self.gate(self.package(legal=real), legal=real[:2], registration='real')
        self.assertEqual(0, same.returncode, same.stdout + same.stderr)
        other = (real[0], real[1] + 1, real[2])
        self.assert_blocked(self.gate(self.package(legal=other), legal=other[:2], registration='real'), 'consent-version')

    def assert_text_blocked(self, result, *reasons):
        self.assert_blocked(result, 'legal-text')
        for reason in reasons:
            self.assertIn(reason, result.stdout)

    def test_bundled_agreement_texts_are_required_and_must_be_intact(self):
        """每次运行都要真扫一遍制品，所以四份各坏一处放在同一次里，逐份点名。"""
        pages = self.legal_pages(*self.legal)
        self.assert_text_blocked(self.gate(self.package(legal_text=None)), '没有协议正文')
        for index, name in enumerate(LEGAL_NAMES):
            with self.subTest('缺一份', name=name):
                self.assert_text_blocked(self.gate(self.package(legal_text=self.legal_json(pages[:index] + pages[index + 1:]))), f'包里没有{name}')
        with self.subTest('各改一个字'):
            changed = [{**page, 'body': page['body'].replace('测试', '测验')} for page in pages]
            self.assert_text_blocked(self.gate(self.package(legal_text=self.legal_json(changed))), *(f'{name}的正文与所记哈希不符' for name in LEGAL_NAMES))
        for name, text in {'不是 JSON': '{', '别的格式': '{"schema": 2}', '重复一份': self.legal_json([*pages, pages[0]])}.items():
            with self.subTest(name):
                self.assert_text_blocked(self.gate(self.package(legal_text=text)), '读不出来')
        with self.subTest('测试环境导出的'):
            self.assert_text_blocked(self.gate(self.package(legal_text=self.legal_json(pages, 'staging'))), 'staging 环境')

    def test_bundled_agreement_texts_must_be_the_ones_online(self):
        package = self.package()
        cases = {
            '清单低一版': [page if index < 2 else {**page, 'version': 9, 'min_version': 9} for index, page in enumerate(self.live_pages)],
            '同一版但正文不同': [{**page, 'text_sha256': 'ab' * 32} for page in self.live_pages],
        }
        for name, live in cases.items():
            with self.subTest(name):
                different = LEGAL_NAMES[2:] if name == '清单低一版' else LEGAL_NAMES
                result = self.gate(package, online=self.online(pages=live))
                self.assert_text_blocked(result, *(f'包里{each}' for each in different))
                self.assertEqual(len(different), result.stdout.count('与线上当前的'), result.stdout)

    def test_default_config_must_match_the_online_versions_too(self):
        """正文换成了新版、包内默认配置还是旧版，而 --legal-versions 照旧版填：首启同意会报错版本。"""
        privacy, agreement = self.legal
        self.live_pages = self.legal_pages(privacy + 1, agreement)
        result = self.gate(self.package(legal_text=self.legal_json(self.live_pages)))
        self.assert_text_blocked(result, '包内默认配置')

    def test_online_snapshot_must_be_fresh_complete_and_from_production(self):
        package = self.package()
        cases = {
            '测试环境': ({'env': 'staging'}, 'staging 环境'),
            '超过一天': ({'age': timedelta(hours=25)}, '24 小时'),
            '时间在以后': ({'age': timedelta(hours=-1)}, '24 小时'),
            '缺一份': ({'pages': self.live_pages[:3]}, '没有个人信息收集清单'),
        }
        for name, (arguments, reason) in cases.items():
            with self.subTest(name):
                self.assert_text_blocked(self.gate(package, online=self.online(**arguments)), reason)

    def test_unreadable_online_snapshot_is_a_tool_failure(self):
        package = self.package()
        exported_at = datetime.now(timezone.utc).isoformat()
        broken = copy.deepcopy(self.live_pages)
        broken[0]['version'] = '13'
        cases = {
            '不是 JSON': '{', '不是对象': '[]', '没有导出时间': self.legal_json(self.live_pages),
            '时间没有时区': self.legal_json(self.live_pages, exported_at='2026-12-01T09:00:00'),
            'pages 不是列表': self.legal_json({}, exported_at=exported_at),
            '版本写成文字': self.legal_json(broken, exported_at=exported_at),
        }
        for name, text in cases.items():
            with self.subTest(name):
                self.assert_tool_failure(self.gate(package, online=self.online(text)))
        self.assert_tool_failure(self.gate(package, online=self.dir / 'nowhere.json'))
        self.assert_tool_failure(self.gate(package, online=None))

    def test_unsigned_package_is_blocked_by_the_real_apksigner(self):
        self.assert_blocked(self.gate(self.package(), apksigner=None), 'unsigned')

    def test_debug_certificate_is_blocked(self):
        self.assert_blocked(self.gate(self.package(), apksigner=self.tool('apksigner', 0, DEBUG_CERT)), 'unsigned')

    def test_version_name_the_router_cannot_read_is_blocked(self):
        for name, blocked in (('1.2.999999999', False), ('0.9.0', True), ('1.02.0', True), ('1.2.2026122210', True), ('1.2.0-staging', True)):
            with self.subTest(name):
                badging = f"package: name='com.couli.app' versionCode='{self.version_code}' versionName='{name}'"
                result = self.gate(self.package(), AAPT2=str(self.badging_tool(badging)))
                if blocked:
                    self.assert_blocked(result, 'debug-residue')
                else:
                    self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_version_code_must_be_greater_than_the_last_one(self):
        package = self.package()
        for last in (self.version_code, self.version_code + 1):
            with self.subTest(last):
                self.assert_blocked(self.gate(package, last=str(last)), 'version-code')
        self.assertEqual(0, self.gate(package, last=str(self.version_code - 1)).returncode)

    def test_debug_residue_is_blocked(self):
        cases = {
            'staging 主机': {'assets': ('https://api-stg.couliapp.cn',)},
            '调试面板标记': {'assets': ('COULI_DEBUG_PANEL',)},
            'staging 验签公钥': {'dex': (PROD_KEY, f'staging:config-staging-test:{SPKI}')},
        }
        for name, extra in cases.items():
            with self.subTest(name):
                self.assert_blocked(self.gate(self.package(**extra)), 'debug-residue')

    # ---------------------------------------------------------------- 工具失败与用法错误：退出 2

    def test_unusable_input_is_a_tool_failure(self):
        broken = self.dir / 'broken.apk'
        broken.write_text('not a zip', encoding='utf-8')
        self.assert_tool_failure(self.gate(broken))
        self.assert_tool_failure(self.gate(self.dir / 'nowhere.apk'))

    def test_failing_tools_are_never_a_verdict(self):
        package = self.package()
        self.assert_tool_failure(self.gate(package, apksigner=self.tool('apksigner', 127)))
        self.assert_tool_failure(self.gate(package, apksigner=self.tool('apksigner', 1, 'Unable to locate a Java Runtime.')))
        self.assert_tool_failure(self.gate(package, apksigner=self.tool('apksigner', 0, 'no certificate line')))
        self.assert_tool_failure(self.gate(package, apksigner=self.dir / 'nowhere'))
        self.assert_tool_failure(self.gate(package, AAPT2=str(self.tool('aapt2', 127))))
        self.assert_tool_failure(self.gate(package, AAPT2=str(self.tool('aapt2', 0, 'nothing useful'))))
        # release-scan 自己的工具坏了（它退出 2），以及它没给结论就以 1 退出
        self.assert_tool_failure(self.gate(package, path=self.tool('strings', 127).parent))
        self.assert_tool_failure(self.gate(package, path=self.tool('bash', 1).parent))

    def test_bad_usage_is_not_a_verdict(self):
        package = self.package()
        self.assert_tool_failure(self.gate(package, last=None))
        for last in ('-1', 'abc', '', '1.5'):
            with self.subTest(last):
                self.assert_tool_failure(self.gate(package, last=last))
        for legal in ('3', '0,1', 'a,b', '1,2,3'):
            with self.subTest(legal):
                self.assert_tool_failure(self.gate(package, legal=legal))


def run_in_parallel():
    """不点名用例时每条各开一个进程、最多 4 条同时跑：每条都要真扫一遍制品，串行要近 4 分钟。各用例只写自己的临时目录。
    协议导出工具的自测（BUNDLE_TEST）也在这里跑：发布闸用的资源格式由它定义。"""
    names = unittest.defaultTestLoader.getTestCaseNames(ReleaseGateTest)
    if not names:
        return 1
    commands = [[__file__, f'ReleaseGateTest.{name}', '-v'] for name in names] + [[str(BUNDLE_TEST), '-v']]
    names.append(BUNDLE_TEST.name)
    with ThreadPoolExecutor(4) as pool:
        results = list(pool.map(lambda command: subprocess.run([sys.executable, *command], capture_output=True, text=True), commands))
    for result in results:
        sys.stderr.write(result.stderr)
    failed = [name for name, result in zip(names, results) if result.returncode != 0]
    print(f'共 {len(names)} 条，失败 {len(failed)} 条：{"、".join(failed) or "无"}')
    return 1 if failed else 0


if __name__ == '__main__':
    if set(sys.argv[1:]) <= {'-v'}:
        sys.exit(run_in_parallel())
    unittest.main()
