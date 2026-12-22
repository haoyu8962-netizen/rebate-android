#!/usr/bin/env python3
"""release-gate.py（正式包发布闸，首单闭环 A10）的自测：每一条都会拦，工具失败与拦截用不同退出码。

运行：python3 tools/ci/tests/test_release_gate.py（先 ./gradlew assembleRelease，没有制品时整个用例组跳过；verify.sh 把跳过当失败）
做法：以本机刚构建的未签名 release 制品为底，合成一个「什么都齐」的包（真地址在 dex 里、补生产公钥与协议版本、签名结论用假 apksigner），
先证明它能过；再每次只弄坏一处，要求以 1 退出且只命中对应的那一条。不生成证书，合成包只在临时目录里。
"""
from concurrent.futures import ThreadPoolExecutor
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
# 发布闸没有「换一份源码来读」的开关（那会变成绕过的口子）；自测在子进程里载入它、只换掉 AppModule.kt 的路径再跑 main
GATE_WITH_APP_MODULE = '''
import importlib.util, pathlib, sys
spec = importlib.util.spec_from_file_location('release_gate', sys.argv.pop(1))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)
gate.APP_MODULE = pathlib.Path(sys.argv.pop(1))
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


def example_legal():
    openapi = json.loads((ROOT / 'contracts/snapshot/contracts/openapi.json').read_text(encoding='utf-8'))
    example = openapi['paths']['/v1/config']['get']['responses']['200']['content']['application/json']['example']
    legal = example['data']['legal']
    return legal['privacy']['version'], legal['agreement']['version']


@unittest.skipUnless(RELEASE.is_file(), '没有 release 制品（先跑 ./gradlew assembleRelease）')
class ReleaseGateTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='couli-release-gate-')
        self.addCleanup(temporary.cleanup)
        self.dir = Path(temporary.name)
        self.example_privacy, self.example_agreement = example_legal()
        self.legal = (self.example_privacy + 10, self.example_agreement + 10)
        metadata = json.loads((RELEASE.parent / 'output-metadata.json').read_text(encoding='utf-8'))
        self.version_code = metadata['elements'][0]['versionCode']

    # ---------------------------------------------------------------- 合成制品与假工具

    def package(self, *, legal='real', dex=(PROD_KEY,), assets=(), drop_config=False, dex_replace=None):
        """legal 为 (隐私, 用户协议)，'real' 是与示例不同的一组；dex / assets 是额外放进去的字符串。"""
        legal = self.legal if legal == 'real' else legal
        target = self.dir / 'synthetic.apk'
        with zipfile.ZipFile(RELEASE) as source, zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED) as out:
            for name in source.namelist():
                content = source.read(name)
                if name == 'default_config.json':
                    if drop_config:
                        continue
                    config = json.loads(content)
                    config['legal']['privacy']['version'], config['legal']['agreement']['version'] = legal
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

    def app_module(self, text=None, *, version=None):
        """假的 AppModule.kt：默认写着与合成包一致的隐私政策版本。"""
        target = self.dir / 'AppModule.kt'
        version = self.legal[0] if version is None else version
        target.write_text(text if text is not None else f'    private const val BUNDLED_PRIVACY_POLICY_VERSION = "{version}"\n', encoding='utf-8')
        return target

    def gate(self, apk, *args, last='0', apksigner='signed', path=None, app_module=None, **env):
        """app_module 不给时用与合成包一致的假源码；给 'real' 时原样运行发布闸，读仓库里真正的源码。"""
        environment = {k: v for k, v in os.environ.items() if k not in ('APKSIGNER', 'AAPT2')}
        if apksigner == 'signed':
            environment['APKSIGNER'] = str(self.tool('apksigner', 0, CERT))
        elif apksigner is not None:
            environment['APKSIGNER'] = str(apksigner)
        if path:
            environment['PATH'] = f"{path}:{environment['PATH']}"
        environment.update(env)
        if app_module == 'real':
            command = ['python3', str(GATE), str(apk), *args]
        else:
            command = ['python3', '-c', GATE_WITH_APP_MODULE, str(GATE), str(app_module or self.app_module()), str(apk), *args]
        if last is not None:
            command += ['--last-version-code', last]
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
        example = (self.example_privacy, self.example_agreement)
        bare = self.package(legal=example, dex=('https://api.prod.couli.invalid',), assets=('COULI_DEBUG_PANEL',))
        self.assert_blocked(
            self.gate(bare, last=str(self.version_code), apksigner=None),
            'address', 'sign-key', 'legal-version', 'consent-version', 'unsigned', 'version-code', 'debug-residue',
        )

    def test_the_everyday_unsigned_build_cannot_be_sent(self):
        result = self.gate(RELEASE, apksigner=None, app_module='real')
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

    def test_example_legal_versions_are_blocked(self):
        real_privacy, real_agreement = self.legal
        example_privacy, example_agreement = self.example_privacy, self.example_agreement
        for legal in ((example_privacy, example_agreement), (example_privacy, real_agreement), (real_privacy, example_agreement)):
            with self.subTest(legal):
                source = self.app_module(version=legal[0])
                self.assert_blocked(self.gate(self.package(legal=legal), app_module=source), 'legal-version')

    def test_unreadable_legal_versions_are_blocked(self):
        self.assert_blocked(self.gate(self.package(drop_config=True)), 'legal-version')
        for legal in (('4', 4), (0, 4), (True, 4), (None, 4)):
            with self.subTest(legal):
                self.assert_blocked(self.gate(self.package(legal=legal)), 'legal-version')

    def test_declared_legal_versions_must_match_exactly(self):
        privacy, agreement = self.legal
        package = self.package()
        self.assertEqual(0, self.gate(package, '--legal-versions', f'{privacy},{agreement}').returncode)
        self.assert_blocked(self.gate(package, '--legal-versions', f'{privacy},{agreement + 1}'), 'legal-version')
        self.assert_blocked(self.gate(package, '--legal-versions', f'{privacy + 1},{agreement}'), 'legal-version')
        # 线上真发布到了与示例相同的号：写明之后按「与线上一致」判断，不会永远发不出去
        same = self.package(legal=(self.example_privacy, self.example_agreement))
        declared = f'{self.example_privacy},{self.example_agreement}'
        source = self.app_module(version=self.example_privacy)
        self.assertEqual(0, self.gate(same, '--legal-versions', declared, app_module=source).returncode)

    def test_recorded_consent_version_must_match_the_bundled_one(self):
        """首启点「同意」记下的版本来自 AppModule.kt 的常量：只改 default_config.json、漏改它，记下的就不是包里那一版。"""
        package = self.package()
        privacy, agreement = self.legal
        for version in (1, privacy - 1, privacy + 1):
            with self.subTest(version):
                self.assert_blocked(self.gate(package, app_module=self.app_module(version=version)), 'consent-version')
        with self.subTest('写明线上版本也不放行'):
            stale = self.app_module(version=1)
            self.assert_blocked(self.gate(package, '--legal-versions', f'{privacy},{agreement}', app_module=stale), 'consent-version')

    def test_unreadable_consent_version_is_a_tool_failure(self):
        package = self.package()
        line = f'private const val BUNDLED_PRIVACY_POLICY_VERSION = "{self.legal[0]}"\n'
        cases = {
            '没有这个常量': 'object AppModule\n',
            '被注释掉': '// ' + line,
            '不是直接写的数字': line.replace(f'"{self.legal[0]}"', 'PRIVACY'),
            '是 0': line.replace(f'"{self.legal[0]}"', '"0"'),
            '写了两处': line * 2,
        }
        for name, text in cases.items():
            with self.subTest(name):
                self.assert_tool_failure(self.gate(package, app_module=self.app_module(text)))
        with self.subTest('没有这个文件'):
            self.assert_tool_failure(self.gate(package, app_module=self.dir / 'nowhere.kt'))

    def test_the_gate_reads_the_repository_source(self):
        """不换源码路径：真正的 AppModule.kt 读得出来，包内版本与它相同就过、不同就拦。"""
        source = (ROOT / 'app/src/main/kotlin/com/couli/app/AppModule.kt').read_text(encoding='utf-8')
        real = int(re.search(r'BUNDLED_PRIVACY_POLICY_VERSION = "(\d+)"', source).group(1))
        agreement = self.legal[1]
        same = self.gate(self.package(legal=(real, agreement)), '--legal-versions', f'{real},{agreement}', app_module='real')
        self.assertEqual(0, same.returncode, same.stdout + same.stderr)
        other = self.gate(self.package(legal=(real + 1, agreement)), '--legal-versions', f'{real + 1},{agreement}', app_module='real')
        self.assert_blocked(other, 'consent-version')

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
                self.assert_tool_failure(self.gate(package, '--legal-versions', legal))


def run_in_parallel():
    """不点名用例时每条各开一个进程、最多 4 条同时跑：每条都要真扫一遍制品，串行要近 4 分钟。各用例只写自己的临时目录。"""
    names = unittest.defaultTestLoader.getTestCaseNames(ReleaseGateTest)
    if not names:
        return 1
    with ThreadPoolExecutor(4) as pool:
        results = list(pool.map(
            lambda name: subprocess.run([sys.executable, __file__, f'ReleaseGateTest.{name}', '-v'], capture_output=True, text=True), names,
        ))
    for result in results:
        sys.stderr.write(result.stderr)
    failed = [name for name, result in zip(names, results) if result.returncode != 0]
    print(f'共 {len(names)} 条，失败 {len(failed)} 条：{"、".join(failed) or "无"}')
    return 1 if failed else 0


if __name__ == '__main__':
    if set(sys.argv[1:]) <= {'-v'}:
        sys.exit(run_in_parallel())
    unittest.main()
