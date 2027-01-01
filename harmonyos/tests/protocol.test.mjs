import assert from 'node:assert/strict'
import test from 'node:test'
import { readFileSync } from 'node:fs'
import {
  ChatWindow, TimelineRows, Gateway, canCommand, elapsed, formAnswers, invitation, lines, operationFor, recommendation, selected, validProfile
} from '../entry/src/main/ets/gateway/Protocol.ts'
import {
  initialEffort, menuLeft, menuWidth, modelName, effortLabel, steps, stepIndex
} from '../entry/src/main/ets/gateway/ModelPresentation.ts'
import { markdown } from '../entry/src/main/ets/gateway/Markdown.ts'
import { checkInvitationNetwork, checkedNetwork, configFor, networkFromQR, normalizeAddress } from '../entry/src/main/ets/gateway/ETConfig.ts'

const base = { address:'https://192.0.2.1:9443', fingerprint:'a'.repeat(64) }
const qr = { ...base, code:'f'.repeat(32), expiresAt:'2099-01-01T00:00:00Z' }
const profile = { ...base, name:'A', token:'b'.repeat(64) }
const active = { id:'a', name:'one', turns:[{id:'t',status:'completed'}], ready:true, writable:true,
  capabilities:{ start:true, steer:true }, promptSuggestion:{turnId:'t',text:'完整推荐\n保留换行'} }
const pending = { id:'abc-def-0000000000', threadId:'a', op:'start' }

test('only foreground polls request live updates, including the first request', async () => {
  const calls = []
  const api = new Gateway({async exchange(_,path,body) {
    assert.equal(body,'')
    calls.push(path)
    return {status:200,body:JSON.stringify({version:5,desktopConnected:true,threads:[active]})}
  }})
  const chat = new ChatWindow('a')
  assert.equal(chat.apply(await api.state(profile,chat.version,true)).turns[0].id,'t')
  await api.state(profile,chat.version,true)
  await api.state(profile,chat.version,false)
  assert.deepEqual(calls,['/v1/state?delta=1&live=1','/v1/state?delta=1&live=1&after=5','/v1/state?delta=1&after=5'])
})

test('selected chat restores only unchanged turns, honors deletion and never caches controls', () => {
  const chat = new ChatWindow('a')
  const previous = {id:'old',input:'cached',status:'completed'}
  const update = {id:'t',status:'inProgress',agentMessages:['partial']}
  chat.apply({version:3,sync:'full',desktopConnected:true,threads:[
    {...active,turns:[{id:'gone'},previous,active.turns[0]]}]})
  const thread=chat.apply({version:4,sync:'delta',baseVersion:3,desktopConnected:true,threads:[
    {id:'a',ready:true,writable:false,turns:[update],turnOrder:['t','old']}]})
  assert.deepEqual(thread.turns,[update,previous])
  assert.equal(thread.turns[1],previous)
  assert.equal(thread.promptSuggestion,undefined)
  assert.equal(operationFor(thread),'')
  const offline=chat.apply({version:5,sync:'delta',baseVersion:4,desktopConnected:false,threads:[
    {...active,turns:[],turnOrder:['old']}]})
  assert.equal(offline.ready,false)
  assert.equal(operationFor(offline),'')
  assert.deepEqual(offline.turns,[previous])
  assert.equal(chat.apply({version:6,desktopConnected:true,threads:[active]}).turns.length,1)
})

test('damaged deltas reset to a full read once and never use a different selection', () => {
  const chat = new ChatWindow('a')
  const frame = {version:3,sync:'full',desktopConnected:true,threads:[active]}
  for (const edit of [{baseVersion:2},{version:2},{threads:[{...active,turnOrder:['t','t']}]},
    {threads:[{...active,turnOrder:['missing']}]},{threads:[{...active,turnOrder:[]}]},
    {threads:[active]},{threads:[{...active,turnOrder:['t'],turns:[...active.turns,...active.turns]}]}]) {
    chat.apply(frame)
    const delta={...frame,sync:'delta',baseVersion:3,threads:[{...active,turnOrder:['t']}],...edit}
    assert.equal(chat.apply(delta),undefined)
    assert.equal(chat.version,-1)
    assert.throws(()=>chat.apply(delta),/完整聊天/)
  }
  assert.throws(()=>chat.apply({...frame,threads:[{...active,metadataOnly:true}]}),/重新选择/)
  assert.throws(()=>new ChatWindow('b').apply(frame),/重新选择/)
})

