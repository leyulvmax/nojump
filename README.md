# 跳转拦截

![题图](cover/题图-抽象版.jpg)

> LSPosed 模块 · 作用域：系统框架 · Android 12+ · 免费、无广告、无内购

**拦的不只是应用，是具体的那个页面。**

在系统框架层拦下每一次跨应用跳转，问到 Activity 这一级：可以拦掉微信的某个 WebView 页面，同时不影响微信的其他跳转。

---

## 下载

| 版本 | 说明 | 下载 |
|---|---|---|
| **v1.8.4** | 最新版 · 修复清任务跳转漏拦 | [GitHub](https://github.com/leyulvmax/nojump/releases) · [jsDelivr 直链](https://cdn.jsdelivr.net/gh/leyulvmax/nojump@v1.8.4/nojump-1.8.4.apk) |
| v1.8.3 | 界面重做 | [nojump-1.8.3.apk](https://cdn.jsdelivr.net/gh/leyulvmax/nojump@v1.8.3/nojump-1.8.3.apk) |
| v1.8.2 | 修复装包跳转 | [nojump-1.8.2.apk](https://gitee.com/leyulvmax/appjump/raw/master/nojump-1.8.2.apk) |
| v1.8.1 | 规则导入导出 | [nojump-1.8.1.apk](https://gitee.com/leyulvmax/appjump/raw/master/nojump-1.8.1.apk) |
| v1.8.0 | 首版 | [nojump-1.8.0.apk](https://gitee.com/leyulvmax/appjump/raw/master/nojump-1.8.0.apk) |

主仓库在 GitHub（[leyulvmax/nojump](https://github.com/leyulvmax/nojump)），后续版本只在 GitHub 发布；Gitee 仓库归档到 **v1.8.2** 为止，之后不再更新。

安装前请确认已装 LSPosed（Magisk / KernelSU + Zygisk）。装完在 LSPosed 里启用模块、作用域勾选**系统框架**，然后重启手机。之后不需要再打开它。

---

## 它解决什么

手指偏一下屏幕就换了应用，点「查看大图」被送去应用商店，一个链接套一层链接最后不知道走到哪。这些跳转系统从不问你。

本模块在 `system_server` 里、跳转发起的那一刻判断一次，然后弹一张底部卡片：

**「A」想要打开「B」**

卡片上直接标出**目标域名**和**目标 Activity**，你决定放行还是拦下。

---

## 核心：Activity 级拦截

大多数拦截工具只能按应用放行或拦截——放行微信，微信里所有跳转就都放行了。这里一条规则有四个维度：

**谁发起 × 跳到谁 × 什么域名 × 哪个页面**

页面维度的写法：

| 写法 | 含义 |
|---|---|
| `*.WXEntryActivity` | 所有以它结尾的页面 |
| `com.tencent.mm.*` | 这个包下的所有页面 |
| `WebViewUI` | 只写短名，按末段匹配 |
| `*` | 整个应用（默认） |

含义很实际：可以让微信正常跳到小程序、支付、扫一扫，但**拦掉它跳去某个具体落地页**；也可以只放行某个 App 的某一个页面，其余照旧询问。

弹窗里对应两个勾选：

- **只对这个页面生效** —— 这条规则只锁当前 Activity，该应用的其他跳转照旧询问；
- **允许该应用跳转至任何应用** —— 反过来，整个应用放行。

另外还有「以后允许该应用跳转至此应用」「以后禁止该应用跳转至此应用」，都不勾就是只对这一次生效。

---

## 其余特性

- **拦截范围**：不止浏览器链接，App 互拉、商店、分享回跳都拦得住，不依赖无障碍。
- **移除澎湃弹窗**：HyperOS 的「链式启动确认」由本模块接管（`WakePathChecker`），一次跳转只问一遍。
- **规则与名单**：放行名单、黑名单、系统应用例外，支付往返免确认。
- **仅记录模式**：只写日志不改道，先看清真实跳转再决定拦谁。
- **不拖慢系统**：判定 1ms、弹窗首帧 43ms；默认不反序列化 Intent extras。
- **桌面 / 系统不记录**：桌面点图标、系统拉起组件既不拦也不写历史。
- **横竖屏都适配**：横屏弹窗收窄居中、左右两栏，四项勾选一屏放得下。
- **规则可带走**：设置页一键导出成 JSON，换机或分享给别人时导入合并，不覆盖本机已有条目。

---

## 权限

只申请两项，且都有明确用途：

| 权限 | 用途 |
|---|---|
| `QUERY_ALL_PACKAGES` | 判断跳转双方是谁（应用名、图标、包名） |
| `INTERNET` | 打开 App 或点「检查更新」时请求一次 `update.json`（不到 1 KB），不后台上报、不传设备信息 |

无无障碍、不读存储，规则和历史只存在本机 `/data/system/appjump/`。

---

## 更新说明

### v1.8.4

修一个「记录里写着询问过，实际根本没弹框就跳走了」的问题，另外补上三个实用项：

- **修复清任务跳转漏拦**：带 `FLAG_ACTIVITY_CLEAR_TASK` 的启动（菜鸟跳淘宝、支付宝唤起、多数电商落地页都是这么写的）此前被当成「改道会丢语义」直接放行，一次都不问。现在按正常流程询问：确认框跑在自己的任务里，点允许后原样重放，目标应用的任务栈照旧清空。
- **记录按真实结果写**：原来在决策那一刻就先记一条「询问」，后面遇到静默放行的分支也不改，于是记录和实际行为对不上。现在只有确认框真的发出去才记「询问」，其余出口分别记成放行并注明原因（分身用户 / 分屏相邻启动 / 快照失败 / 改道失败）。
- **推荐作用域**：manifest 声明了 `xposedscope`，LSPosed 里启用模块时会自动勾选「系统框架」，新装或换机不必自己去一长串列表里翻。
- **导出日志**：关于页 → 反馈 → 导出日志，一键打包版本信息、机型、模块状态、诊断日志尾 600 行、最近 300 条跳转记录和全部规则，存到 `下载/nojump/` 并拉起分享面板。别人反馈时让他导出这个文件就行，比截图有效得多。

### v1.8.3

界面整体重做，功能逻辑没动，装上去就是另一个观感：

- **整页流光背景**：四团柔光按正弦轨迹缓慢游走、彼此叠加，12 秒一圈，切页面时背景不动。取的是 HyperOS「BgEffect」那一套，不依赖 Compose / RuntimeShader，纯 `View` 自绘 + 预建 `RadialGradient`，30fps、不可见时自停。
- **玻璃卡片**：卡片改成半透明渐变 + 一圈白色高光描边，光从卡片底下透上来；弹层仍是实底，保证表单可读。
- **大标题**：页面标题随滚动在 0→92dp 内淡出并轻微缩小，同时固定顶栏接管，回到顶部自动还原。
- **悬浮底栏**：贴底的实心白条换成悬浮玻璃胶囊，左右 16dp、离手势条 10dp。
- **图标**：盾牌 + 贯穿斜带，颜色改为引用系统莫奈取色（`system_accent1_100` / `600`），跟着壁纸变。Android 12 以下解析不到该资源会回落到默认色。
- **规则分组**：自定义与其他分组默认折叠，展开再收起不会丢高度；导入的规则自动命名「导入规则 1/2/3…」，不再全堆在一个地方，且分组支持改名。
- **确认弹窗重做**：竖屏按内容高度展开/收起（展开 240ms），展开后一屏内能点到全部按钮，不用滚动；横屏改成居中对话框，左右两栏，四项勾选一屏放得下，入退场带 alpha + 缩放。
- 修正：改名分组后组开关失灵（`mergeMirror` 现在会同步 group，需重启 system_server 生效）。

### v1.8.2

- 修复装包跳转经确认放行后，目标应用读不到待安装文件（安装器拿到的 uri 已被回收）

### v1.8.1

- 新增「导出规则 / 导入规则」：设置页 → 规则备份，导出成 JSON 文件，换机或分享给别人时导入
- 导入是合并：同样的匹配（来源 / 目标 / host / 页面）本机已有时保留本机判定，重复导入不会翻倍
- 导出内容只有规则和三份名单，不含开关状态（仅记录、记录 extras 这些是本机偏好）
- 每次打开 App 都自检更新，发现新版直接弹卡片问「立即更新 / 稍后」；点稍后只是关掉这一次，下次打开仍会提醒
- 只有真正离开 App 再回来才算一次打开：关掉跳转确认框、从浏览器或文件选择器返回不重复弹卡片

### v1.8.0

- 新增应用内「检查更新」：关于页点击，或打开 App 时一天自动查一次
- `versionCode` 改为随版本号自动递增（1.8.0 → 10800），修复此前固定 102 导致系统提示「同版本」的问题
- 横屏弹窗重做：宽度封顶 560dp 居中，左右两栏，四项勾选一屏可见

### v1.7.9 及以前

- 横屏弹窗版式（见上）
- 熔断改用「装配完成标记」，不再把正常重启误判成崩溃
- 修复分享文件时目标读不到 `content://`（微信「未获取到内容」、QQ 预览空白）
- 桌面 / 系统进程发起的跳转不再写入历史

---

## 从源码构建

这不是一个 Gradle 工程。为了只替换 `classes.dex`、完全沿用原包的 manifest / 资源 / xposed 元数据，构建链是手写的：

```
build.sh          javac → d8 → 重组 apk（改包名/版本号/图标/权限）→ zipalign → apksigner
patch_manifest.py 直接改二进制 AXML：字符串池替换、加 uses-permission、改 versionCode
patch_icon.py     改 res/r2.xml 的矢量路径与配色
src/              37 个 Java 文件，约 10900 行
libs/xp.jar       Xposed API 桩，仅编译期使用（Apache-2.0，来自 LSPosed）
```

`build.sh` 需要一个**原版 base apk**（`com.lzy.appjump`）来取出 manifest、资源表和 `assets/xposed_init`。该文件不随仓库分发，因为它是上一个发行版的整体容器；换用它自己的发行包也可以，只要能提供同样的资源路径。

```bash
ANDROID_SDK_ROOT=~/Android/Sdk \
BASE_APK=/path/to/base.apk \
bash build.sh
```

发版只需改 `build.sh` 顶部的 `VER_NEW`，`versionCode` 会自动推导成 `主*10000 + 次*100 + 修订`。

### 发版顺序（标签要打在最终提交上）

1. 改代码 → `build.sh` 把 `VER_NEW` 提到新版本 → 打包
2. `update.json` 的 `versionCode` / `versionName` / `note` 同步成新版本
3. 新 APK 与 `src/` 同步进仓库，`git add -A && git commit && git push github main`
4. **确认 GitHub 已经是刚才那次提交**，再建发行版（Releases）：标签填 `v<版本>`、目标分支选 `main`、附件传 `nojump-<版本>.apk`、不勾「预发布」
5. 发行版建好后不要再往里推功能提交 —— 标签是固定的，之后的提交不会进源码包

> 从 v1.8.2 起只发 GitHub，Gitee 仓库停在 1.8.2 不再更新。想给国内用户留一条能连上的更新链路，靠的是下面 `jsDelivr` 那条镜像，不用再手动同步 Gitee。

标签名不能复用（已发布过会提示「该标签已经存在发行版」），删标签会连带删掉发行版和附件。想更明确地控制标签指向，也可以先打标签再建发行版：

```bash
git checkout master && git pull
git tag -a v1.8.2 -m "v1.8.2"
git push github v1.8.2
```

---

## 更新清单

`update.json` 是签名之外的唯一「服务器」——一个静态文件，App 直接 GET 它：

```json
{
  "versionCode": 10804,
  "versionName": "1.8.4",
  "url": "https://github.com/leyulvmax/nojump/releases",
  "urlAlt": "https://cdn.jsdelivr.net/gh/leyulvmax/nojump@v1.8.4/nojump-1.8.4.apk",
  "note": "本次改了什么"
}
```

发新版时把 `versionCode` / `versionName` / `note` 改掉、把 `url` 指向新的发行页，提交并推到 GitHub 即可。

App 端按顺序试这三个地址，谁先回来用谁（国内直连 GitHub 经常不通，所以 GitHub 之后跟了 jsDelivr 和 Gitee 两条备用）：

```
https://raw.githubusercontent.com/leyulvmax/nojump/main/update.json
https://cdn.jsdelivr.net/gh/leyulvmax/nojump@main/update.json
https://gitee.com/leyulvmax/appjump/raw/master/update.json
```

`versionCode` 比当前安装的大才会提示更新。`urlAlt` 是备用下载地址（可以直接给 APK 直链），弹窗里会多出一行「GitHub 打不开？走备用下载页」。

备用直链用 jsDelivr 并**钉在 tag 上**（`@v1.8.4`）而不是 `@main`：jsDelivr 对分支有缓存，换版本后可能还发旧包；tag 是不可变的，指哪打哪。Gitee 那份停在 1.8.2，只当最后一道兜底 —— 它永远不会再报「有新版本」，不会造成误提示。

---

## 许可

MIT，见 [LICENSE](LICENSE)。
