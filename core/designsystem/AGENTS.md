# AGENTS.md（core/designsystem）

改这里或任何页面的系统控件（底栏、顶栏、弹窗、半屏、开关、输入框等）前，先读规划仓库的界面规则（总则是同目录的 `README.md`）。工作树里也能用：

```bash
common=$(git rev-parse --path-format=absolute --git-common-dir)
git -C "${COULI_DIR:-$common/../../couli}" show origin/main:design/ui-rules/android.md
```

- 设计稿管信息、顺序、文案和品牌色；系统控件的外形、尺寸、安全区按 Material 3，不照搬稿上的画法，也不跟 iOS 比像素。
- 底栏 `TabBar` 外面不套胶囊、投影、描边或固定高度，调用处也一样。`TabBarPlatformShapeTest` 比对组件本身，`TabShell` 里外加的修饰和单独的投影要靠评审与真机看。
