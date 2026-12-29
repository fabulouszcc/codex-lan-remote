# Codex LAN Remote 0.7.0

Android 内置 EasyTier 不再占用系统 VPN。Mac 可以随 Codex 插件加载恢复连接，手机可以接着桌面推荐继续提问。iOS 和鸿蒙提供可自行签名的 ARM64 真机预览包。

<!-- codex-lan-update: {"minDesktopVersion":"0.7.0"} -->

## 下载与升级

Android 用户请先覆盖安装并重新打开 App，再更新每台电脑的插件。保留原 App 和数据，已有配对、证书和组网设置可以继续使用。旧手机发出的插话缺少目标任务编号，新插件会提示升级。

| 平台 | 下载 | 安装方法 |
| --- | --- | --- |
| Android 9+ · ARM64 | [codex-lan-0.7.0.apk](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-0.7.0.apk) | 与 0.6.0 使用相同的项目开发签名，构建号 61。如曾手动暂停内置 ET，请在「设置 → EasyTier 组网」点连接 |
| iPhone · iOS 18+ | [codex-lan-0.7.0-ios-arm64-unsigned.ipa](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-0.7.0-ios-arm64-unsigned.ipa) | 未签名真机预览包。自签时保留实时活动扩展。[iOS 自签教程](https://github.com/fabulouszcc/codex-lan-remote/blob/main/README.md#ios-sign) |
| HarmonyOS NEXT 5.0+ · ARM64 | [codex-lan-0.7.0-harmonyos-arm64-unsigned.hap](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-0.7.0-harmonyos-arm64-unsigned.hap) | 未签名调试包。需匹配包名和设备的调试 Profile。[鸿蒙自签教程](https://github.com/fabulouszcc/codex-lan-remote/blob/main/README.md#harmony-sign) |
| Windows x64 | [codex-lan-desktop-0.7.0.zip](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-desktop-0.7.0.zip) | 完整解压到固定目录，运行 `install-desktop-plugin.ps1`，首次安装需联网补齐依赖。[Windows 指南](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/电脑端插件使用指南.md) |
| macOS · 已测试 Apple Silicon | [codex-lan-desktop-0.7.0-macos.zip](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.7.0/codex-lan-desktop-0.7.0-macos.zip) | 需要 Node.js 24。完整解压到固定目录，双击「安装到 Codex.command」，保留解压目录。[Mac 指南](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/macOS电脑端使用指南.md) |

## 这次更新了什么

- **应用内组网**　内置 EasyTier 只为已配对电脑转发本应用的连接。其他 VPN 仍需允许 Codex LAN 访问组网节点。可[复制 EasyTier 配置提示词](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/README.md#et-setup)。
- **智能连接和诊断**　按电脑选择是否优先使用局域网，验证失败后再试已保存的 ET。手机和电脑可一键诊断连接。Mac 的「随 Codex 启动」默认关闭，开启后在插件加载时恢复。
- **原生推荐**　首次读取时请在手机和电脑打开同一条已完成的聊天。插件在本机识别可见灰字，无法核对时留空。本轮读取成功后，电脑可以切走。长推荐上下滑动查看，点「填入」后核对再发送。[读取条件和权限](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/原生推荐同步.md)
- **发送与切换电脑**　按电脑保留草稿、可读附件和模型选择。切后台再返回会核对发送回执。结果待确认时请先查看原聊天，应用不会自动重发。
- **实时任务**　在「设置 → 通知与后台运行 → 实时任务与超级岛」开启。小米超级岛的展示取决于设备、系统版本和通知权限。

## iOS 和鸿蒙真机预览

两个包均为 **0.7.0（构建号 2）**，内置 [EasyTier 2.7.0](https://github.com/EasyTier/EasyTier/tree/v2.7.0)。请先在本地使用自己的开发者身份签名，再安装。未提供 TestFlight 或 AppTest 邀请。

- **iPhone**　主程序和实时活动扩展需要同一开发团队分别签名。只安装描述文件无法运行未签名 IPA。[Xcode 源码安装](https://github.com/fabulouszcc/codex-lan-remote/blob/main/ios/README.md#device-sign)
- **鸿蒙**　包名为 `dev.codexlan.remote`。没有匹配的调试 Profile 时，可[修改源码包名并自动签名](https://github.com/fabulouszcc/codex-lan-remote/blob/main/harmonyos/README.md#device-sign)。

签名结构已在临时副本上检查。两端的应用内组网、聊天、模型浮窗和思考强度滑条已用模拟器和独立网关测试。尚未用真实开发者账号在真机上安装或联调。

桌面仅能读取历史时无法发送。停止、审批、队列等操作取决于[桌面能力](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/新版桌面会话兼容.md)。Android 沿用固定的 ARM64 预编译 EasyTier 库，原生库的可复现构建仍待补齐。[来源和校验记录](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.7.0/docs/Moonlight内置EasyTier参考.md)

## SHA-256

下载后可用以下 SHA-256 核对文件完整性。

```text
27483d67d4ca93dbcb728c935062758d21c11d826bbaac057aba20f75f794865  codex-lan-0.7.0.apk
e61fcd2a2185fcfb129db344ac897e204b933ac5c82854a905c52d2e8b1c80b1  codex-lan-desktop-0.7.0.zip
1537ba7657f590adac93ded4ed333a6a4ef8d5994e4c763ca81aab87ddcd73d2  codex-lan-desktop-0.7.0-macos.zip
2a857012d2b73308bd26e63dae1546be90efd31c4ebded0d32f1d8dcde42c337  codex-lan-0.7.0-ios-arm64-unsigned.ipa
c61038640b74b1a228d9aa3e3283203d3d0c9442efa806288a3e5f151c4ec790  codex-lan-0.7.0-harmonyos-arm64-unsigned.hap
```
