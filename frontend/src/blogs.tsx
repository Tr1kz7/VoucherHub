import { useState, type ChangeEvent, type FormEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { Camera, Store, X } from 'lucide-react'
import { api, dateTime, errorText, formatBlogContent, query, splitImages, type Blog, type Id, type Shop, type User } from './api'
import { LikeButton } from './market'
import { Avatar, Empty, LoadState, PageHeading, Photo, useResource } from './ui'

export function FollowButton({ userId, onChange }: { userId: Id; onChange?: () => void }) {
  const relationship = useResource<boolean>(`/follow/or/not/${userId}`)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [updated, setUpdated] = useState<boolean>()
  const following = updated ?? relationship.data

  async function follow() {
    setBusy(true)
    setError('')
    try {
      await api(`/follow/${userId}/${!following}`, { method: 'PUT' })
      setUpdated(!following)
      onChange?.()
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }
  return <div className="follow-action">
    <button className={`button ${following ? 'secondary' : ''}`} disabled={busy || relationship.loading || !!relationship.error} onClick={follow}>
      {following ? '取消关注' : '关注'}
    </button>
    {(error || relationship.error) && <small className="error" role="alert">{error || relationship.error}</small>}
  </div>
}

export function BlogDetailPage() {
  const { id } = useParams()
  const blog = useResource<Blog>(id ? `/blog/${id}` : undefined)
  const likes = useResource<User[]>(id ? `/blog/likes/${id}` : undefined)
  const user = useResource<User>('/user/me')
  const shop = useResource<Shop>(blog.data?.shopId ? `/shop/${blog.data.shopId}` : undefined)
  return <LoadState result={blog}>{(item) => <article className="article">
    <PageHeading title={item.title} back="/" />
    <div className="article-author">
      <Link className="author" to={`/users/${item.userId}`}><Avatar src={item.icon} name={item.name} />
        <span><strong>{item.name || '点评用户'}</strong><small>{dateTime(item.createTime)}</small></span>
      </Link>
      {user.data && String(user.data.id) !== String(item.userId) && <FollowButton key={item.userId} userId={item.userId} />}
    </div>
    {!!splitImages(item.images).length && <div className="image-gallery article-images">
      {splitImages(item.images).map((src, index) => <Photo src={src} key={`${src}-${index}`} />)}
    </div>}
    <p className="article-text preserve-lines">{formatBlogContent(item.content)}</p>
    {shop.data && <Link className="mention" to={`/shops/${shop.data.id}`}><Store size={19} /> {shop.data.name}</Link>}
    <div className="article-likes">
      <LikeButton key={item.id} blog={item} />
      <div className="avatar-list" aria-label="点赞的用户">
        {likes.data?.map((person) => <Link key={person.id} title={person.nickName} to={`/users/${person.id}`}><Avatar src={person.icon} name={person.nickName} /></Link>)}
      </div>
    </div>
  </article>}</LoadState>
}

export function BlogEditPage() {
  const [title, setTitle] = useState('')
  const [content, setContent] = useState('')
  const [term, setTerm] = useState('')
  const [shopSearch, setShopSearch] = useState<string>()
  const [shop, setShop] = useState<Shop>()
  const [uploads, setUploads] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState('')
  const results = useResource<Shop[]>(shopSearch === undefined ? undefined : query('/shop/of/name', { name: shopSearch, current: 1 }))
  const navigate = useNavigate()

  async function upload(event: ChangeEvent<HTMLInputElement>) {
    const files = Array.from(event.target.files ?? []).slice(0, 9 - uploads.length)
    event.target.value = ''
    if (!files.length) return
    setBusy(true)
    setError('')
    try {
      for (const file of files) {
        if (file.size > 5 * 1024 * 1024) throw new Error('每张图片最多 5 MB')
        const form = new FormData()
        form.append('file', file)
        const name = await api<string>('/upload/blog', { method: 'POST', body: form })
        setUploads((current) => [...current, name])
      }
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }

  async function remove(name: string) {
    setBusy(true)
    setError('')
    try {
      await api(query('/upload/blog/delete', { name }))
      setUploads((current) => current.filter((item) => item !== name))
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }

  async function save(event: FormEvent) {
    event.preventDefault()
    if (!shop || !title.trim() || !content.trim()) { setError('请填写标题、正文并选择商户'); return }
    setSaving(true)
    setError('')
    try {
      const id = await api<Id>('/blog', { method: 'POST', body: {
        title: title.trim(), content: content.trim(), shopId: shop.id,
        images: uploads.map((path) => `/imgs${path}`).join(','),
      } })
      navigate(`/blogs/${id}`)
    } catch (error) { setError(errorText(error)) }
    finally { setSaving(false) }
  }
  return <>
    <PageHeading title="发布探店笔记" back="/me" />
    <form className="panel editor" onSubmit={save}>
      <label className="field">标题<input maxLength={120} required value={title} onChange={(event) => setTitle(event.target.value)} placeholder="给这次探店起个标题" /></label>
      <label className="field">正文<textarea maxLength={2000} required rows={8} value={content} onChange={(event) => setContent(event.target.value)} placeholder="写下你的到店体验" /></label>
      <div className="field">
        <label htmlFor="shop-search">关联商户</label>
        <div className="inline-field">
          <input id="shop-search" value={term} onChange={(event) => { setTerm(event.target.value); setShop(undefined) }} placeholder="输入商户名称" onKeyDown={(event) => {
            if (event.key === 'Enter') { event.preventDefault(); setShopSearch(term.trim()) }
          }} />
          <button className="button secondary" type="button" onClick={() => { setShopSearch(term.trim()); if (shopSearch === term.trim()) results.reload() }}>查找</button>
        </div>
        {shop ? <span className="success">已选择 {shop.name}</span> : shopSearch !== undefined && <LoadState result={results}>{(items) => (
          items.length ? <div className="shop-choices">{items.map((item) => <button key={item.id} type="button" onClick={() => setShop(item)}>{item.name}<small>{item.address}</small></button>)}</div> : <Empty text="没有找到商户" />
        )}</LoadState>}
      </div>
      <div className="field">
        <span>探店图片 <small>{uploads.length}/9</small></span>
        <div className="uploads">
          {uploads.map((path) => <div className="upload-thumb" key={path}><Photo src={`/imgs${path}`} /><button type="button" aria-label="移除图片" disabled={busy || saving} onClick={() => remove(path)}><X size={16} /></button></div>)}
          {uploads.length < 9 && <label className="upload-button"><Camera size={23} />{busy ? '上传中…' : '添加图片'}<input disabled={busy || saving} type="file" accept="image/jpeg,image/png,image/gif,image/webp" multiple onChange={upload} /></label>}
        </div>
      </div>
      {error && <p className="error" role="alert">{error}</p>}
      <button className="button" type="submit" disabled={busy || saving}>{saving ? '发布中…' : '发布笔记'}</button>
    </form>
  </>
}
