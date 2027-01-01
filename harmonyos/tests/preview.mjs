// Offline smoke test for the macOS ARM OpenHarmony API 23 Previewer.
// Keep the Stage project untouched. Only the temporary preview has test data.
import assert from 'node:assert/strict'
import { execFileSync, spawn } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { createServer } from 'node:net'
import { homedir } from 'node:os'
import { resolve } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'

const sdk = resolve(process.env.OPENHARMONY_SDK_23 || homedir() + '/Library/OpenHarmony/Sdk/23')
const loader = sdk + '/ets/build-tools/ets-loader'
const bin = sdk + '/previewer/common/bin'
const source = resolve(import.meta.dirname, '../entry/src/main/ets')
const output = resolve(import.meta.dirname, '../../.local/verification/simulator')
const scheme = process.argv.includes('--dark') ? 'dark' : 'light'
const require = createRequire(import.meta.url)
const hint = '请对照手机和电脑的测试结果，检查长文字换行。再列出仍需验证的场景，尤其是键盘弹出、切换聊天、大字号和横屏时是否出现误触或截断，并检查滚动时填入按钮能否保持在原位置。'
const chat = {
  name: 'Mac / OpenHarmony', id: 'sample', ready: true, writable: true, capabilities: { start: true },
  model: 'gpt-6.3-astra', reasoningEffort: 'persistent',
  turns: [{id: 'one', status: 'completed', input: '能让手机上的长推荐完整显示吗？', agentMessages: [
    '已经改成可滚动的多行预览。向上滑动即可阅读剩余内容，右侧的「填入」会一直显示。',
    '填入后可以继续编辑。清空草稿，同一轮推荐还会重新出现。'
  ]}],
  promptSuggestion: {turnId: 'one', text: hint}
}

