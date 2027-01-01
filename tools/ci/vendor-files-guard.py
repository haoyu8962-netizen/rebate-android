"""供应商 SDK 文件守卫（TB-APP-AUTH-AND 计划 §2、§6、§7「脚本测试」；D10-3711 / D10-3717）。

SDK 二进制与安全图片放在仓库外（计划 §2.1），仓库里只有 tools/vendor/*.sha256 摘要清单（文件名与摘要，公开元数据）。
.gitignore 挡得住 git add，挡不住 git add -f；本守卫按 git ls-files 实际列出的文件判：

用法：
  python3 -I tools/ci/vendor-files-guard.py
      列 `git ls-files -z --cached --others --exclude-standard`（已跟踪、已暂存、以及没被忽略的新文件，也就是下一次提交可能带进去的），
      命中下面任何一条即失败：
        aar        任何 .aar（不分大小写）；
        jar        任何 .jar，唯一例外是 Gradle 包装器 gradle/wrapper/gradle-wrapper.jar（完整路径精确相等）；
        so         任何 .so 或 .so.<版本>；
        yw_1222    文件名以 yw_1222 开头（百川安全图片，任何扩展名、不分大小写）；
        vendor_dir tools/vendor/ 下除「直接放在 tools/vendor/ 里的 *.sha256 摘要清单」以外的任何文件；
        sdk_path   路径里任何一段是 SDK 制品名加版本（alibc… / osmss3rd… / cpp_shared 后接 -<数字>.<数字>…，即摘要清单里的命名）、
                   SDK 目录名（baichuan-sdk、_vendor-sdk、couli-private）、含「百川」，或位于仓库根的 third_party/。
  python3 -I tools/ci/vendor-files-guard.py --self-test
      证明守卫有牙齿：一份照本仓库现状写的合成清单（含 gradle-wrapper.jar、摘要清单、baichuanSdk 源码、AlibcSdkPort.kt 这类
      看起来像 SDK 的我方源码）必须通过；每加一个违规样本，必须以违规退出且报出预期的那一条规则、预期的路径。

退出码：0 通过；1 检出违规（逐条列出路径与规则）；2 用法错误或工具失败（git 失败、列不出任何文件）。
"""
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]

GRADLE_WRAPPER_JAR = 'gradle/wrapper/gradle-wrapper.jar'
VENDOR_DIR = 'tools/vendor/'
# 摘要清单里 SDK 制品的命名：<制品名>-<版本>（例 alibclogin-5.0.2.6.aar、osmss3rd-core-android-0.0.1.aar、cpp_shared-0.0.3.aar）
SDK_ARTIFACT = re.compile(r'^(?:alibc[a-z_]*|osmss3rd[a-z_-]*|libosmss3rd[a-z_-]*|cpp_shared)-\d+(?:\.\d+)+', re.I)
SDK_DIR_NAMES = {'baichuan-sdk', '_vendor-sdk', 'couli-private'}
SO = re.compile(r'\.so(?:\.\d+)*$', re.I)


def violations(paths):
    """返回 [(路径, 规则, 说明)]，按路径、规则排序；空 = 通过。"""
    out = []
    for path in paths:
        parts = path.split('/')
        name = parts[-1]
        lower = name.lower()
        if lower.endswith('.aar'):
            out.append((path, 'aar', 'SDK 的 aar 不进仓库（放仓库外的 SDK 目录，计划 §2.1）'))
        if lower.endswith('.jar') and path != GRADLE_WRAPPER_JAR:
            out.append((path, 'jar', 'jar 不进仓库（唯一例外是 ' + GRADLE_WRAPPER_JAR + '）'))
        if SO.search(name):
            out.append((path, 'so', '原生库 .so 不进仓库'))
        if lower.startswith('yw_1222'):
            out.append((path, 'yw_1222', '百川安全图片不进仓库'))
        if path.startswith(VENDOR_DIR):
            rest = path[len(VENDOR_DIR):]
            if '/' in rest or not rest.endswith('.sha256'):
                out.append((path, 'vendor_dir', 'tools/vendor/ 下只许放 *.sha256 摘要清单'))
        if parts[0] == 'third_party' or any(
            SDK_ARTIFACT.match(part) or part.lower() in SDK_DIR_NAMES or '百川' in part for part in parts
        ):
            out.append((path, 'sdk_path', '路径像是 SDK 原件或 SDK 目录（摘要清单以外的 SDK 文件不进仓库）'))
    return sorted(out)


def listed_files():
    try:
        result = subprocess.run(
            ['git', '-C', str(ROOT), 'ls-files', '-z', '--cached', '--others', '--exclude-standard'],
            capture_output=True,
        )
    except OSError as error:
        print(f'vendor-files-guard: 工具失败：运行 git 失败（{error}）', file=sys.stderr)
        sys.exit(2)
    if result.returncode != 0:
        detail = result.stderr.decode('utf-8', 'replace').strip()
        print(f'vendor-files-guard: 工具失败：git ls-files 退出码 {result.returncode}：{detail}', file=sys.stderr)
        sys.exit(2)
    paths = sorted({p for p in result.stdout.decode('utf-8', 'surrogateescape').split('\0') if p})
    if not paths:
        print('vendor-files-guard: 工具失败：git ls-files 没有列出任何文件，无法判定', file=sys.stderr)
        sys.exit(2)
    return paths


