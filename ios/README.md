# Codex LAN · iPhone 开发预览

从同一局域网、已接入的 EasyTier 网络，或编译了 ET 核心的 App 连接电脑插件。SwiftUI 客户端面向 iOS 18 及以上的 iPhone。

**已有 IPA**　[下载 1.0.0 未签名真机包](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-ios-arm64-unsigned.ipa)，按[自签安装教程](../README.md#ios-sign)操作。IPA 包含内置 EasyTier 和锁屏实时活动扩展，不能在模拟器中运行。

<a name="device-sign"></a>

## 在 Mac 上用 Xcode 签名安装

这条路径从源码编译，Apple 账户只在 Xcode 中登录。

1. 在 Mac 上下载[项目源码](https://github.com/fabulouszcc/codex-lan-remote/archive/refs/tags/v1.0.0.zip)并解压。需要内置 EasyTier 时先按下方[编译步骤](#编译)生成 `iphoneos` 目标的库。只用局域网或手机已有网络时可以跳过。
2. 在 Xcode 的 Settings → Accounts 中添加自己的 Apple 账户。打开 `ios/CodexLAN.xcodeproj`，选择 **CodexLAN** 方案。
3. 在左侧选中项目，分别点开 **CodexLAN** 和 **CodexActivity** 两个 target 的 Signing & Capabilities。都开启 **Automatically manage signing**，选择同一个 Team。个人免费账户选择 Personal Team。
4. 将主程序标识改成自己唯一可用的 Bundle ID，例如 `com.example.yourname.codexlan`，扩展使用同一标识加 `.activity`。请把示例中的域名和用户名换成自己的值。如果扩展签名失败，先检查两个标识和 Team。
5. 连接并解锁 iPhone，确认信任 Mac。在 Xcode 中选择这台手机，按提示[开启开发者模式](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device/)并重启。回到 Xcode 点击 Run。若设备要求信任开发者，请只确认自己的开发者身份。

免费团队的[预置描述文件有效期为 7 天](https://developer.apple.com/cn/help/account/basics/about-your-developer-account/)。续签时保持两个标识和团队不变，重新运行工程。更换团队或主程序标识可能导致系统将其视为另一款应用，原钥匙串中的配对信息也可能不可用。

## 开始使用

1. 在电脑端生成配对二维码，手机上点「添加电脑」，扫码或粘贴配对信息。首次访问时允许本地网络。
2. 核对连接地址和证书指纹。若二维码附带 ET 参数，且当前包支持内置 ET，可选择导入组网。已入网时直接配对即可。
3. 从列表底部切换电脑。在齿轮菜单查看连接方式、剩余额度、外观、任务提醒和实时活动。每台电脑各自保存地址和已确认的 ET 设置。
4. 按项目展开、搜索和选择聊天。网关开放新建权限时，右上角可以基于已有聊天的工作目录创建聊天。仅能读取历史时保持只读。
5. 发送失败或超时时先点「核对回执」，在原聊天确认结果后再决定是否清除未知回执。应用不会自动重发。「忘记电脑」移除本机配对和草稿，电脑端授权可另行撤销。

## 聊天与操作

- 聊天有三轮及以上时，拖动右侧刻度预览，松手定位，左滑取消。也可从「定位对话」按问题或回复搜索。
- 输入 `/` 查看当前可用的快捷命令。支持 `/model`、`/skills`、`/new`、`/queue`、`/compact`、`/search`、`/status`、`/usage`、`/settings`、`/sync` 和 `/help`。语音输入沿用 iPhone 系统键盘听写。
- 点输入框右下角的模型，左右滑动调节思考强度，点浮窗中间的模型名切换模型。选择后点外部即可收起。新版桌面中，右上角重置会恢复跟随电脑，调整只用于下一次新任务，插话和排队不带模型参数。电脑支持时长按 ∞ 启用 Persistent，轻点退出。旧版插件支持时闪电按钮可在标准和快速之间切换，右上角重置只恢复默认强度。
- 空草稿时显示当前轮次的原生推荐，长内容可上下滑动，滚动条隐藏。点「填入」写入草稿，发送需另行确认。没有推荐时留空。
- 「＋」可插入代码块、引用上条回复、选照片、文件或电脑上的技能。附件先在本机预览，发送时上传。每条最多 8 个附件，单个上限 32 MiB，总计上限 64 MiB。HEIC 等未被网关接受的照片会转为 JPEG。
- 支持 Markdown 标题、列表、引用、表格、链接和可复制的代码块。外链只允许用户确认后打开 HTTP 或 HTTPS 地址。图片默认直接显示，点按可系统预览。文件读取只使用网关为当前聊天签发的引用。工具记录使用桌面提供的摘要并可展开查看输入输出。
- 运行中可按电脑能力插话、排队、撤回本机可管理的队列项和停止任务。普通选择题默认选中第一项，私密问题和自由输入留空。收起后再展开会保留非私密回答，私密内容会清空。只有点击「提交回答」才会发送，每题提交一个答案。仅在电脑可处理的请求会提示返回电脑。审批显示命令、目录或文件变更，允许执行前再次确认。
- 锁屏和灵动岛使用独立 WidgetKit 实时活动扩展。提醒和实时活动默认关闭。开启后仅显示当前聊天的通用状态，切入后台最多额外完成一次状态读取。系统暂停应用后不保证实时更新，过期状态显示「待同步」。没有接入 APNs 常驻推送。

## 编译

用 Xcode 16 或更新版本打开 [CodexLAN.xcodeproj](CodexLAN.xcodeproj)，选择 CodexLAN 方案。真机需给 CodexLAN 和 CodexActivity 设置同一开发团队和可签名的 Bundle ID，扩展标识以主 App 标识加 `.activity` 结尾。可从仓库根目录编译无签名模拟器包。

```sh
xcodebuild -project ios/CodexLAN.xcodeproj -scheme CodexLAN \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath ios/.local/DerivedData CODE_SIGNING_ALLOWED=NO build
```

若要加入内置 ET，在安装对应 ARM64 Rust 目标和 Xcode 后，将环境变量 `ETROOT` 指向本机 EasyTier v2.7.0 源码，按目标运行构建脚本，再编译应用。

```sh
bash scripts/build-mobile-et.sh iphonesimulator
bash scripts/build-mobile-et.sh iphoneos
```

脚本在本地生成静态库与目标对应的 xcconfig。未编译该目标 ET 核心时仍可局域网直连或通过系统已有网络连接。内置 ET 使用进程内的端口转发连接选中网关，不创建 VPN 接口。

### 打包未签名真机 IPA

维护者可在包含 `v1.0.0` 标签的 Git 仓库中运行下列命令。使用 [EasyTier v2.7.0 源码](https://github.com/EasyTier/EasyTier/tree/v2.7.0)，将 `ETROOT` 设为解压后的绝对路径。发布构建请使用不含空格的源码、Cargo 缓存和输出路径。

```sh
ET_RELEASE=1 CARGO_PROFILE_RELEASE_LTO=false CARGO_PROFILE_RELEASE_CODEGEN_UNITS=16 \
  CARGO_PROFILE_RELEASE_OPT_LEVEL=1 bash scripts/build-mobile-et.sh iphoneos
bash scripts/package-unsigned-ios.sh 1.0.0
```

[打包脚本](../scripts/package-unsigned-ios.sh)从版本标签提取客户端，使用本地构建的 ARM64 库，核对主程序和扩展，再将 IPA 写到 `.local/releases/v1.0.0/`。只给自己的手机安装时，直接运行 Xcode 工程即可。

## 数据与测试

- 配对令牌、ET 配置和未确认操作编号保存在本机钥匙串。聊天、草稿、待发送附件及答案只在内存中维护。系统预览使用文件保护的临时副本，关闭预览时清理。
- 只接受 HTTPS IPv4 地址，固定二维码中整张叶证书的 SHA-256，核对有效期并仅以该证书作为本次 X.509 信任锚，拒绝 HTTP 重定向。桌面自签证书可同时服务多个 IP，证书轮换后需重新配对。
- 在安装 Swift 6、Node.js 的 macOS 15 以上开发机运行 `ios/Tests/check.sh`，校验工程、解析 Swift 并把客户端协议层连到[临时网关](../scripts/test-mobile-gateway.mjs)。覆盖错误证书、无效配对、只读历史、推荐、模型、技能、额度、附件上传与读取、答题校验和回执。ET 边界用例仅解析合成二维码并校验生成的配置，覆盖自动与固定地址、跨子网和地址冲突、错误节点、字符串转义和免 VPN 参数，不实际加入网络。
- iOS 模拟器流程只使用项目回环服务。相机、局域网授权、真实电脑、移动网络切换、锁屏提醒及签名需另做设备验证。

## 隔离的模拟器测试

独立 CodexLANSmoke 方案每轮生成新的 App 标识和专用钥匙串。先在仓库根目录启动临时网关并保留进程。

```sh
node scripts/test-mobile-gateway.mjs --serve
```

在另一终端传入专用 iPhone 模拟器 UUID 和上一步输出的 `pairFile` 路径。不要使用真实配对信息。

```sh
ios/Tests/smoke.sh '<iPhone 模拟器 UUID>' '<pairFile 路径>'
```

用例从空白配对页进入，检查项目折叠、只读聊天、推荐滚动、模型浮窗与二级列表、滑动调节强度、Persistent 和旧版快速模式、模拟发送与回执、重启恢复和前后台切换，再验证答题收放、审批、图文与工具、排队与停止、额度及新建会话。结果与截图位于 `ios/.local/smoke-*/Smoke.xcresult`。测试后在网关终端按 Ctrl+C 清理临时凭据。重测时重新启动网关生成新文件。

### 隔离的内置 ET 测试

需要 Apple Silicon、ARM64 模拟器用的 ET 核心，以及同一版本 ET 的本地测试节点。先设置 `ETROOT` 并运行 `bash scripts/mobile-tests/build-peer.sh`。启动一份全新的 `--serve` 临时网关，将它输出的配对文件写成相对于仓库根目录的路径。保持网关与下方节点分别在两个终端运行。

```sh
node scripts/mobile-tests/peer.mjs '.local/codex-lan-mobile-test-<本轮编号>/pair.local.json'
```

节点就绪后在另一终端运行测试。这里使用临时网关配对文件的绝对路径。用例额外读取同目录的 `et.local.json`，只允许测试网的本机节点和本轮证书指纹。

```sh
ios/Tests/smoke.sh '<iPhone 模拟器 UUID>' '<pairFile 绝对路径>' --et
```

用例导入独立组网，检查配对后能获取聊天目录，重启后再打开同一测试聊天核对推荐。结束后先退出测试节点，再退出临时网关。