test('streamed changes reuse unchanged rows and only a changed tool or message receives a new key', () => {
  const timeline = new TimelineRows()
  const old = {id:'old',input:'history'}
  const tool = {type:'tool',toolType:'commandExecution',title:'执行命令',output:'one'}
  const running = {id:'run',timeline:[{type:'user',text:'go'},tool,{type:'message',text:'before'}]}
  const first = timeline.update([old,running])
  assert.equal(timeline.update([old,running]),undefined)
  const next = timeline.update([old,{...running,timeline:[running.timeline[0],tool,{type:'message',text:'after'}]}])
  for (const i of [0,1,2]) assert.equal(first[i],next[i])
  assert.notEqual(first[3].key,next[3].key)
  assert.equal(next[3].line.text,'after')
  const changed = timeline.update([{...running,timeline:[running.timeline[0],{...tool,output:'two'}]}])
  assert.notEqual(changed[1].key,first[2].key)
  assert.equal(changed[0],first[1])
  assert.equal(changed.length,2)
  timeline.clear()
  assert.notEqual(timeline.update([old])[0].key,first[0].key)
})

test('IPv4 HTTPS, fingerprint and expiry are mandatory, network secrets are discarded', () => {
  assert.deepEqual(invitation(JSON.stringify({...qr,easytier:{secret:'unused'}})),qr)
  for (const address of ['http://192.0.2.1:9443','https://192.0.2.1:9443/path',
    'https://192.0.2.1:9443@example.com','https://999.0.0.1:443','https://192.0.2.1:65536',
    'https://0192.0.2.1:9443']) {
    assert.throws(()=>invitation(JSON.stringify({...qr,address})))
  }
  for (const bad of [{code:'ABC'},{expiresAt:'2020-01-01'},{fingerprint:'0'.repeat(63)}]) {
    assert.throws(()=>invitation(JSON.stringify({...qr,...bad})))
  }
})

test('replacement token is sent only to the same pinned endpoint', async () => {
  const calls = []
  const gw = new Gateway({ async exchange(...args) {
    calls.push(args)
    return {status:200,body:JSON.stringify({protocol:1,token:profile.token})}
  } })
  await assert.rejects(gw.pair(qr,{...profile,fingerprint:'c'.repeat(64)}))
  await assert.rejects(gw.pair(qr,{...profile,pending}))
  assert.equal(calls.length,0)
  await gw.pair(qr,profile)
  assert.equal(JSON.parse(calls[0][2]).replaceToken,profile.token)
})

test('desktop availability, explicit selection and newest completed turn govern a suggestion', () => {
  assert.equal(recommendation(active,''),active.promptSuggestion.text)
  assert.equal(recommendation(active,' '),'')
  for (const change of [{activeTurnId:'run'},{ready:false},{metadataOnly:true},{writable:false},
    {turns:[{id:'next',status:'completed'}]},{turns:[{id:'t',status:'failed'}]},
    {queuedMessages:[{}]},{attentionRequests:[{}]},{questions:[{}]},{approvals:[{}]}]) {
    assert.equal(recommendation({...active,...change},''),'')
  }
  const offline = selected({desktopConnected:false,threads:[{...active}]},'a')
  assert.equal(operationFor(offline),'')
  assert.equal(selected({desktopConnected:true,threads:[active]},'b'),undefined)
})

test('preserve chronology, avoid duplicating fallback texts and hide tool bodies', () => {
  const row = {input:'duplicate',agentMessages:['duplicate'],timeline:[
    {type:'user',text:'u'},{type:'tool',text:'private'},{type:'message',text:'r'},{type:'user',text:'more'}]}
  assert.deepEqual(lines(row).map(line=>line.text),['u','r','more'])
  assert.deepEqual(lines({input:'in',agentMessages:['out']}).map(line=>line.user),[true,false])
})

test('a timed-out command is never replayed, receipt for a different thread is ignored', async () => {
  const calls=[]
  const gateway=new Gateway({async exchange(e,path,body,token,id) {
    calls.push({path,body,id})
    if (path === '/v1/command') throw Error('timeout')
    return {status:200,body:JSON.stringify({threadId:'other',op:'steer',status:'accepted'})}
  }})
  const p = {...profile,pending:{...pending,op:'steer'}}
  await assert.rejects(gateway.dispatch(p,active,'x'))
  assert.equal(calls.length,0)
  await assert.rejects(gateway.dispatch(p,{...active,activeTurnId:'current'},'x'),/timeout/)
  assert.equal(await gateway.receipt(p),'unknown')
  assert.equal(calls[0].id,pending.id)
  assert.equal(JSON.parse(calls[0].body).turnId,'current')
  assert.deepEqual(calls.map(r=>r.path),['/v1/command','/v1/receipt?id='+pending.id])
})

