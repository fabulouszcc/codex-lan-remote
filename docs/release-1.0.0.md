# Codex LAN Remote 1.0.0

**电脑继续跑，手机接着聊。** 这次重点改进了打开聊天、收到回复和阅读长文的体验。手机在前台跟进任务时，即使桌面一次发来完整回复，文字也会逐字出现，直到最后一个字。

<!-- codex-lan-update: {"minDesktopVersion":"1.0.0"} -->

[复制电脑端一键安装提示词](https://github.com/fabulouszcc/codex-lan-remote/blob/v1.0.0/README.md#quick-install) · [配置 EasyTier](https://github.com/fabulouszcc/codex-lan-remote/blob/v1.0.0/README.md#et-setup) · [查看完整使用指南](https://github.com/fabulouszcc/codex-lan-remote/blob/v1.0.0/README.md)

## 下载安装

| 平台 | 安装包 | 安装方法 |
| --- | --- | --- |
| Android 9+ · ARM64 | [下载 APK](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0.apk) | 沿用原项目签名，直接覆盖安装 |
| Windows x64 | [下载 Windows ZIP](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-desktop-1.0.0.zip) | 完整解压并运行 `install-desktop-plugin.ps1` |
| macOS · 已测试 Apple Silicon | [下载 Mac ZIP](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-desktop-1.0.0-macos.zip) | 完整解压并双击「安装到 Codex.command」 |
| iPhone · iOS 18+ | [未签名 IPA](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-ios-arm64-unsigned.ipa) | 开发预览 · [iOS 自签教程](https://github.com/fabulouszcc/codex-lan-remote/blob/v1.0.0/README.md#ios-sign) |
| HarmonyOS NEXT 5.0+ | [未签名 HAP](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-harmonyos-arm64-unsigned.hap) | 开发预览 · [鸿蒙自签教程](https://github.com/fabulouszcc/codex-lan-remote/blob/v1.0.0/README.md#harmony-sign) |

**从旧版升级**　Android 用户先覆盖安装并重新打开 App，再更新每台电脑上的插件。请勿卸载或清除应用数据。原有配对、局域网地址和 EasyTier 配置可继续使用。想用前台加速，请将手机和电脑插件都更新至 1.0.0。

## 这次更新了什么

- **整段回复也逐字显示**　手机看到当前轮次正在运行后，正文会从首字开始淡入。电脑生成完成后，手机从当前文字继续显示，约 200 字的整段回复用时约 6 秒。长文会均匀加速，打开历史、切换聊天或重连时直接显示已有内容。
- **优先更新正在看的聊天**　局域网和 EasyTier 都支持。电脑优先刷新手机当前打开的聊天，同一聊天有多台手机查看时共用读取结果。离开聊天后恢复常规刷新。
- **减少等待**　已配对的 Android 手机会同时读取本地缓存和连接电脑。iOS 和鸿蒙按变化更新会话，减少长对话的重复传输。电脑收到发送回执后会主动核对新一轮进度，不会自动重发消息。

手机先显示缓存时，需等桌面连接就绪后才能发送。停止、审批和排队等操作取决于桌面当前可用的功能。[查看兼容性和刷新说明](https://github.com/fabulouszcc/codex-lan-remote/blob/v1.0.0/docs/新版桌面会话兼容.md)

## iOS 和鸿蒙真机预览

两个未签名包均为 **1.0.0（构建号 3）**，面向 ARM64 真机，内置 [EasyTier 2.7.0](https://github.com/EasyTier/EasyTier/tree/v2.7.0)。需要先在本地自行签名。iPhone 需同时签署主程序和实时活动扩展。鸿蒙提供调试构建，需匹配设备、包名和证书的调试 Profile。两端已通过构建和自动化测试，本版尚未在实体 iPhone 或鸿蒙手机上签名安装验证。

Android 沿用固定的 ARM64 预编译 EasyTier 库。[组件来源和校验记录](https://github.com/fabulouszcc/codex-lan-remote/blob/v1.0.0/docs/Moonlight内置EasyTier参考.md)

如果觉得好用，欢迎给[项目](https://github.com/fabulouszcc/codex-lan-remote)点个 Star，也可以推荐给好友。

## SHA-256

下载后可用以下 SHA-256 核对文件完整性。

```text
6976ca6a4b8b3a642d3761d9a5ed655d9321d1731b5d5e18773217e81d42cd4d  codex-lan-1.0.0.apk
abc73c14105caf28a43f2e91c378c0ca2d38d488f70d02235e5395b6622d4c34  codex-lan-desktop-1.0.0.zip
06ef74da99fc4331ff221b746835a8d85e2962639b185dc23e6b585868eb7882  codex-lan-desktop-1.0.0-macos.zip
72412f1dfdf4dbb1078ad372bca4a3dd0f7f7462168b96e3aa14bf6a8ea0cd6a  codex-lan-1.0.0-ios-arm64-unsigned.ipa
af3709b22eeb648a74f967db605a1e94eee890350cf7041945fc2f26756460ec  codex-lan-1.0.0-harmonyos-arm64-unsigned.hap
```
