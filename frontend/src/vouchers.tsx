import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { ChevronDown, ChevronRight, Store } from 'lucide-react'
import { api, dateTime, errorText, formatVoucherRules, money } from './api'
import { Empty, LoadState, PageHeading, useResource } from './ui'

interface WalletItem {
  orderId: string; shopId?: string; shopName?: string; title: string; rules?: string; actualValue: number; type: number
  status: number; validUntil?: string; createTime: string; useTime?: string; returnTime?: string
  expiringSoon: boolean; refreshAfterSeconds?: number
}

export function ReturnVoucher({ orderId, title, onReturned }: {
  orderId: string; title: string; onReturned: (message: string) => void
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function submit() {
    if (!window.confirm(`确认退回「${title}」？退回后这张券将失效，能否再次领取取决于库存和活动时间。`)) return
    setBusy(true)
    setError('')
    try {
      const pending = await api<boolean>(`/voucher-order/${orderId}/return`, { method: 'POST' })
      onReturned(pending ? '已退券，库存同步中，请稍后再抢领。' : `已退回「${title}」。`)
    } catch (error) {
      setError(errorText(error))
      setBusy(false)
    }
  }
  return <div>
    <button type="button" className="text-button" disabled={busy} onClick={submit}>{busy ? '退券中…' : '退券'}</button>
    {error && <p className="error" role="alert">{error}</p>}
  </div>
}

const sections = ['待使用', '已核销', '已退券', '已过期']

// Map 保留接口返回的顺序，待使用分组以店内最早到期的券为准。
function groupByShop(items: WalletItem[]) {
  const groups = new Map<string, WalletItem[]>()
  for (const item of items) {
    const key = item.shopId ?? `unknown-${item.orderId}`
    const group = groups.get(key)
    if (group) group.push(item)
    else groups.set(key, [item])
  }
  return Array.from(groups.entries())
}

function WalletCoupon({ item, onReturned }: { item: WalletItem; onReturned: (message: string) => void }) {
  const [expanded, setExpanded] = useState(false)
  const rulesId = `rules-${item.orderId}`
  const active = item.status === 1
  return <article className={active ? 'wallet-ticket' : 'wallet-ticket wallet-inactive'}>
    <div className="wallet-face">
      <div className="voucher-price">
        <strong><span>¥</span>{money(item.actualValue)}</strong>
        <span>{item.type === 1 ? '秒杀券' : '普通券'}</span>
      </div>
      <div className="wallet-body">
        {!active && <span className="wallet-stamp">{sections[item.status - 1]}</span>}
        <h3>{item.title}</h3>
        <small className={item.expiringSoon ? 'wallet-expiring' : undefined}>
          {item.expiringSoon && <strong>即将过期</strong>}
          {item.status === 2 ? `核销时间 ${dateTime(item.useTime)}`
            : item.status === 3 ? `退券时间 ${dateTime(item.returnTime)}`
              : item.validUntil ? `使用截止 ${dateTime(item.validUntil)}` : '长期有效'}
        </small>
        <div className="wallet-actions">
          {active && <ReturnVoucher orderId={item.orderId} title={item.title} onReturned={onReturned} />}
          <button type="button" aria-expanded={expanded} aria-controls={rulesId}
            aria-label={`${expanded ? '收起' : '展开'}「${item.title}」使用规则`}
            onClick={() => setExpanded(!expanded)}>
            使用规则<ChevronDown size={17} aria-hidden="true" />
          </button>
        </div>
      </div>
    </div>
    <div id={rulesId} hidden={!expanded} className="wallet-rules preserve-lines">
      {formatVoucherRules(item.rules ?? '').trim() || '商家暂未填写使用规则'}
    </div>
  </article>
}

export function WalletPage() {
  const [status, setStatus] = useState(1)
  const vouchers = useResource<WalletItem[]>(`/voucher-wallet?status=${status}`)
  const [notice, setNotice] = useState('')
  useEffect(() => {
    if (!vouchers.data) return
    const next = vouchers.data.reduce((min, item) =>
      Math.min(min, item.refreshAfterSeconds ?? Infinity), Infinity)
    if (!Number.isFinite(next)) return
    const timer = window.setTimeout(vouchers.reload, Math.min(2147483647, Math.max(1, next) * 1000))
    return () => window.clearTimeout(timer)
  }, [vouchers.data, status])
  return <>
    <PageHeading title="券包"><Link className="button secondary" to="/shops">去领券</Link></PageHeading>
    <div className="filters wallet-filters" role="group" aria-label="领券状态">
      {sections.map((label, i) => <button key={label} aria-pressed={status === i + 1}
        onClick={() => { setNotice(''); setStatus(i + 1) }}>{label}</button>)}
    </div>
    {notice && <p className="success" role="status">{notice}</p>}
    <LoadState result={vouchers}>{items => items.length ? <div className="stack">
      {groupByShop(items).map(([key, group]) => {
        const { shopId, shopName } = group[0]
        return <section className="wallet-shop" key={key}>
          <header>
            <Store size={19} aria-hidden="true" />
            <h2>{shopName || '商户信息暂缺'}</h2>
            {shopId && <Link to={`/shops/${shopId}`}>查看商户<ChevronRight size={16} aria-hidden="true" /></Link>}
          </header>
          {group.map(item => <WalletCoupon key={item.orderId} item={item} onReturned={message => {
            setNotice(message)
            vouchers.reload()
          }} />)}
        </section>
      })}
    </div> : <Empty text={`暂无${sections[status - 1]}的优惠券`} />}</LoadState>
    {status !== 1 && <p className="wallet-history-note">仅展示最近 3 天{sections[status - 1].slice(1)}的优惠券</p>}
  </>
}
