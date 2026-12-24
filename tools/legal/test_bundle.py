#!/usr/bin/env python3
"""tools/legal/bundle.py 的自测：正文是测试里虚构的，接口由本机假服务给，不访问线上。

运行：python3 tools/legal/test_bundle.py（test_release_gate.py 不点名用例时会带着它一起跑）
"""
from contextlib import redirect_stderr, redirect_stdout
import copy
from datetime import datetime
from http.server import BaseHTTPRequestHandler, HTTPServer
import io
import json
from pathlib import Path
import sys
import tempfile
import threading
import unittest
from unittest import mock

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
import bundle  # noqa: E402

# App 端读取测试（LegalCopiesTest）用的同一份导出结果；改了导出格式就用 --write-app-fixture 重新生成
APP_FIXTURE = bundle.ROOT / 'app/src/test/resources/legal' / bundle.RESOURCE
WRITE_APP_FIXTURE = '--write-app-fixture' in sys.argv
VERSIONS = {'privacy': (3, 2), 'agreement': (2, 2), 'sdk_list': (5, 5), 'collect_list': (4, 4)}


def text(value, *marks):
    return {'type': 'text', 'text': value, **({'marks': list(marks)} if marks else {})}


def node(kind, *content, **attrs):
    return {'type': kind, **({'attrs': attrs} if attrs else {}), 'content': list(content)}


def document(kind):
    """用到全部允许的节点与样式。"""
    link = {'type': 'link', 'attrs': {'href': 'https://docs.example.test/x', 'target': '_blank', 'rel': None, 'class': None}}
    return node(
        'doc',
        node('heading', text(f'测试正文 {kind}'), level=1),
        node('paragraph', text('一段 '), text('加粗', {'type': 'bold'}), {'type': 'hardBreak'}, text('斜体', {'type': 'italic'})),
        node('heading', text('二级'), level=2),
        node('orderedList', node('listItem', node('paragraph', text('<script>第三项</script> & "引号"', link))), start=3),
        node('heading', text('三级'), level=3),
        node('bulletList', node('listItem', node('paragraph', text('外层')), node('bulletList', node('listItem', node('paragraph', text('里层')))))),
        node('blockquote', node('paragraph', text('引用'))),
        {'type': 'horizontalRule'},
        {'type': 'paragraph'},
    )


def fixture():
    data = {'/v1/agreements': {}, '/v1/config': {'legal': {'ai_third_party': {'version': 1}}}}
    for kind, (version, minimum) in VERSIONS.items():
        body = json.dumps(document(kind), ensure_ascii=False)
        pointer = {
            'type': kind, 'version': version, 'min_version': minimum, 'article_id': f'article-{kind}', 'article_version': 7,
            'text_sha256': bundle.digest(body), 'url': f'https://h5.example.test/{kind}', 'published_at': '2026-12-01T09:00:00+08:00',
        }
        data[f'/v1/agreements/{kind}'] = pointer
        data[article_path(kind)] = {
            'article_id': f'article-{kind}', 'version': 7, 'category': 'agreement', 'title': f'测试 {kind}',
            'published_at': pointer['published_at'], 'body': body,
        }
        if kind in bundle.CONSENT_KINDS:
            data['/v1/agreements'][kind] = copy.deepcopy(pointer)
            data['/v1/config']['legal'][kind] = {'version': version, 'min_version': minimum}
    del data['/v1/config']['legal']['agreement']['min_version']  # 契约里是可选的
    return data


def article_path(kind):
    return f'/v1/articles/article-{kind}?version=7'


class LegalBundleTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='couli-legal-')
        self.addCleanup(temporary.cleanup)
        self.dir = Path(temporary.name)
        self.target = self.dir / 'assets' / bundle.RESOURCE
        self.data = fixture()
        self.requests = []
        self.before_response = lambda path: None
        self.registration = self.dir / 'legal-versions.json'
        self.register({'privacy': {'version': 3, 'min_version': 2}, 'agreement': {'version': 2}})
        self.origin = self.serve()

    def register(self, content):
        self.registration.write_text(json.dumps({'note': '测试', **content}), encoding='utf-8')

    def serve(self):
        test = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):  # noqa: N802
                test.requests.append((self.path, dict(self.headers)))
                test.before_response(self.path)
                data = test.data.get(self.path)
                found = data is not None
                payload = json.dumps({'code': 0 if found else 30701, 'msg': '', 'data': data, 'trace_id': 't'}).encode()
                self.send_response(200 if found else 404)
                self.send_header('Content-Length', str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

            def log_message(self, *args):
                pass

        server = HTTPServer(('127.0.0.1', 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return f'http://127.0.0.1:{server.server_port}'

    def run_tool(self, *args):
        """原样跑 main，只把接口地址、目标位置与登记文件换成测试的。返回 (退出码, 输出)。"""
        output = io.StringIO()
        with mock.patch.multiple(
            bundle, api_origin=lambda env: self.origin, LEGAL_VERSIONS=self.registration, TARGETS={'prod': self.target, 'staging': self.target},
        ), redirect_stdout(output), redirect_stderr(output):
            code = bundle.main(args)
        return code, output.getvalue()

    def assert_refused(self, reason):
        """失败、说得出原因，且上一次导出的文件原样不动。"""
        self.target.parent.mkdir(exist_ok=True)
        self.target.write_text('上一次的', encoding='utf-8')
        code, output = self.run_tool('export', '--env', 'prod')
        self.assertEqual(1, code, output)
        self.assertIn(reason, output)
        self.assertEqual('上一次的', self.target.read_text(encoding='utf-8'))
        self.assertEqual([self.target], list(self.target.parent.iterdir()), '不留半份文件')

    def set_body(self, kind, body):
        """换正文并让哈希跟上，像后台真的发布了这样一份。"""
        self.data[article_path(kind)]['body'] = body
        for pointer in (self.data[f'/v1/agreements/{kind}'], self.data['/v1/agreements'].get(kind, {})):
            pointer['text_sha256'] = bundle.digest(body)

    # ---------------------------------------------------------------- 导出

    def test_four_pages_keep_the_published_text_byte_for_byte(self):
        code, output = self.run_tool('export', '--env', 'prod')
        self.assertEqual(0, code, output)
        first = self.target.read_bytes()
        result = json.loads(first)
        self.assertEqual((1, 'prod', list(VERSIONS)), (result['schema'], result['env'], [page['type'] for page in result['pages']]))
        for page in result['pages']:
            kind = page['type']
            self.assertEqual({*bundle.FIELDS, 'body'}, set(page))
            self.assertEqual(VERSIONS[kind], (page['version'], page['min_version']))
            self.assertEqual(bundle.digest(page['body']), page['text_sha256'])
            self.assertEqual(document(kind), json.loads(page['body']), '标题层级、段落、列表、链接都还在')
        self.assertEqual(0, self.run_tool('export', '--env', 'prod')[0])
        self.assertEqual(first, self.target.read_bytes(), '内容没变时重复导出逐字节相同')
        if WRITE_APP_FIXTURE:
            APP_FIXTURE.parent.mkdir(exist_ok=True)
            APP_FIXTURE.write_bytes(first)
        self.assertEqual(first, APP_FIXTURE.read_bytes(), 'App 端读取测试的夹具要与导出结果一致')

    def test_requests_are_anonymous(self):
        self.run_tool('export', '--env', 'prod')
        self.assertTrue(self.requests)
        for path, headers in self.requests:
            names = {name for name in headers if name.startswith('X-')}
            self.assertEqual({'X-App-Id', 'X-Platform', 'X-App-Version', 'X-Channel', 'X-Trace-Id'}, names, path)
            self.assertNotIn('Authorization', headers)

    def test_online_snapshot_records_time_and_environment_without_the_text(self):
        out = self.dir / 'online.json'
        self.register({'privacy': {'version': 9, 'min_version': 9}, 'agreement': {'version': 9}})
        code, output = self.run_tool('online', '--env', 'prod', '--out', str(out))
        self.assertEqual(0, code, '只记线上现状，与登记是否一致由发布闸判：' + output)
        result = json.loads(out.read_bytes())
        self.assertEqual('prod', result['env'])
        self.assertIsNotNone(datetime.fromisoformat(result['exported_at']).tzinfo)
        self.assertEqual([set(bundle.FIELDS)] * 4, [set(page) for page in result['pages']])
        self.assertFalse(self.target.exists(), '不动包内资源')

    def test_usage(self):
        for args in (['online', '--env', 'prod'], ['export', '--env', 'prod', '--out', 'x'], ['export'], ['export', '--env', 'test']):
            with self.subTest(args), self.assertRaises(SystemExit):
                self.run_tool(*args)

    def test_addresses_come_from_the_environment_tables(self):
        self.assertEqual('https://api.couliapp.com', bundle.api_origin('prod'))
        self.assertRegex(bundle.api_origin('staging'), r'^https://api-stg\.')

    # ---------------------------------------------------------------- 每次只坏一处

    def test_a_missing_page_refuses_the_whole_export(self):
        for kind in VERSIONS:
            with self.subTest(kind):
                self.data = fixture()
                del self.data[f'/v1/agreements/{kind}']
                self.assert_refused('30701')
        for kind in bundle.CONSENT_KINDS:
            with self.subTest('总表里是 null', kind=kind):
                self.data = fixture()
                self.data['/v1/agreements'][kind] = None
                self.assert_refused('总表')

    def test_article_must_be_the_published_one(self):
        cases = {'version': (8, '不是发布的那一版'), 'article_id': ('other', '不是发布的那一版'), 'category': ('help', '不是发布的那一版'),
                 'title': (' ', '缺标题'), 'body': ('{}', '哈希不符')}
        for key, (value, reason) in cases.items():
            with self.subTest(key):
                self.data = fixture()
                self.data[article_path('sdk_list')][key] = value
                self.assert_refused(reason)

    def test_config_and_pointer_versions_must_agree(self):
        for kind, key, value in (('privacy', 'version', 4), ('privacy', 'version', True), ('privacy', 'min_version', 1),
                                 ('agreement', 'version', 1), ('agreement', 'min_version', 1)):
            with self.subTest(kind=kind, key=key, value=value):
                self.data = fixture()
                self.data['/v1/config']['legal'][kind][key] = value
                self.assert_refused('/v1/config')

    def test_config_true_is_not_version_one(self):
        for key in ('version', 'min_version'):
            with self.subTest(key):
                self.data = fixture()
                for pointer in (self.data['/v1/agreements/privacy'], self.data['/v1/agreements']['privacy']):
                    pointer.update(version=1, min_version=1)
                self.data['/v1/config']['legal']['privacy'] = {'version': 1, 'min_version': 1, key: True}
                self.assert_refused('/v1/config')

    def test_config_must_carry_the_privacy_minimum(self):
        self.data = fixture()
        del self.data['/v1/config']['legal']['privacy']['min_version']
        self.assert_refused('/v1/config')

    def test_pointer_numbers_must_make_sense(self):
        for kind, key, value, reason in (('sdk_list', 'min_version', 4, '最低版本'), ('sdk_list', 'version', '5', '版本号'),
                                         ('collect_list', 'article_version', 0, '版本号'), ('collect_list', 'article_id', '../x', '文章编号')):
            with self.subTest(kind=kind, key=key):
                self.data = fixture()
                self.data[f'/v1/agreements/{kind}'][key] = value
                self.assert_refused(reason)

    def test_registered_versions_must_match(self):
        for content in ({'privacy': {'version': 2, 'min_version': 2}, 'agreement': {'version': 2}},
                        {'privacy': {'version': 3, 'min_version': 3}, 'agreement': {'version': 2}},
                        {'privacy': {'version': 3, 'min_version': 2}, 'agreement': {'version': 1}}):
            with self.subTest(content):
                self.register(content)
                self.assert_refused('legal-versions.json')

    def test_a_version_published_while_reading_refuses_the_export(self):
        def publish(path):
            if path == article_path('collect_list'):
                self.data['/v1/agreements/privacy'] = {**self.data['/v1/agreements/privacy'], 'version': 4}

        self.before_response = publish
        self.assert_refused('换了版本')

    def test_content_the_reader_cannot_show_refuses_the_export(self):
        paragraph = node('paragraph', text('文字'))
        deep = paragraph
        for _ in range(bundle.MAX_DEPTH):
            deep = node('blockquote', deep)
        cases = {
            '图片': ([paragraph, {'type': 'image', 'attrs': {'src': 'https://cdn.example.test/a.png'}}], 'image'),
            '未知节点': ([paragraph, node('table')], 'table'),
            '列表里不是列表项': ([node('bulletList', paragraph)], 'paragraph'),
            '文字直接放在最外层': ([text('文字')], 'text'),
            '四级标题': ([node('heading', text('文字'), level=4)], '1–3'),
            '标题没有层级': ([node('heading', text('文字'))], '1–3'),
            '未知样式': ([node('paragraph', text('文字', {'type': 'underline'}))], 'underline'),
            '链接没有地址': ([node('paragraph', text('文字', {'type': 'link', 'attrs': {}}))], '缺地址'),
            '未知属性': ([node('paragraph', text('文字'), textAlign='center')], '不认识的属性'),
            '列表序号是 0': ([node('orderedList', node('listItem', paragraph), start=0)], '起始序号'),
            '嵌套太深': ([deep], '太深'),
            '没有文字': ([{'type': 'paragraph'}], '没有文字'),
        }
        for name, (content, reason) in cases.items():
            with self.subTest(name):
                self.data = fixture()
                self.set_body('agreement', json.dumps(node('doc', *content), ensure_ascii=False))
                self.assert_refused(reason)
        for body in ('<p>文字</p>', '[]', '"文字"'):
            with self.subTest(body):
                self.data = fixture()
                self.set_body('privacy', body)
                self.assert_refused('正文')


if __name__ == '__main__':
    unittest.main(argv=[arg for arg in sys.argv if arg != '--write-app-fixture'])
