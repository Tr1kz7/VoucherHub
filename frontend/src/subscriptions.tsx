import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { Check, Plus, Store } from 'lucide-react'
import { api, errorText, type Id } from './api'
import { useSession } from './session'
import { LoadState, useLoginRedirect, useResource } from './ui'

export function ShopFollow({ id }: { id: Id }) {
  const { signedIn } = useSession()
  const login = useLoginRedirect()
  const path = '/subscriptions/shops/' + id
  const state = useResource<boolean>(signedIn ? path : undefined)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function toggle() {
    if (!signedIn) { login(); return }
    setBusy(true)
    setError('')
    try {
      await api(path, { method: state.data ? 'DELETE' : 'PUT' })
      state.reload()
    } catch (e) { setError(errorText(e)) }
    finally { setBusy(false) }
  }
  return <div>
    <button type="button" aria-pressed={!!state.data} className={state.data ? 'button secondary' : 'button'}
      disabled={busy || state.loading} onClick={toggle}>
      {state.data ? <Check size={16} /> : <Plus size={16} />}{state.data ? '已关注' : '关注商铺'}
    </button>
    {(error || state.error) && <p className="error" role="alert">{error || state.error}</p>}
  </div>
}

export function ShopSubscriptions() {
  const shops = useResource<{ id: Id; name: string }[]>('/subscriptions/shops')
  return <section className="stack">
    <p className="muted">绑定邮箱后，关注的商铺上架秒杀券时会邮件提醒你。<Link className="text-button" to="/me/details">管理邮箱</Link></p>
    <LoadState result={shops}>{items => items.length ? items.map(shop =>
      <Link className="panel text-button" key={shop.id} to={'/shops/' + shop.id}><Store size={17} />{shop.name}</Link>
    ) : <Link to="/shops" className="text-button">还没有关注商铺，去逛逛</Link>}</LoadState>
  </section>
}

export function EmailSettings() {
  const path = '/subscriptions/email'
  const current = useResource<{ email: string }>(path)
  const [email, setEmail] = useState('')
  const [code, setCode] = useState('')
  const [error, setError] = useState('')
  const [message, setMessage] = useState('')
  const [seconds, setSeconds] = useState(0)
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    if (!seconds) return
    const timer = setTimeout(() => setSeconds(seconds - 1), 1000)
    return () => clearTimeout(timer)
  }, [seconds])
  async function change(method: 'POST' | 'PUT' | 'DELETE') {
    setBusy(true)
    setMessage('')
    setError('')
    try {
      const result = await api<{ simulated: boolean } | undefined>(method === 'POST' ? path + '/code' : path,
        { method, body: method === 'DELETE' ? undefined : { email, code } })
      if (method === 'POST') {
        setSeconds(60)
        setMessage(result?.simulated ? '本地模拟邮件，请在后端日志中查看 BIND_EMAIL 验证码。' : '验证码已发送，5 分钟内有效。')
      } else {
        setEmail('')
        setCode('')
        current.reload()
        setMessage(method === 'PUT' ? '邮箱已绑定' : '邮箱已解绑')
      }
    } catch (e) { setError(errorText(e)) }
    finally { setBusy(false) }
  }
  return <section className="section panel editor">
    <h2>秒杀券上架提醒</h2>
    <p className="muted">绑定邮箱后，关注的商铺上架秒杀券时会发邮件给你。取消关注或解绑邮箱即可停止接收。</p>
    <LoadState result={current}>{item => item.email ? <>
      <strong>{item.email}</strong>
      <button className="button secondary" disabled={busy} onClick={() => change('DELETE')}>解绑邮箱</button>
    </> : <>
      <label className="field">收件邮箱<input type="email" autoComplete="email" value={email}
        onChange={e => setEmail(e.target.value.trim())} /></label>
      <div className="field">
        <label htmlFor="mail-code">邮箱验证码</label>
        <div className="inline-field">
          <input id="mail-code" inputMode="numeric" maxLength={6} value={code} onChange={e => setCode(e.target.value.replace(/\D/g, ''))} />
          <button className="button secondary" disabled={busy || !!seconds || !email} onClick={() => change('POST')}>
            {seconds ? seconds + 's 后重发' : '发送验证码'}
          </button>
        </div>
      </div>
      <button className="button" disabled={busy || !email || code.length !== 6} onClick={() => change('PUT')}>验证并绑定</button>
    </>}</LoadState>
    {error && <p className="error" role="alert">{error}</p>}
    {message && <p className="success" role="status">{message}</p>}
  </section>
}
