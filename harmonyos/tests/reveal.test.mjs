import assert from 'node:assert/strict'
import test from 'node:test'
import { TimelineRows, revealTurn } from '../entry/src/main/ets/gateway/Protocol.ts'
import { markdown, ReplyReveal } from '../entry/src/main/ets/gateway/Markdown.ts'

const turn = (...timeline) => ({id:'t', status:'inProgress', timeline})
const reply = (text, props = {}) => ({type:'message', id:'r', text, ...props})
const body = (stream, time) => {
  stream.advance(time)
  return stream.frame(time).flatMap(block => block.parts.map(part => part.text)).join('')
}

test('initial and resynced timelines stay still, then only a live prefix extension reuses its component', () => {
  const view = new TimelineRows()
  const first = view.update([turn(reply('初始'))], 't')[0]
  assert.equal(first.start, undefined)
  const more = view.update([turn(reply('初始追加'))], 't')[0]
  assert.equal(more.start.prefix, '初始')
  assert.notEqual(first.key, more.key)
  const next = view.update([turn(reply('初始追加内容'))], 't')[0]
  assert.equal(next.key, more.key)
  assert.equal(next.line.text, '初始追加内容')
  const rewrite = view.update([turn(reply('修订'))], 't')[0]
  assert.notEqual(next.key, rewrite.key)
  assert.equal(rewrite.start, undefined)
  const changed = view.update([turn(reply('修订后', {id:'another'}))], 't')[0]
  assert.equal(changed.start, undefined)
  const filled = view.update([turn(reply('较早消息'), reply('修订后补充', {id:'another'}))], 't')
  assert.equal(filled[1].start, undefined)
  view.clear()
  assert.equal(view.update([turn(reply('修订后重新打开'))], 't')[0].start, undefined)
  assert.equal(view.update([turn(reply('修订后重新打开重连'))])[0].start, undefined)
})

test('only the active assistant tail can grow, including its first text after a running snapshot', () => {
  const view = new TimelineRows()
  const user = {type:'user', text:'提问'}
  const tool = {type:'tool', toolType:'exec', title:'已运行命令'}
  view.update([turn(user)])
  const rows = view.update([turn(user, tool, reply('第一段'))], 't')
  assert.deepEqual(rows.map(row => row.start?.prefix), [undefined, undefined, ''])
  const next = view.update([turn(user, tool, reply('第一段'), tool)], 't')
  assert.ok(next.every(row => !row.start))
  assert.notEqual(next[2].key, rows[2].key)
  for (const item of [user, tool, reply('选择', {delivery:'async'}), reply('选择', {questions:[{}]}),
    reply('失败', {status:'failed'}), reply('已停止', {status:'interrupted'}), reply('附件', {files:[{id:'a'.repeat(64), name:'f'}]})]) {
    view.clear()
    view.update([turn()])
    assert.equal(view.update([turn(item)], 't')[0].start, undefined)
  }
})

test('interruption, disconnect and disable deselect an animated row even with unchanged text', () => {
  for (const status of ['completed', 'interrupted', 'failed', 'inProgress']) {
    const view = new TimelineRows()
    const running = turn(reply('回答'))
    view.update([turn()])
    const first = view.update([running], 't')[0]
    const finish = view.update([status === 'inProgress' ? running : {...running, status}], '')[0]
    assert.ok(first.start)
    assert.equal(finish.start, undefined)
    assert.notEqual(first.key, finish.key)
    assert.equal(finish.line.text, '回答')
  }
})

test('33 ms batches respect emoji, combining characters, flags and variation selectors', () => {
  const clusters = ['中','👨‍👩‍👧‍👦','🇨🇳','👍🏾','e\u0301','3️⃣','𠮷','文']
  const stream = new ReplyReveal('已有')
  stream.append('已有' + clusters.join(''), 0)
  for (let i = 0; i < clusters.length; i++) {
    const expected = '已有' + clusters.slice(0, i+1).join('')
    assert.equal(body(stream, 33*i), expected)
    assert.equal(body(stream, 33*i+32), expected)
    assert.equal(stream.frame(33*i)[0].parts[0].alpha, undefined)
  }
  const done = (clusters.length - 1) * 33 + 220
  assert.equal(stream.advance(done), false)
  assert.deepEqual(stream.frame(done), markdown('已有' + clusters.join('')))
})

