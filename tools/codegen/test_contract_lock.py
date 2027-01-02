#!/usr/bin/env python3
"""包内链接规则与三端共用样例的锁定测试（随 test_gen.py 一起跑，也可单独运行）。

- 包内默认配置的 link_patterns 由锁定提交的 specs/link-patterns.yaml 生成（BR-ATTR-29 细则「平台链接形态表」；规划/03 §5.1），
  形状按 openapi 的 ConfigLinkPatterns / LinkPatternRule；
- 三端共用样例 specs/client/ 按平台仓库同目录 README「三端怎么锁」锁进 contract.lock；安卓 specs/ 里的同名文件与它的差异逐条登记在
  specs/client-known-differences.json，登记与实际必须一一对应。
"""

import copy
import hashlib
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gen  # noqa: E402

ROOT = Path(gen.ROOT)
SNAPSHOT = ROOT / "contracts" / "snapshot"
LINK_PATTERNS = "specs/link-patterns.json"
RULE_KEYS = ("platform", "category", "hosts", "path_patterns")
DEFAULT_CONFIG = f"{gen.RESOURCES}/default_config.json"
CLIENT = "specs/client"
DIFFERENCES = "specs/client-known-differences.json"
# 与平台逐项相同、要一直相同的六份
SAME_VECTORS = {
    "clipboard-candidates-vectors.json", "format-vectors.json", "login-vectors.json", "oauth-login-vectors.json",
    "privacy-visual-vectors.json", "risk-appeal-visual-vectors.json",
}


