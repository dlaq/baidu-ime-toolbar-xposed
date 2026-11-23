# 百度输入法工具栏同行「英」快捷切换模块 (`baidu-ime-toolbar-xposed`)

一个轻量级 Xposed / NPatch 模块（包名：`app.moli.baidutoolbar`，目标应用：`com.baidu.input`），在百度输入法原生工具栏**同一行**无缝增加一个独立 **`英`** 快捷切换按钮，实现 **`英` / `笔` / `拼`** 三输入法一键直达切换。

## 核心特性

- **零额外占高（工具栏同行融合）**：直接 Hook 百度输入法工具栏底层绘制（`AbsCandHandler.b2`）与触摸事件（`CandHandler.I4`），将 **`英`** 按钮直接绘制在百度原有的 `du / 表情 / 笔 / 拼 / 夜间模式 / 收起` 同一行中，圆形尺寸、垂直居中、颜色风格与百度原生按钮保持一致，支持直板屏与折叠屏内外屏自适应。
- **不覆盖原自定义切换按钮**：Hook `KeyMapSwitcher.o(InputType)` 拦截百度自动替换槽位的行为，并同步 `KeyMapSwitcher.l(0x11)` 槽位状态。点击 **`英`** 切换英文时，**你预设的两个百度原生按钮（如 `笔划` 和 `全拼`）保持原样且不被覆盖**，点击 `笔` 直接切笔划，点击 `拼` 直接切全拼，点击 `英` 直接切英文。
- **候选栏自动避让**：Hook `AbsCandHandler.F1` 并检查 `ICandStatus.C()`，打字弹出候选词时按钮自动隐藏，完全不遮挡候选词。
- **深浅皮肤自适应**：自动读取百度当前渲染文字色（`CandRender.e()`）与系统/导航栏明暗状态，无缝适配深色与浅色皮肤；英文激活时文字高亮为百度蓝 `#377EF7`。
- **长按切换布局**：短按 **`英`** 一键切换英文（遵循已选的英文 26 键/9 键）；**长按 `英`** 在 **英文 26 键 ↔ 英文 9 键** 之间切换。

## 实测兼容环境

- 目标输入法：**百度输入法 `com.baidu.input` v13.2.22.37**（`versionCode=1123`）
- 实测机型：OPPO Find N5（`PKH110`，Android 16 / SDK 36，外屏与折叠内屏均验证通过）
- 运行方式：支持 **NPatch 集成模式**（无 Root / 重启永久生效）或 LSPosed 框架加载

## 目录结构

```text
.
├── AndroidManifest.xml                                 # 模块清单与 Xposed 元数据
├── assets/xposed_init                                  # Xposed 入口类声明
├── res/values/arrays.xml                               # 默认作用域 (com.baidu.input)
├── src/app/moli/baidutoolbar/MainHook.java             # 核心 Hook 与同行绘制/触摸逻辑
├── stubs/de/robv/android/xposed/                       # 仅编译期使用的 Xposed API Stub（不打入 DEX）
├── prebuilt/baidu-ime-toolbar-xposed.apk               # 预编译好的独立模块 APK（约 21KB）
└── build.sh                                            # 纯命令行编译脚本（javac + d8 + aapt2 + apksigner）
```

## 使用方式

### 方式一：NPatch 集成模式注入（推荐，免 Root 永久生效）

1. 在手机上安装 **NPatch**（`top.nkbe.npatch`）和模块包 [`prebuilt/baidu-ime-toolbar-xposed.apk`](prebuilt/baidu-ime-toolbar-xposed.apk)。
2. 打开 NPatch → 选择官方版百度输入法（`com.baidu.input` v13.2.22.37）。
3. 补丁模式选择 **集成模式（Embed / Integrated）**，勾选嵌入本模块 **`百度输入法快捷栏`**。
4. 关键参数：
   - **签名绕过等级**：选择 **Level 4 (`Seccomp`)**（绕过百度 Sofire 原生校验，避免启动 5 秒后闪退）
   - **隐藏库（`--hidelibs`）**：勾选开启
5. 生成修补包后，卸载原版百度输入法并安装生成的 APK 即可（生成的集成包可直接发给其他同型号手机单独安装，目标手机无需 Root 也无需安装 NPatch）。

也可以使用手机端 NPatch 命令行一键注入：

```bash
CLASSPATH=$(pm path top.nkbe.npatch | cut -d: -f2) \
app_process / top.nkbe.npatch.patch.NPatch \
  --embed /sdcard/baidu-ime-toolbar-xposed.apk \
  --sigbypasslv 4 --hidelibs --npatch-keystore --force \
  -o /sdcard/Download \
  /sdcard/baidu-input-13.2.22.37-official.apk
```

### 方式二：LSPosed / Root Xposed 环境

直接安装 `prebuilt/baidu-ime-toolbar-xposed.apk`，在 LSPosed 中启用模块并勾选作用域 `百度输入法 (com.baidu.input)`，强行停止百度输入法后重新调起键盘即可生效。

## 从源码编译

需要 JDK 17 与 Android SDK（API 35 / Build-Tools 35.0.0）：

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_SDK_ROOT=/path/to/android-sdk
./build.sh
# 默认产物输出至 dist/baidu-ime-toolbar-xposed.apk（可通过 OUT_APK=... 自定义输出路径）
```

> **说明**：`build.sh` 仅将 `src/` 编译后的类打包进 `classes.dex`，`stubs/` 下的 Xposed API 存根仅参与 `javac` 编译期检查，不会打入最终 APK。
