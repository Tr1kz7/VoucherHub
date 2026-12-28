import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate, NavLink, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { Bell, Check, ChevronRight, LogOut, MapPin, Pencil, Ticket, Users } from 'lucide-react'
import { api, dateTime, errorText, query, type Blog, type Feed, type FollowCounts, type InboxMessage, type Page, type User, type UserInfo } from './api'
import { FollowButton } from './blogs'
import { EmailSettings, ShopSubscriptions } from './subscriptions'
import { useSession } from './session'
import { Avatar, BlogCard, Empty, LoadState, PageHeading, useResource } from './ui'

export function LoginPage() {
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState('')
  const [seconds, setSeconds] = useState(0)
  const [sending, setSending] = useState(false)
  const [sentTo, setSentTo] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const { signIn } = useSession()
  const location = useLocation()
  const navigate = useNavigate()

  useEffect(() => {
    if (seconds < 1) return
    const timer = window.setTimeout(() => setSeconds(seconds - 1), 1000)
    return () => window.clearTimeout(timer)
  }, [seconds])

  async function send() {
    if (!/^1\d{10}$/.test(phone)) { setError('请输入有效的手机号'); return }
    setError('')
    setSending(true)
    try {
      const result = await api<{ simulated: boolean }>(query('/user/code', { phone }), { method: 'POST' })
      setSentTo(result?.simulated ? phone : '')
      setSeconds(60)
    } catch (error) { setError(errorText(error)) }
    finally { setSending(false) }
  }

  async function login(event: FormEvent) {
    event.preventDefault()
    setBusy(true)
    setError('')
    try {
      const token = await api<string>('/user/login', { method: 'POST', body: { phone, code } })
      signIn(token)
      const target = location.state?.from
      navigate(typeof target === 'string' && /^\/(?!\/)/.test(target) ? target : '/me', { replace: true })
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }
  return <section className="login">
    <h1>登录券券通</h1>
    <form className="panel editor" onSubmit={login}>
      <label className="field">手机号<input required type="tel" autoComplete="tel" maxLength={11} value={phone} onChange={(event) => setPhone(event.target.value.replace(/\D/g, ''))} /></label>
      <div className="field">
        <label htmlFor="code">验证码</label>
        <div className="inline-field">
          <input id="code" required inputMode="numeric" autoComplete="one-time-code" maxLength={6} value={code} onChange={(event) => setCode(event.target.value.replace(/\D/g, ''))} />
          <button type="button" className="button secondary" disabled={sending || seconds > 0} onClick={send}>{seconds > 0 ? `${seconds}s 后重发` : sending ? '发送中…' : '获取验证码'}</button>
        </div>
      </div>
      {error && <p className="error" role="alert">{error}</p>}
      {sentTo && <small role="status">验证码已发送，<a className="text-button" target="_blank" rel="noreferrer"
        href={'http://127.0.0.1:8092/#' + sentTo}>打开模拟短信收件箱 ↗</a></small>}
      <button type="submit" className="button" disabled={busy}>{busy ? '登录中…' : '登录'}</button>
    </form>
  </section>
}

function Notes({ path }: { path: string }) {
  const [page, setPage] = useState(1)
  const notes = useResource<Blog[]>(path + (path.includes('?') ? '&' : '?') + `current=${page}`)
  return <>
    <LoadState result={notes}>{(items) => items.length ? <div className="cards blog-grid">{items.map((blog) => <BlogCard key={blog.id} blog={blog} />)}</div> : <Empty text="暂无探店笔记" />}</LoadState>
    {(page > 1 || Boolean(notes.data?.length)) && <div className="pagination"><button className="button secondary" disabled={page === 1} onClick={() => setPage(page - 1)}>上一页</button><span>第 {page} 页</span><button className="button secondary" disabled={!notes.data?.length} onClick={() => setPage(page + 1)}>下一页</button></div>}
  </>
}

function FollowFeed() {
  const [startedAt] = useState(Date.now)
  const first = useResource<Feed>(query('/blog/of/follow', { lastId: startedAt, offset: 0 }))
  const [extra, setExtra] = useState<Blog[]>([])
  const [cursor, setCursor] = useState<Feed | null>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const active = cursor === undefined ? first.data : cursor
  async function more() {
    if (!active || busy) return
    setBusy(true)
    setError('')
    try {
      const next = await api<Feed | null>(query('/blog/of/follow', { lastId: active.minTime, offset: active.offset }))
      setExtra((current) => [...current, ...(next?.list || [])])
      setCursor(next === undefined ? null : next)
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }
  return <LoadState result={first} empty="关注的人还没有发布笔记">{(feed) => <>
    <div className="cards blog-grid">{[...feed.list, ...extra].map((blog) => <BlogCard key={blog.id} blog={blog} />)}</div>
    {error && <p className="error" role="alert">{error}</p>}
    {active && <div className="pagination"><button className="button secondary" disabled={busy} onClick={more}>{busy ? '加载中…' : '加载更多'}</button></div>}
  </>}</LoadState>
}

function UserCard({ user, info, counts, own }: { user: User; info?: UserInfo; counts?: FollowCounts; own?: boolean }) {
  const relations = own ? '/me/follows' : `/users/${user.id}/follows`
  return <div className="profile-card panel">
    <Avatar src={user.icon} name={user.nickName} />
    <div className="profile-copy">
      <h2>{user.nickName}</h2>
      {info?.introduce && <p>{info.introduce}</p>}
      {info?.city && <div className="shop-meta"><span><MapPin size={15} />{info.city}</span></div>}
      <nav className="profile-relations" aria-label="关注和粉丝">
        <Link to={`${relations}/following`}>关注{counts && <strong>{counts.following}</strong>}</Link>
        <Link to={`${relations}/followers`}>粉丝{counts && <strong>{counts.followers}</strong>}</Link>
      </nav>
    </div>
  </div>
}

export function FollowListPage() {
  const { id: profileId, kind } = useParams()
  const [params] = useSearchParams()
  const rawPage = Number(params.get('page') || 1)
  const page = Number.isInteger(rawPage) && rawPage > 0 && rawPage <= 2147483647 ? rawPage : 1
  const current = useResource<User>('/user/me')
  const id = profileId ?? current.data?.id
  const following = kind === 'following'
  const valid = following || kind === 'followers'
  const list = useResource<Page<User>>(valid && id ? query(`/follow/${kind}/${id}`, { current: page }) : undefined)
  if (!valid) return <Navigate to="/me" replace />
  if (!id) return <LoadState result={current}>{() => null}</LoadState>

  const base = profileId ? `/users/${profileId}/follows` : '/me/follows'
  const profile = !profileId || String(current.data?.id) === profileId ? '/me' : `/users/${profileId}`
  const pages = list.data?.pages ?? 0
  return <>
    <PageHeading title={following ? '关注' : '粉丝'} back={profile} />
    <nav className="filters relation-tabs" aria-label="关注关系">
      <NavLink className={({ isActive }) => isActive ? 'selected' : ''} to={`${base}/following`}>关注</NavLink>
      <NavLink className={({ isActive }) => isActive ? 'selected' : ''} to={`${base}/followers`}>粉丝</NavLink>
    </nav>
    <LoadState result={list}>{({ records }) => records.length ? (
      <ul className="relation-list">
        {records.map((person) => <li key={person.id}>
          <Link aria-label={person.nickName} to={String(person.id) === String(current.data?.id) ? '/me' : `/users/${person.id}`}>
            <Avatar src={person.icon} name={person.nickName} />
            <span>{person.nickName}</span>
            <ChevronRight size={18} aria-hidden="true" />
          </Link>
        </li>)}
      </ul>
    ) : <p className="muted" role="status">{following ? '暂无关注' : '暂无粉丝'}</p>}</LoadState>
    {(page > 1 || pages > 1) && <nav className="pagination" aria-label="列表分页">
      {page > 1 && <Link className="button secondary" to={query(`${base}/${kind}`, { page: page - 1 })}>上一页</Link>}
      <span>第 {page} 页</span>
      {page < pages && <Link className="button secondary" to={query(`${base}/${kind}`, { page: page + 1 })}>下一页</Link>}
    </nav>}
  </>
}

export function AccountPage({ details = false }: { details?: boolean }) {
  const user = useResource<User>('/user/me')
  const info = useResource<UserInfo>(user.data ? `/user/info/${user.data.id}` : undefined)
  const counts = useResource<FollowCounts>(user.data ? `/follow/counts/${user.data.id}` : undefined)
  const session = useSession()
  const navigate = useNavigate()
  const [tab, setTab] = useState<'notes' | 'following' | 'shops'>('notes')
  const [error, setError] = useState('')

  async function logout() {
    try { await session.signOut(); navigate('/') }
    catch (error) { setError(errorText(error)) }
  }
  return <>
    <PageHeading title={details ? '个人资料' : '个人中心'} back={details ? '/me' : undefined} />
    <LoadState result={user}>{(person) => <UserCard user={person} info={info.data} counts={counts.data} own />}</LoadState>
    {details && <EmailSettings />}
    {!details && <>
      <div className="account-actions profile-actions">
        <Link className="button" to="/inbox"><span className="nav-icon"><Bell size={18} />{session.hasUnread && <span className="unread-dot" role="img" aria-label="有未读通知" />}</span>通知</Link>
        <Link className="button secondary" to="/wallet"><Ticket size={18} />我的券包</Link>
        <Link className="button secondary" to="/blogs/new"><Pencil size={17} />发布笔记</Link>
        <Link className="button secondary" to="/me/details">个人资料</Link>
        <button className="button secondary" onClick={logout}><LogOut size={16} />退出登录</button>
      </div>
      {error && <p className="error" role="alert">{error}</p>}
      <nav className="filters" aria-label="个人动态">
        <button type="button" aria-pressed={tab === 'notes'} onClick={() => setTab('notes')}>我的笔记</button>
        <button type="button" aria-pressed={tab === 'following'} onClick={() => setTab('following')}>关注动态</button>
        <button type="button" aria-pressed={tab === 'shops'} onClick={() => setTab('shops')}>关注的商铺</button>
      </nav>
      {tab === 'notes' ? <Notes path="/blog/of/me" /> : tab === 'shops' ? <ShopSubscriptions /> : <FollowFeed />}
    </>}
  </>
}

export function OtherUserPage() {
  const { id } = useParams()
  const user = useResource<User>(id ? `/user/${id}` : undefined)
  const info = useResource<UserInfo>(id ? `/user/info/${id}` : undefined)
  const counts = useResource<FollowCounts>(id ? `/follow/counts/${id}` : undefined)
  const current = useResource<User>('/user/me')
  const common = useResource<User[]>(id && current.data && String(current.data.id) !== id ? `/follow/common/${id}` : undefined)
  return <LoadState result={user}>{(person) => <>
    <PageHeading title={person.nickName} back="/" />
    <UserCard user={person} info={info.data} counts={counts.data} />
    {id && current.data && String(current.data.id) !== id && <div className="account-actions">
      <FollowButton key={id} userId={id} onChange={counts.reload} />
      {!!common.data?.length && <div className="common-followers"><Users size={17} />共同关注 {common.data.map((entry) => <Link key={entry.id} to={`/users/${entry.id}`}><Avatar src={entry.icon} name={entry.nickName} /></Link>)}</div>}
    </div>}
    <div className="section-heading section"><h2>探店笔记</h2></div>
    <Notes key={person.id} path={query('/blog/of/user', { id: person.id })} />
  </>}</LoadState>
}

export function InboxPage() {
  const first = useResource<InboxMessage[]>('/inbox')
  const { refreshUnread } = useSession()
  const [extra, setExtra] = useState<InboxMessage[]>([])
  const [read, setRead] = useState<Record<string, string>>({})
  const [deletedIds, setDeletedIds] = useState(() => new Set<string>())
  const [finished, setFinished] = useState(false)
  const [busy, setBusy] = useState(false)
  const [pendingId, setPendingId] = useState<string>()
  const [error, setError] = useState('')
  const loadedMessages = [...(first.data || []), ...extra]
  const last = loadedMessages[loadedMessages.length - 1]
  const messages = loadedMessages.filter((message) => !deletedIds.has(message.id))

  async function more() {
    if (!last) return
    setBusy(true)
    setError('')
    try {
      const next = await api<InboxMessage[]>(query('/inbox', { beforeId: last.id }))
      setExtra((current) => [...current, ...next])
      setFinished(next.length < 20)
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }

  async function mark(item: InboxMessage) {
    setPendingId(item.id)
    setError('')
    try {
      await api(`/inbox/${item.id}/read`, { method: 'PUT' })
      setRead((current) => ({ ...current, [item.id]: new Date().toISOString() }))
      refreshUnread()
    } catch (error) { setError(errorText(error)) }
    finally { setPendingId(undefined) }
  }

  async function remove(item: InboxMessage) {
    setPendingId(item.id)
    setError('')
    try {
      await api(`/inbox/${item.id}`, { method: 'DELETE' })
      setDeletedIds((current) => new Set(current).add(item.id))
    } catch (error) { setError(errorText(error)) }
    finally { setPendingId(undefined) }
  }

  return <>
    <PageHeading title="通知" back="/me" />
    <LoadState result={first}>{() => messages.length ? <div className="stack inbox-list">
      {messages.map((message) => {
        const readAt = message.readAt || read[message.id]
        return <article key={message.id} className={`panel inbox-item ${readAt ? '' : 'unread'}`}>
          <span className="inbox-icon"><Bell size={21} /></span>
          <div><h2>{message.title}</h2><p>{message.content}</p><time dateTime={message.deliveredAt}>{dateTime(message.deliveredAt)}</time></div>
          {readAt ? <div className="inbox-actions">
            <span className="muted"><Check size={16} />已读</span>
            <button className="button secondary" disabled={pendingId !== undefined} onClick={() => remove(message)}>{pendingId === message.id ? '删除中…' : '删除'}</button>
          </div> :
            <button className="button secondary" disabled={pendingId !== undefined} onClick={() => mark(message)}>{pendingId === message.id ? '保存中…' : '标记已读'}</button>}
        </article>
      })}
    </div> : <p className="muted" role="status">暂无通知</p>}</LoadState>
    {error && <p className="error" role="alert">{error}</p>}
    {!finished && loadedMessages.length >= 20 && <div className="pagination"><button className="button secondary" disabled={busy} onClick={more}>{busy ? '加载中…' : '加载更多'}</button></div>}
  </>
}
