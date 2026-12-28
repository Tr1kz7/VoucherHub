import { createServer } from 'node:http'
import { readFile } from 'node:fs/promises'
import { setTimeout as wait } from 'node:timers/promises'
import { pathToFileURL } from 'node:url'

const files = new Map([['/', ['index.html', 'text/html']], ['/app.js', ['app.js', 'text/javascript']], ['/style.css', ['style.css', 'text/css']]])
const types = new Set(['LOGIN_SMS', 'SECKILL_SMS'])
const modes = new Set(['normal', 'slow', 'fail', 'timeout'])
const requestId = /^[\w-]{1,80}$/
const day = 86400000

export function createGateway({ slow = 1500, timeout = 4500, now = Date.now } = {}) {
  let messages = []
  const faults = new Map()
  const events = []
  let inFlight = 0

  function prune() {
    const t = now()
    messages = messages.filter(sms => t - sms.at < (sms.type === 'LOGIN_SMS' ? 120000 : day))
    for (const [key, rule] of faults) if (rule.until <= t) faults.delete(key)
    while (events.length && events[0].at <= t - day) events.shift()
  }

  function record({ phone, type, id }, status) {
    events.push({ phone, type, id, status, at: now() })
    if (events.length > 2000) events.shift()
  }

  async function accept(sms) {
    const key = sms.phone + ':' + sms.type
    const mode = faults.get(key)?.mode
    faults.delete(key)
    if (mode === 'slow') await wait(slow)
    if (mode === 'fail') {
      record(sms, 'failed')
      return 503
    }
    // 登录请求超时不收件，防止显示后端未缓存的验证码。订单超时模拟回执丢失。
    if (mode === 'timeout' && sms.type === 'LOGIN_SMS') {
      record(sms, 'timeout')
      await wait(timeout)
      return 504
    }
    messages.push({ ...sms, at: now() })
    if (messages.length > 1000) messages.shift()
    record(sms, mode === 'timeout' ? 'lost' : mode === 'slow' ? 'slow' : 'delivered')
    if (mode === 'timeout') await wait(timeout)
    return 200
  }

  const server = createServer(async (req, res) => {
    res.setHeader('Cache-Control', 'no-store')
    res.setHeader('Content-Security-Policy', "default-src 'self'; frame-ancestors 'none'; base-uri 'none'")
    res.setHeader('Referrer-Policy', 'no-referrer')
    function reply(status, data = {}) {
      res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' })
      res.end(JSON.stringify(data))
    }
    try {
      const host = req.headers.host
      const port = server.address().port
      if (![ '127.0.0.1:' + port, 'localhost:' + port ].includes(host) ||
          (req.headers.origin && req.headers.origin !== 'http://' + host)) return reply(403)
      if (req.method === 'GET' && req.url === '/health') {
        return reply(200, { service: 'hmdp-mock-sms', statusLookup: true })
      }
      if (req.method === 'GET' && files.has(req.url)) {
        const [name, mime] = files.get(req.url)
        const body = await readFile(new URL(name, import.meta.url))
        res.writeHead(200, { 'Content-Type': mime + '; charset=utf-8' })
        return res.end(body)
      }
      if (req.method !== 'POST' || !['/send', '/inbox', '/fault', '/status'].includes(req.url)) return reply(404)
      if (req.headers['content-type']?.split(';')[0] !== 'application/json') return reply(415)
      const chunks = []
      let length = 0
      for await (const chunk of req) {
        if ((length += chunk.length) > 4096) return reply(413)
        chunks.push(chunk)
      }
      const { phone, type, mode, id, content } = JSON.parse(Buffer.concat(chunks).toString())
      prune()
      if (req.url === '/status') {
        if (typeof id !== 'string' || !requestId.test(id)) return reply(400)
        const history = events.filter(event => event.id === id && event.type === 'SECKILL_SMS')
        if (history.some(event => ['delivered', 'slow', 'lost'].includes(event.status))) {
          return reply(200, { status: 'ACCEPTED' })
        }
        return reply(200, { status: history.some(event => event.status === 'failed') ? 'NOT_ACCEPTED' : 'UNKNOWN' })
      }
      if (typeof phone !== 'string' || !/^1[3-9]\d{9}$/.test(phone)) return reply(400)
      if (req.url === '/inbox') {
        const mine = item => item.phone === phone
        return reply(200, {
          messages: messages.filter(mine).reverse().slice(0, 50),
          events: events.filter(mine).reverse().slice(0, 20),
          rules: [...types].map(type => ({ type, mode: faults.get(phone + ':' + type)?.mode || 'normal' }))
        })
      }
      if (!types.has(type)) return reply(400)
      if (req.url === '/fault') {
        if (!modes.has(mode)) return reply(400)
        const key = phone + ':' + type
        if (mode === 'normal') faults.delete(key)
        else if (faults.size < 500) faults.set(key, { mode, until: now() + 600000 })
        else return reply(429)
        return reply(200)
      }
      if (typeof id !== 'string' || !requestId.test(id) ||
          typeof content !== 'string' || !content || content.length > 500) return reply(400)
      if (inFlight >= 128) {
        record({ phone, type, id }, 'failed')
        return reply(503, { accepted: false, status: 'NOT_ACCEPTED' })
      }
      inFlight++
      try {
        const status = await accept({ phone, type, id, content })
        if (status === 503) return reply(503, { accepted: false, status: 'NOT_ACCEPTED' })
        return reply(status, { accepted: status === 200 })
      } finally { inFlight-- }
    } catch { reply(400) }
  })
  const timer = setInterval(prune, 10000).unref()
  server.on('close', () => clearInterval(timer))
  return server
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  createGateway().listen(8092, '127.0.0.1', () => console.log('模拟短信收件箱 http://127.0.0.1:8092/'))
}