test('only a definite rejection allows a fresh submission', async () => {
  for (const [notDelivered,expected] of [[true,'failed'],[false,'unknown']]) {
    const gateway = new Gateway({async exchange(){
      return {status:409,body:JSON.stringify({notDelivered})}
    }})
    assert.equal(await gateway.dispatch({...profile,pending},active,'x'), expected)
  }
})

test('an incomplete success response keeps the same operation pending', async () => {
  for (const body of ['', '<html>', '{}', '{"accepted":false}']) {
    const api = new Gateway({async exchange() { return {status:200,body} }})
    assert.equal(await api.dispatch({...profile,pending},active,'hello'), 'unknown')
  }
})

test('stage-model project entry, resources and network permission agree', () => {
  const read = path=>readFileSync(new URL('../'+path,import.meta.url),'utf8')
  const json = path=>JSON.parse(read(path))
  const mod = json('entry/src/main/module.json5').module
  assert.equal(mod.mainElement,mod.abilities[0].name)
  assert.deepEqual(mod.requestPermissions,[{name:'ohos.permission.INTERNET'}])
  const page = json('entry/src/main/resources/base/profile/main_pages.json').src[0]
  assert.match(read('entry/src/main/ets/'+page+'.ets'),/@Entry/)
  assert.ok(read('entry/src/main/'+mod.abilities[0].srcEntry).includes(page))
  assert.equal(json('build-profile.json5').modules[0].name,mod.name)
  assert.match(read('AppScope/resources/base/media/app_icon.svg'),/<svg/)
})

test('native model overrides are new-task-only and never carry a service tier', () => {
  const next = {...active,modelSelectionMode:'nextTurn',capabilities:{...active.capabilities,model:true}}
  const c = {op:'start',threadId:next.id,text:'demo',model:'test',effort:'high'}
  assert.ok(canCommand(next,c))
  for (const bad of [{effort:''},{model:undefined},{op:'model'},{serviceTier:'priority'}]) {
    assert.equal(canCommand(next,{...c,...bad}),false)
  }
  const legacy = {...next,modelSelectionMode:undefined}
  assert.equal(canCommand(legacy,c),false)
  assert.ok(canCommand(legacy,{op:'model',threadId:next.id,model:'test',effort:'high',serviceTier:'priority'}))
  assert.equal(canCommand({...next,activeTurnId:'turn'},{...c,op:'steer',turnId:'turn'}),false)
})

test('answers keep every question, allow only one choice, and preserve string or numeric IDs', () => {
  const form = {id:'42',turnId:'turn',kind:'async',questions:[
    {id:'1',options:[{label:'手机'},{label:'电脑'}]},
    {id:'2',options:[{label:'a'}],isOther:true},
    {id:'3',isSecret:true,options:[]}
  ]}
  const t = {...active,activeTurnId:'turn',questions:[form],capabilities:{answer:true,steer:true}}
  assert.equal(formAnswers(form,['手机','a']),undefined)
  assert.equal(formAnswers(form,['不在选项中','a','b']),undefined)
  assert.equal(formAnswers(form,['手机','a',' ']),undefined)
  const values = ['手机','自填','临时输入']
  const answers = formAnswers(form,values)
  assert.deepEqual(Object.values(answers).map(v=>v.answers),values.map(v=>[v]))
  const c = {op:'answer',requestId:'42',turnId:'turn',threadId:t.id,answers}
  assert.ok(canCommand(t,c))
  for (const edit of [{turnId:'gone'},{requestId:42},{answers:{...answers,1:{answers:['手机','电脑']}}}]) {
    assert.equal(canCommand(t,{...c,...edit}),false)
  }
  for (const change of [{submitting:true},{readOnly:true}]) {
    assert.equal(canCommand({...t,questions:[{...form,...change}]},c),false)
  }
  const approval = {id:42,turnId:'turn',kind:'command',decisions:['accept','cancel']}
  const a = {...active,activeTurnId:'turn',approvals:[approval],capabilities:{approvals:true}}
  const reply = {op:'approve',threadId:a.id,requestId:42,turnId:'turn',decision:'accept'}
  assert.ok(canCommand(a,reply))
  for (const edit of [{decision:'decline'},{requestId:'42'},{turnId:'gone'}]) {
    assert.equal(canCommand(a,{...reply,...edit}),false)
  }
})

