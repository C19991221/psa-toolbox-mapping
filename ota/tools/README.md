# tools —— 三个「修复包」的分发目录

这里放的是**由 App 下载并安装的第三方/系统应用修复包**，不参与本仓库构建：

| 目录 | 目标包名 | 谁在用 |
| --- | --- | --- |
| `hicar/hicar_fix.apk` | `com.huawei.hicar.demoapp` | 音乐助手 → 修复Hicar方控（标致） |
| `hicar/citroen/hicar_fix.apk` | `com.huawei.hicar.demoapp` | 音乐助手 → 修复Hicar方控（雪铁龙） |
| `mediaplugin/mediaplugin.apk` | `com.cusc.media` | 音乐助手 → 安装多媒体插件 |
| `carlife/carlife_fix.apk` | `com.baidu.carlifevehicle` | 音乐助手 → 修复Carlife方控 |

## 当前状态

| 目录 | 状态 |
| --- | --- |
| `hicar/` | ✅ `hicar_fix.apk` 8,587,821 B / versionName `11.5 fix3-psa` / md5 `7f279cee7f2eac30998615b6b52c6c82`（我们在车友版 fix2 基础上做的优化版，见 `01_诊断分析/20261129_HiCar车载端APK优化.md`） |
| `carlife/` | ✅ 已补：`carlife_fix.apk` 7,295,261 B / versionName `4.4.4 fix4` / md5 `50a7f977f16c645ddef448c2173d4def`（含「修改 Carlife 分辨率」入口 `com.baidu.carlifevehicle/.SettingsActivity`） |
| `hicar/citroen/` | ⬜ 空：车上没有雪铁龙的修复包，界面入口已隐藏 |
| `mediaplugin/` | ⬜ 空：暂时没有可提取的修复版，界面入口已隐藏 |

`carlife_fix.apk` 是 2026-11-16 从实车（408 / `3VS121`）`adb pull` 出来的**车友已修复版**，不是我们做的。

`hicar_fix.apk` 原本也是同一来源（`11.5 fix2`）。2026-11-29 我们在它基础上重打了 **`11.5 fix3-psa`**：
码率不再被 `/system/etc/hicar.properties` 的 0.5 Mbps 压死、帧率与编码格式可经 `persist.hicar.*` 调、
去掉了每条 DMSDP 数据回调的 fastjson 解析与华为日志双写。原版留在
`05_产物/PSA工具箱/HiCar原版_11.5fix2_车友版.apk` 备查，完整分析见
`01_诊断分析/20261129_HiCar车载端APK优化.md`。

仍需补齐（或恢复界面入口）的是雪铁龙 HiCar 与多媒体插件。

```powershell
adb connect <车机IP>:5555
adb shell pm path com.huawei.hicar.demoapp      # 得到 /data/app/.../base.apk
adb pull /data/app/.../base.apk D:\cusc_build_temp\hicar_fix.apk
adb shell pm path com.baidu.carlifevehicle
adb pull /data/app/.../base.apk D:\cusc_build_temp\carlife_fix.apk
adb shell pm path com.cusc.media
adb pull /data/app/.../base.apk D:\cusc_build_temp\mediaplugin.apk
```

拉到之后按上表放进对应目录，再补三个 `*_md5` 与 `*_version`：

- `*_md5`：`Get-FileHash -Algorithm MD5` 出来的小写十六进制，一行。
- `*_version`：**必须写这个包自己的 `versionName`**（不是本 App 的版本），
  因为 `VersionUtils.isRemoteVersionDiff(context, versionUrl, "com.huawei.hicar.demoapp")`
  比的是**目标包**的 versionName。写错了会导致「每次都提示有新版本」或「永远提示已修复」。

取 versionName：

```powershell
adb shell dumpsys package com.huawei.hicar.demoapp | Select-String versionName
```
