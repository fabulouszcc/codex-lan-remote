# Codex LAN Remote 免 VPN 组网与移动端移植评估

## 0.7.0 进展

Android 从 0.6.1-preview.4 起已移除系统 VPN 方案，改用 EasyTier 内置的固定目标 TCP 转发。[iOS](../ios/README.md) 和[原生鸿蒙](../harmonyos/README.md) 也能从源码集成内置 ET。两端均在模拟器里用独立节点和本机测试网关验证了应用内组网、配对、历史、推荐、模拟发送和重启恢复。真机签名、扫码、真实桌面联调及后台表现仍需验证。

后文保留初期选型、PR 对比和工期估算，当前构建步骤和验证范围以各客户端 README 为准。

| 用户实际需求 | 推荐选择 | 对系统网络的影响 |
| --- | --- | --- |
| 同一 Wi-Fi 下使用 | 局域网直连 | 不启动 ET，不占 VPN |
| 手机已经通过其他 ET 客户端入网 | 使用已有网络 | Codex LAN 不创建 VPN，已有客户端可能仍占用系统 VPN |
| 手机正在使用另一个 VPN，想同时远控电脑 | 内置 EasyTier 应用内连接 | ET 运行在应用内，只为指定网关建立连接，仍受系统与其他 VPN 的底层连通性限制 |
| 需要手机其他应用也访问 ET 网段 | 使用独立 ET 客户端 | 由该客户端提供系统路由，Codex LAN 可使用已有网络 |

## 一、Android 免 VPN 方案

### Android 0.6.1-preview.4 的实现

- 内置 ET 使用 `no_tun`、`use_smoltcp` 和 `[[port_forward]]`。每个本机回环端口只对应一个电脑网关，无通用 SOCKS 入口。应用发起请求时核对电脑指纹、目标地址、虚拟节点路由，再通过原 HTTPS 协议验证桌面证书和配对。局域网仍可独立直连。
- 使用原签名覆盖安装，沿用按电脑保存的配对和网络参数。同网且没有独立组网配置的电脑在验证通过后可引用原配置。诊断和后台探测不会为未知网关重启 ET。手动添加、修改或移除目标时，当前 JNI 库需刷新本应用内的 ET 实例，可能短暂重连。
- 不注册 Android VPN 服务，不创建 TUN 或增加系统路由。回环端口本身不能隔离其他本机进程，因此网关仍要求配对凭据。第三方 VPN 的联网策略仍可能影响 ET 底层连接。
- 真机已验证沿用配对分别访问 Mac 和 Windows 的 ET 网关。下表中的第三方 VPN 共存、移动数据切换等仍需单独验证。

### 原方案评估（0.6.1-preview.3）