test('queue removal, compact, interrupt and uploads honor current controls', () => {
  const caps = {start:true,steer:true,compact:true,queue:true,attachments:true,skills:true,interrupt:true}
  const busy = {...active,capabilities:caps,activeTurnId:'running',queuedMessages:[{id:'a',removable:true}]}
  const interrupt = {op:'interrupt',threadId:active.id,turnId:'running'}
  assert.ok(canCommand(busy,interrupt))
  assert.equal(canCommand({...busy,activeTurnId:'other'},interrupt),false)
  const compact = {op:'compact',threadId:active.id}
  assert.equal(canCommand(busy,compact),false)
  assert.ok(canCommand({...active,capabilities:caps},compact))
  const remove = {op:'queue-remove',messageId:'a',threadId:active.id}
  assert.ok(canCommand(busy,remove))
  assert.equal(canCommand({...busy,queuedMessages:[{id:'a',removable:false}]},remove),false)
  const upload = {op:'queue',text:'',attachmentIds:['a'.repeat(36)],threadId:active.id}
  assert.equal(canCommand(busy,upload),false)
  assert.ok(canCommand({...busy,capabilities:{...caps,queueAttachments:true}},upload))
  assert.equal(canCommand(busy,{...upload,op:'steer',turnId:'running',attachmentIds:['../../bad']}),false)
  for (const op of ['queue','queue-remove','compact','model','answer','approve','new-thread','interrupt']) {
    assert.ok(validProfile({...profile,pending:{...pending,op}}))
  }
  assert.equal(validProfile({...profile,pending:{...pending,op:'unknown'}}),false)
})

test('render user images, compact tool groups, approved answers and safe Markdown links', () => {
  const file = {id:'a'.repeat(64),name:'shot.png',kind:'image'}
  const tool = {type:'tool',toolType:'imageView',title:'查看图片',files:[file]}
  const rows = lines({timeline:[
    {type:'user',text:'# Files mentioned by the user:\n## shot.png: /private/a\n## My request:\n说明\n',files:[file]},
    tool,tool,{type:'tool',title:'执行命令',toolType:'commandExecution',input:'echo ok',output:'ok'},
    {type:'user',text:'<send_user_message_question_reply>[{"question":"设备","answer":"手机"}]</send_user_message_question_reply>'}
  ]})
  assert.equal(rows[0].text,'说明')
  assert.equal(rows[0].files[0].kind,'image')
  assert.equal(rows[1].text,'已查看 2 张图像')
  assert.equal(rows[2].tools[0].output,'ok')
  assert.equal(rows[3].text,'设备\n手机')
  const blocks = markdown('## 标题\n**检查** [#2](https://example.org/2) [bad](file:///etc/passwd)\n```js\n  fn()\n```')
  assert.equal(blocks[0].kind,'heading')
  assert.deepEqual(blocks[1].parts.filter(p=>p.href),[{text:'#2',href:'https://example.org/2',style:'link'}])
  assert.equal(blocks[2].text,'  fn()')
  assert.equal(markdown('![远程图片](https://example.org/p.png)')[0].parts[0].href,undefined)
})

test('activity labels use the desktop phase boundaries, time omits zero units', () => {
  const tool = {type:'tool',title:'读取文件',toolType:'commandExecution',input:'',output:''}
  const rows = lines({timeline:[
    {...tool,activityLabel:'正在核对测试',activityGroup:1},
    {...tool,activityLabel:'正在核对测试',activityGroup:1},
    {...tool,activityLabel:'已验证接口',activityGroup:2},
    {type:'tool',title:'子代理已完成',toolType:'subAgentActivity',agentName:'Verify issues',action:'completed'}
  ]})
  assert.equal(rows.length,3)
  assert.equal(rows[0].tools.length,2)
  assert.equal(rows[0].text,'正在核对测试')
  assert.equal(rows[1].text,'已验证接口')
  assert.match(rows[2].text,/Verify issues 已完成/)
  assert.equal(elapsed(-50),'0秒')
  assert.equal(elapsed(3600000),'1小时')
  assert.equal(elapsed(86461000),'1天 1分钟 1秒')
})