function page(showChat) {
  const common = ['gateway/Protocol.ts','gateway/Markdown.ts','gateway/ETConfig.ts',
    'gateway/ModelPresentation.ts','pages/EffortTrack.ets','pages/ModelMenu.ets',
    'pages/Message.ets','pages/RequestCard.ets','pages/ActivityClock.ets','pages/ConversationRail.ets']
    .map(file=>readFileSync(source+'/'+file,'utf8')
      .replace(/^import [^']*from '[^']+'\s*/gm,'').replace(/^export /gm,'')).join('\n')
  const index = readFileSync(source + '/pages/Index.ets', 'utf8')
    .replace(/^import [^']*from '[^']+'\s*/gm, '')
    .replace('.onFocus(() => { this.typing = true })',
      ".onFocus(() => { this.typing = true; if (!this.draft) console.info('fixture-editing') })")
  const entry = index.match(/aboutToAppear\(\): void \{[^}]*this\.restore\(\)\s*\}/)?.[0]
  assert.ok(index.includes(entry) && !/^import /m.test(index), 'Review preview fixture after Index.ets changes')
  const initial = showChat ? `
    this.page = 'chat'
    this.current = 0
    this.names = ['测试电脑']
    this.catalog = [{id: 'sample', name: '移动端推荐排版验证', groupId: 'demo', groupName: '示例项目'},
      {id: 'archived', name: '检查桌面同步状态', groupId: 'demo', groupName: '示例项目'},
      {id: 'sample-2', name: '界面动效与交互', groupId: 'ui', groupName: '设计验证'}]
    this.profiles = [{name: '桌面预览', fingerprint: '', token: '', address: ''}]
    this.title = '移动端推荐排版验证'
    this.chat = 'sample'
    this.notice = '离线预览'
    this.renderThread(${JSON.stringify(chat)})` : 'this.restore()'
  const appear = `aboutToAppear(): void {
    ${initial}
    setInterval(() => {
      if (this.page === 'home' && !this.busy) console.info('fixture-home')
      if (this.page === 'pair') console.info('fixture-pair')
      if (this.drawer) console.info('fixture-directory')
      if (this.drawer && !this.expanded('0:demo')) console.info('fixture-folded')
      if (this.usingHint() && !this.drawer && !this.draft && !this.canSend()) {
        const offset = this.hintScroller.currentOffset()?.yOffset
        if (offset === 0) console.info('fixture-chat')
        if (offset > 0 && this.hintScroller.isAtEnd()) console.info('fixture-scrolled')
      }
      if (this.draft === '${hint}' && !this.suggestion && this.canSend()) console.info('fixture-filled')
    }, 120)
  }`
  return `${common}
    class TaskReminder {
      begin() { return false }
      end() {}
      finished() { return '' }
      async allow() { return false }
    }
    const accessibility = { isAnimationReduceEnabledSync: () => false, isOpenTouchGuideSync: () => false }
    const deviceInfo = { sdkApiVersion: 23 }
    const et = { available: () => false }
    const scanBarcode = { startScanForResult: async () => { throw Error('离线预览不调用相机') } }
    const util = { generateRandomUUID: () => { throw Error('离线预览不可发送消息') } }
    class HarmonyTransport {
      close() {}
      release() {}
      async exchange() { throw Error('离线预览未连接电脑') }
    }
    async function loadProfiles(): Promise<Profile[]> { return [] }
    async function saveProfile(p: Profile) { throw Error('离线预览不可修改配对') }
    ${index.replace(entry, appear)}`
}

function compile(dir, showChat) {
  const ts = require(loader + '/node_modules/typescript')
  const config = require(loader + '/main.js')
  const { processUISyntax, transformLog } = require(loader + '/lib/process_ui_syntax')
  const { validateUISyntax } = require(loader + '/lib/validate_ui_syntax')
  const file = dir + '/pages/Index'
  const src = page(showChat)
  mkdirSync(dir + '/pages', { recursive: true })
  writeFileSync(dir + '/preview.json', '{}')
  writeFileSync(dir + '/manifest.json', JSON.stringify({
    appID: 'dev.codexlan.remote', appName: 'Codex LAN', deviceType: ['phone'], type: 'ets',
    pages: ['pages/Index'], window: {designWidth: 720, autoDesignWidth: false}
  }))
  writeFileSync(file + '.ets', src)
  process.env.compiler = 'on'
  process.env.compileMode = 'moduleJson'
  Object.assign(config.projectConfig, {
    projectPath: dir, projectRootPath: dir, moduleName: 'entry', bundleName: 'dev.codexlan.remote',
    compileMode: 'jsbundle', isPreview: false, compileSdkVersion: 23, compatibleSdkVersion: 12
  })
  config.partialUpdateConfig.partialUpdateMode = true
  require(loader + '/lib/utils').storedFileInfo.setCurrentArkTsFile()
  const options = ts.readConfigFile(loader + '/tsconfig.json', ts.sys.readFile).config.compilerOptions
  assert.deepEqual(validateUISyntax(src, src, file + '.ets', ''), [])
  const result = ts.transpileModule(src, {
    fileName: file + '.ets', reportDiagnostics: true, transformers: {before: [processUISyntax(null)]},
    compilerOptions: {...options, target: ts.ScriptTarget.ES2021, module: ts.ModuleKind.ESNext,
      sourceMap: false, moduleResolution: ts.ModuleResolutionKind.NodeJs}
  })
  assert.deepEqual(result.diagnostics.map(d => d.messageText), [])
  assert.deepEqual(transformLog.errors || [], [])
  writeFileSync(file + '.js', result.outputText)
  execFileSync(loader + '/bin/ark/build-mac/bin/es2abc',
    ['--target-api-version', '23', '--output', file + '.abc', file + '.js'])
}

async function preview(dir, showChat) {
  compile(dir, showChat)
  const sid = randomBytes(16).toString('hex')
  const ephemeral = createServer().listen(0, '127.0.0.1')
  await once(ephemeral, 'listening')
  const port = ephemeral.address().port
  ephemeral.close()
  const pipe = createServer().listen('/tmp/' + sid + '_commandPipe')
  await once(pipe, 'listening')
  const app = spawn(bin + '/Previewer', [
    '-s', sid, '-sid', sid, '-lws', String(port), '-j', dir, '-f', dir + '/preview.json',
    '-or', '1080', '2172', '-cr', '1080', '2172', '-n', 'entry', '-av', 'ACE_2_0',
    '-url', 'pages/Index', '-device', 'phone', '-sd', '420', '-shape', 'rect', '-cm', scheme,
    '-o', 'portrait', '-refresh', 'full', '-l', 'zh_CN', '-pm', 'FA', '-arp', dir, '-sm', 'dynamic'
  ], {cwd: bin, timeout: 24000})
  let socket, ws, frame, failure, log = ''
  app.on('error', err => { failure = err })
  for (const stream of [app.stdout, app.stderr]) stream.on('data', bytes => {
    log = (log + bytes).slice(-512000)
  })
  pipe.on('connection', s => { socket = s; s.resume(); s.on('error', err => { failure = err }) })
  const until = async (check, label) => {
    for (let i = 0; i < 80; i++) {
      if (failure) throw failure
      if (app.exitCode !== null || app.signalCode) throw Error('Previewer stopped at ' + label)
      if (check()) return
      await delay(50)
    }
    throw Error('Timed out at ' + label)
  }
  const capture = async name => {
    await until(() => socket && frame && log.includes('fixture-' + name), name)
    await delay(450) // let ArkUI finish the scroll/tap animation
    writeFileSync(output + '/harmonyos-' + (scheme === 'dark' ? 'dark-' : '') + name + '.jpg', frame)
    console.log('Previewer OK', name, frame.length)
    frame = undefined
    log = ''
  }
  const send = (command, x, y) => socket.write(
    JSON.stringify({version: '1.0.1', type: 'action', command, args: {x, y}}) + '\0')
  // Coordinates refer to the 1080 × 2172 Previewer frame at 420 dpi.
  const tap = async (x, y) => {
    send('MousePress', x, y)
    await delay(85)
    send('MouseRelease', x, y)
  }
  try {
    await until(() => {
      if (!ws || ws.readyState === WebSocket.CLOSED) {
        ws = new WebSocket('ws://127.0.0.1:' + port + '/' + sid, 'ws')
        ws.binaryType = 'arraybuffer'
        ws.onmessage = event => {
          const data = Buffer.from(event.data)
          const i = data.indexOf(Buffer.from([255, 216, 255]))
          if (i >= 0 && i <= 64) frame = data.subarray(i)
        }
      }
      return ws.readyState === WebSocket.OPEN
    }, 'Previewer connection')
    if (showChat) {
      await capture('chat')
      send('MousePress', 420, 1840)
      for (let i = 1; i <= 10; i++) {
        await delay(29)
        send('MouseMove', 420, 1840 - 18 * i)
      }
      await delay(29)
      send('MouseRelease', 420, 1660)
      await capture('scrolled')
      await tap(400, 1830)
      await capture('editing')
      await tap(85, 85)
      await until(() => log.includes('fixture-directory'), 'open drawer')
      await delay(450)
      await tap(980, 80)
      await until(() => log.includes('fixture-chat'), 'restore hint')
      await delay(450)
      await tap(968, 1725)
      await capture('filled')
      await tap(85, 85)
      await capture('directory')
      await tap(380, 400)
      await capture('folded')
    } else {
      await capture('home')
      await tap(540, 370)
      await capture('pair')
    }
  } catch (error) {
    if (frame) writeFileSync(output + '/harmonyos-error.jpg', frame)
    writeFileSync(output + '/previewer-error.log', log)
    throw error
  } finally {
    ws?.close()
    if (app.exitCode === null && !app.signalCode && app.pid) {
      app.kill('SIGTERM')
      await once(app, 'exit')
    }
    socket?.destroy()
    pipe.close()
  }
}

process.umask(0o077)
assert.equal(JSON.parse(readFileSync(sdk + '/previewer/oh-uni-package.json', 'utf8')).apiVersion, '23')
mkdirSync(output, {recursive: true})
const work = mkdtempSync(output + '/arkui-')
try {
  if (process.argv.includes('--compile-only')) {
    compile(work + '/chat', true)
    console.log('Compiled ArkUI offline fixture.')
  } else {
    await preview(work + '/home', false)
    await preview(work + '/chat', true)
  }
} finally {
  rmSync(work, {recursive: true, force: true})
}