test('later packets do not restart playback, stalls catch up and stop restores the exact Markdown', () => {
  const stream = new ReplyReveal('')
  stream.append('正在', 0)
  assert.equal(body(stream, 0), '正')
  stream.append('正在检', 15)
  assert.equal(body(stream, 20), '正')
  assert.equal(body(stream, 50), '正在')
  assert.equal(body(stream, 100), '正在检')
  const source = '正在检**查**[链接](https://example.org)与`文本`'
  stream.append(source, 400)
  assert.equal(body(stream, 450), '正在检查链')
  const spans = stream.frame(450)[0].parts
  assert.equal(spans.at(-2).style, 'strong')
  assert.equal(spans.at(-1).href, 'https://example.org')
  stream.finish()
  assert.deepEqual(stream.frame(451), markdown(source))
  stream.append('改写', 460)
  assert.equal(stream.advance(460), false)
  assert.deepEqual(stream.frame(460), markdown('改写'))
})

test('code, tables and Markdown rewrites render directly without a partial fence', () => {
  for (const src of ['```js\nfoo()\n```','|左|右|\n|A|B|']) {
    const stream = new ReplyReveal('')
    stream.append(src, 0)
    assert.equal(stream.advance(0), false)
    assert.deepEqual(stream.frame(0), markdown(src))
  }
  const stream = new ReplyReveal('**部分')
  stream.append('**部分文本**', 0)
  assert.equal(stream.advance(0), false)
  assert.deepEqual(stream.frame(0), markdown('**部分文本**'))
})

test('commentary fades the new suffix for 150 ms without truncation and never animates a history snapshot', () => {
  const view = new TimelineRows()
  const note = text => reply(text, {phase:'commentary'})
  assert.equal(view.update([turn(note('进度'))], 't')[0].start, undefined)
  const row = view.update([turn(note('进度说明已更新'))], 't')[0]
  const stream = new ReplyReveal(row.start.prefix, row.line.phase === 'commentary')
  stream.append(row.line.text, 0)
  assert.equal(body(stream, 0), '进度说明已更新')
  const [old, added] = stream.frame(0)[0].parts
  assert.equal(old.alpha, undefined)
  assert.ok(added.alpha > 0 && added.alpha < 255)
  assert.equal(stream.advance(149), true)
  assert.equal(stream.advance(150), false)
  assert.deepEqual(stream.frame(150), markdown(row.line.text))
})

test('new paragraphs keep the earlier backlog and never animate code contents', () => {
  const stream = new ReplyReveal('')
  const source = '第一段文字\n```js\nhello()\n```\n**新的**段落'
  stream.append('第一段文字', 0)
  assert.equal(body(stream, 0), '第')
  stream.append(source, 50)
  assert.equal(body(stream, 50), '第一')
  assert.equal(stream.frame(50).length, 1)
  assert.equal(body(stream, 132), '第一段文字')
  assert.equal(stream.frame(132)[1].text, 'hello()')
  assert.equal(body(stream, 165), '第一段文字新')
  assert.deepEqual(stream.advance(600), false)
  assert.deepEqual(stream.frame(600), markdown(source))
})

test('an emoji or accent extended by a later packet stays one styled span', () => {
  for (const [partial, whole] of [['👩', '👩🏽‍💻'], ['🇨','🇨🇳'], ['e','e\u0301'], ['👨‍', '👨‍👦']]) {
    const stream = new ReplyReveal('')
    stream.append(partial, 0)
    assert.equal(body(stream, 0), partial)
    stream.append(whole + '好', 50)
    assert.equal(body(stream, 50), whole + '好')
    assert.equal(stream.frame(50)[0].parts[0].text, whole)
  }
})

const thread = (turn, extra={}) => ({
  id:'thread', ready:true, historyReady:true, turns:[turn],
  activeTurnId:turn.status === 'inProgress' ? turn.id : '', ...extra
})
const completed = (...items) => ({...turn(...items), status:'completed'})
const publish = (view, previous, current, live=true) =>
  view.update(current.turns, revealTurn(previous, current, live))?.at(-1)

