const $ = id => document.getElementById(id)
const typeNames = { LOGIN_SMS: '登录验证码', SECKILL_SMS: '秒杀成功' }
const outcomes = { failed: '发送失败', timeout: '超时未送达', lost: '送达后超时', slow: '延迟送达', delivered: '已送达' }
let phone = ''
let revision = 0
let previous = ''
const element = (tag, text, cls = '') => {
  const node = document.createElement(tag)
  node.textContent = text
  node.className = cls
  return node
}
const time = at => new Date(at).toLocaleTimeString('zh-CN', { hour12: false })

async function request(path, data) {
  const response = await fetch(path, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data), signal: AbortSignal.timeout(4000) })
  if (!response.ok) throw Error('请求失败')
  return response.json()
}

function message(item) {
  const row = element('article', '')
  const head = element('div', '')
  head.append(element('small', '券券通 · ' + typeNames[item.type]), element('time', time(item.at)))
  row.append(head, element('p', item.content))
  const code = item.type === 'LOGIN_SMS' && item.content.match(/\b\d{6}\b/)?.[0]
  if (code) {
    const actions = element('div', '')
    const copy = element('button', '复制验证码', 'link')
    copy.onclick = async () => {
      try {
        await navigator.clipboard.writeText(code)
        copy.textContent = '已复制'
        setTimeout(() => { copy.textContent = '复制验证码' }, 2000)
      } catch { copy.textContent = '请手动复制' }
    }
    actions.append(element('span', code, 'code'), copy)
    row.append(actions)
  }
  return row
}

function empty(title, hint) {
  const box = element('div', '', 'empty')
  box.innerHTML = '<svg viewBox="0 0 64 52" aria-hidden="true"><rect x="5" y="8" width="54" height="38" rx="6"/><path d="m6 12 23 18q3 2 6 0l23-18M7 43l16-17m34 17L41 26"/></svg>'
  box.append(element('strong', title), element('span', hint))
  $('messages').replaceChildren(box)
}

function render(data) {
  $('messages').replaceChildren(...data.messages.map(message))
  if (!data.messages.length) empty('暂无短信', '收到新短信后会自动显示在这里')
  $('events').replaceChildren(...data.events.map(item => {
    const row = element('div', '', 'event')
    row.append(element('time', time(item.at)), element('span', typeNames[item.type]),
      element('b', outcomes[item.status], ['failed','lost','timeout'].includes(item.status) ? 'warn' : ''))
    return row
  }))
  if (!data.events.length) $('events').append(element('p', '暂无投递记录'))
  $('rules').replaceChildren(...data.rules.filter(r => r.mode !== 'normal').map(r =>
    element('p', typeNames[r.type] + ' · ' + $('mode').querySelector('option[value="' + r.mode + '"]').textContent)))
}

async function refresh() {
  if (!phone) return
  const current = ++revision
  try {
    const data = await request('/inbox', { phone })
    if (current !== revision) return
    $('state').textContent = '自动刷新中'
    $('state').className = ''
    const snapshot = JSON.stringify(data)
    if (previous !== snapshot) render(data)
    previous = snapshot
  } catch {
    if (current !== revision) return
    $('state').textContent = '连接中断，正在重试'
    $('state').className = 'off'
    previous = ''
    empty('暂时无法连接', '请检查本机模拟短信服务')
  }
}

function select(value) {
  phone = /^1[3-9]\d{9}$/.test(value) ? value : ''
  revision++
  previous = ''
  $('phone').value = phone
  $('number').textContent = phone ? phone.slice(0,3) + ' ' + phone.slice(3,7) + ' ' + phone.slice(7) : '收件记录'
  $('reload').disabled = !phone
  $('fault').querySelector('fieldset').disabled = !phone
  $('notice').textContent = ''
  $('rules').replaceChildren()
  $('events').replaceChildren(element('p', '暂无投递记录'))
  if (!phone) return empty('等待选择收件号码', '输入测试手机号，查看验证码和抢购通知')
  empty('正在查询', '')
  refresh()
}
$('search').onsubmit = e => {
  e.preventDefault()
  history.replaceState(null, '', '#' + $('phone').value)
  select($('phone').value)
}
$('fault').onsubmit = async e => {
  e.preventDefault()
  const selected = phone
  try {
    await request('/fault', { phone, type: $('type').value, mode: $('mode').value })
    if (selected !== phone) return
    $('notice').textContent = '已更新 ' + phone + ' 的模拟设置'
    refresh()
  } catch { $('notice').textContent = '设置失败，请重试' }
}
$('reload').onclick = refresh
window.onhashchange = () => select(location.hash.slice(1))
select(location.hash.slice(1))
document.addEventListener('visibilitychange', () => { if (!document.hidden) refresh() })
setInterval(() => { if (!document.hidden) refresh() }, 2000)
