# 收藏夹本地联调

覆盖 APP-16 / AC-S1-139。两名临时会员在独立测试库中登录，安卓设备通过本机回环地址调用平台 API。只在 `androidTest` 里给测试会话提供收藏夹路由。不会修改正式入口、应用环境配置或契约。

## 环境

- 使用专用的 Android 模拟器，先安装同一次构建的 Debug 和 androidTest 两个 APK。脚本会启动测试进程，优先使用空白模拟器。调试面板的假登录服务保持关闭，无需手机号或账号。
- 在 Linux 或 WSL 使用本机的 Git、Bash、OpenSSL、Node 24.15、pnpm 10.33.1、Docker 和 adb。准备好平台同版本的 pnpm 缓存以及两个本地镜像 `pgvector/pgvector:0.8.6-pg18-trixie`、`redis:7.4.11-alpine`。脚本使用离线安装，镜像缺失会退出。
- 推荐关闭模拟器外网。只使用 `adb reverse` 连接本机的 18631 和 18632 两个设备端口，已有映射不会被覆盖。Windows 上运行模拟器时，在 WSL 中将 `ADB` 设为同一套 Android SDK 的 `adb.exe` 路径。

## 运行

在 Android 工程根目录执行。将示例中的 `emulator-5554` 换成专用模拟器编号。

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5554 install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
work=$(mktemp -d)
git -C ../rebate-platform archive --format=tar -o "$work/platform.tar" eee3fc4a9652b283b0f928d82b5fc9f323e5d05b
bash tools/tests/favorites/run-local.sh "$work/platform.tar" emulator-5554
```

使用交付包时，直接安装包内的两个 APK，在脚本目录下执行最后一条命令并将脚本路径改成 `./run-local.sh`。归档必须从可信的平台仓库导出。平台版本与此用例一起固定。升级时同时核对短信、商品详情、收藏及删除测试工具的接口。

脚本在临时目录展开归档，启动只绑定本机的临时 PostgreSQL 和 Redis。平台测试工具按用例建库，走正式的请求校验、设备注册、登录、商品详情、收藏读写和幂等处理。验证码来自平台的内存测试发件箱，演示商品来自平台 DemoUnionAdapter。账号凭据留在测试进程中，每个会员单独使用临时路由待办文件。执行结束会移除本轮创建的端口映射、容器和临时目录。脚本不会清除应用数据，也不会删除自行导出的归档。

## 通过条件与范围

成功时可见 `API search to detail OK`、15 个 `Android fixture check ... OK`、请求计数和最终通过提示。设备端和平台端必须同时通过。普通全量设备测试未传 `couliFavoritesLocal=1` 时会跳过这个专用用例。

- 游客点收藏先去登录，登录后连续恢复只写入一次。详情取消收藏后重新读取为未收藏。
- 仅在测试库将容量调成三件，验证超限被拒绝。模拟一件商品下架，真实收藏夹页面只展示失效汇总。点击清除后返回不删，再次确认仅删失效项。点击管理、全选、确认删除同步更新详情状态。
- 联调脚本从搜索接口获取演示商品，把 `item_ref` 交给详情接口后清除详情缓存。设备再按商品键查询，验证缺少 `item_ref` 时仍能从已登记的引用读取商品。详情请求总数包含脚本的准备请求和设备的 7 次查询。
- 由平台测试工具构造 21 条历史收藏，检查两页顺序、跨页选择、相同幂等键重放以及第二名会员的数据隔离。重复执行注销所用的收藏清理函数，验证另一会员不受影响。这一步只覆盖清理函数，未发起完整注销。
- 登录后的详情控制器、分页和重放由设备测试驱动。清除、取消确认、批量删除由 Compose 页面点击驱动。整个流程不依赖远程 staging 或生产会员、真实短信和外部联盟。

热销榜预览独立于本测试。仅在 Debug 或 Staging 构建中选 TEST 环境，进入 Debug panel，打开 Fake login server，选择 Hot rank preview 的场景，再点 Open HotRankList。切回 Off、关闭假服务或结束进程会清除预览选择。
