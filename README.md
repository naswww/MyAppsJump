# 我的应用跳板（JumpApp）· 独立项目 v1.10.0

> 发布整理稿 · **暂不发布**。本目录只含源码与 APK，不含任何私钥、内网地址、个人路径。
> 签名密钥与 adb 私钥由使用者首次构建/首次运行时本地生成。
>
> **许可协议：与 TVMouse 相同，GNU General Public License v3.0（GPL-3.0）**。
> 可自由使用、修改、分发；衍生作品须以同一协议开源。全文见目录内 `LICENSE`。

## 1. 它是什么

一个**无界面、不驻留**的 Android 小工具。被拉起后立刻把**聚好看里的「我的应用」页**顶到前台，然后 `finish()`；
页面落地后再做两段后台清理（影视进程、鼠标 App 控制面），最后回收自身进程。

> **术语澄清**：本文所有「我的应用」都指**聚好看 App（`com.jamdeo.tv.vod`）内置的「我的应用」页面**，
> 不是独立桌面 App，也不是系统应用列表。跳板只是 `startActivity` 到聚好看的该页面，
> 页面本身由聚好看渲染，卸载跳板后聚好看的「我的应用」照常可用。

- 包名：`com.tv.home.jump`
- 版本：**v1.10.0 / versionCode 13**
- 目标页：`com.jamdeo.tv.vod/com.ju.main.apppage.AppPageActivity`
  - 起来后会拉起 `com.jamdeo.tv.vod/.loader.a.ActivityN1NRNTSLS1` 承载内容，前台显示这个类名是正常现象。
- 不申请 root、不申请无障碍、不申请通知读取。仅用本机 adb（127.0.0.1:5555）的 shell 权限。

## 2. 与 TVMouse 的相互作用（重点）

两者是**完全独立**的两个 App，互不依赖、可单独安装卸载。**推荐配合 TVMouse 使用**：
TVMouse 负责接收遥控器长按事件并发起跳转，跳板负责落地到聚好看「我的应用」页并清理后台。
单独安装跳板也能用（点图标即跳），但没有「长按切换键一键直达」的入口。协作链路如下：

```
[遥控器] 长按切换键 ≥1s
        │
        ▼
[ TVMouse native 守护进程 ]  fork+exec  am start -n com.tv.home.jump/.JumpActivity
        │                     （长按阈值 1000ms，冷却 1500ms，短按仍是鼠标/遥控切换）
        ▼
[ JumpActivity ]  jump() 先跳转，立刻 finish（Theme.NoDisplay 要求）
        │
        ├─ +300ms   第一段清理：检测影视后台 → 有则 force-stop×2 + drop_caches；
        │            无条件 am kill com.tv.remotemouse.v2
        └─ +3500ms  第二段清理：仍停留「我的应用」时广谱 am kill 所有 u0_a 三方进程 + drop_caches
```

**关键边界（必须理解）**

| 项 | TVMouse 侧 | 跳板侧 |
| --- | --- | --- |
| 长按目标 | `-j <组件>` 指定；默认 `com.tv.home.jump/.JumpActivity` | 被动接收 `am start` |
| 自选应用 | 设置页取消勾选「固定进入我的应用」→ 选任意桌面应用；此时 `longjump.comp` 改为目标组件，长按**不再经过跳板** | 不会被调用 |
| 清理动作 | native daemon 用 `pkill -x tvmouse` 才会终止；`am kill` **只清 App 控制面，不碰 daemon** | 只 `am kill` 鼠标 App 进程，切换键/长按继续可用 |
| 开机自启 | BootReceiver 拉起 daemon（可能被系统禁用 → App 内自恢复） | BootReceiver 收 LOCKED_BOOT_COMPLETED，排 3s / 25s 两次跳转，boot_id 去重 |
| 悬浮窗权限 | 不需要 | 必须 `SYSTEM_ALERT_WINDOW=allow`，否则 `startActivity` 被静默丢弃 |

**为什么长按跳板比主页直接启动慢**：主页直接 `am start` 到「我的应用」约 0.4s；v1.9.0 及以前跳板在 `onCreate` 里同步清理 1.5~3.2s，全算在等待里。v1.10.0 把清理移到页面落地后，实测 `am start → 页面出现` **620/643ms**，含 1s 长按约 1.6s。

### 配合遥控鼠标的完整用法（海信 VIDAA 折中方案）

海信 VIDAA 系统**不允许替换默认桌面**。推荐组合：保留聚好看桌面 + TVMouse + 跳板，用长按代替第三方桌面：

