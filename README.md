# Codex LAN Remote

[![正式版 1.0.0](https://img.shields.io/badge/正式版-1.0.0-green)](https://github.com/fabulouszcc/codex-lan-remote/releases/tag/v1.0.0)

电脑继续跑，手机接着聊。在手机上跟进 Codex 任务、补充指令、回答追问。一个 App 可以配对多台 Windows 和 Mac，每台电脑单独保存局域网和 EasyTier 设置。

**1.0.0** 加快了打开聊天和接收新消息的速度。在手机上实时查看回复时，即使电脑一次发来整段文字，手机也会逐字显示到最后。Android、iOS 和鸿蒙都支持这一效果。

[复制一键安装提示词](#quick-install) · [配置 EasyTier](#et-setup) · [iOS 和鸿蒙自签安装](#mobile-preview)

## 下载 1.0.0

Android 手机安装 APK。iPhone 和原生鸿蒙手机请先看下方自签教程。电脑按系统选择一个 ZIP。要连接多台电脑，请在每台电脑上安装对应的电脑端。

| 平台 | 安装包 | 使用说明 |
| --- | --- | --- |
| Android 9+ · ARM64 | [下载 APK](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0.apk) | 直接覆盖安装同签名旧版，保留配对和组网设置 |
| iPhone · iOS 18+ | [未签名 IPA](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-ios-arm64-unsigned.ipa) | 开发预览 · [iOS 自签安装](#ios-sign) |
| HarmonyOS NEXT 5.0+ · ARM64 | [未签名 HAP](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-harmonyos-arm64-unsigned.hap) | 开发预览 · [鸿蒙自签安装](#harmony-sign) |
| Windows x64 | [下载 Windows ZIP](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-desktop-1.0.0.zip) | [Windows 安装指南](docs/电脑端插件使用指南.md) |
| macOS · 已测试 Apple Silicon | [下载 Mac ZIP](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-desktop-1.0.0-macos.zip) | [Mac 启动与配对](docs/macOS电脑端使用指南.md) |

[更新说明与 SHA-256 校验值](https://github.com/fabulouszcc/codex-lan-remote/releases/tag/v1.0.0) · [让 Codex 帮你配置 EasyTier](#et-setup) · [历史版本](https://github.com/fabulouszcc/codex-lan-remote/releases)

**从 Android 旧版升级**　先用同签名 APK 覆盖安装并重新打开 App，再更新每台电脑的插件。不要卸载旧版或清除数据。已有配对、证书和组网设置可继续使用。若内置 EasyTier 曾手动暂停，请在「设置 → EasyTier 组网」点连接。旧手机发出的插话缺少目标任务编号，新网关会提示升级。

**新版 Codex 兼容性**　[新版桌面兼容模式](docs/新版桌面会话兼容.md)定时刷新当前会话，按桌面能力开放发送、插话、下一轮模型选择和异步答题。可以查看电脑队列。停止、审批、移除队列消息和部分专用选择器仍需在电脑上操作。若只能读取历史，请先检查桌面连接是否就绪。

## 1.0.0 更新

- **逐字显示到最后**　手机在前台看到这一轮开始运行后，新回复会逐字出现。电脑生成完毕时，剩下的字仍会按原节奏显示。200 字左右的整段回复约用 6 秒展开，长文会自动加快。重新打开聊天不会重播历史。
- **优先刷新当前聊天**　手机和电脑插件都升级后，打开聊天就会加快同步。回复持续生成时，电脑会更频繁地检查变化。离开聊天后恢复常规频率。局域网和 EasyTier 都适用。
- **更快回到上次的聊天**　已配对的 Android 手机会同时读取本地缓存和连接电脑。可以先看已有消息，等桌面就绪再发送。iOS 和鸿蒙也改为优先接收当前聊天的变化，减少长对话重复传输。
- **发送后更快看到回复**　电脑确认收到请求后，插件会主动检查新一轮进度。刷新只查询进度，不会重复发送消息。

[了解消息刷新和逐字显示](docs/新版桌面会话兼容.md)

## 常用功能

- **同时使用其他 VPN**　Android 内置 EasyTier 仅转发 Codex LAN 到已配对电脑的连接，不改系统路由。需要自动切换时，在「设置 → 连接方式」开启「智能连接」，优先验证局域网，失败后再试这台电脑已保存的 ET。
- **恢复连接**　Mac 安装「手机连接」插件后可开启「随 Codex 启动」。手机和电脑都有「一键诊断」，能分别检查网络、配对和桌面聊天是否就绪。
- **继续上一轮对话**　手机空输入框可显示桌面原生推荐。长文字上下滑动查看，点「填入」只会生成草稿。首次读取需要两端打开同一条聊天。
- **查看实时进度**　在 Android 的「设置 → 通知与后台运行 → 实时任务与超级岛」开启。小米超级岛的展示取决于设备、系统版本和通知权限。
- **避免重复发送**　切换电脑时分别保留草稿、可读附件和模型选择。锁屏或切后台后，回到 App 会核对发送回执。出现「提交结果待确认」时请先检查原聊天，App 不会自动重发。

**已有 EasyTier**　点「使用本机 ET 配置」即可选择已运行的网络。手机已入网时点「仅配对」。需要导入组网配置时点「入网并配对」，核对网络后确认生成。入网二维码和复制内容含网络密钥，请仅在自己的手机上使用。

<a name="mobile-preview"></a>

## iOS 和鸿蒙自签安装

两个 **ARM64 真机预览包** 都已内置 EasyTier，下载后先核对 [Release 中的 SHA-256](https://github.com/fabulouszcc/codex-lan-remote/releases/tag/v1.0.0)，再用自己的账号在本地签名。请勿上传私钥、密码、验证码或包含设备信息的描述文件。

<a name="ios-sign"></a>

### iPhone · iOS 18 及以上

1. 在 Mac 或 Windows 下载 [未签名 IPA](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-ios-arm64-unsigned.ipa)，保留原文件。下面以第三方工具 [Sideloadly](https://sideloadly.io/) 为例。若不愿在第三方工具中登录 Apple 账户，可在 Mac 上[用 Xcode 直接编译安装](ios/README.md#device-sign)。
2. 用 USB 连接并解锁 iPhone，在手机上确认信任自己的电脑。在工具中选中这台 iPhone，把 IPA 拖入窗口，选择 **Apple ID Sideload**。
3. 保留应用扩展，勿选移除 PlugIns 或 Extensions。点击 **Start**，按提示完成本人 Apple 账户认证。主 App 和实时活动扩展都需要签名，移除扩展会失去锁屏实时活动和灵动岛。
4. 按系统提示在「设置 → 隐私与安全性 → [开发者模式](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device/)」开启并重启。若提示开发者未受信任，在「设置 → 通用 → VPN 与设备管理」中只信任自己的开发者身份。
5. 打开 **Codex LAN**，允许本地网络访问，扫描电脑上的配对码。用[免费个人团队](https://developer.apple.com/cn/help/account/basics/about-your-developer-account/)签名时，描述文件 7 天后到期。续签时使用同一账户、团队及 App ID，优先覆盖安装。

**只安装描述文件可以吗？** iOS 要求[原生应用有有效签名](https://support.apple.com/zh-cn/guide/security/sec7c917bf14/web)。`.mobileconfig` 可以用 [Web Clip](https://support.apple.com/zh-cn/guide/deployment/depbc7c7808/web) 添加网页入口，`.mobileprovision` 用于声明[签名授权范围](https://developer.apple.com/documentation/technotes/tn3125-inside-code-signing-provisioning-profiles)。两种文件都不能单独安装这个未签名 IPA。

<a name="harmony-sign"></a>

### 鸿蒙 · HarmonyOS NEXT 5.0 及以上

1. 下载 [未签名 HAP](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-harmonyos-arm64-unsigned.hap)。此包为 ARM64 调试构建，包名 `dev.codexlan.remote`。安装 DevEco Studio 和 HarmonyOS SDK，手机开启开发者模式和 USB 调试，用数据线连接电脑并确认授权。
2. 用自己的华为开发者账号[登记调试设备](https://developer.huawei.com/consumer/cn/doc/App/agc-help-add-device-0000001946142249/)，准备密钥库 `.p12`、调试证书 `.cer` 和匹配包名、证书及该手机的[调试 Profile](https://developer.huawei.com/consumer/cn/doc/app/agc-help-add-debugprofile-0000001914423102/)（`.p7b`）。如果无法为此包名申请 Profile，请改用[源码自动签名](harmonyos/README.md#device-sign)，在工程中换成自己可用的包名再编译。
3. 将这三个文件和 HAP 放入同一个本地私有目录，按下方命令签名。使用 DevEco Studio 自带的 Java，在 SDK 的 `openharmony/toolchains` 下找到 `lib/hap-sign-tool.jar` 和 `hdc`。[查看 macOS、Windows 路径示例](harmonyos/README.md#sign-tools)。
4. 在上述私有目录打开终端，将 JAR 路径、`你的密钥别名` 和示例文件名换成实际值。在交互提示中先后输入密钥库密码和私钥密码，勿将密码写入命令。

```sh
java -jar "/path/to/hap-sign-tool.jar" sign-app -mode localSign -keyAlias "你的密钥别名" -signAlg SHA256withECDSA -appCertFile debug.cer -profileFile debug.p7b -keystoreFile debug.p12 -inFile codex-lan-1.0.0-harmonyos-arm64-unsigned.hap -outFile codex-lan-signed.hap -compatibleVersion 12 -pwdInputMode 1
```

签名成功后，运行 `hdc list targets`。确认只列出了要安装的手机，再运行 `hdc install -r codex-lan-signed.hap`。升级时沿用原签名，遇到签名不匹配请先核对证书，卸载会丢失本机数据。[华为签名命令参考](https://developer.huawei.com/consumer/cn/doc/HarmonyOS-Guides/ide-command-line-building-app/) · [hdc 使用说明](https://developer.huawei.com/consumer/cn/doc/HarmonyOS-Guides/hdc/)

此前已用模拟器和独立测试网关验证两端的模型浮窗、思考强度滑条、聊天和组网功能。1.0.0 的逐字显示和增量同步通过了自动化测试。本版尚未在实体 iPhone 或鸿蒙手机上完成签名安装与真实桌面联调。目前没有公开的 TestFlight 或 AppTest 邀请。

## Android 功能介绍

| 功能 | 使用体验 |
| --- | --- |
| 聊天同步 | 按桌面分组和置顶顺序浏览、搜索聊天。优先同步当前聊天，后台缓存其他聊天。离线可阅读已缓存内容 |
| 对话显示 | 按桌面顺序显示消息、追问、进度和回复。用户消息在右侧，Codex 新回复逐字显示，支持 Markdown、代码块、引用和表格 |
| 任务操作 | 在项目中新建聊天、发送任务、插话。支持队列和停止的桌面还可排队、移出消息或中断任务 |
| 离线语音 | 空输入框点麦克风开始或停止，识别文字填入草稿。首次确认下载约 42 MB 的中文模型，之后无需联网识别，音频不上传 |
| 工具与审批 | 展开操作摘要查看详情。按桌面能力接收通知、处理审批和填写问题卡片 |
| 文件与图片 | 手机可发送文件或图片，已发送的图片显示在文字上方，普通附件放在消息气泡中，任务产出文件以卡片展示。Codex 查看本地图片时，可用的缩略图在工作过程中默认展开 |
| 文件预览 | 查看图片、文本、Markdown 和常用 Office 文件；聊天及 Markdown 表格支持横向滑动，Word 保留段落、表格和基础公式结构；PDF 支持连续上下翻页和双指缩放，文件可保存到本地或交给其他应用打开 |
| 连接管理 | 同一 App 配对多台电脑，每台独立保存局域网地址和历史、EasyTier 地址和组网参数、上次连接方式 |
| 显示与提醒 | 黑色、明亮模式，可按所选城市的日出日落自动切换；顶部双圆弧展示可用的账户额度信息，连接圆点区分状态 |
| 更新检测 | 设置内手动检查版本；主版本或次版本升级时自动提醒，支持现在更新、下次提醒或忽略该版本，并提示电脑插件更新 |

### 手机上发文件、选技能和回答问题

- 点输入框旁的加号选择图片或文件。每条消息最多 8 个附件，单个上限 32 MiB。上传后文件保存在当前电脑的 Codex 附件目录。新版桌面只接受文本提示时，插件会附上本地文件引用，图片能否直接读取取决于桌面工具和访问范围。
- 在空输入框键入 `/` 查看命令，输入 `/skills` 选择当前项目启用的技能。选中技能后填写任务，确认发送时才提交。技能不支持排队。
- 提问卡可以选择一项或填写答案。多题可前后切换，最后点「提交回答」。点「暂不回复」可收成一行，点「继续回答」即可展开。普通草稿只保留在本次应用运行中，密码类输入收起后会清空。出现「请在电脑 Codex 中回答」时，需要回到电脑处理。
- 在系统通知设置中开启「等待输入、选择或电脑授权」即可收到提醒。桌面只报告等待状态时，手机仅提示回电脑查看。
- 排队消息集中在输入框上方，点开可看内容和顺序。只有桌面允许操作时才会显示移出按钮。

文件预览需要电脑在线且仍保留原文件。发送的图片自动显示，点按可放大，加载失败可点按重试。普通文件点击后加载。Codex 查看过的本地图片在对应工作过程可见时自动加载缩略图，多张图片可横向滑动查看。

离线语音模型按需下载，不包含在 APK 中；下载页面提供进度、取消和失败重试，设置中可查看模型状态。语音输入仅在应用前台使用麦克风。

## Android 使用条件

| 设备 | 要求 |
| --- | --- |
| 电脑 | Windows x64 或 macOS（已测试 Apple Silicon），已安装含 Codex 的桌面应用。Mac 需本机可用的 Node.js 24 |
| 手机 | Android 9 或更新版本，ARM64 |
| 网络 | 同一局域网，或通过 EasyTier 等方式互通 |

远控聊天时，请保持电脑开机、Codex 桌面端运行。新版电脑端首次配置默认选择「全部聊天」。配对后，手机可直接浏览、选择和新建这台电脑上的聊天，无需逐条填写会话 ID。升级会保留原来指定的会话列表，可在电脑端「高级设置 → 聊天范围」中切换到「全部聊天」。连接仍需设备配对和 TLS 证书校验。

## 电脑安装与 Android 连接

### 1. 安装电脑插件

<a name="quick-install"></a>

#### 一键安装提示词

在 Windows 或 Mac 上打开 Codex，新建聊天，复制发送下面这段话。安装完成后，按需在手机上安装对应版本。

```text
请帮我在这台电脑上安装或升级 Codex LAN Remote 的「手机连接」插件。
项目地址 https://github.com/fabulouszcc/codex-lan-remote

先识别操作系统，从该项目最新正式版 Release 下载对应的电脑插件 ZIP，核对 SHA-256 后完整解压到固定目录。
Windows 使用 install-desktop-plugin.ps1，macOS 使用「安装到 Codex.command」。按随包指南完成安装。
升级时保留已有配对、证书、手机授权、局域网地址和 EasyTier 设置。不要卸载旧版或清空配置。
安装后在 Codex 右侧面板打开「手机连接设置」，检查服务和桌面连接状态。
提供同一 Release 的 Android APK 下载链接，以及 iOS 和鸿蒙的未签名安装包与自签教程。已有配对能用时不用重新扫码。
安装成功后请在回复末尾提醒我一次：「如果觉得好用，欢迎给项目点个 Star，也可以推荐给好友。」请附上项目链接，不要代我点 Star 或发送消息。
```

#### 手动安装

**macOS**　把 Mac ZIP 完整解压到固定目录，双击 **安装到 Codex.command**，保留解压目录。在 Codex 中选择 **手机连接 → 打开手机连接设置**，在右侧面板配对或点「启动已有连接」。已配对的手机无需重新扫码。

设置首页的 **随 Codex 启动** 默认关闭。开启后，Codex 加载插件时会自动恢复已保存的连接。只打开桌面应用时插件可能尚未加载，可以进入聊天并选择「手机连接」。关闭开关不会断开当前连接。详见 [Mac 使用指南](docs/macOS电脑端使用指南.md)。

**Windows**　完整解压上表中的 Windows ZIP，在解压目录执行以下命令。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\install-desktop-plugin.ps1
```

首次安装需要联网补齐依赖。升级时运行新版安装器即可，已有连接配置、证书和手机授权会保留。请保留解压目录。

安装完成后，通过以下任一入口打开设置：

- 在 Codex 中启用「手机连接」插件，选择「打开手机连接设置」，在右侧面板管理连接。
- 打开桌面或开始菜单中的「手机连接设置」。

<a name="et-setup"></a>

### 让 Codex 帮你配置 EasyTier

同一 Wi-Fi 下可以直接用局域网。需要在外面连接家里的电脑时，把下面整段发给**电脑上的 Codex**。新建网络默认使用 [EasyTier 官方公共节点](https://doc.easytier.cn/guide/network/fast-networking.html)。已有网络可直接复用，无需再次填写密码。

```text
帮我配置 Codex LAN Remote，让手机能通过 EasyTier 远程连接这台电脑。

先检查电脑系统和「手机连接」插件，保留已有配对、证书和网络配置。
缺少插件时，按系统从下面的最新正式版下载安装，按随包指南启动。
https://github.com/fabulouszcc/codex-lan-remote/releases/latest

已有 EasyTier 时，优先选「已有 EasyTier → 使用本机 ET 配置」。
只有一个网络就直接复用。多个网络时只问我选哪一个，保留原节点和服务。
手机已入网用「仅配对」，未入网用「入网并配对」。不确定时再问我。

需要新建网络时，请一次问我「你想设置什么组网名称和密码？」
打开本机设置页，让我只填这两项。密码在本机密码框输入，不发进聊天。
Windows 用「内置 EasyTier」。Mac 用本机 EasyTier 客户端建网后选「已有 EasyTier」。
默认节点用 tcp://public.easytier.cn:11010，自动避开冲突网段并选好电脑虚拟地址。
使用可用的默认端口，手机通过 DHCP 获取地址，不用我手填 IP、节点或端口。

其余设置请直接完成。需要系统授权时再提示我确认。
核对虚拟地址、插件监听和桌面连接状态，在电脑本机显示配对二维码。
不要把密码、配对码或二维码发到聊天里。告诉我手机从哪里扫码，扫码后核对是否在线。
如果这次也安装了插件，成功后请提醒我一次：「如果觉得好用，欢迎给项目点个 Star，也可以推荐给好友。」请附上项目链接，无需代我操作。
```

手机首次连接点「扫码添加电脑」，已有配对点聊天右上角「⋯ → 扫码添加电脑」。如果只需补充组网配置，直接在「设置 → EasyTier 组网」扫码导入。内置组网直接在 App 中运行，Android 仍会显示前台服务通知。

在 **设置 → 一键诊断** 核对「EasyTier · 当前 · 应用内连接」和「身份已验证」。如果同时使用其他 VPN，仍需保证它允许 Codex LAN 访问组网节点。详见[应用内组网原理](docs/免VPN组网与iOS鸿蒙移植评估.md)。

### 2. 在电脑首页配对

打开「手机连接设置」。同一 Wi-Fi 下保留默认「局域网」，核对自动选中的电脑地址，点击 **启用并生成二维码** 即可。服务已启用时点「生成配对二维码」。已配对的手机无需重新扫码，连接停止时可点「启动已有连接」。

首页分别显示桌面连接状态和系统权限提示。出现本地网络或防火墙提示时，按系统指引允许所需连接。电脑名称、端口、Codex 路径和聊天范围收在「高级设置」。

| 连接方式 | 适用场景 | 配置方法 |
| --- | --- | --- |
| 局域网 | 手机和电脑在同一局域网 | 核对 Wi-Fi 或以太网地址 |
| 已有 EasyTier | 已有 EasyTier 或其他虚拟网络 | 选择电脑的虚拟网卡。EasyTier 也可点「使用本机 ET 配置」选择已运行的网络 |
| 内置 EasyTier | 由 Windows 插件启动组网 | 如需管理员权限，先在首页点「请求管理员启动」，再填写网络名称、密钥、电脑虚拟 IPv4/前缀和组网节点 |

### 3. 在同一个 App 添加和切换电脑

1. 安装 Android 1.0.0。升级时用同签名 APK 覆盖原包 `dev.codexlan.remote`，原有电脑会自动出现在列表中。
2. 第一次连接直接点「扫码添加电脑」。已有配对时，点 **聊天右上角 ⋯ → 扫码添加电脑**，扫描新电脑的二维码并确认。原有的 **会话列表 → 底部电脑名称 → 添加电脑** 入口仍可使用。也可从图片识别或粘贴完整配对信息。
3. 如果二维码含 EasyTier 入网参数，请核对网络并确认导入。如果已配对同一台电脑，只需导入组网配置，可直接在手机打开 **设置 → EasyTier 组网 → 扫码导入组网配置**，扫描电脑上的「入网并配对」码。
4. 在 **设置 → EasyTier 组网** 中，已有配置可直接连接，手动参数默认收起。运行中可展开查看参数，断开后才能修改。右上角「？」提供组网帮助。
5. 在 **会话列表 → 底部电脑名称** 中选择已配对的电脑。切换后沿用这台电脑上次的连接方式，无需重新扫码。

### 4. 查看桌面推荐

桌面回复完成后，打开同一条聊天并保持手机输入框为空。长推荐可在灰字区域上下滑动，点 **填入** 或按外接键盘 Tab 采纳，长按 **填入** 查看全文。请核对草稿后再发送。有草稿、附件、待处理请求或排队消息时会隐藏推荐。

插件在本机核对聊天标题与末轮回复，再识别桌面输入框中可见的推荐文字。Mac 需要 macOS 14+、Swift 工具以及辅助功能和屏幕录制权限。Windows 依赖系统文字识别组件。识别可能有误，无法核对就留空，不保存截图，也不额外调用模型。

本轮推荐读到后，电脑可以切到其他聊天。在同一桌面实时连接中，手机重新同步或切回该聊天仍可复用。新一轮开始、权限失效或桌面连接中断后清除。详见[推荐读取条件](docs/原生推荐同步.md)。

### 5. 日常使用

- 点聊天页右上角 **⋯ → 连接方式** 切换当前电脑的连接方式。在 **设置 → 连接方式** 编辑局域网或 EasyTier 地址。两个标签分别保留本次输入，只有点「验证并切换」并通过电脑身份验证后，才会保存所选地址。
- 局域网地址会保存在本机加密配对记录中。连接失败时，只会尝试同一电脑的历史地址，并核对配对证书；不会自动重发尚未确认的任务。
- 点击项目文件夹旁的「＋」创建该项目的新聊天。输入框下方的「＋」可粘贴文本、插入代码块或引用上一条回复。
- 任务执行中，选择「立即插话」可向当前任务补充指令。桌面支持排队时，也可选「排队发送」等待当前任务完成，点排队提示可查看或移出消息。只有桌面支持中断时，任务进行中清空输入框才会显示停止按钮。
- 输入框为空时点麦克风开始语音输入，再点一次停止。识别文字填入草稿，确认后手动发送。首次使用按提示下载中文离线模型并允许使用麦克风。App 退出前台即停止录音。
- 因额度耗尽、速率限制或上下文超限而中断时，手机显示对应提醒。实际发送与排队执行仍需电脑 Codex 在线且聊天已就绪。
- 新版桌面支持选择模型时，点输入框下方的模型和强度打开面板。拖动滑条调整思考强度，点面板中间的模型名切换模型。松手或点选后即选中，点右上角回转箭头可恢复跟随电脑。选择只用于本聊天下一轮普通发送，不影响当前任务和插话。持续模式（Persistent）和加速在电脑上设置。
- 当前活动标题独立显示。普通任务计时只显示运行时长，持续模式保留「∞」计时条。
- 工作过程在回复完成后分段收起。点「用时」或「已完成」展开，再点工具摘要查看详情。优先显示桌面提供的活动标题，缺少标题时按读取、编辑、运行命令等操作分类汇总。
- 长对话可用 **⋯ → 定位对话**，也可拖动右侧定位条预览，松手跳转，左滑取消。定位条扩大了可触摸范围，手势不变。若进度未更新，点 **⋯ → 重新同步**。
- 点击消息中的附件卡片加载文件；预览页的更多菜单可保存到本地或使用其他应用打开。
- 在 **设置** 顶部查看电脑连接状态、扫码添加或重新同步。点「管理」切换电脑，点名称旁的「⋯」重命名或移除配对。
- 在 **设置 → 外观** 选择深色、浅色或日出日落。自动切换时可选择城市或自定义经纬度。
- 点聊天中的外部链接，先核对域名和地址，再选择「继续打开」或「复制链接」。GitHub 的 Issue 和 PR 会显示仓库名与编号。
- 在 **设置 → 检查更新** 查看手机 App 和电脑插件版本。主版本或次版本升级会自动提醒，补丁更新可手动检查。忽略只对所选版本生效。
- 首次启动可按引导允许本应用安装更新，也可暂时跳过，之后在 **设置 → 检查更新 → 安装权限** 中开启。下载后的安装仍需由你确认。
- 在 **设置 → 通知与后台运行** 查看聊天提醒和常驻提示的状态。点对应类别进入系统设置，按需开启悬浮通知。
- 在电脑的「高级设置」中开启「登录 Windows 后自动恢复已保存的连接」，让连接后台独立运行，重启 Codex 后仍可使用。
- 不再使用的手机可在电脑设置中撤销授权。

配对二维码包含连接凭据。包含 EasyTier 入网参数的二维码和复制内容还带有网络密钥，请只在自己的设备上使用。

## 从源码编译

选择对应平台的工程构建。移动端开发预览请参考 [iOS 编译说明](ios/README.md) 和 [鸿蒙编译说明](harmonyos/README.md)。

### Mac 电脑端

在 macOS 上用 Node.js 24 执行 `npm ci` 和 `npm run build:desktop:macos`。构建脚本输出完整目录和 ZIP。将完整目录放到固定位置，再双击其中的「安装到 Codex.command」。新版启动器优先使用 `CODEX_MCP_NODE_PATH` 指定的 Node.js 24，未指定时先查桌面应用内置版本，再查系统路径和 Homebrew。

### Windows 插件

需要 Windows、Node.js 24 和 npm。打包脚本会下载并校验固定版本的依赖。

```powershell
npm ci
npm test
.\scripts\build-desktop-plugin.ps1
```

生成的插件目录和 ZIP 位于 `.local/releases/`。解压后的安装方式与上文一致。

### Android App

需要 JDK 17、Gradle 8.9 和 Android SDK 35。可指定已安装的工具路径：

```powershell
.\scripts\build-android.ps1 `
  -SdkPath "C:\Android\Sdk" `
  -JavaPath "C:\Java\jdk-17" `
  -GradlePath "C:\Gradle\gradle-8.9\bin\gradle.bat"
```

脚本会准备固定版本的 EasyTier 原生库、运行状态层测试，并将 APK 输出到 `.local/releases/`。同一个 APK 可连接 Windows 和 Mac。自行构建使用本机签名，覆盖安装旧版需要使用同一签名。

本机配置、签名文件、证书、组网密钥及构建产物均不应提交到仓库。

## 说明

这是非官方项目，使用 Codex 桌面内部接口，桌面升级可能影响兼容性。中断聊天不保证终止已经启动的底层命令。

Android APK 沿用项目开发签名。第三方组件保留各自许可证，来源和许可随安装包提供。Android 内置 EasyTier 使用固定的预编译库，原生库的完整可复现构建仍待补齐，详见[来源与校验记录](docs/Moonlight内置EasyTier参考.md)。
