"""TB-APP-AUTH-AND 计划 §5、§7「脚本测试」：tools/ci/manifest-surface.sh（合并清单的入站面必须正好等于基线）。

底稿 fixtures/manifest-surface/staging-1a0787d.xmltree.txt 是 main 1a0787d 的 staging 包（没有百川 SDK）用 aapt2 36.0.0
`dump xmltree --file AndroidManifest.xml` 导出的原样输出；release 底稿由它去掉 MainActivity 的 couli-dev 那个 intent-filter 得到。
反例都在底稿上增删组件合成：
- 正例：staging / release 底稿各自通过；SDK 覆盖清单处理之后的样子（ALPEntranceActivity 去掉 filter 且 exported=false、
  LoginBroadcastReceiver exported=false、其余 SDK 组件不导出也没有 filter）在 staging 通过；
- 反例（以 1 退出并报出组件名）：多一个导出组件、多一个带 filter 的不导出组件、少一个基线组件、基线组件的 filter 变了、
  tbopen、http / https 的 filter、HOST_APDU_SERVICE、LoginBroadcastReceiver 导出或没写 exported 或出现在 release、
  ProfileInstallReceiver 没有 DUMP 权限、两个变体互换；
- 用法与工具（以 2 退出）：没参数、变体不认识、文件不存在、读不出 application；apk 模式下 aapt2 失败。
apk 模式用 AAPT2 环境变量注入假 aapt2（照 release-scan.sh 的解析顺序），核对它被以 dump xmltree --file AndroidManifest.xml <apk> 调用。
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / 'tools/ci/manifest-surface.sh'
STAGING = (Path(__file__).resolve().parent / 'fixtures/manifest-surface/staging-1a0787d.xmltree.txt').read_text(encoding='utf-8')

NS = 'http://schemas.android.com/apk/res/android'
# 与 aapt2 输出一致的属性资源 id
IDS = {'name': '0x01010003', 'permission': '0x01010006', 'exported': '0x01010010', 'mimeType': '0x01010026',
       'scheme': '0x01010027', 'host': '0x01010028'}
LOGIN_RECEIVER = 'com.alibaba.alibclogin.listener.LoginBroadcastReceiver'
LOGIN_ACTIONS = ['NOTIFY_LOGIN_SUCCESS', 'NOTIFY_LOGIN_FAILED', 'NOTIFY_LOGIN_CANCEL', 'NOTIFY_LOGOUT']
ALP = 'com.alibaba.alibclinkpartner.smartlink.ALPEntranceActivity'


def attr(depth, key, value):
    pad = ' ' * depth
    if isinstance(value, bool):
        return f'{pad}A: {NS}:{key}({IDS[key]})={"true" if value else "false"}'
    return f'{pad}A: {NS}:{key}({IDS[key]})="{value}" (Raw: "{value}")'


def intent_filter(*items):
    """items：('action'|'category', name) 或 ('data', {'scheme': …, 'host': …, 'mimeType': …})。"""
    lines = ['              E: intent-filter (line=901)']
    for kind, value in items:
        lines.append(f'                  E: {kind} (line=902)')
        if kind == 'data':
            lines += [attr(20, k, v) for k, v in value.items()]
        else:
            lines.append(attr(20, 'name', value))
    return lines


def component(tag, name, exported=None, permission=None, filters=()):
    lines = [f'          E: {tag} (line=900)', attr(12, 'name', name)]
    if permission is not None:
        lines.append(attr(12, 'permission', permission))
    if exported is not None:
        lines.append(attr(12, 'exported', exported))
    for f in filters:
        lines += f
    return lines


def with_components(base, *components):
    """把组件追加到 application 的末尾（application 是底稿里最后一个元素，子元素缩进 10）。"""
    extra = [line for c in components for line in c]
    return base.rstrip('\n') + '\n' + '\n'.join(extra) + '\n'


def element_block(text, marker):
    """底稿里含 [marker] 的那一行所在元素（E: 行）及其全部子行的起止行号。"""
    lines = text.split('\n')
    at = next(i for i, line in enumerate(lines) if marker in line)
    start = at
    while not lines[start].lstrip().startswith('E: '):
        start -= 1
    depth = len(lines[start]) - len(lines[start].lstrip())
    end = start + 1
    while end < len(lines) and lines[end].strip() and len(lines[end]) - len(lines[end].lstrip()) > depth:
        end += 1
    return lines, start, end


def without_element(text, marker):
    lines, start, end = element_block(text, marker)
    return '\n'.join(lines[:start] + lines[end:])


def couli_dev_filter_removed(text):
    """去掉 MainActivity 的 couli-dev 那个 intent-filter（data 行的上一层）。"""
    lines = text.split('\n')
    data = next(i for i, line in enumerate(lines) if '"couli-dev"' in line)
    start = data
    while 'E: intent-filter' not in lines[start]:
        start -= 1
    depth = len(lines[start]) - len(lines[start].lstrip())
    end = start + 1
    while end < len(lines) and len(lines[end]) - len(lines[end].lstrip()) > depth:
        end += 1
    return '\n'.join(lines[:start] + lines[end:])


RELEASE = couli_dev_filter_removed(STAGING)


def insert_after(text, marker, new_lines):
    """在含 [marker] 的那个元素的子行末尾插入 [new_lines]。"""
    lines, start, end = element_block(text, marker)
    return '\n'.join(lines[:end] + new_lines + lines[end:])


class ManifestSurfaceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def run_script(self, *args, env=None):
        full_env = dict(os.environ)
        if env:
            full_env.update(env)
        return subprocess.run(['bash', str(SCRIPT), *args], capture_output=True, text=True, env=full_env, timeout=60)

    def check(self, text, variant='staging'):
        dump = self.dir / f'dump-{len(list(self.dir.iterdir()))}.txt'
        dump.write_text(text, encoding='utf-8')
        return self.run_script('--variant', variant, '--xmltree', str(dump))

    def assert_passes(self, text, variant='staging', why=''):
        r = self.check(text, variant)
        self.assertEqual(0, r.returncode, f'{why}\nstdout:\n{r.stdout}\nstderr:\n{r.stderr}')

    def assert_violation(self, text, mention, variant='staging', why=''):
        r = self.check(text, variant)
        self.assertEqual(1, r.returncode, f'{why}：应以 1 退出\nstdout:\n{r.stdout}\nstderr:\n{r.stderr}')
        self.assertIn(mention, r.stdout + r.stderr, f'{why}：要报出 {mention}')

    # ------------------------------------------------------------ 正例

    def test_p01_the_staging_baseline_passes(self):
        self.assert_passes(STAGING, 'staging', 'main 1a0787d 的 staging 清单')

    def test_p02_the_release_baseline_passes(self):
        self.assertNotIn('couli-dev', RELEASE)
        self.assert_passes(RELEASE, 'release', 'release 清单（没有 couli-dev）')

    def test_p03_the_sdk_overrides_as_planned_pass_on_staging(self):
        sdk = with_components(
            STAGING,
            component('activity', ALP, exported=False),
            component('receiver', LOGIN_RECEIVER, exported=False,
                      filters=[intent_filter(*[('action', a) for a in LOGIN_ACTIONS])]),
            component('activity', 'com.ali.auth.third.ui.QrLoginConfirmActivity'),
            component('service', 'com.alibaba.triver.ipc.server.IpcMsgServerService', exported=False),
            component('provider', 'com.alibaba.triver.SomeProvider', exported=False),
        )
        self.assert_passes(sdk, 'staging', 'SDK 覆盖清单之后：ALP 去掉 filter 且不导出、登录广播不导出、其余不导出无 filter')

    # ------------------------------------------------------------ 多 / 少 / 变

    def test_n01_an_extra_exported_component_fails(self):
        for tag in ['activity', 'activity-alias', 'service', 'receiver', 'provider']:
            self.assert_violation(with_components(STAGING, component(tag, f'com.example.Extra_{tag}', exported=True)),
                                  f'com.example.Extra_{tag}', why=f'多一个导出的 {tag}')

    def test_n02_an_extra_component_with_a_filter_fails_even_when_not_exported(self):
        extra = component('receiver', 'com.example.HiddenReceiver', exported=False,
                          filters=[intent_filter(('action', 'com.example.PING'))])
        self.assert_violation(with_components(STAGING, extra), 'com.example.HiddenReceiver', why='不导出但带 filter、不在基线')

    def test_n03_a_missing_baseline_component_fails(self):
        for name in ['com.couli.app.clipboard.ShareReceiverActivity', 'com.couli.app.inbound.InboundSchemeActivity',
                     'androidx.profileinstaller.ProfileInstallReceiver']:
            self.assert_violation(without_element(STAGING, f'"{name}"'), name, why=f'少了 {name}（正好等于基线）')

    def test_n04_a_changed_filter_on_a_baseline_component_fails(self):
        evil = intent_filter(('action', 'android.intent.action.VIEW'), ('category', 'android.intent.category.BROWSABLE'),
                             ('data', {'scheme': 'evil'}))
        self.assert_violation(insert_after(STAGING, '"com.couli.app.MainActivity"', evil),
                              'com.couli.app.MainActivity', why='MainActivity 多一个 scheme')
        self.assert_violation(STAGING.replace('"text/plain" (Raw: "text/plain")', '"*/*" (Raw: "*/*")'),
                              'com.couli.app.clipboard.ShareReceiverActivity', why='分享接收的 mime 放宽')

    def test_n05_profile_install_receiver_needs_the_dump_permission(self):
        text = STAGING.replace('="android.permission.DUMP" (Raw: "android.permission.DUMP")', '="" (Raw: "")')
        self.assertNotEqual(STAGING, text)
        self.assert_violation(text, 'androidx.profileinstaller.ProfileInstallReceiver', why='ProfileInstallReceiver 没有 DUMP 权限')

    def test_n06_variants_are_not_interchangeable(self):
        self.assert_violation(STAGING, 'couli-dev', 'release', why='release 里出现 couli-dev')
        self.assert_violation(RELEASE, 'com.couli.app.MainActivity', 'staging', why='staging 少了 couli-dev 的 filter')

    # ------------------------------------------------------------ 绝对不许的

    def test_n07_tbopen_fails_anywhere(self):
        alp = component('activity', ALP, exported=False, filters=[intent_filter(
            ('action', 'com.alibaba.intent.action.GETWAY'), ('category', 'android.intent.category.DEFAULT'),
            ('category', 'android.intent.category.BROWSABLE'), ('data', {'scheme': 'tbopen', 'host': 'linkpartner'}))])
        self.assert_violation(with_components(STAGING, alp), 'tbopen', why='SDK 的 tbopen 入口没删')
        on_main = intent_filter(('action', 'android.intent.action.VIEW'), ('data', {'scheme': 'tbopen'}))
        self.assert_violation(insert_after(STAGING, '"com.couli.app.MainActivity"', on_main), 'tbopen', why='tbopen 挂到基线组件上')

    def test_n08_http_and_https_filters_fail(self):
        for scheme in ['http', 'https']:
            on_inbound = intent_filter(('action', 'android.intent.action.VIEW'), ('category', 'android.intent.category.BROWSABLE'),
                                       ('data', {'scheme': scheme, 'host': 'example.com'}))
            self.assert_violation(insert_after(STAGING, '"com.couli.app.inbound.InboundSchemeActivity"', on_inbound),
                                  scheme, why=f'{scheme} filter 挂到入站中转上')
            hidden = component('activity', 'com.example.Web', exported=False,
                               filters=[intent_filter(('action', 'android.intent.action.VIEW'), ('data', {'scheme': scheme}))])
            self.assert_violation(with_components(STAGING, hidden), scheme, why=f'不导出组件上的 {scheme} filter')

    def test_n09_host_apdu_service_fails(self):
        apdu = 'android.nfc.cardemulation.action.HOST_APDU_SERVICE'
        for exported in [True, False]:
            hce = component('service', 'com.alibaba.ariver.commonability.device.jsapi.nfc.service.TinyAppHostApduService',
                            exported=exported, filters=[intent_filter(('action', apdu))])
            self.assert_violation(with_components(STAGING, hce), 'HOST_APDU_SERVICE', why=f'HCE 服务（exported={exported}）')

    def test_n10_the_login_receiver_must_be_unexported_and_staging_only(self):
        actions = intent_filter(*[('action', a) for a in LOGIN_ACTIONS])
        for exported, why in [(True, '导出'), (None, '没写 exported')]:
            receiver = component('receiver', LOGIN_RECEIVER, exported=exported, filters=[actions])
            self.assert_violation(with_components(STAGING, receiver), LOGIN_RECEIVER, why=f'登录广播{why}')
        unexported = component('receiver', LOGIN_RECEIVER, exported=False, filters=[actions])
        self.assert_violation(with_components(RELEASE, unexported), LOGIN_RECEIVER, 'release', why='release 里不该有 SDK 组件')
        extra_action = component('receiver', LOGIN_RECEIVER, exported=False,
                                 filters=[intent_filter(*[('action', a) for a in LOGIN_ACTIONS + ['com.example.MORE']])])
        self.assert_violation(with_components(STAGING, extra_action), LOGIN_RECEIVER, why='登录广播多收一个 action')

    # ------------------------------------------------------------ 用法与工具

    def test_u01_usage_errors_exit_2(self):
        dump = self.dir / 'ok.txt'
        dump.write_text(STAGING, encoding='utf-8')
        cases = [
            ((), '没参数'),
            (('--xmltree', str(dump)), '没写变体'),
            (('--variant', 'debug', '--xmltree', str(dump)), '变体不认识'),
            (('--variant', 'staging', '--xmltree', str(self.dir / 'missing.txt')), 'dump 文件不存在'),
            (('--variant', 'staging', str(self.dir / 'missing.apk')), 'apk 不存在'),
        ]
        for args, why in cases:
            r = self.run_script(*args)
            self.assertEqual(2, r.returncode, f'{why}：应以 2 退出\nstdout:\n{r.stdout}\nstderr:\n{r.stderr}')

    def test_u02_a_dump_without_an_application_exits_2(self):
        no_application = 'N: android=http://schemas.android.com/apk/res/android (line=2)\n  E: manifest (line=2)\n'
        for text, why in [('', '空文件'), (no_application, '没有 application')]:
            dump = self.dir / 'bad.txt'
            dump.write_text(text, encoding='utf-8')
            r = self.run_script('--variant', 'staging', '--xmltree', str(dump))
            self.assertEqual(2, r.returncode, f'{why}：读不出清单不能当通过\nstdout:\n{r.stdout}\nstderr:\n{r.stderr}')

    def fake_aapt2(self, status, output):
        out = self.dir / 'aapt2-output.txt'
        out.write_text(output, encoding='utf-8')
        args = self.dir / 'aapt2-args.txt'
        tool = self.dir / 'aapt2'
        tool.write_text(f'#!/bin/sh\nprintf "%s\\n" "$@" > "{args}"\ncat "{out}"\nexit {status}\n', encoding='utf-8')
        tool.chmod(0o755)
        apk = self.dir / 'app.apk'
        apk.write_bytes(b'PK\x05\x06' + b'\x00' * 18)
        return tool, args, apk

    def test_u03_apk_mode_reads_the_manifest_through_aapt2(self):
        tool, args, apk = self.fake_aapt2(0, STAGING)
        r = self.run_script('--variant', 'staging', str(apk), env={'AAPT2': str(tool)})
        self.assertEqual(0, r.returncode, f'stdout:\n{r.stdout}\nstderr:\n{r.stderr}')
        self.assertTrue(args.is_file(), '应调用 AAPT2 指定的 aapt2')
        self.assertEqual(['dump', 'xmltree', '--file', 'AndroidManifest.xml', str(apk)], args.read_text(encoding='utf-8').split('\n')[:-1])
        bad, _, apk = self.fake_aapt2(0, with_components(STAGING, component('activity', 'com.example.Extra', exported=True)))
        r = self.run_script('--variant', 'staging', str(apk), env={'AAPT2': str(bad)})
        self.assertEqual(1, r.returncode, 'apk 模式同样判违规')

    def test_u04_an_aapt2_failure_exits_2(self):
        tool, _, apk = self.fake_aapt2(1, '')
        r = self.run_script('--variant', 'staging', str(apk), env={'AAPT2': str(tool)})
        self.assertEqual(2, r.returncode, f'aapt2 失败不能当通过\nstdout:\n{r.stdout}\nstderr:\n{r.stderr}')


if __name__ == '__main__':
    unittest.main()
