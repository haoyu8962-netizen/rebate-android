#!/usr/bin/env python3
"""包内协议副本（BR-ID-11 细则「包内协议副本」）：从线上匿名读取四份当前生效的公开文本，整份核对后写成一个 JSON。要联网，由发版的人手动运行，不进 CI。

用法：
  python3 tools/legal/bundle.py export --env prod               打正式包之前：写 app/src/release/assets/legal_pages_v1.json，随代码提交
  python3 tools/legal/bundle.py export --env staging            打测试包之前：写 app/src/staging/assets/ 下的同名文件，不提交
  python3 tools/legal/bundle.py online --env prod --out <文件>   跑发布闸之前：只记线上当前的版本与正文哈希，给 release-gate.py --legal-online

资源格式：{"schema": 1, "env": …, "pages": [四项，顺序同 KINDS]}，每项是 FIELDS 加 body。body 是后台发布的原文（Tiptap JSON 字符串），
一个字节不改：sha256(body) 等于 text_sha256，标题层级（heading 1–3）、段落、列表、链接都在里面；节点与样式只会是下面 CHILDREN 与 check_marks 列的。
没有导出过就没有这个文件，App 照旧打开线上页，正式包由发布闸拦下。

退出码：0 成功；1 没有导出（目标文件保持原样）。
"""
import argparse
from datetime import datetime, timezone
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import sys
from urllib.parse import urlsplit
import uuid

ROOT = Path(__file__).resolve().parents[2]
LEGAL_VERSIONS = ROOT / 'tools/codegen/legal-versions.json'
RESOURCE = 'legal_pages_v1.json'
TARGETS = {'prod': ROOT / 'app/src/release/assets' / RESOURCE, 'staging': ROOT / 'app/src/staging/assets' / RESOURCE}
ENDPOINTS = {
    'prod': ROOT / 'core/config/src/main/kotlin/com/couli/core/config/AppEnvironment.kt',
    'staging': ROOT / 'core/config/src/debugFeatures/kotlin/com/couli/core/config/EnvironmentEndpointsCatalog.kt',
}
SCHEMA = 1
NAMES = {'privacy': '隐私政策', 'agreement': '用户协议', 'sdk_list': '第三方 SDK 共享清单', 'collect_list': '个人信息收集清单'}
KINDS = tuple(NAMES)
CONSENT_KINDS = KINDS[:2]  # 另外两份清单不参与同意，不在总表与 config.legal 里（D10-465）
POINTER_FIELDS = ('type', 'version', 'min_version', 'article_id', 'article_version', 'text_sha256', 'published_at')
FIELDS = (*POINTER_FIELDS, 'title')
MAX_BYTES = 4 * 1024 * 1024
MAX_DEPTH = 20

BLOCKS = {'paragraph', 'heading', 'bulletList', 'orderedList', 'blockquote', 'horizontalRule'}
INLINE = {'text', 'hardBreak'}
# 后台正文白名单去掉图片：断网时图片显示不了，遇到就导出失败
CHILDREN = {
    'doc': BLOCKS, 'blockquote': BLOCKS, 'listItem': BLOCKS,
    'bulletList': {'listItem'}, 'orderedList': {'listItem'},
    'paragraph': INLINE, 'heading': INLINE,
    'horizontalRule': set(), 'hardBreak': set(),
}


class Invalid(ValueError):
    """内容不能用：不导出。"""


def require(condition, reason):
    if not condition:
        raise Invalid(reason)


def is_number(value):
    return type(value) is int and 1 <= value <= 2147483647


def is_text(value):
    return isinstance(value, str) and value.strip() != ''


def digest(text):
    return hashlib.sha256(text.encode('utf-8')).hexdigest()


# ---------------------------------------------------------------- 正文


def check_marks(marks):
    require(isinstance(marks, list), '文字样式格式错误')
    for mark in marks:
        kind = mark.get('type') if isinstance(mark, dict) else None
        require(kind in ('bold', 'italic', 'link'), f'正文有不支持的文字样式 {kind!r}')
        if kind == 'link':
            require(isinstance(mark.get('attrs'), dict) and is_text(mark['attrs'].get('href')), '正文有链接缺地址')