test('a one-packet final, even with activeTurnId cleared, grows only after observing the running turn', () => {
  const user = {type:'user', text:'提问'}
  const running = thread(turn(user))
  for (const closed of [true, false]) {
    const view = new TimelineRows()
    publish(view, undefined, running, false)
    const item = reply('整段终稿', {final:true, completedAtMs:100, phase:'final_answer'})
    const final = thread(closed ? completed(user, item) : turn(user, item))
    const first = publish(view, running, final)
    assert.equal(first.start.prefix, '')
    const stream = new ReplyReveal(first.start.prefix)
    stream.append(first.line.text, 0)
    assert.equal(body(stream, 0), '整')
    assert.equal(body(stream, 66), '整段终')
    const same = thread(completed(user, item))
    const duplicate = publish(view, final, same)
    assert.equal(duplicate, first)
    assert.equal(publish(view, same, thread(completed(user, item))), first)
    assert.equal(body(stream, 99), '整段终稿')
    assert.equal(stream.advance(320), false)
    assert.equal(publish(view, same, thread(completed(user, item))), first)
  }
})

test('completion carries an unfinished reply across the final phase and never restarts its clock', () => {
  const view = new TimelineRows()
  const start = thread(turn())
  const live = thread(turn(reply('前半段仍未展示')))
  const source = '前半段仍未展示，继续显示**后半段**'
  const done = thread(completed(reply(source, {phase:'final_answer', completedAtMs:123})))
  publish(view, undefined, start)
  const first = publish(view, start, live)
  const stream = new ReplyReveal(first.start.prefix)
  stream.append(first.line.text, 0)
  assert.equal(body(stream, 33), '前半')
  const final = publish(view, live, done)
  assert.equal(final.key, first.key)
  stream.append(final.line.text, 50)
  assert.equal(body(stream, 50), '前半')
  assert.equal(body(stream, 66), '前半段')
  assert.equal(body(stream, 99), '前半段仍')
  assert.equal(stream.advance(900), false)
  assert.deepEqual(stream.frame(900), markdown(source))
  const rewrite = publish(view, done, thread(completed(reply('改写结果'))))
  assert.equal(rewrite.start, undefined)
})

test('history, reconnects, selection changes, pending requests and stopped runs never start a terminal animation', () => {
  const running = thread(turn())
  const done = thread(completed(reply('结果', {final:true})))
  const history = new TimelineRows()
  assert.equal(publish(history, undefined, done).start, undefined)
  assert.equal(publish(history, done, thread(completed(reply('结果', {final:true})))).start, undefined)
  for (const previous of [undefined, {...running, ready:false}, {...running, id:'other'},
    {...running, activeTurnId:''}, {...running, historyReady:false}, thread({...turn(),id:'other'})]) {
    assert.equal(revealTurn(previous, done, true), '')
  }
  for (const current of [{...done, ready:false}, {...done, historyReady:false}, {...done, connectionMode:'offline'},
    {...done, activeTurnId:'other'}, {...done, questions:[{}]}, {...done, approvals:[{}]},
    {...done, attentionRequests:[{}]}, thread({...turn(), status:'interrupted'}), thread({...turn(), status:'failed'})]) {
    assert.equal(revealTurn(running, current, true), '')
  }
  assert.equal(revealTurn(running, done, false), '')
})

test('a 200-character response and an oversized packet pace the entire backlog through the last frame', () => {
  for (const count of [200, 1000, 5000]) {
    const source = '字'.repeat(count)
    const stream = new ReplyReveal('')
    stream.append(source, 0)
    assert.equal(body(stream, 0), '字')
    let now = 0, previous = 1
    const ticks = []
    while (previous < count && now < 6000) {
      now += stream.delay(now)
      const shown = body(stream, now).length
      ticks.push(shown - previous)
      previous = shown
    }
    assert.equal(previous, count)
    assert.ok(now >= 4000 && now <= 5780)
    assert.ok(Math.min(...ticks) >= 1)
    assert.ok(Math.max(...ticks) - Math.min(...ticks) <= 1)
    if (count === 200) assert.ok(ticks.every(step => step === 1))
    assert.equal(stream.advance(now + 220), false)
    assert.deepEqual(stream.frame(now + 220), markdown(source))
  }
})
