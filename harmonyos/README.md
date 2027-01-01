# Codex LAN · HarmonyOS NEXT

基于 ArkTS、ArkUI 和 Stage 模型，面向 HarmonyOS 5.0.0（API 12）手机和平板。可以用同一套桌面网关协议接入 Mac 和 Windows。支持局域网直连，也可使用手机已有的 EasyTier 网络。含内置 ET 的 ARM64 构建可单独转发当前电脑的聊天连接，无需占用系统 VPN。

已在 Apple 芯片 Mac 上用 DevEco Studio 26.0.1.470 和 HarmonyOS SDK 26.0.1 构建调试 HAP，并在 Mate 70 模拟器（HarmonyOS 7.0.0.131）安装运行。通过反向端口连接本机测试网关，验证了粘贴配对、RCP HTTPS 请求、只读历史、聊天切换、推荐滑动与填入、模拟发送和回执。重启后仍能从 Asset 恢复配对并重新读取聊天。已另用隔离的内置 ET 节点测试答题和收卡、审批、图片预览、工具展开、排队撤回、任务停止、新建聊天以及两台电脑独立切换。相机、真机局域网、真实桌面会话和正式签名仍需单独验证。

**已有 HAP**　[下载 1.0.0 未签名真机包](https://github.com/fabulouszcc/codex-lan-remote/releases/download/v1.0.0/codex-lan-1.0.0-harmonyos-arm64-unsigned.hap)，按[自签安装教程](../README.md#harmony-sign)操作。该包为 ARM64 调试构建，已内置 EasyTier。

<a name="device-sign"></a>

## 通过 DevEco Studio 自动签名

没有与 `dev.codexlan.remote` 匹配的调试 Profile 时，请从源码编译。DevEco Studio 的自动签名操作针对打开的工程，不能直接为下载的 HAP 更换包名。

1. [下载源码](https://github.com/fabulouszcc/codex-lan-remote/archive/refs/tags/v1.0.0.zip)，解压到英文路径，用 DevEco Studio 打开 `harmonyos` 目录。需要应用内组网时，先按下方[构建说明](#在-mac-上构建和运行-hap)准备 ARM64 原生库。
2. 在 [AppScope/app.json5](AppScope/app.json5) 中将 `app.bundleName` 改为自己可用的唯一包名。后续更新沿用同一包名和签名。
3. 手机开启开发者模式和 USB 调试，连接电脑并授权。进入 **File → Project Structure → Project → Signing Configs**，登录自己的华为开发者账号，勾选 **Automatically generate signature**，选中真机并应用设置。
4. 选择 **entry** 模块和自己的手机，点击 Run。升级时先在运行配置中确认保留应用数据，避免卸载旧包。签名材料和生成的本机配置请勿提交到仓库。

<a name="sign-tools"></a>

## 给下载好的 HAP 签名

按照[华为签名指南](https://developer.huawei.com/consumer/cn/doc/HarmonyOS-Guides/ide-command-line-building-app/)创建密钥库与证书申请文件，在开发者中心申请调试证书、登记手机 UDID，再下载使用该证书、设备和包名的[调试 Profile](https://developer.huawei.com/consumer/cn/doc/app/agc-help-add-debugprofile-0000001914423102/)。证书必须和本地密钥库中的私钥匹配。

下列命令只在当前终端中设置工具路径。按实际安装位置修改第一行，再将输出的 JAR 文件路径代入[主教程的签名命令](../README.md#harmony-sign)。请使用支持 `-pwdInputMode 1` 的新版签名工具，在终端提示时输入密码。

**macOS**

```sh
studio="/Applications/DevEco-Studio.app/Contents"
tools="$studio/sdk/default/openharmony/toolchains"
export PATH="$studio/jbr/Contents/Home/bin:$tools:$PATH"
ls "$tools/lib/hap-sign-tool.jar"
```

**Windows PowerShell**

```powershell
$studio = "C:\Program Files\Huawei\DevEco Studio"
$tools = Join-Path $studio "sdk\default\openharmony\toolchains"
$env:Path = "$studio\jbr\bin;$tools;$env:Path"
Get-Item (Join-Path $tools "lib\hap-sign-tool.jar")
```

如果 SDK 单独安装，请在 DevEco Studio 的 SDK 设置中找到实际路径。签名阶段提示 Profile 不符时，依次核对包名、调试证书、密钥别名和手机 UDID。安装时若提示签名不一致，请先确认旧版使用的签名。

## 打开工程

1. 在 DevEco Studio 打开本目录，等待 Hvigor 同步。项目最低兼容 API 12。构建入口为 [hvigorfile.ts](hvigorfile.ts) 和 [entry/hvigorfile.ts](entry/hvigorfile.ts)。Hvigor 拒绝含中文的项目路径，Mac 上可用下方构建脚本。
2. 选择 entry 模块，执行 Build Hap(s) 或 Run。本地模拟器支持未签名的调试 HAP。真机开发需要在本机配置调试签名。不提交签名资料、证书路径、密码或开发者账号信息。
3. 在电脑的「手机连接」中生成配对二维码。手机点「添加电脑」，扫描后核对地址，再点「验证并配对」。也可粘贴桌面生成的完整配对 JSON。仅支持带端口的 HTTPS IPv4 地址，若自行粘贴请及时清理剪贴板。
4. 从会话列表底部选择电脑，打开聊天。只读历史不会启用输入提交。桌面就绪后才允许发送，运行中的任务另需有插话能力。回到前台会重新选择和读取当前聊天。

## 连接方式

手机已在同一网络时直接配对。含 ET 的构建识别到有效的桌面组网二维码后，会提供「导入组网并使用内置 ET」开关，默认关闭。只在确实需要内置组网时开启。进入会话列表底部或聊天右上角「连接方式」，可分别管理各台电脑的直连和 ET 地址。新地址能通过证书和目录验证后才会保存。手动组网默认使用官方公共节点，高级设置可换节点或指定手机虚拟地址。应用只管理自己的 ET 实例。

## 会话与操作

- [Protocol.ts](entry/src/main/ets/gateway/Protocol.ts) 共用配对、聊天目录、历史读取、会话选择、状态长轮询、文本发送、指定轮次插话和回执。只显示网关提供的最新已完成轮次的推荐。遇到草稿、待处理请求、只读、失联或聊天不匹配时隐藏。
- [会话页](entry/src/main/ets/pages/Index.ets) 支持多电脑、项目分组、搜索、新建聊天、插话、排队、撤回可移除的排队项、停止和压缩上下文。可用操作取决于电脑返回的能力。输入 `/` 可查看命令，右上角可查账号用量、定位对话或重新同步。
- 点输入框右下角的模型名打开[模型浮窗](entry/src/main/ets/pages/ModelMenu.ets)。点浮窗正中的模型名切换模型，拖动滑杆可预览思考强度，松手采用。原生模式支持 Persistent 的模型可长按右侧 ∞ 启用，再次轻点回到滑杆强度。右上方的复位键可恢复跟随桌面。原生 `nextTurn` 模式只对下一条新任务生效，插话和排队沿用桌面设置。支持直接修改的电脑会使用 `model` 操作，只有明确提供 `priority` 的模型才可点闪电图标切换快速模式。推荐超过 100 vp 时可上下滑动，右侧「填入」固定，填入后仍需手动发送。
- [消息](entry/src/main/ets/pages/Message.ets) 显示常用 Markdown、代码、引用、Issue 链接、图片和可展开的工具详情。只读取网关提供的文件编号，外部链接确认后才交给系统。三条以上提问会出现[侧边定位栏](entry/src/main/ets/pages/ConversationRail.ets)，上下拖动预览，松手定位，左滑取消。持续模式显示居中的运行时间，普通任务只显示计时。
- 输入框左下角「＋」可选图片、文件或电脑技能。[系统选择器](entry/src/main/ets/gateway/Media.ets)只读取用户选中的项目。选择后文件即上传至电脑临时区，点移除可撤销。每条最多 8 个文件，单件不超过 32 MiB，合计不超过 64 MiB。网关会清理一小时未提交的上传。聊天中的图片点开可放大，文本文件可预览前 128 KiB，支持将文件另存到系统选择的位置。
- [答题与审批卡](entry/src/main/ets/pages/RequestCard.ets) 支持多题逐项选择、按需自填、密码遮蔽、暂不回复与重新展开。每题按网关约定提交一个答案，只有手动提交才向电脑发送。收起时清除敏感字段。审批仅提供电脑允许的决定，并展示适用的命令、理由、工作目录或文件差异。只读请求需在电脑处理。
- 草稿、附件引用与下一轮模型选择按电脑和聊天隔离。进程退出后不保留这些内容。聊天通常在前台通过状态长轮询更新。在右上角开启[任务提醒](entry/src/main/ets/gateway/TaskReminder.ets)后，切到后台时会申请系统的短时执行额度。当前任务在这段时间内完成或等待输入、审批时可发本地通知，锁屏不显示聊天内容。实况窗还需设备支持并允许对应的 Live View Kit 场景。系统暂停运行或退出应用后无法持续接收事件。

## 数据与权限
- [HarmonyTransport.ets](entry/src/main/ets/gateway/HarmonyTransport.ets) 通过 [RCP 自定义校验回调](https://developer.huawei.com/consumer/en/doc/harmonyos-guides/remote-communication-customsecurityconfig/) 核对网关单张自签叶证书的[有效期和完整 DER](https://developer.huawei.com/consumer/en/doc/harmonyos-references/js-apis-cert) SHA-256 指纹。禁止自动重定向及系统代理。无证书、证书链不符、回调异常或指纹不同都拒绝。平台实测若失败应检查证书和 SDK 兼容性，保留校验。
- [Vault.ets](entry/src/main/ets/gateway/Vault.ets) 使用 [Asset Store Kit](https://developer.huawei.com/consumer/cn/doc/HarmonyOS-references/js-apis-asset/) 保存本机解锁后可访问的配对记录。每台电脑最多一条未决提交，提交前先持久化操作编号。请求中断后可以查询回执，只核对相同电脑、聊天与操作类型，不自动重发。结果未知时先检查原聊天，再决定是否关闭记录。
- [Scan Kit 默认扫码界面](https://developer.huawei.com/consumer/en/doc/harmonyos-references/scan-scanbarcode-api/)由系统提供。应用清单只声明联网权限。选择文件使用系统文件选择器，通知授权在主动开启任务提醒时申请。

## 本机测试

在仓库根目录使用 Node.js 24 运行以下命令。回环联调还需要可调用的 OpenSSL。测试服务只绑定本机，使用一次性证书和模拟聊天，不接触真实账号、设备配对或模型。

```sh
node --test harmonyos/tests/protocol.test.mjs
node scripts/test-mobile-gateway.mjs node harmonyos/tests/integration.mjs
node harmonyos/tests/interactive.mjs
```

联调程序使用 Node HTTPS 适配器调用与鸿蒙共用的 TypeScript 协议层，校验错误指纹拒绝、配对、选择、只读历史、推荐、模型覆盖、用量、技能、附件上传撤销、模拟发送和回执。第三条命令会另起一个隔离的样例网关，验证题卡、审批、图像字节、排队、撤回、插话、停止、压缩和新建聊天。这些测试不覆盖鸿蒙系统的 TLS 实现、真机扫码或后台权限。

### 在 Mac 上构建和运行 HAP

需要内置 ET 时，将 `ETROOT` 设为 EasyTier v2.7.0 源码目录，准备 Rust 的 `aarch64-unknown-linux-ohos` 目标和 DevEco Native SDK，在仓库根目录运行 `scripts/build-mobile-et.sh harmonyos`。[构建脚本](../scripts/build-mobile-et.sh)会将 ARM64 静态库写入本地忽略目录。缺少该库时 HAP 仍支持直连和外部组网。

在仓库根目录执行 `harmonyos/tests/build-macos.sh`。脚本从用户或系统的应用程序目录寻找 DevEco Studio，也可通过 `DEVECO_STUDIO_HOME` 指定应用程序包路径。它在独立的临时英文路径中编译，结束后清除临时工程，产物位于 `harmonyos/.local/entry-default-unsigned.hap`。脚本不改全局 PATH。

从 DevEco Studio 设备管理器启动专用手机模拟器。在 SDK 工具终端用 `hdc list targets` 核实目标，把该模拟器的连接标识放入 `KEY`，在仓库根目录运行下面两条命令。

```sh
hdc -t "$KEY" install harmonyos/.local/entry-default-unsigned.hap
hdc -t "$KEY" shell aa start -a EntryAbility -b dev.codexlan.remote -m entry
```

本地联调可另开终端运行 `node scripts/test-mobile-gateway.mjs --serve`，将返回的端口设为 `PORT`，再运行 `hdc -t "$KEY" rport "tcp:$PORT" "tcp:$PORT"`。仅向专用模拟器提供该次返回的 `pairFile` 内容。结束后用 `hdc -t "$KEY" fport rm "tcp:$PORT" "tcp:$PORT"` 撤销该映射，在测试网关终端按 Ctrl+C。该网关只提供样例数据。

### 在模拟器上独立测试内置 ET

先按上方说明编译带 ET 的 ARM64 HAP。使用相同的 EasyTier v2.7.0 源码，运行 `bash scripts/mobile-tests/build-peer.sh`。在仓库根目录启动新的 `node scripts/test-mobile-gateway.mjs --serve`，将它输出的相对路径传给另一个终端中的测试节点。

```sh
node scripts/mobile-tests/peer.mjs '.local/codex-lan-mobile-test-<本轮编号>/pair.local.json'
```

仅将**测试节点**打印的端口通过 HDC 的 `rport` 映射到模拟器，保留网关端口未映射。粘贴本轮生成的 `et.local.json`，勾选「导入组网并使用内置 ET」后验证并配对。完全退出 App 后重新打开，检查电脑目录和会话。检查完用 `fport rm` 移除节点端口映射，先退出临时节点再退出网关。不要使用真实配对文件。若要测多电脑，可另起 `CODEX_LAN_SECOND_FIXTURE=1 node scripts/test-mobile-gateway.mjs --serve` 作为第二台直连测试电脑。

### 免登录的 ArkUI 离线预览

Mac ARM 可从[华为云公开的 OpenHarmony 6.1.1 LTS 目录](https://repo.huaweicloud.com/openharmony/os/6.1.1-LTS/)下载 `L2-SDK-MAC-M1-PUBLIC.tar.gz`，使用同目录的 `.sha256` 校验。解开其中的 `ets` 和 `previewer` 压缩包，使这两个目录同处于 `~/Library/OpenHarmony/Sdk/23`，或通过 `OPENHARMONY_SDK_23` 指定它们的父目录。实测组件版本为 6.1.0.47。脚本使用该版本 SDK 的 ArkTS 转换器和 Previewer 通信格式，换用其他版本时需重新验证。

运行 `node harmonyos/tests/preview.mjs --compile-only` 只编译离线样本，不启动预览器。需要界面截图时在仓库根目录运行以下命令，无需登录、连接真实电脑或配置签名。

```sh
node harmonyos/tests/preview.mjs
node harmonyos/tests/preview.mjs --dark
```

[预览脚本](tests/preview.mjs)在临时目录编译页面组件和协议文件，用离线样本替代网络和系统服务。它检查首页、配对、聊天、推荐滚动、空白编辑、完整填入、会话目录和分组折叠，不会提交消息。浅色和深色各 8 张截图保存在仓库的 `.local/verification/simulator/harmonyos-*.jpg`。

公开 SDK 不含本工程依赖的 Scan Kit 和 Remote Communication Kit，也未附带商业 HarmonyOS 整机模拟器。运行完整应用需另行准备[华为开发工具与 HarmonyOS SDK](https://developer.huawei.com/consumer/en/doc/harmonyos-guides/ide-software-install/)及[模拟器](https://developer.huawei.com/consumer/cn/doc/harmonyos-guides/ide-emulator-command-line/)或真机。

### 真机验收

真机验收时应先用本机测试网关和临时证书，确认错误指纹、过期证书、重定向和地址切换均不会发出凭据。再验证前后台切换、长推荐滚动、大字体、双电脑切换和断网后的回执。扫码验证还应覆盖取消、过期二维码和已有系统组网。