def check_node(node, allowed, depth=1):
    """逐个节点核对，返回纯文字；不认识或放错位置的内容一律失败，不丢内容。"""
    kind = node.get('type') if isinstance(node, dict) else None
    require(isinstance(kind, str) and kind in allowed, f'正文有不支持或放错位置的内容 {kind!r}')
    require(depth <= MAX_DEPTH, '正文嵌套太深')
    if kind == 'text':
        require(set(node) <= {'type', 'text', 'marks'} and isinstance(node.get('text'), str) and node['text'], '正文文字节点格式错误')
        check_marks(node.get('marks', []))
        return node['text']
    require(set(node) <= {'type', 'attrs', 'content'}, f'正文节点 {kind} 有不认识的字段')
    attrs = node.get('attrs', {})
    require(isinstance(attrs, dict), f'正文节点 {kind} 的属性格式错误')
    require(set(attrs) <= {'heading': {'level'}, 'orderedList': {'start'}}.get(kind, set()), f'正文节点 {kind} 有不认识的属性')
    if kind == 'heading':
        require(type(attrs.get('level')) is int and attrs['level'] in (1, 2, 3), '标题层级只能是 1–3')
    require(is_number(attrs.get('start', 1)), '有序列表的起始序号错误')
    content = node.get('content', [])
    require(isinstance(content, list), f'正文节点 {kind} 的内容格式错误')
    return ''.join(check_node(child, CHILDREN[kind], depth + 1) for child in content)


def check_body(raw):
    try:
        document = json.loads(raw)
    except ValueError as error:
        raise Invalid('正文不是 JSON') from error
    require(check_node(document, {'doc'}).strip() != '', '正文没有文字')


# ---------------------------------------------------------------- 读取线上


def check_pointer(kind, pointer):
    name = NAMES[kind]
    require(isinstance(pointer, dict) and pointer.get('type') == kind, f'{name}没有发布，或类型不符')
    require(all(is_number(pointer.get(key)) for key in ('version', 'min_version', 'article_version')), f'{name}的版本号错误')
    if kind in CONSENT_KINDS:
        require(pointer['min_version'] <= pointer['version'], f'{name}的最低版本高于当前版本')
    else:
        require(pointer['min_version'] == pointer['version'], f'{name}的最低版本与当前版本不同')
    require(isinstance(pointer.get('article_id'), str) and re.fullmatch(r'[A-Za-z0-9_-]{1,64}', pointer['article_id']), f'{name}的文章编号错误')
    require(re.fullmatch(r'[0-9a-f]{64}', str(pointer.get('text_sha256'))) and is_text(pointer.get('published_at')), f'{name}缺正文哈希或发布时间')
    return {key: pointer[key] for key in POINTER_FIELDS}


def same_number(value, expected):
    """Python 里 True == 1，先看类型。"""
    return type(value) is int and value == expected


def same_pointer(pointer, other):
    return isinstance(other, dict) and all(other.get(key) == pointer[key] for key in POINTER_FIELDS)


def read_page(fetch, kind, listed, legal):
    name = NAMES[kind]
    pointer = check_pointer(kind, fetch(f'/v1/agreements/{kind}'))
    if kind in CONSENT_KINDS:
        require(same_pointer(pointer, listed.get(kind)), f'{name}在总表里没有，或与分类型读到的不一致')
        configured = legal.get(kind)
        require(
            isinstance(configured, dict) and same_number(configured.get('version'), pointer['version'])
            and (same_number(configured.get('min_version'), pointer['min_version'])
                 # 契约里只有用户协议可以不下发最低版本
                 or (kind == 'agreement' and 'min_version' not in configured)),
            f'{name}在 /v1/config 里的版本与发布的不一致',
        )
    article = fetch(f'/v1/articles/{pointer["article_id"]}?version={pointer["article_version"]}')
    require(
        isinstance(article, dict) and article.get('category') == 'agreement'
        and article.get('article_id') == pointer['article_id'] and article.get('version') == pointer['article_version'],
        f'{name}读到的文章不是发布的那一版',
    )
    require(is_text(article.get('title')) and is_text(article.get('body')), f'{name}缺标题或正文')
    require(digest(article['body']) == pointer['text_sha256'], f'{name}的正文与发布时的哈希不符')
    try:
        check_body(article['body'])
    except Invalid as error:
        raise Invalid(f'{name}：{error}') from error
    return {**pointer, 'title': article['title'], 'body': article['body']}