[Issue #2](https://github.com/fabulouszcc/codex-lan-remote/issues/2) 记录了两个 VPN 相互挤占的问题。[PR #12](https://github.com/fabulouszcc/codex-lan-remote/pull/12) 给出了实现。[Android 官方说明](https://developer.android.com/develop/connectivity/vpn)指出同一用户或工作配置同时只能激活一个 VPN 服务。把系统 VPN 限制到单个应用仍会占用这一个位置。

### 数据怎么走

1. 开启 EasyTier 的 `no_tun`，让 `smoltcp` 在应用内处理虚拟网络，无需为此创建系统网卡。使用原有网络名、密码、节点和地址策略。[EasyTier 无 TUN 说明](https://doc.easytier.cn/guide/network/no-root.html)和[配置参考](https://doc.easytier.cn/guide/network/configurations.html)。
2. 原型可走 PR 的本机 SOCKS5。Codex LAN 仅把当前已选 ET 电脑的 HTTPS 连接交给它，电脑端仍接收原有网关请求。局域网直连、应用检查更新和语音模型下载按原路线走。无需引入新的公网业务服务器，ET 发现及中转仍沿用原组网。
3. 在 ET 通道内部继续做端到端 TLS。保持扫码绑定的整张叶证书 SHA-256 指纹、证书有效期、配对授权和操作编号。切换电脑时关闭旧连接，核对电脑身份后才更新地址。网关地址不能因代理而改写成回环地址。
4. 原型应将「当前电脑、当前 ET 实例、目标虚拟 IP、端口和所选网络」放在一次请求内核对。切网、重配或退出后，旧回调不能更新新电脑。ET 故障时给出重试选项，不自动开启系统 VPN。

### PR 能用到什么程度

截至本次核对，GitHub 将 [PR #12](https://github.com/fabulouszcc/codex-lan-remote/pull/12/files) 标为开放、有冲突。作者的[实测说明](https://github.com/fabulouszcc/codex-lan-remote/blob/d64a9a48c0583a241fad992c41de7860ce5121c3/docs/EasyTier%E5%85%8DVPN%E5%85%BC%E5%AE%B9%E6%A8%A1%E5%BC%8F.md)记录了 Android 16 ARM64 和实际跨节点访问。本次小米测试使用当前正式打包的预览版，没有安装 PR。

- 在工作区执行只读的 `git apply --check`，AndroidManifest.xml、EasyTierVpnService.java、MainActivity.java、PairingCoordinator.java 和 MobileStateTest.java 五处无法直接套用。应保留新版按电脑暂停、扫码失败回收、智能选路和回执逻辑，逐处移植。
- [RemoteApi.java](../android/app/src/main/java/dev/codexlan/remote/RemoteApi.java) 有三个 HTTPS 建连入口。必须统一处理普通接口、文件下载和附件上传，验证诊断、回执、会话轮询与新建聊天均使用同一套连接决策。只移植旧版两处改动会遗漏上传。
- **不占 VPN 和仅本应用可用是两个验收条件。** PR 的随机回环端口没有提供完整的应用隔离。[Android 安全建议](https://developer.android.com/privacy-and-security/security-tips)指出本机端口可被其他应用访问。正式版应优先验证进程内连接。短期如保留 SOCKS，需要代理端本身能做每实例认证、限制目标和可靠清理。仅在 Java 调用方判断子网无法保证其他应用用不了这个端口。
- [EasyTier 上游 C 接口](https://github.com/EasyTier/EasyTier/blob/main/easytier-contrib/easytier-ffi/src/lib.rs#L298-L307)已有应用内会话和 TCP 读写入口。本次核查 preview.3 的两份 Android ARM64 动态库，均未导出 `data_plane_*`。这条路线需要选择并固定上游版本、重编库、适配移动端桥接及 TLS 流。现有库可以优先验证 PR 描述的 SOCKS 方案。
- 原型要兼顾另一个 VPN 的全局路由、UDP、DNS 与始终开启策略。没有 TUN 不等于一定能接通每个网络。仍需处理前台提示、系统回收、耗电和重连。

### 上线前必须验到的行为

| 场景 | 验收结果 |
| --- | --- |
| 另一个 VPN 运行时启动和停止 ET | 不申请新的系统 VPN，不替换原 VPN，两台电脑均能通信 |
| 使用同一组网的 Windows、Mac 来回切换 | 不重配，草稿与回执按电脑隔离，地址重叠时不误走其他入口 |
| 消息、图片上传、文件下载、选择题、插话 | 身份验证一致，附件完整，回执不明时没有自动重复提交 |
| 地址变化和错误证书 | 同身份可验证新地址，错误证书在发出配对码或凭据前拒绝 |
| 手机息屏、断网、Wi-Fi 与移动数据切换 | 按原偏好恢复，手动暂停保持，失败不会自动启动系统 VPN |
| 应用内通道隔离 | 不对外提供未授权代理，实例退出后不遗留可用端口，非 ET 连接不被改写 |

## 二、iOS 与原生鸿蒙

两端都可复用现有电脑插件、配对码格式、HTTPS `/v1` 协议和测试数据。需要为各平台实现原生界面、端侧状态缓存、安全存储、通知和文件授权。建议先定义统一的测试样例，覆盖已完成历史与实时状态的区别、操作回执、题卡、工具摘要和图片。首版可直接使用系统网络，原生 ET 可单独迭代。

### iOS

- **首版**采用 SwiftUI、Swift 并发和 URLSession，凭据放 Keychain。先用 iPhone 核实局域网权限、ATS、二维码指纹和 IP 变动，按域使用手动信任校验。不要全局放宽 TLS。[局域网隐私](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)和[手动服务器信任校验](https://developer.apple.com/documentation/foundation/performing-manual-server-trust-authentication)。
- **组网**优先使用系统已经连通的网络。普通用户设备的系统按应用 VPN 或 App Proxy 受管理设备条件限制，参见 [Apple TN3134](https://developer.apple.com/documentation/technotes/tn3134-network-extension-provider-deployment)。内置 ET 建议先用 [Rust iOS 目标](https://doc.rust-lang.org/rustc/platform-support/apple-ios.html)生成库，封装为 [XCFramework](https://developer.apple.com/documentation/xcode/creating-a-multiplatform-binary-framework-bundle)，验证真机、模拟器及应用内 TCP 通道。
- **后台**先做前台实时、返回补同步。若需锁屏提醒或灵动岛持续更新，评估用户自愿启用的 [APNs](https://developer.apple.com/documentation/usernotifications/setting-up-a-remote-notification-server) 和 [ActivityKit](https://developer.apple.com/documentation/activitykit/starting-and-updating-live-activities-with-activitykit-push-notifications)。需可信推送端，通知只带不含正文的事件标记，正文回前台连接原电脑读取。保留纯本地模式。
- **分发**需先准备完整 Xcode、iPhoneOS SDK、签名和 iPhone。上架前核实[审核指南](https://developer.apple.com/app-store/review/guidelines/) 4.2.7 对特定软件远程镜像的适用性。项目通过结构化协议重绘聊天，不能预先断定其分类。若产品实际提供 VPN 服务，还要评估第 5.4 条及组织账号要求。

### 原生鸿蒙 HarmonyOS NEXT

- **首版**使用 ArkTS 和 ArkUI，扫描配对码、管理多台电脑、拉取历史、收发消息和回执。先验证 [Remote Communication Kit](https://developer.huawei.com/consumer/cn/doc/harmonyOS-references/remote-communication-rcp/) 的自定义证书校验回调能否在整张叶证书上复现原指纹验证，同时覆盖上传下载。敏感信息使用 [Asset Store Kit](https://developer.huawei.com/consumer/cn/doc/harmonyOS-guides/asset-store-kit-overview/)。
- **组网**可先用 [EasyTier 鸿蒙客户端](https://easytier.cn/guide/gui/easytier-harmonyos.html)提供通路。[上游 OHOS 构建](https://github.com/EasyTier/EasyTier/blob/main/.github/workflows/ohos.yml)具备 HAR 路线，但 [OHOS 特性清单](https://github.com/EasyTier/EasyTier/blob/main/easytier-contrib/easytier-ohrs/Cargo.toml#L13-L30)未显式启用 SOCKS5。应实测编译选项及导出接口，必要时用 [NDK](https://developer.huawei.com/consumer/en/doc/harmonyos-guides/build-with-ndk-overview) 与 [Node-API](https://developer.huawei.com/consumer/cn/doc/harmonyos-references/napi/)接入同一套应用内传输层。
- **后台和分发**要单独验证[长时任务](https://developer.huawei.com/consumer/cn/doc/harmonyOS-guides/continuous-task/)所支持的具体场景。离线提醒可以另选 [Push Kit](https://developer.huawei.com/consumer/en/doc/harmonyos-guides/push-server-intro)。开发准备 DevEco Studio、匹配 SDK、支持原生鸿蒙的真机和[调试签名](https://developer.huawei.com/consumer/cn/doc/app/agc-help-debug-overview-0000001955332054)，发布另走 [AppGallery Connect](https://developer.huawei.com/consumer/en/doc/app/agc-help-release-app-submit-0000002286180890/)。

## 三、工期和取舍

按 1 名熟悉对应平台与网络编程的开发者全职投入估算。前提为可用真机、签名、现有网关协议相对稳定。核心版含扫码、多电脑、聊天列表、历史和实时状态、发送、插话、基础题卡、附件及回执。估算不含商店审核等待、账号申请、完整本地语音、大型文档预览或专门推送服务建设。

| 工作 | 工程估计 | 先做的验证 |
| --- | --- | --- |
| Android 兼容模式 | 原型 2–4 个工作日，含原型的试用版约 1–2 人周 | 已有库能否满足身份隔离和附件传输。需重编换库时另估 |
| iOS 核心版 | 3–5 人周 | 两台已配对电脑的 TLS、真机局域网、审核分类 |
| iOS 内置 ET | 另加 2–4 人周 | 进程内通道与 TLS。已有推送基础设施时，APNs 和灵动岛另加 1–3 人周 |
| 原生鸿蒙核心版 | 4–7 人周 | 首 3–5 个工作日验证签名、扫码、证书和分别发送到两端 |
| 鸿蒙内置 ET | 另加 3–6 人周 | OHOS 目标构建、原生接口、后台限制和真机切网 |

本机检查时仅有 Command Line Tools，找不到 iPhoneOS SDK，常用目录或 PATH 未发现 DevEco Studio、hdc 及 Rust 工具链。以上工期是工作量估计。先验证最容易影响交付的网络、证书和系统权限，再决定是否共用原生传输层。
