import { useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { ArrowRight, Clock3, Heart, MapPin, Navigation, Star, Ticket } from 'lucide-react'
import { api, dateTime, errorText, imageUrl, money, query, splitImages, type Blog, type Page, type Shop, type ShopType, type Voucher } from './api'
import { useSession } from './session'
import { BlogCard, Empty, LoadState, PageHeading, Photo, SearchBox, ShopCard, useLoginRedirect, useResource } from './ui'

export function LikeButton({ blog }: { blog: Blog }) {
  const { signedIn } = useSession()
  const login = useLoginRedirect()
  const [like, setLike] = useState(Boolean(blog.isLike))
  const [count, setCount] = useState(blog.liked)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function toggle() {
    if (!signedIn) { login(); return }
    setBusy(true)
    setError('')
    try {
      await api(`/blog/like/${blog.id}`, { method: 'PUT' })
      setLike(!like)
      setCount((current) => Math.max(0, current + (like ? -1 : 1)))
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }
  return <span className="like-control">
    <button type="button" className={`text-button like ${like ? 'is-liked' : ''}`} disabled={busy} aria-pressed={like} aria-label={like ? `取消点赞，${count} 人点赞` : `点赞，${count} 人点赞`} onClick={toggle}>
      <Heart size={18} fill={like ? 'currentColor' : 'none'} /> {count}
    </button>
    {error && <small className="error" role="alert">{error}</small>}
  </span>
}

export function HomePage() {
  const [page, setPage] = useState(1)
  const types = useResource<ShopType[]>('/shop-type/list')
  const blogs = useResource<Blog[]>(query('/blog/hot', { current: page }))
  const shops = useResource<Shop[]>(query('/shop/of/name', { current: 1 }))
  const featured = shops.data?.find((shop) => splitImages(shop.images).length)

  return <>
    <section className="hero">
      <div className="hero-content">
        <span className="location"><MapPin size={16} /> 杭州</span>
        <h1>发现身边<br />值得去的好店</h1>
        <SearchBox large />
      </div>
      {featured ? <Link className="hero-media" to={`/shops/${featured.id}`} aria-label={featured.name}>
        <Photo src={splitImages(featured.images)[0]} />
        <span className="hero-caption">{featured.name}<ArrowRight size={16} /></span>
      </Link> : <div className="hero-media hero-empty" />}
    </section>

    <LoadState result={types}>{(items) => items.length ? (
      <nav className="category-list" aria-label="商户分类">
        {items.map((type) => <Link key={type.id} to={query('/shops', { type: type.id })}>
          <Photo src={imageUrl(type.icon)} /><span>{type.name}</span>
        </Link>)}
      </nav>
    ) : <Empty text="暂无商户分类" />}</LoadState>

    <section className="section">
      <div className="section-heading"><h2>热门探店</h2><Link className="text-button" to="/blogs/new">发布笔记<ArrowRight size={16} /></Link></div>
      <LoadState result={blogs}>{(items) => items.length ? (
        <div className="cards blog-grid">{items.map((blog) => <BlogCard key={blog.id} blog={blog} action={<LikeButton blog={blog} />} />)}</div>
      ) : <Empty text="这一页暂无探店笔记" />}</LoadState>
      <Pagination page={page} hasNext={Boolean(blogs.data?.length)} change={setPage} />
    </section>
  </>
}

function Pagination({ page, hasNext, change }: { page: number; hasNext: boolean; change: (page: number) => void }) {
  return <div className="pagination">
    <button className="button secondary" disabled={page === 1} onClick={() => change(page - 1)}>上一页</button>
    <span>第 {page} 页</span>
    <button className="button secondary" disabled={!hasNext} onClick={() => change(page + 1)}>下一页</button>
  </div>
}

export function ShopListPage() {
  const [params, setParams] = useSearchParams()
  const name = params.get('name') || ''
  const type = params.get('type') || ''
  const page = Math.max(1, Number(params.get('page')) || 1)
  const [nearby, setNearby] = useState<{ x: number; y: number }>()
  const [locationError, setLocationError] = useState('')
  const types = useResource<ShopType[]>('/shop-type/list')
  const result = useResource<Shop[] | Page<Shop>>(type ? query('/shop/of/type', {
    typeId: type, current: page, x: nearby?.x, y: nearby?.y,
  }) : query('/shop/of/name', { name, current: page }))
  const shops = Array.isArray(result.data) ? result.data : result.data?.records
  const category = types.data?.find((item) => String(item.id) === type)
  const heading = type ? category?.name || '商户分类' : name ? `“${name}”的搜索结果` : '商户发现'
  function changePage(next: number) {
    const search = new URLSearchParams(params)
    if (next === 1) search.delete('page')
    else search.set('page', String(next))
    setParams(search)
  }
  function locate() {
    setLocationError('')
    if (nearby) { setNearby(undefined); changePage(1); return }
    if (!navigator.geolocation) { setLocationError('此浏览器无法定位'); return }
    navigator.geolocation.getCurrentPosition(
      ({ coords }) => { setNearby({ x: coords.longitude, y: coords.latitude }); changePage(1) },
      () => setLocationError('定位失败，可以继续按分类浏览'),
      { timeout: 5000 },
    )
  }
  return <>
    <PageHeading title={heading} back="/" />
    <div className="list-toolbar"><SearchBox initial={name} key={name} />
      {type && <button type="button" className="button secondary" aria-pressed={Boolean(nearby)} onClick={locate}><Navigation size={16} />{nearby ? '查看全部' : '查找附近'}</button>}
    </div>
    {locationError && <p role="status" className="muted">{locationError}</p>}
    <nav className="filters" aria-label="筛选商户">
      <Link className={!type && !name ? 'selected' : ''} to="/shops">全部</Link>
      {types.data?.map((item) => <Link key={item.id} className={String(item.id) === type ? 'selected' : ''} to={query('/shops', { type: item.id })}>{item.name}</Link>)}
    </nav>
    <LoadState result={result}>{() => shops?.length ? <div className="cards shop-grid">
      {shops.map((shop) => <ShopCard key={shop.id} shop={shop} />)}
    </div> : <Empty text="没有找到符合条件的商户" />}</LoadState>
    <Pagination page={page} hasNext={Boolean(shops?.length)} change={changePage} />
  </>
}

function VoucherCard({ voucher }: { voucher: Voucher }) {
  const { signedIn } = useSession()
  const login = useLoginRedirect()
  const [busy, setBusy] = useState(false)
  const [order, setOrder] = useState('')
  const [error, setError] = useState('')
  const start = voucher.beginTime ? +new Date(voucher.beginTime) : -Infinity
  const end = voucher.endTime ? +new Date(voucher.endTime) : Infinity
  const unavailable = start > Date.now() ? '未开始' : end < Date.now() ? '已结束' : (voucher.stock ?? 0) <= 0 ? '已抢完' : ''
  async function buy() {
    if (!signedIn) { login(); return }
    setBusy(true)
    setError('')
    try {
      const id = await api<string | number>(`/voucher-order/seckill/${voucher.id}`, { method: 'POST' })
      setOrder(String(id))
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }
  return <article className="voucher-card">
    <div className="voucher-price"><Ticket size={22} /><strong>¥{money(voucher.payValue)}</strong><span>抵 ¥{money(voucher.actualValue)}</span></div>
    <div className="voucher-content">
      <h3>{voucher.title}</h3><p>{voucher.subTitle}</p>
      {voucher.rules && <details><summary>使用规则</summary><p className="preserve-lines">{voucher.rules}</p></details>}
      {voucher.type === 1 && <small>{dateTime(voucher.beginTime)} 至 {dateTime(voucher.endTime)} · 剩余 {voucher.stock ?? 0} 张</small>}
      {order && <p className="success" role="status">订单已受理，编号 {order}。<Link to="/inbox">查看站内信</Link></p>}
      {error && <p className="error" role="alert">{error}</p>}
    </div>
    {voucher.type === 1 && <button className="button" onClick={buy} disabled={busy || Boolean(unavailable || order)}>
      {order ? '已受理' : busy ? '提交中…' : unavailable || '立即抢购'}
    </button>}
  </article>
}

export function ShopDetailPage() {
  const { id } = useParams()
  const shop = useResource<Shop>(id ? `/shop/${id}` : undefined)
  const vouchers = useResource<Voucher[]>(id ? `/voucher/list/${id}` : undefined)
  return <LoadState result={shop}>{(item) => <>
    <PageHeading title={item.name} back="/shops" />
    <article className="shop-summary">
      <div className="image-gallery">{splitImages(item.images).map((src, index) => <Photo key={`${src}-${index}`} src={src} alt={item.name} />)}</div>
      <div className="shop-facts">
        {item.score != null && <p className="rating"><Star size={18} fill="currentColor" /> {(item.score / 10).toFixed(1)} 分 {item.comments != null && <span className="muted">· {item.comments} 条评价</span>}</p>}
        {item.avgPrice != null && <p>人均 ¥{item.avgPrice}</p>}
        {item.address && <p><MapPin size={18} /> {item.address}</p>}
        {item.openHours && <p><Clock3 size={18} /> {item.openHours}</p>}
      </div>
    </article>
    <section className="section"><div className="section-heading"><h2>优惠券</h2></div>
      <LoadState result={vouchers}>{(items) => items.length ? <div className="stack">{items.map((voucher) => <VoucherCard key={voucher.id} voucher={voucher} />)}</div> : <Empty text="该商户暂无优惠券" />}</LoadState>
    </section>
  </>}</LoadState>
}
