# Codex LAN Remote 0.6.0

同一个 Android App 现在可以连接 Windows 和 Mac。在聊天右上角点「⋯ → 切换电脑」，即可回到另一台电脑的聊天列表。每台电脑分别保存配对信息、局域网地址和 EasyTier 设置。

<!-- codex-lan-update: {"minDesktopVersion":"0.6.0"} -->

## 下载与升级

请在手机上安装 APK，并为每台电脑下载对应系统的 ZIP。

| 平台 | 下载 | 安装方法 |
| --- | --- | --- |
| Android 9+ · ARM64 | [codex-lan-0.6.0.apk](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.6.0/codex-lan-0.6.0.apk) | 覆盖安装同签名旧版，首次打开会迁移已有配对和组网设置。请勿先卸载或清除数据 |
| Windows x64 | [codex-lan-desktop-0.6.0.zip](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.6.0/codex-lan-desktop-0.6.0.zip) | 完整解压并运行 `install-desktop-plugin.ps1`，保留解压目录。首次安装需联网补齐依赖 |
| macOS · 已测试 Apple Silicon | [codex-lan-desktop-0.6.0-macos.zip](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v0.6.0/codex-lan-desktop-0.6.0-macos.zip) | 需要 Node.js 24。完整解压，建议从 Codex 运行「打开手机连接设置.command」并保持前台进程 |

[Windows 安装指南](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.6.0/docs/电脑端插件使用指南.md) · [Mac 启动与配对](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.6.0/docs/macOS电脑端使用指南.md) · [复制 EasyTier 配置提示词](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.6.0/README.md#et-setup)

## 主要变化

- **新版桌面兼容**　分别检查历史读取和桌面连接状态。按当前桌面支持的操作发送、插话、查看队列，或为下一轮选择模型与思考强度。
- **多电脑切换**　点「⋯ → 扫码添加电脑」即可添加另一台电脑。切换时恢复该电脑上次的连接方式，连接失败时只尝试这台电脑的已验证地址。
- **配对与组网**　电脑首页显示连接状态和权限提示。选择「使用本机 ET 配置」可复用已有网络。已入网的手机用「仅配对」，新手机用「入网并配对」。已有配对也能单独扫码补充组网设置。
- **对话与图片**　按桌面顺序显示追问、操作摘要和回复。已发送的图片直接展示，工具查看过的本地图片可显示缩略图。优化长对话定位、外链确认和 GitHub Issue 链接。
- **手机答题**　支持选项、文字输入和多题切换。点「暂不回复」收成一行，之后可继续作答。Mac 可匹配到前台原生单题卡时优先用原卡提交，无法匹配时仍会转发，桌面可能显示为工具消息。

## 使用提示

- 同一 Wi-Fi 下可直接用局域网。Windows 支持内置 EasyTier，Mac 使用本机已有的组网服务。配对二维码可能包含网络密钥，请只在自己的设备上使用。
- 新版 Codex 的部分操作仍需在电脑处理，包括停止、审批和移出队列。历史可读时也要确认桌面已就绪才能发送。详见[兼容说明](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.6.0/docs/新版桌面会话兼容.md)。
- Android 使用与 0.5.0 相同的开发签名，构建号为 51。内置 EasyTier 沿用固定的 ARM64 预编译库，原生库的完整可复现构建仍待补齐。见[来源及校验记录](https://github.com/fabulouszcc/codex-lan-remote/blob/v0.6.0/docs/Moonlight内置EasyTier参考.md)。

## SHA-256

下载后可用以下 SHA-256 核对文件完整性。

```text
75b69e19b4b33d1da442212deb8c72c3529f5b0d6a23086ecd7450980a231643  codex-lan-0.6.0.apk
0eec9ae36a35ab9cc8c93c9adea328ca1bb2b2c3b4b061dcd3d15465c203120a  codex-lan-desktop-0.6.0.zip
d3abea55bcebe336c24f4652981336d77f1067e379b73e96a9e77829842becf1  codex-lan-desktop-0.6.0-macos.zip
```
