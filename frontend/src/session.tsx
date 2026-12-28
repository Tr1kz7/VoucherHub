import { createContext, useContext, useEffect, useState, type ReactNode } from 'react'
import { api } from './api'

interface Session {
  hasUnread: boolean
  refreshUnread: () => void
  signedIn: boolean
  signIn: (token: string) => void
  signOut: () => Promise<void>
}

const SessionContext = createContext<Session | null>(null)

export function SessionProvider({ children }: { children: ReactNode }) {
  const [signedIn, setSignedIn] = useState(() => Boolean(sessionStorage.getItem('token')))
  useEffect(() => {
    const ended = () => setSignedIn(false)
    window.addEventListener('hmdp-session-ended', ended)
    return () => window.removeEventListener('hmdp-session-ended', ended)
  }, [])

  const [hasUnread, setHasUnread] = useState(false)
  const [revision, setRevision] = useState(0)
  useEffect(() => {
    if (!signedIn) { setHasUnread(false); return }
    const controller = new AbortController()
    async function check() {
      if (document.hidden) return
      try {
        const count = await api<number>('/inbox/unread-count', { signal: controller.signal })
        if (!controller.signal.aborted) setHasUnread(count > 0)
      } catch { /* 保留上次结果，下一轮重试 */ }
    }
    void check()
    const poll = window.setInterval(check, 15000)
    document.addEventListener('visibilitychange', check)
    return () => {
      controller.abort()
      window.clearInterval(poll)
      document.removeEventListener('visibilitychange', check)
    }
  }, [signedIn, revision])
  const refreshUnread = () => setRevision(value => value + 1)

  const signIn = (token: string) => {
    sessionStorage.setItem('token', token)
    setSignedIn(true)
  }
  const signOut = async () => {
    await api<void>('/user/logout', { method: 'POST' })
    sessionStorage.removeItem('token')
    setSignedIn(false)
  }
  return <SessionContext.Provider value={{ signedIn, signIn, signOut, hasUnread, refreshUnread }}>{children}</SessionContext.Provider>
}

export function useSession() {
  const context = useContext(SessionContext)
  if (!context) throw new Error('缺少登录会话')
  return context
}