# 照本仓库现状写的合成清单：都必须通过（防守卫误伤我方源码，也防放行面比现在大）
SELF_TEST_BASE = [
    GRADLE_WRAPPER_JAR,
    '.gitignore',
    'tools/vendor/baichuan-android-5.0.2.6.sha256',
    'app/src/baichuanSdk/AndroidManifest.xml',
    'app/src/baichuanSdk/kotlin/.gitkeep',
    'app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan/AlibcSdkPort.kt',
    'app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan/BaichuanAuthActivity.kt',
    'app/src/baichuanStub/kotlin/com/couli/app/trade/baichuan/VariantBaichuan.kt',
    'app/src/main/res/mipmap-xxhdpi/ic_launcher.png',
    'core/tradejump/src/main/kotlin/com/couli/core/tradejump/SdkBaichuanAdapter.kt',
    'build-logic/convention/src/main/kotlin/com/couli/buildlogic/VendorSdk.kt',
    'tools/ci/lint-fixtures/sdk-init-only-in-privacy-gate-baichuan-port-allowed/'
    'app/src/baichuanSdk/kotlin/com/couli/app/trade/baichuan/AlibcSdkPort.kt',
    'docs/third_party_notices.md',
]

# (样本路径, 预期规则)：每条单独加进合成清单，必须以违规退出、恰好报出这些规则
SELF_TEST_SAMPLES = [
    ('app/libs/alibclogin-5.0.2.6.aar', {'aar', 'sdk_path'}),
    ('app/libs/renamed.AAR', {'aar'}),
    ('app/libs/classes.jar', {'jar'}),
    ('gradle/wrapper/gradle-wrapper2.jar', {'jar'}),
    ('vendor/gradle/wrapper/gradle-wrapper.jar', {'jar'}),
    ('app/src/main/jniLibs/arm64-v8a/libosmss3rd-0.0.4.so', {'so', 'sdk_path'}),
    ('app/src/main/jniLibs/arm64-v8a/libfoo.so.1', {'so'}),
    ('app/src/main/res/drawable/yw_1222_baichuan.jpg', {'yw_1222'}),
    ('app/src/main/res/drawable/YW_1222_BAICHUAN.PNG', {'yw_1222'}),
    ('tools/vendor/alibclogin-classes.txt', {'vendor_dir'}),
    ('tools/vendor/sub/other.sha256', {'vendor_dir'}),
    ('app/libs/osmss3rd-core-android-0.0.1/AndroidManifest.xml', {'sdk_path'}),
    ('app/libs/cpp_shared-0.0.3/R.txt', {'sdk_path'}),
    ('docs/baichuan-sdk/android/5.0.2.6/README.txt', {'sdk_path'}),
    ('third_party/alibc/notes.txt', {'sdk_path'}),
    ('docs/百川电商SDKandroid旗舰版-5026.zip', {'sdk_path'}),
]


def self_test():
    base = violations(SELF_TEST_BASE)
    if base:
        print(f'vendor-files-guard --self-test：失败，照现状写的合成清单不应有违规：{base}', file=sys.stderr)
        return 1
    print(f'  合成清单（{len(SELF_TEST_BASE)} 个文件，含 gradle-wrapper.jar、摘要清单、baichuanSdk 源码）通过（预期）')
    for sample, rules in SELF_TEST_SAMPLES:
        got = violations(SELF_TEST_BASE + [sample])
        if not got:
            print(f'vendor-files-guard --self-test：失败，{sample} 没有被拦，守卫没有牙齿', file=sys.stderr)
            return 1
        if {p for p, _, _ in got} != {sample} or {r for _, r, _ in got} != rules:
            print(f'vendor-files-guard --self-test：失败，{sample} 应只报 {sorted(rules)}，实际 {got}', file=sys.stderr)
            return 1
        print(f'  {sample} 被拦（{"、".join(sorted(rules))}，预期）')
    print(f'vendor-files-guard --self-test：通过（{len(SELF_TEST_SAMPLES)} 个违规样本全部被拦）')
    return 0


def main(argv):
    if argv == ['--self-test']:
        return self_test()
    if argv:
        print('vendor-files-guard: 用法错误：只认 --self-test 或不带参数', file=sys.stderr)
        return 2
    paths = listed_files()
    found = violations(paths)
    if found:
        for path, rule, reason in found:
            print(f'{path}: [{rule}] {reason}')
        print(f'vendor-files-guard：失败，{len(found)} 处（共列出 {len(paths)} 个文件）', file=sys.stderr)
        return 1
    print(f'vendor-files-guard：通过（git ls-files 列出 {len(paths)} 个文件，没有 SDK 原件、安全图片、.so，tools/vendor 只有摘要清单）')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
