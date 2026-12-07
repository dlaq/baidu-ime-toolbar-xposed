# 百度输入法工具栏同行「英」/「顺」快捷模块 & 独立查笔顺 APP (`baidu-ime-toolbar-xposed`)

包含两个配合使用的离线组件：

1. **`app.moli.baidutoolbar`（Xposed / NPatch 模块）**：
   - 在百度输入法 `com.baidu.input` v13.2.22.37 原生工具栏**同一行**无缝增加 **`英`** 快捷切换按钮与 **`顺`** 笔顺快查按钮（空间足够时自动显示，零常驻占高）。
   - 支持拼音/手写/语音等非笔画模式下上屏 1~4 个汉字时，在键盘上方**临时浮现**离线五笔画序列提示条（约 6 秒自动隐藏，不影响宿主应用排版）。
2. **`stroke-lookup-app/`（独立「查笔顺」Android APP，`app.moli.strokelookup`）**：
   - **免 Root / 免 NPatch**，可直接安装在任意同型号或不同型号安卓手机上。
   - 支持直接输汉字、拼音反查（如 `dou`）、五笔画前缀反查（如 `325`）、系统划词菜单 **`查笔顺`（`ACTION_PROCESS_TEXT`）**、快捷磁贴、逐笔矢量动画播放、9 键跟练、易错字提示与收藏历史。

## 核心特性（输入法模块）

- **零额外常驻占高（工具栏同行融合）**：直接 Hook 百度输入法工具栏底层绘制（`AbsCandHandler.b2`）与触摸事件（`CandHandler.I4`），基于 `AbsCandHandler.q1` 真实图标坐标与 `FixedSwitchLayout` 锚定，支持直板屏与折叠屏内外屏自适应。
- **不覆盖原自定义切换按钮**：Hook `KeyMapSwitcher.o(InputType)` 并同步 `KeyMapSwitcher.l(0x11)`。点击 **`英`** 切英文时，原有的 `笔划`、`全拼` 快捷按钮保持原样且不被覆盖；长按 **`英`** 在英文 26 键 ↔ 9 键间切换。
- **离线笔顺反查浮条**：
  - 内置 8,133 个常用单字国标五笔画码表与拼音（`StrokeData.java` 内存解压，无需外部存储权限）。
  - 非笔画模式上屏 1~4 字时自动浮现临时笔顺条，点击 **`详`** 可直接调起独立 `查笔顺` APP 弹窗观看逐笔动画。
  - 短按工具栏 **`顺`** 可查询选中字 / 光标前汉字 / 剪贴板汉字（长按 **`顺`** 可开关自动上屏提示）。
- **候选栏自动避让 & 深浅皮肤自适应**：自动匹配深浅主题，英文激活 / 浮条开启时对应按钮高亮为百度蓝 `#377EF7`。

## 实测兼容环境

- 目标输入法：**百度输入法 `com.baidu.input` v13.2.22.37**（`versionCode=1123`）
- 机型参考：OPPO Find N5（`PKH110`，Android 16 / SDK 36，折叠屏内外屏）
- 独立 `查笔顺` APP：Android 8.0+（API 26 ~ 35），无需 Root 或 NPatch

## 目录结构

```text
.
├── AndroidManifest.xml                                 # 模块清单与 Xposed 元数据
├── assets/xposed_init                                  # Xposed 入口类声明
├── res/values/arrays.xml                               # 默认作用域 (com.baidu.input)
├── src/app/moli/baidutoolbar/                          # Xposed 模块源码 (MainHook, StrokeData, StrokeDict, StrokeHintOverlay)
├── stubs/de/robv/android/xposed/                       # 仅编译期使用的 Xposed API Stub（不打入 DEX）
├── prebuilt/baidu-ime-toolbar-xposed.apk               # 预编译模块 APK
├── build.sh                                            # 模块 CLI 编译脚本
├── tools/gen_stroke_table.py                           # 离线码表 & 矢量动画数据生成脚本
├── THIRD_PARTY_LICENSES.md                             # 第三方数据许可说明
└── stroke-lookup-app/                                  # 独立「查笔顺」Android APP 源码、assets 与 build.sh
    ├── AndroidManifest.xml
    ├── build.sh
    ├── prebuilt/stroke-lookup-app.apk
    ├── assets/
    ├── res/
    └── src/app/moli/strokelookup/
```

## 从源码编译

需要 JDK 17 与 Android SDK（API 35 / Build-Tools 35.0.0）：

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK_ROOT=/path/to/android-sdk

# 编译输入法 Xposed 模块
./build.sh

# 编译独立查笔顺 APP
cd stroke-lookup-app && ./build.sh
```
