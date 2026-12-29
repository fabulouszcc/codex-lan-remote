# Codex LAN Remote 0.7.0

Android 内置 EasyTier 不再占用系统 VPN。Mac 可以随 Codex 插件加载恢复连接，手机可以接着桌面推荐继续提问。iOS 和鸿蒙首次提供开发预览源码。

<!-- codex-lan-update: {"minDesktopVersion":"0.7.0"} -->

## 下载与升级

请先覆盖安装 Android 版并重新打开，再更新每台电脑的插件。保留原 App 和数据，已有配对、证书和组网设置可以继续使用。旧手机发出的插话缺少目标任务编号，新插件会提示升级。

| 平台 | 下载 | 安装方法 |
| --- | --- | --- |
| Android 9+ · ARM64 | [codex-lan-0.7.0.apk](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-0.7.0.apk) | 与 0.6.0 使用相同的项目开发签名，构建号 61。如曾手动暂停内置 ET，请在「设置 → EasyTier 组网」点连接 |
| Windows x64 | [codex-lan-desktop-0.7.0.zip](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-desktop-0.7.0.zip) | 完整解压到固定目录，运行 `install-desktop-plugin.ps1`，首次安装需联网补齐依赖。[Windows 指南](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/电脑端插件使用指南.md) |
| macOS · 已测试 Apple Silicon | [codex-lan-desktop-0.7.0-macos.zip](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-desktop-0.7.0-macos.zip) | 需要 Node.js 24。完整解压到固定目录，双击「安装到 Codex.command」，保留解压目录。[Mac 指南](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/macOS电脑端使用指南.md) |

## 这次更新了什么

- **应用内组网**　内置 EasyTier 只为已配对电脑转发本应用的连接。其他 VPN 仍需允许 Codex LAN 访问组网节点。可[复制 EasyTier 配置提示词](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/README.md#et-setup)。
- **智能连接和诊断**　按电脑选择是否优先使用局域网，验证失败后再试已保存的 ET。手机和电脑可一键诊断连接。Mac 的「随 Codex 启动」默认关闭，开启后在插件加载时恢复。
- **原生推荐**　首次读取时请在手机和电脑打开同一条已完成的聊天。插件在本机识别可见灰字，无法核对时留空。本轮读取成功后，电脑可以切走。长推荐上下滑动查看，点「填入」后核对再发送。[读取条件和权限](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/原生推荐同步.md)
- **发送与切换电脑**　按电脑保留草稿、可读附件和模型选择。切后台再返回会核对发送回执。结果待确认时请先查看原聊天，应用不会自动重发。
- **实时任务**　在「设置 → 通知与后台运行 → 实时任务与超级岛」开启。小米超级岛的展示取决于设备、系统版本和通知权限。

## iOS 和鸿蒙开发预览

[iOS 18+ 源码与构建](https://github.com/fabulouszcc/codex-lan-remote/tree/v0.7.0/ios) · [HarmonyOS NEXT 5.0+ 源码与构建](https://github.com/fabulouszcc/codex-lan-remote/tree/v0.7.0/harmonyos)

两端已在模拟器上使用独立测试网关验证应用内组网、多电脑切换、聊天、答题卡、模型浮窗及思考强度滑条。真机需要自行签名，本次没有可直接安装的 IPA、签名 HAP 或公开测试邀请。

桌面仅能读取历史时无法发送。停止、审批、队列等操作取决于[桌面能力](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/新版桌面会话兼容.md)。Android 沿用固定的 ARM64 预编译 EasyTier 库，原生库的可复现构建仍待补齐。[来源和校验记录](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/Moonlight内置EasyTier参考.md)

## SHA-256

```text
27483d67d4ca93dbcb728c935062758d21c11d826bbaac057aba20f75f794865  codex-lan-0.7.0.apk
e61fcd2a2185fcfb129db344ac897e204b933ac5c82854a905c52d2e8b1c80b1  codex-lan-desktop-0.7.0.zip
1537ba7657f590adac93ded4ed333a6a4ef8d5994e4c763ca81aab87ddcd73d2  codex-lan-desktop-0.7.0-macos.zip
```
