import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { ArrowLeft, ArrowRight, ImageOff, Search, Star } from 'lucide-react'
import { api, errorText, formatBlogContent, imageUrl, query, splitImages, type Blog, type Shop } from './api'

type Load<T> = { data?: T; error?: string; loading: boolean }

export function useResource<T>(url?: string) {
  const [key, setKey] = useState(0)
  const [result, setResult] = useState<Load<T> & { url?: string }>({ loading: Boolean(url) })
  useEffect(() => {
    if (!url) return
    const controller = new AbortController()
    setResult({ url, loading: true })
    api<T>(url, { signal: controller.signal })
      .then((data) => setResult({ url, data, loading: false }))
      .catch((error: unknown) => {
        if (!controller.signal.aborted) setResult({ url, error: errorText(error), loading: false })
      })
    return () => controller.abort()
  }, [url, key])
  return {
    ...(url === result.url ? result : { loading: Boolean(url), data: undefined, error: undefined }),
    reload: () => setKey((current) => current + 1),
  }
}

export function LoadState<T>({ result, children, empty }: {
  result: Load<T>; children: (data: T) => ReactNode; empty?: string
}) {
  if (result.loading) return <div className="state" role="status">正在加载…</div>
  if (result.error) return <div className="state error" role="alert">{result.error}</div>
  if (result.data == null) return <Empty text={empty || '暂无内容'} />
  return children(result.data)
}

export function Empty({ text }: { text: string }) {
  return <div className="state">{text}</div>
}

export function Photo({ src, alt = '', className = '' }: { src?: string; alt?: string; className?: string }) {
  const [broken, setBroken] = useState<string>()
  if (!src || src === broken) return <span className={`photo-placeholder ${className}`} role={alt ? 'img' : undefined} aria-label={alt || undefined}><ImageOff size={21} /></span>
  return <img src={src} alt={alt} className={className} loading="lazy" onError={() => setBroken(src)} />
}

export function Avatar({ src, name }: { src?: string; name?: string }) {
  return <Photo src={imageUrl(src) || '/imgs/icons/default-icon.png'} alt={name || '用户头像'} className="avatar" />
}

export function SearchBox({ initial = '', large = false }: { initial?: string; large?: boolean }) {
  const [value, setValue] = useState(initial)
  const navigate = useNavigate()
  function search(event: FormEvent) {
    event.preventDefault()
    navigate(query('/shops', { name: value.trim() }))
  }
  return <form className={`search ${large ? 'search-large' : ''}`} onSubmit={search}>
    <Search size={19} />
    <input aria-label="搜索商户" placeholder="搜索商户" value={value} onChange={(event) => setValue(event.target.value)} />
    <button type="submit">搜索</button>
  </form>
}

export function PageHeading({ title, back, children }: { title: string; back?: string; children?: ReactNode }) {
  return <div className="page-heading">
    <div>{back && <Link className="back" to={back}><ArrowLeft size={16} /> 返回</Link>}<h1>{title}</h1></div>
    {children}
  </div>
}

export function BlogCard({ blog, action }: { blog: Blog; action?: ReactNode }) {
  return <article className="card blog-card">
    <Link className="card-image-link" to={`/blogs/${blog.id}`}>
      <Photo src={splitImages(blog.images)[0]} className="card-image" />
    </Link>
    <div className="card-body">
      <Link className="card-title" to={`/blogs/${blog.id}`}>{blog.title}</Link>
      <p className="card-excerpt">{formatBlogContent(blog.content)}</p>
      <div className="card-footer">
        <span className="author"><Avatar src={blog.icon} name={blog.name} />{blog.name || '点评用户'}</span>
        {action || <span className="muted">{blog.liked} 赞</span>}
      </div>
    </div>
  </article>
}

export function ShopCard({ shop }: { shop: Shop }) {
  return <Link className="card shop-card" to={`/shops/${shop.id}`}>
    <Photo src={splitImages(shop.images)[0]} className="card-image" />
    <div className="card-body">
      <strong className="card-title">{shop.name}</strong>
      <div className="shop-meta">
        {shop.score != null && <span className="rating"><Star size={15} fill="currentColor" />{(shop.score / 10).toFixed(1)}</span>}
        {shop.avgPrice != null && <span>¥{shop.avgPrice}/人</span>}
        {shop.distance != null && <span>{shop.distance < 1000 ? `${Math.round(shop.distance)}m` : `${(shop.distance / 1000).toFixed(1)}km`}</span>}
      </div>
      <p className="muted">{shop.area || shop.address || '查看商户详情'}</p>
    </div>
    <ArrowRight className="shop-arrow" size={18} />
  </Link>
}

export function useLoginRedirect() {
  const navigate = useNavigate()
  const location = useLocation()
  return () => navigate('/login', { state: { from: location.pathname + location.search } })
}
