import { StrictMode, useEffect, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, Navigate, NavLink, Outlet, Route, Routes, useLocation } from 'react-router-dom'
import { Bell, Compass, MapPin, PencilLine, Store, Ticket, UserRound } from 'lucide-react'
import { AccountPage, FollowListPage, InboxPage, LoginPage, OtherUserPage } from './account'
import { BlogDetailPage, BlogEditPage } from './blogs'
import { HomePage, ShopDetailPage, ShopListPage } from './market'
import { WalletPage } from './vouchers'
import { SessionProvider, useSession } from './session'
import { Empty } from './ui'
import './styles.css'

const navigation = [
  { to: '/', title: '发现', icon: Compass },
  { to: '/shops', title: '商户', icon: Store },
  { to: '/blogs/new', title: '发布', icon: PencilLine },
  { to: '/inbox', title: '通知', icon: Bell },
  { to: '/wallet', title: '券包', icon: Ticket },
  { to: '/me', title: '我的', icon: UserRound },
]

function Shell() {
  const { hasUnread } = useSession()
  const { pathname, search } = useLocation()
  useEffect(() => {
    window.scrollTo(0, 0)
  }, [pathname, search])
  return <>
    <a className="skip" href="#content">跳至内容</a>
    <header className="topbar">
      <div className="topbar-inner">
        <Link className="brand" to="/"><span className="brand-icon"><MapPin size={22} /></span>券券通</Link>
        <nav className="nav" aria-label="主导航">
          {navigation.map(({ to, title, icon: Icon }) => <NavLink key={to} to={to} end={to === '/'}>
            <span className="nav-icon"><Icon size={19} strokeWidth={1.8} />
              {to === '/inbox' && hasUnread && <span className="unread-dot" role="img" aria-label="有未读通知" />}
            </span><span>{title}</span>
          </NavLink>)}
        </nav>
      </div>
    </header>
    <main id="content" className="container"><Outlet /></main>
  </>
}

function Private({ children }: { children: ReactNode }) {
  const { signedIn } = useSession()
  const location = useLocation()
  return signedIn ? children : <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />
}

function LegacyRoute({ to, withId = false }: { to: string; withId?: boolean }) {
  const { search } = useLocation()
  const id = new URLSearchParams(search).get('id')
  return <Navigate replace to={withId ? id ? `${to}/${encodeURIComponent(id)}` : '/' : `${to}${search}`} />
}

function App() {
  return <Routes><Route element={<Shell />}>
    <Route index element={<HomePage />} />
    <Route path="shops" element={<ShopListPage />} />
    <Route path="shops/:id" element={<ShopDetailPage />} />
    <Route path="login" element={<LoginPage />} />
    <Route path="blogs/:id" element={<Private><BlogDetailPage /></Private>} />
    <Route path="blogs/new" element={<Private><BlogEditPage /></Private>} />
    <Route path="me" element={<Private><AccountPage /></Private>} />
    <Route path="me/vouchers" element={<Navigate to="/wallet" replace />} />
    <Route path="wallet" element={<Private><WalletPage /></Private>} />
    <Route path="me/details" element={<Private><AccountPage details /></Private>} />
    <Route path="me/follows/:kind" element={<Private><FollowListPage /></Private>} />
    <Route path="users/:id" element={<Private><OtherUserPage /></Private>} />
    <Route path="users/:id/follows/:kind" element={<Private><FollowListPage /></Private>} />
    <Route path="inbox" element={<Private><InboxPage /></Private>} />
    <Route path="index.html" element={<LegacyRoute to="/" />} />
    <Route path="shop-list.html" element={<LegacyRoute to="/shops" />} />
    <Route path="shop-detail.html" element={<LegacyRoute to="/shops" withId />} />
    <Route path="blog-detail.html" element={<LegacyRoute to="/blogs" withId />} />
    <Route path="blog-edit.html" element={<LegacyRoute to="/blogs/new" />} />
    <Route path="login.html" element={<LegacyRoute to="/login" />} />
    <Route path="login2.html" element={<LegacyRoute to="/login" />} />
    <Route path="info.html" element={<LegacyRoute to="/me" />} />
    <Route path="info-edit.html" element={<LegacyRoute to="/me/details" />} />
    <Route path="other-info.html" element={<LegacyRoute to="/users" withId />} />
    <Route path="*" element={<><Empty text="没有找到这个页面" /><Link className="button" to="/">回到首页</Link></>} />
  </Route></Routes>
}

createRoot(document.getElementById('root')!).render(
  <StrictMode><BrowserRouter><SessionProvider><App /></SessionProvider></BrowserRouter></StrictMode>,
)