test('pending controls require a live matching turn even when stale cards survive a reconnect', () => {
  const t = {...active,activeTurnId:'changed',capabilities:{approvals:true,answer:true,queue:true},
    approvals:[{id:0,turnId:'old',decisions:['accept']}],questions:[{id:'q',turnId:'old',questions:[{id:'input'}]}]}
  assert.equal(canCommand(t,{op:'approve',threadId:t.id,turnId:'old',requestId:0,decision:'accept'}),false)
  assert.equal(canCommand(t,{op:'answer',threadId:t.id,turnId:'old',requestId:'q',answers:{input:{answers:['ok']}}}),false)
  assert.equal(canCommand(t,{op:'queue',threadId:t.id,text:'wait'}),false)
})

test('ET import is separate from desktop pairing and rejects conflicting addresses', () => {
  const address = normalizeAddress('192.0.2.1')
  assert.equal(address,'https://192.0.2.1:9443')
  const net = {name:'fixture',secret:'sample',peers:'tcp://gateway.example:11010',cidr:'192.0.2.2/24'}
  const invitationData = {...qr,networkMode:'easytier',easytier:net}
  assert.deepEqual(invitation(JSON.stringify(invitationData)),qr)
  checkInvitationNetwork(JSON.stringify(invitationData))
  assert.throws(()=>checkInvitationNetwork(JSON.stringify({...invitationData,networkMode:'lan'})))
  assert.throws(()=>checkInvitationNetwork(JSON.stringify({...invitationData,easytier:{...net,cidr:undefined,dhcp:true}})))
  assert.equal(networkFromQR(JSON.stringify(invitationData)).cidr,net.cidr)
  assert.equal(networkFromQR(JSON.stringify({...invitationData,networkMode:'lan'})),undefined)
  for (const change of [{cidr:'192.0.2.1/24'},{cidr:'192.0.3.2/24'},{cidr:'192.0.2.255/24'},
    {dhcp:true},{peers:'tcp://192.0.2.20:11010'},{peers:'tcp://bad.example:65536'}]) {
    assert.throws(()=>checkedNetwork({...net,...change},address))
  }
})

test('ET port forwarding binds only to loopback, keeps TLS target, escapes TOML text and disables tun', () => {
  const address = 'https://192.0.2.1:9443'
  const net = {name:'fixture',secret:'test"\n[[peer]]\n',peers:'tcp://relay.example:11010',dhcp:true}
  const config = configFor(net,address,'example',43001)
  assert.ok(config.includes('bind_addr = "127.0.0.1:43001"'))
  assert.ok(config.includes('dst_addr = "192.0.2.1:9443"'))
  assert.ok(config.includes('no_tun = true'))
  assert.ok(config.includes('enable_encryption = true'))
  assert.ok(config.includes('network_secret = ' + JSON.stringify(net.secret)))
  assert.equal(config.split('\n').filter(line=>line==='[[peer]]').length,1)
  assert.throws(()=>configFor(net,address,'example',0))
})

test('Android-compatible effort tracks keep Persistent separate and preserve an active Max', () => {
  const all = ['low','medium','high','xhigh','max','ultra','persistent']
  const regular = steps(all,'high',true)
  assert.deepEqual(regular,['low','medium','high','xhigh','ultra'])
  assert.deepEqual(steps(all,'max',true),all.slice(0,-1))
  assert.deepEqual(steps(all,'max',false),all)
  assert.deepEqual(steps(all,'high',false),[...regular,'persistent'])
  assert.equal(stepIndex(regular,'persistent'),regular.length-1)
  assert.equal(stepIndex(['high'],'xhigh'),0)
  assert.equal(initialEffort(regular,'medium','high'),'medium')
  assert.equal(initialEffort(regular,'persistent','high'),'high')
  assert.equal(initialEffort(regular,'persistent','max'),'low')
})

test('Android-compatible display names, effort captions and composer anchoring', () => {
  assert.equal(modelName('gPt-6.3-aSTRa','null'),'GPT-6.3 Astra')
  assert.equal(modelName('ignored','gpt-6.3-terra'),'GPT-6.3 Terra')
  assert.equal(modelName('auto'),'自动')
  assert.equal(modelName('gpt-5.4-mini',' GPT-5.4 mini '),'GPT-5.4 mini')
  assert.deepEqual(['none','minimal','low','medium','high','xhigh','max','ultra','persistent'].map(effortLabel),
    ['无','极低','轻度','中','高','极高','Max','Ultra','Persistent'])
  assert.equal(menuWidth(390,true),256)
  assert.equal(menuWidth(390,false),320)
  assert.equal(menuLeft(390,332,true),76)
  assert.equal(menuLeft(390,252,true),9)
  assert.equal(menuWidth(270,true),246)
  assert.ok(menuLeft(270,255,false)+menuWidth(270,false)<=258)
})