def read_json(path: Path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def sample_table() -> dict:
    """与平台文件同结构的规则表；主机只用来验证生成过程。"""
    def rule(platform, category, hosts, paths):
        return {"platform": platform, "category": category, "hosts": hosts, "path_patterns": paths}

    return {
        "version": "901",
        "rules": [
            rule("taobao", "union_host", ["taobao.com", "tmall.com"], []),
            rule("taobao", "product", ["item.taobao.com"], ["/item.htm"]),
            rule("taobao", "promo", ["m.tb.cn"], ["/h.*"]),
            rule("jd", "union_host", ["jd.com"], []),
            rule("jd", "product", ["item.jd.com"], ["/*.html"]),
            rule("pdd", "union_host", ["pinduoduo.com", "yangkeduo.com"], []),
            rule("pdd", "product", ["mobile.yangkeduo.com"], ["/goods.html", "/goods2.html"]),
        ],
    }


def _first(rules, category):
    return next(rule for rule in rules if rule["category"] == category)


def _edit(change):
    def apply(table):
        change(table["rules"], table)
    return apply


# 平台文件里能变的每一处各改一下
CHANGES = {
    "版本": _edit(lambda rules, table: table.update(version="902")),
    "类别": _edit(lambda rules, table: rules[2].update(category="union_host", path_patterns=[])),
    "平台": _edit(lambda rules, table: rules[2].update(platform="jd")),
    "主机改名": _edit(lambda rules, table: rules[1].update(hosts=["item2.taobao.com"])),
    "多一个主机": _edit(lambda rules, table: rules[3]["hosts"].append("jd.hk")),
    "少一个主机": _edit(lambda rules, table: rules[0]["hosts"].pop()),
    "路径改写": _edit(lambda rules, table: rules[4].update(path_patterns=["/product/*.html"])),
    "少一个路径": _edit(lambda rules, table: rules[6]["path_patterns"].pop()),
    "多一条": _edit(lambda rules, table: rules.append(dict(copy.deepcopy(rules[2]), hosts=["e.tb.cn"]))),
    "少一条": _edit(lambda rules, table: rules.pop(2)),
}

# 客户端按整表校验：有一条不合格整张表就作废，包内表作废后什么网页都打不开，所以坏的来源不能生成出包
BROKEN = {
    "没有版本": _edit(lambda rules, table: table.pop("version")),
    "版本为空": _edit(lambda rules, table: table.update(version="")),
    "版本不是字符串": _edit(lambda rules, table: table.update(version=2)),
    "没有规则": _edit(lambda rules, table: table.pop("rules")),
    "规则为空": _edit(lambda rules, table: rules.clear()),
    "规则不是对象": _edit(lambda rules, table: rules.append("taobao.com")),
    "类别不在契约里": _edit(lambda rules, table: rules[1].update(category="shop")),
    "平台不在契约里": _edit(lambda rules, table: rules[1].update(platform="unknown_mall")),
    "没有平台": _edit(lambda rules, table: rules[1].pop("platform")),
    "没有主机": _edit(lambda rules, table: rules[1].update(hosts=[])),
    "主机带协议": _edit(lambda rules, table: rules[1].update(hosts=["https://item.taobao.com"])),
    "主机不是字符串": _edit(lambda rules, table: rules[1].update(hosts=[1])),
    "缺路径字段": _edit(lambda rules, table: rules[1].pop("path_patterns")),
    "商品规则没有路径": _edit(lambda rules, table: rules[1].update(path_patterns=[])),
    "路径不以斜杠开头": _edit(lambda rules, table: rules[1].update(path_patterns=["item.htm"])),
    "路径带问号": _edit(lambda rules, table: rules[1].update(path_patterns=["/item.htm?id=*"])),
    "主机有大写": _edit(lambda rules, table: _first(rules, "union_host")["hosts"].append("Taobao.com")),
    "主机是数字地址": _edit(lambda rules, table: _first(rules, "union_host")["hosts"].append("127.0.0.1")),
    "主机是十六进制地址": _edit(lambda rules, table: _first(rules, "union_host")["hosts"].append("0x7f.0x1")),
    "主机只有一段": _edit(lambda rules, table: _first(rules, "union_host")["hosts"].append("taobao")),
    "主机重复": _edit(lambda rules, table: rules[1].update(hosts=[rules[1]["hosts"][0]] * 2)),
    "商品页主机不在同平台整域规则里": _edit(lambda rules, table: _first(rules, "product").update(hosts=["item.other-mall.cn"])),
    "整域规则带路径": _edit(lambda rules, table: _first(rules, "union_host").update(path_patterns=["/item.htm"])),
    "缺一个平台的整域规则": _edit(lambda rules, table: rules.pop(5)),
}


class BundledLinkPatternsTest(unittest.TestCase):
    """包内链接规则只来自锁定的平台文件。"""

    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="couli-link-patterns-")
        self.addCleanup(shutil.rmtree, self.tmp, ignore_errors=True)
        self.snapshot = os.path.join(self.tmp, "snapshot")
        shutil.copytree(SNAPSHOT, self.snapshot)
        patcher = patch.object(gen, "SNAPSHOT", self.snapshot)
        patcher.start()
        self.addCleanup(patcher.stop)

    def put(self, table):
        path = Path(self.snapshot, LINK_PATTERNS)
        path.unlink(missing_ok=True)
        if table is not None:
            path.write_text(json.dumps(table, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    def config(self) -> dict:
        out = tempfile.mkdtemp(dir=self.tmp)
        gen.generate(out)
        return read_json(Path(out, DEFAULT_CONFIG))

    def config_or_refusal(self):
        """生成出来的包内配置；生成器拒绝时为 None。"""
        try:
            return self.config()
        except gen.GenError:
            return None

    def test_committed_table_equals_the_locked_file_rule_by_rule(self):
        locked = SNAPSHOT / LINK_PATTERNS
        self.assertTrue(locked.is_file(), f"契约快照里没有 {LINK_PATTERNS}")
        source = read_json(locked)
        want = [{key: rule[key] for key in RULE_KEYS} for rule in source["rules"]]
        bundled = read_json(ROOT / DEFAULT_CONFIG)["link_patterns"]
        self.assertEqual({"version", "rules"}, set(bundled))
        self.assertEqual(source["version"], bundled["version"], "版本取平台文件自己的")
        self.assertEqual(len(want), len(bundled["rules"]), "规则条数")
        for index, (expected, actual) in enumerate(zip(want, bundled["rules"])):
            with self.subTest(rule=index):
                self.assertEqual(expected, actual)

    def test_committed_table_blocks_every_union_platform_by_its_whole_domain(self):
        # BR-ATTR-29：内置快照至少含各联盟平台网页的注册域，按整域判定；MVP 覆盖淘宝 / 天猫、京东、拼多多
        rules = read_json(ROOT / DEFAULT_CONFIG)["link_patterns"]["rules"]
        hosts = {host for rule in rules if rule["category"] == "union_host" for host in rule["hosts"]}
        self.assertEqual(set(), {"taobao.com", "tmall.com", "jd.com", "pinduoduo.com", "yangkeduo.com"} - hosts, "缺整域规则")

    def test_generated_table_follows_the_platform_file(self):
        table = sample_table()
        self.put(table)
        self.assertEqual(table, self.config()["link_patterns"])

    def test_every_kind_of_change_in_the_platform_file_changes_the_bundled_table(self):
        for name, change in CHANGES.items():
            with self.subTest(name):
                table = sample_table()
                change(table)
                self.assertNotEqual(sample_table(), table, "前提：确实改了")
                self.put(table)
                self.assertEqual(table, self.config()["link_patterns"])

    def test_check_notices_that_the_platform_file_and_the_bundled_table_differ(self):
        with patch.object(sys, "argv", ["gen.py", "--check"]), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            self.assertEqual(0, gen.main(), "前提：没改时一致")
            table = sample_table()
            self.put(table)
            self.assertEqual(1, gen.main(), "平台文件变了而包内表没跟着重新生成，检查要报出来")

    def test_only_the_link_table_depends_on_the_platform_file(self):
        def others():
            return {key: value for key, value in self.config().items() if key != "link_patterns"}

        committed = {key: value for key, value in read_json(ROOT / DEFAULT_CONFIG).items() if key != "link_patterns"}
        for table in (sample_table(), dict(sample_table(), version="902", rules=sample_table()["rules"][:-1])):
            self.put(table)
            self.assertEqual(committed, others(), "协议版本、开关等其余字段一字不变")

    def test_fields_kept_for_the_server_do_not_reach_the_package(self):
        table = sample_table()
        table["rules"][1].update(note="服务端备注", evidence="样本编号")
        self.put(table)
        config = self.config_or_refusal()
        if config is not None:
            self.assertEqual(sample_table()["rules"], config["link_patterns"]["rules"], "只带契约的四个字段")

    def test_a_rule_marked_as_not_in_use_is_never_bundled(self):
        for marker in ({"status": "pending"}, {"enabled": False}):
            with self.subTest(marker):
                table = sample_table()
                table["rules"][2].update(marker)
                self.put(table)
                config = self.config_or_refusal()
                if config is not None:
                    expected = sample_table()["rules"]
                    del expected[2]
                    self.assertEqual(expected, config["link_patterns"]["rules"])

    def test_a_broken_or_missing_platform_file_stops_the_generation(self):
        self.put(sample_table())
        self.assertIsNotNone(self.config_or_refusal(), "前提：好的规则表能生成")
        for name, change in {"没有这个文件": None, **BROKEN}.items():
            with self.subTest(name):
                table = None
                if change is not None:
                    table = sample_table()
                    change(table)
                self.put(table)
                config = self.config_or_refusal()
                self.assertTrue(config is None, f"坏的规则表生成进了包：{(config or {}).get('link_patterns')}")


# ---------------------------------------------------------------- 三端共用样例


def digest(value) -> str:
    text = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:16]


def _rows(value):
    """每行都有不重复 name 的列表 → {name: 行}；不是这种列表为 None。"""
    if not isinstance(value, list) or not value or not all(isinstance(row, dict) for row in value):
        return None
    names = [row.get("name") for row in value]
    if not all(isinstance(name, str) for name in names) or len(set(names)) != len(names):
        return None
    return dict(zip(names, value))


def vector_differences(platform, android, path="") -> dict:
    """两份样例的差异：路径 → (平台值摘要, 安卓值摘要)，缺的一边为 None。用例按 name 对应，其余列表整体比较。"""
    if digest(platform) == digest(android):
        return {}
    ordered = None
    left, right = platform, android
    if isinstance(platform, list) and isinstance(android, list):
        left, right = _rows(platform), _rows(android)
        if left is not None and right is not None:
            ordered = ([name for name in left if name in right], [name for name in right if name in left])
    if not isinstance(left, dict) or not isinstance(right, dict):
        return {path: (digest(platform), digest(android))}
    found = {}
    for key in [*left, *(key for key in right if key not in left)]:
        at = f"{path}/{key}"
        if key not in right:
            found[at] = (digest(left[key]), None)
        elif key not in left:
            found[at] = (None, digest(right[key]))
        else:
            found.update(vector_differences(left[key], right[key], at))
    if ordered is not None and ordered[0] != ordered[1]:
        found[f"{path}#order"] = (digest(ordered[0]), digest(ordered[1]))
    return found


class VectorDifferencesTest(unittest.TestCase):
    """比对本身的检查：多、少、改、换顺序都看得见。"""

    def test_every_kind_of_difference_is_found_at_its_own_path(self):
        base = {"cases": [{"name": "a", "expect": {"fen": 0}}, {"name": "b", "expect": {"list": [1, 2]}}]}
        self.assertEqual({}, vector_differences(base, copy.deepcopy(base)))
        edits = {
            "/cases/a/expect/fen": lambda cases: cases[0]["expect"].update(fen=None),
            "/cases/a/expect/extra": lambda cases: cases[0]["expect"].update(extra=None),
            "/cases/b/expect/list": lambda cases: cases[1]["expect"]["list"].reverse(),
            "/cases/b": lambda cases: cases.pop(),
            "/cases/c": lambda cases: cases.append({"name": "c"}),
            "/cases#order": lambda cases: cases.reverse(),
        }
        for path, edit in edits.items():
            with self.subTest(path):
                other = copy.deepcopy(base)
                edit(other["cases"])
                self.assertEqual([path], list(vector_differences(base, other)))

    def test_zero_false_and_null_are_different(self):
        for left, right in ((0, False), (0, None), (1, True), ("", None)):
            self.assertEqual(["/v"], list(vector_differences({"v": left}, {"v": right})))


class ClientVectorsLockTest(unittest.TestCase):
    """三端共用样例锁进契约；安卓自己的同名样例与它的差异全部登记在案。"""

    def setUp(self):
        manifest = SNAPSHOT / CLIENT / "manifest.json"
        self.assertTrue(manifest.is_file(), f"契约快照里没有 {CLIENT}/manifest.json")
        self.manifest = read_json(manifest)["files"]

    def actual(self) -> dict:
        found = {}
        for name in sorted(self.manifest):
            differences = vector_differences(read_json(SNAPSHOT / CLIENT / name), read_json(ROOT / "specs" / name))
            found.update({(name, path): digests for path, digests in differences.items()})
        return found

    def listed(self) -> list:
        return read_json(ROOT / DIFFERENCES)["differences"]

    def test_every_shared_vector_is_locked_with_the_platform_hash(self):
        # 平台 specs/client/README.md「三端怎么锁」：键 specs/client/<文件>，值是该文件原字节的 sha256
        have = {path.relative_to(SNAPSHOT / CLIENT).as_posix() for path in (SNAPSHOT / CLIENT).rglob("*") if path.is_file()}
        self.assertEqual({*self.manifest, "manifest.json"}, have, "快照与清单一一对应")
        locked = read_json(ROOT / "contract.lock")["files"]
        self.assertIn(f"{CLIENT}/manifest.json", locked)
        self.assertIn(LINK_PATTERNS, locked)
        for name, entry in self.manifest.items():
            with self.subTest(name):
                raw = (SNAPSHOT / CLIENT / name).read_bytes()
                self.assertEqual(entry, {"sha256": hashlib.sha256(raw).hexdigest(), "bytes": len(raw)}, "原样保存")
                self.assertEqual(entry["sha256"], locked.get(f"{CLIENT}/{name}"), "锁的是平台清单里的摘要")

    def test_android_has_every_shared_vector(self):
        self.assertEqual([], [name for name in self.manifest if not (ROOT / "specs" / name).is_file()])

    def test_vectors_that_are_the_same_stay_the_same(self):
        self.assertEqual(set(), SAME_VECTORS - set(self.manifest), "清单里没有这几份")
        for name in sorted(SAME_VECTORS):
            with self.subTest(name):
                self.assertEqual({}, vector_differences(read_json(SNAPSHOT / CLIENT / name), read_json(ROOT / "specs" / name)))

    def test_the_list_of_known_differences_is_exact(self):
        actual = self.actual()
        listed = [(item["file"], item["path"]) for item in self.listed()]
        self.assertEqual(len(listed), len(set(listed)), "同一处不登记两次")

        def lines(keys):
            return "\n".join(
                json.dumps({"file": name, "path": path, "platform": actual[name, path][0], "android": actual[name, path][1]},
                           ensure_ascii=False)
                for name, path in keys
            )

        missing = [key for key in actual if key not in listed]
        self.assertFalse(missing, f"有 {len(missing)} 处差异没有登记：\n{lines(missing)}")
        self.assertEqual([], [key for key in listed if key not in actual], "登记了但已经没有差异")
        for item in self.listed():
            with self.subTest(file=item["file"], path=item["path"]):
                self.assertEqual(actual[item["file"], item["path"]], (item["platform"], item["android"]), "两边的内容变了要重新核对")

    def test_every_known_difference_says_who_changes_and_why(self):
        items = self.listed()
        self.assertTrue(items, "四份样例与平台不同，差异清单不能是空的")
        for item in items:
            with self.subTest(file=item["file"], path=item["path"]):
                self.assertIn(item.get("fix"), ("platform", "android"), "写明平台改还是安卓改")
                for key in ("rule", "why"):
                    self.assertTrue(str(item.get(key) or "").strip(), f"缺 {key}")


if __name__ == "__main__":
    unittest.main()
