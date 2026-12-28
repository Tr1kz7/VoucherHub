import test from 'node:test'
import assert from 'node:assert/strict'
import { once } from 'node:events'
import { createGateway } from './server.mjs'

const phone = '19900000000'
const order = { phone, type: 'SECKILL_SMS', id: 'notify-123', content: '订单 123' }
const login = { phone, type: 'LOGIN_SMS', id: 'login-1', content: '验证码 123456' }

async function fixture(t, timeout = 60) {
  let time = Date.now()
  const server = createGateway({ slow: 40, timeout, now: () => time })
  server.listen(0, '127.0.0.1')
  await once(server, 'listening')
  t.after(() => server.close())
  const base = 'http://127.0.0.1:' + server.address().port
  const post = (path, data, headers = {}, signal) => fetch(base + path, {
    method: 'POST', headers: { 'Content-Type': 'application/json', ...headers }, body: JSON.stringify(data), signal
  })
  return {
    health: async () => (await fetch(base + '/health')).json(),
    send: (sms, signal) => post('/send', sms, {}, signal),
    status: async id => (await post('/status', { id })).json(),
    fault: (mode, type = order.type) => post('/fault', { phone, type, mode }),
    inbox: async (number = phone) => (await post('/inbox', { phone: number })).json(),
    advance: ms => { time += ms },
    post
  }
}

test('按号码隔离，验证码到期后清除，订单保留一天', async t => {
  const { send, inbox, advance } = await fixture(t)
  await send(order)
  await send(login)
  assert.equal((await inbox()).messages.length, 2)
  assert.deepEqual((await inbox('19900000001')).messages, [])
  advance(120000)
  const result = await inbox()
  assert.equal(result.messages.length, 1)
  assert.ok(!JSON.stringify(result).includes(login.content))
  advance(86400000)
  assert.equal((await inbox()).messages.length, 0)
})

test('延迟期间同一订单的并发请求分别收件', async t => {
  const { send, inbox, fault } = await fixture(t)
  await fault('slow')
  const all = await Promise.all([send(order), send(order), send(order)])
  assert.ok(all.every(r => r.status === 200))
  const result = await inbox()
  assert.deepEqual(result.messages.map(m => m.id), [order.id, order.id, order.id])
  assert.deepEqual(result.events.map(e => e.status), ['slow', 'delivered', 'delivered'])
})

test('明确拒绝可查单，且不影响登录短信', async t => {
  const { send, fault, inbox, status } = await fixture(t)
  await fault('fail')
  assert.equal((await send(login)).status, 200)
  const rejected = await send(order)
  assert.equal(rejected.status, 503)
  assert.deepEqual(await rejected.json(), { accepted: false, status: 'NOT_ACCEPTED' })
  assert.deepEqual(await status(order.id), { status: 'NOT_ACCEPTED' })
  assert.deepEqual(await status(login.id), { status: 'UNKNOWN' })
  assert.equal((await inbox()).messages.length, 1)
  const retry = { ...order, id: 'notify-123-retry' }
  assert.equal((await send(retry)).status, 200)
  assert.deepEqual(await status(retry.id), { status: 'ACCEPTED' })
  assert.equal((await inbox()).messages.length, 2)
})

test('登录超时不展示未生效的验证码', async t => {
  const { send, fault, inbox } = await fixture(t)
  await fault('timeout', login.type)
  assert.equal((await send(login)).status, 504)
  assert.equal((await inbox()).messages.length, 0)
})

test('响应超时后可查到已受理，同一请求手动重发仍会再次收件', async t => {
  const { send, fault, inbox, status, advance, health } = await fixture(t, 600)
  assert.deepEqual(await health(), { service: 'hmdp-mock-sms', statusLookup: true })
  assert.deepEqual(await status(order.id), { status: 'UNKNOWN' })
  await fault('timeout')
  await assert.rejects(send(order, AbortSignal.timeout(200)), { name: 'TimeoutError' })
  assert.deepEqual(await status(order.id), { status: 'ACCEPTED' })
  assert.deepEqual((await inbox()).messages.map(m => m.id), [order.id])

  const retry = await send(order)
  assert.equal(retry.status, 200)
  assert.deepEqual(await retry.json(), { accepted: true })
  const result = await inbox()
  assert.deepEqual(result.messages.map(m => m.id), [order.id, order.id])
  assert.deepEqual(result.events.map(e => e.status), ['delivered', 'lost'])
  advance(86400000)
  assert.deepEqual(await status(order.id), { status: 'UNKNOWN' })
})

test('拒绝跨站请求和无效号码', async t => {
  const { post, send } = await fixture(t)
  assert.equal((await post('/inbox', { phone }, { Origin: 'https://example.org' })).status, 403)
  assert.equal((await send({ ...login, phone: '' })).status, 400)
})
