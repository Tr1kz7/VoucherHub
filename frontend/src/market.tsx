import { useEffect, useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { ArrowRight, Clock3, Heart, MapPin, Navigation, Star, Ticket } from 'lucide-react'
import { api, dateTime, errorText, formatVoucherRules, imageUrl, money, query, splitImages, type Blog, type Page, type Shop, type ShopType, type Voucher, type VoucherOrderReceipt } from './api'
import { useSession } from './session'
import { ReturnVoucher } from './vouchers'
import { ShopFollow } from './subscriptions'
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

  return <>
    <LoadState result={types}>{(items) => items.length ? (
      <nav className="category-list" aria-label="商户分类">
        {items.map((type) => <Link key={type.id} to={query('/shops', { type: type.id })}>
          <Photo src={imageUrl(type.icon)} /><span>{type.name}</span>
        </Link>)}
      </nav>
    ) : <Empty text="暂无商户分类" />}</LoadState>

    <div className="home-search"><SearchBox /></div>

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

const voucherOrderStatuses: Record<number, string> = {
  1: '已领取', 2: '已核销', 3: '已退券', 4: '已过期',
}

type VoucherActions = { onReturned: (message: string) => void; onClaim: () => void }

function VoucherCard({ voucher, now, onReturned, onClaim }: { voucher: Voucher; now: number } & VoucherActions) {
  const { signedIn } = useSession()
  const login = useLoginRedirect()
  const [busy, setBusy] = useState(false)
  const [claimReceipt, setClaimReceipt] = useState<VoucherOrderReceipt>()
  const [soldOut, setSoldOut] = useState(false)
  const { refreshUnread } = useSession()
  useEffect(() => {
    if (!claimReceipt) return
    // 通知由消息队列异步投递，稍后再刷新一次未读状态。
    const timer = window.setTimeout(refreshUnread, 1800)
    return () => window.clearTimeout(timer)
  }, [claimReceipt])
  const [error, setError] = useState('')
  const seckill = voucher.type === 1
  const normal = voucher.type === 0
  const status = claimReceipt?.status ?? voucher.orderStatus
  const returnOrderId = claimReceipt?.orderId ?? voucher.returnOrderId
  const currentLabel = status != null && status !== 3
    ? voucherOrderStatuses[status] || '领取状态已更新' : ''
  const orderLabel = signedIn ? currentLabel : ''
  const stock = voucher.stock
  const start = voucher.beginTime ? +new Date(voucher.beginTime) : -Infinity
  const end = voucher.endTime ? +new Date(voucher.endTime) : Infinity
  const seckillUnavailable = start > now ? '未开始' : end <= now ? '已结束' : soldOut || (stock ?? 0) <= 0 ? '已抢完' : ''
  const normalUnavailable = stock != null && stock <= 0
  const unavailable = seckill ? seckillUnavailable : normalUnavailable ? '已领完' : ''
  const buttonLabel = seckill ? '立即抢购' : '免费领取'
  async function claim() {
    if (!signedIn) { login(); return }
    onClaim()
    setBusy(true)
    setError('')
    try {
      if (seckill) {
        const signal = AbortSignal.timeout(20000)
        try {
          const id = await api<string | number>(`/voucher-order/seckill/${voucher.id}`, { method: 'POST', signal })
          // 预扣成功后仍需等待消费者创建订单，只确认本次抢购返回的订单号。
          for (const delay of [350, 700, 1200, 2000, 3000, 4000, 5000]) {
            await new Promise(resolve => window.setTimeout(resolve, delay))
            const result = await api<string>(`/voucher-order/seckill/${id}`, { signal })
            if (result === 'CLAIMED') {
              setClaimReceipt({ orderId: String(id), status: 1 })
              return
            }
            if (result === 'SOLD_OUT') { setSoldOut(true); return }
            if (result !== 'PENDING') {
              setError(result === 'CLOSED' ? '抢领活动已结束' :
                result === 'DUPLICATE' || result === 'INACTIVE' ? '请到券包查看领取记录' : '领取失败，请稍后重试')
              return
            }
          }
        } catch (error) {
          if (!signal.aborted) {
            if (errorText(error) === '库存不足') { setSoldOut(true); return }
            throw error
          }
        }
        setError('暂未确认抢购结果，请稍后到券包查看。')
      } else {
        const receipt = await api<VoucherOrderReceipt>(`/voucher-order/normal/${voucher.id}`, { method: 'POST' })
        setClaimReceipt(receipt)
      }
    } catch (error) { setError(errorText(error)) }
    finally { setBusy(false) }
  }
  return <article className="voucher-card">
    <div className="voucher-price"><Ticket size={22} /><strong>¥{money(voucher.actualValue)}</strong><span>抵扣金额</span></div>
    <div className="voucher-content">
      <div className="voucher-heading">
        <h3>{voucher.title}</h3>
        {voucher.subTitle && <p>{voucher.subTitle}</p>}
      </div>
      {voucher.rules && <details><summary>使用规则</summary><p className="preserve-lines">{formatVoucherRules(voucher.rules)}</p></details>}
      {voucher.validUntil && <small>使用截止 {dateTime(voucher.validUntil)}</small>}
      {seckill && <small>抢领时间 {dateTime(voucher.beginTime)} 至 {dateTime(voucher.endTime)}</small>}
      <div className="voucher-actions">
        {signedIn && status === 1 && returnOrderId && <ReturnVoucher orderId={returnOrderId} title={voucher.title} onReturned={onReturned} />}
        {status === 1 && <Link className="text-button" to="/wallet">查看券包</Link>}
        {(seckill || normal) && <button className="button claim-button" aria-busy={busy} onClick={claim} disabled={busy || Boolean(orderLabel || unavailable)}>
          {busy && seckill ? <span className="claim-spinner" role="status" aria-label="正在确认抢购结果" />
            : orderLabel || (busy ? '领取中…' : unavailable || buttonLabel)}
        </button>}
      </div>
      {error && <p className="error" role="alert">{error}</p>}
    </div>
  </article>
}

function VoucherList({ items, onReturned, onClaim }: { items: Voucher[] } & VoucherActions) {
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    // 整个列表共用一个定时器，只在下一次活动状态变化时更新。
    let next = Infinity
    for (const item of items) {
      for (const time of [Date.parse(item.validUntil ?? ''), Date.parse(item.beginTime ?? ''), Date.parse(item.endTime ?? ''), item.hideAt]) {
        if (time != null && time > now) next = Math.min(next, time)
      }
    }
    if (!Number.isFinite(next)) return
    const timer = window.setTimeout(() => setNow(Date.now()), Math.min(next - Date.now(), 2_147_483_647))
    return () => window.clearTimeout(timer)
  }, [items, now])

  const visible = items.filter(item => (!item.validUntil || Date.parse(item.validUntil) > now) &&
    (item.type !== 1 || item.hideAt == null || item.hideAt > now))
  if (!visible.length) return <Empty text="该商户暂无优惠券" />
  return <div className="stack">{visible.map(voucher => <VoucherCard key={voucher.id} voucher={voucher} now={now} onReturned={onReturned} onClaim={onClaim} />)}</div>
}

export function ShopDetailPage() {
  const { id } = useParams()
  const shop = useResource<Shop>(id ? `/shop/${id}` : undefined)
  const vouchers = useResource<Voucher[]>(id ? `/voucher/list/${id}` : undefined)
  const [returned, setReturned] = useState<{ shop?: string; message: string }>()
  return <LoadState result={shop}>{(item) => <>
    <PageHeading title={item.name} back="/shops"><ShopFollow key={item.id} id={item.id} /></PageHeading>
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
      {returned && returned.shop === id && <p className="success" role="status">{returned.message}</p>}
      <LoadState result={vouchers}>{(items) => <VoucherList items={items} onClaim={() => setReturned(undefined)} onReturned={message => {
        setReturned({ shop: id, message })
        vouchers.reload()
      }} />}</LoadState>
    </section>
  </>}</LoadState>
}