1. **硬件前提**：电视 USB 口常插一只 **2.4G 无线鼠标接收器**（任意常见型号）。否则 TVMouse 能启动但看不到光标。
2. **风险点**：此方案依赖 **adb 长期开启**（USB 调试常开），只在自家可信局域网使用。
3. **安装**：装 TVMouse（发布版）和跳板两个 App。
4. **自启**：小聚助手 → 系统管理 → 启动管理，把「遥控鼠标」和「我的应用跳板」都设为允许自启动。
5. **日常使用**：在聚好看里正常看电视；要找应用时**长按切换键 1 秒** → 跳板把**聚好看的「我的应用」页**顶到前台，等同于一键回应用列表。

职责划分：TVMouse 管按键与 daemon，跳板管跳转与清理，聚好看管页面渲染，2.4G 接收器只管鼠标模式下的光标可见。
链路：`小聚助手自启 → TVMouse daemon → 长按切换键 1s → 跳板 → 聚好看我的应用页`。

## 3. 测试环境版本号（实机读取）

| 项 | 值 |
| --- | --- |
| 品牌 / 机型 | Hisense / VIDAA_TV（设备代号 NOVA72691） |
| 系统版本 | Android **9**，API **28** |
| 构建描述 | `V1KR-user 9 PPR2.180905.006.A1 04.02.60.03 release-keys` |
| 完整 fingerprint | `Hisense/VIDAA_TV/NOVA72691:9/PPR2.180905.006.A1/04.02.60.03:user/release-keys` |
| 海信软版本 | `ro.build.hisense.softversion = V0000.00.01A` |
| Launcher 版本 | `ro.his.tv.launcher_version = V6LITE` |
| FTE / LinkTV | `ro.tv.fte.version = 1.14` / `ro.product.linktv_version = 0.5` |
| **聚好看版本** | `versionName = 2026.9.0.20.6890000.0`，`versionCode = 1500711284`（另有残留旧版记录 `2023.7.5.21.356000.0` / `1500360598`，非当前启用） |
| 屏幕 | 1920×1080 @ 320dpi |

以上为**测试基线**，非适配承诺。其它机型/系统版本需重新验证三个前提（见下）。

## 4. 三个必须满足的前提

1. 组件 `enabled`（查 `dumpsys package com.tv.home.jump` 的 `disabledComponents`）。
2. 包非 `stopped`：重装/强停后必须手动打开一次。
3. `SYSTEM_ALERT_WINDOW` appop = `allow`：`appops set com.tv.home.jump SYSTEM_ALERT_WINDOW allow`。

本机 `pm enable ...` 报 `SecurityException: Shell cannot change component state`，需在小聚助手「启动管理」里打开，或在系统设置中允许自启动。

## 5. 目录结构

```
README.md                     本说明
AndroidManifest.xml           清单（vc13 / v1.10.0）
build.ps1                     构建脚本（相对路径 + 环境变量，无硬编码个人路径）
src/                          6 个源码文件（com.tv.home.jump 包）
assets/adbkey.pub              示例公钥（不含私钥；私钥首次构建本地生成）
LICENSE                       GPL-3.0
jumpapp-v1.10.0.apk           已构建产物（SHA256 见 SHA256SUMS.txt）
SHA256SUMS.txt
```

## 6. 构建与部署

构建脚本用相对路径 + `TV_TOOLCHAIN` 环境变量覆盖，不再写死任何个人目录。详见 `build.ps1` 头部注释。
首次构建需在 `assets/` 放一把本地 adb 私钥 `adbkey`（PKCS#8 PEM，2048-bit RSA），公钥由 `adbkey_pub.py` 生成。
**不要把私钥放进发布包、源码包或仓库。**

部署（把 `<电视IP>` 换成实际地址）：

```bash
adb connect <电视IP>:5555
adb install -r jumpapp-v1.10.0.apk
adb shell appops set com.tv.home.jump SYSTEM_ALERT_WINDOW allow
adb shell am start -n com.tv.home.jump/.JumpActivity   # 清 stopped 状态
```

然后在电视上：小聚助手 → 系统管理 → 启动管理 → 允许「我的应用跳板」自启动。
若配合 TVMouse 使用，同一页面把「遥控鼠标」也设为自启，并确保 USB 口插着 2.4G 无线鼠标接收器。

卸载：`adb uninstall com.tv.home.jump`，聚好看行为完全恢复，无残留。

## 7. 已知限制

- 开机广播在本机对第三方延迟投递；用 `LOCKED_BOOT_COMPLETED` 抢早，仍可能约 30s 后才落到「我的应用」。
- 兜底跳转（25s）会检测前台，用户已打开别的应用时跳过，不打扰。
- 落地后 3.5s 的广谱清理会 `am kill` 所有 u0_a 三方进程，可能造成落地后短暂卡顿；这是 v1.9.0 既有行为。
- 清理异常一律静默，绝不影响跳转主链路。
