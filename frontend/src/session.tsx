import { createContext, useContext, useEffect, useState, type ReactNode } from 'react'
import { api } from './api'

interface Session {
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

  const signIn = (token: string) => {
    sessionStorage.setItem('token', token)
    setSignedIn(true)
  }
  const signOut = async () => {
    await api<void>('/user/logout', { method: 'POST' })
    sessionStorage.removeItem('token')
    setSignedIn(false)
  }
  return <SessionContext.Provider value={{ signedIn, signIn, signOut }}>{children}</SessionContext.Provider>
}

export function useSession() {
  const context = useContext(SessionContext)
  if (!context) throw new Error('缺少登录会话')
  return context
}