def collect(fetch):
    """四份全部核对通过才返回。"""
    listed = fetch('/v1/agreements')
    config = fetch('/v1/config')
    legal = config.get('legal') if isinstance(config, dict) else None
    require(isinstance(listed, dict) and isinstance(legal, dict), '读不到协议总表或 /v1/config 的 legal')
    pages = [read_page(fetch, kind, listed, legal) for kind in KINDS]
    # 读完再取一次指针：读取途中有新版发布就作废，不拼出新旧混在一起的一套
    for page in pages:
        require(same_pointer(page, fetch(f'/v1/agreements/{page["type"]}')), f'读取途中{NAMES[page["type"]]}换了版本，请重新运行')
    return pages


def client(base_url):
    """匿名读：只带契约要求的公共头，不带设备、登录与签名。"""
    url = urlsplit(base_url)
    connect = http.client.HTTPSConnection if url.scheme == 'https' else http.client.HTTPConnection
    # 协议内容与 App 版本无关，这里填最低的合法版本
    headers = {'X-App-Id': 'couli', 'X-Platform': 'android', 'X-App-Version': '1.0.0', 'X-Channel': 'official', 'Accept': 'application/json'}

    def fetch(path):
        connection = connect(url.netloc, timeout=15)
        try:
            connection.request('GET', path, headers={**headers, 'X-Trace-Id': str(uuid.uuid4())})
            response = connection.getresponse()
            payload = response.read(MAX_BYTES + 1)
        finally:
            connection.close()
        require(len(payload) <= MAX_BYTES, f'{path} 的响应太大')
        try:
            body = json.loads(payload)
        except ValueError:
            body = None
        code = body.get('code') if isinstance(body, dict) else None
        require(response.status == 200 and type(code) is int and code == 0, f'{path} 没有可用内容（HTTP {response.status}，code {code}）')
        return body.get('data')

    return fetch


def api_origin(env):
    """接口地址只取工程里的环境表，不另写一份。"""
    source = ENDPOINTS[env].read_text(encoding='utf-8').partition('AppEnvironment.STAGING ->' if env == 'staging' else 'object ProdEndpoints')[2]
    match = re.search(r'apiBaseUrl = "(https://[A-Za-z0-9.-]+)"', source)
    require(match and not match[1].endswith('.invalid'), f'环境表里没有 {env} 的接口地址')
    return match[1]


# ---------------------------------------------------------------- 导出


def check_registered(pages):
    """隐私政策、用户协议的版本只登记在 legal-versions.json；首启同意与登录报的是登记的版本，正文必须是同一版。"""
    registered = json.loads(LEGAL_VERSIONS.read_text(encoding='utf-8'))
    for page in pages:
        for key, value in registered.get(page['type'], {}).items():
            require(
                page[key] == value,
                f'{NAMES[page["type"]]}的 {key} 线上是 {page[key]}、tools/codegen/legal-versions.json 登记的是 {value}。'
                '要先改登记并运行 python3 tools/codegen/gen.py，再导出',
            )


def bundle_document(env, pages):
    return {'schema': SCHEMA, 'env': env, 'pages': pages}


def online_document(env, pages, now):
    return {
        'schema': SCHEMA, 'env': env, 'exported_at': now.isoformat(timespec='seconds'),
        'pages': [{key: page[key] for key in FIELDS} for page in pages],
    }


def write(document, target):
    data = (json.dumps(document, ensure_ascii=False, indent=2) + '\n').encode('utf-8')
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_name(target.name + '.tmp')
    temporary.write_bytes(data)
    os.replace(temporary, target)


def main(argv=None):
    parser = argparse.ArgumentParser(description='包内协议副本的导出（说明见文件头）')
    parser.add_argument('action', choices=('export', 'online'))
    parser.add_argument('--env', required=True, choices=tuple(TARGETS))
    parser.add_argument('--out', type=Path, help='online 的输出文件，放仓库外')
    args = parser.parse_args(argv)
    if (args.action == 'online') != bool(args.out):
        parser.error('online 必须给 --out；export 的位置是固定的，不收 --out')
    target = args.out or TARGETS[args.env]
    try:
        pages = collect(client(api_origin(args.env)))
        if args.action == 'export':
            check_registered(pages)
            write(bundle_document(args.env, pages), target)
        else:
            write(online_document(args.env, pages, datetime.now(timezone.utc)), target)
    except (OSError, ValueError, http.client.HTTPException) as error:
        print(f'没有导出：{error}', file=sys.stderr)
        return 1
    print(f'已写入 {target}：' + '、'.join(f'{NAMES[page["type"]]} v{page["version"]}' for page in pages))
    return 0


if __name__ == '__main__':
    sys.exit(main())
