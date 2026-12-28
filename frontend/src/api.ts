import { isLosslessNumber, parse } from 'lossless-json'

export type Id = number | string

export interface ShopType { id: Id; name: string; icon?: string }
export interface Shop {
  id: Id; name: string; images?: string; area?: string; address?: string
  openHours?: string; avgPrice?: number; score?: number; sold?: number
  comments?: number; distance?: number
}
export interface Blog {
  id: Id; userId: Id; shopId?: Id; title: string; content: string; images?: string
  liked: number; isLike?: boolean; name?: string; icon?: string; createTime?: string
}
export interface User { id: Id; nickName: string; icon?: string }
export interface UserInfo { city?: string; introduce?: string; fans?: number; followee?: number; createTime?: string }
export interface FollowCounts { following: number; followers: number }
export interface Voucher {
  id: Id; title: string; subTitle?: string; rules?: string; type: number
  actualValue: number; stock?: number; beginTime?: string; endTime?: string
  validUntil?: string; hideAt?: number; orderStatus?: number; returnOrderId?: string
}
export interface VoucherOrderReceipt { orderId: string; status: number; stock?: number }
export interface InboxMessage {
  id: string; orderId: string; voucherId: string; title: string; content: string
  deliveredAt: string; readAt?: string
}
export interface Page<T> { records: T[]; pages?: number }
export interface Feed { list: Blog[]; minTime: number; offset: number }

export class RequestError extends Error {
  constructor(message: string, readonly status: number) { super(message) }
}

type Result<T> = { success: boolean; errorMsg?: string; data?: T }
type Options = Omit<RequestInit, 'body'> & { body?: unknown }

export async function api<T>(path: string, options: Options = {}): Promise<T> {
  const { body, ...init } = options
  const headers = new Headers(init.headers)
  const token = sessionStorage.getItem('token')
  if (token) headers.set('authorization', token)
  const json = body !== undefined && !(body instanceof FormData)
  if (json) headers.set('content-type', 'application/json')

  const response = await fetch('/api' + path, {
    ...init,
    headers,
    body: json ? JSON.stringify(body) : body as FormData | undefined,
  })
  if (response.status === 401) {
    if (token && token === sessionStorage.getItem('token')) {
      sessionStorage.removeItem('token')
      window.dispatchEvent(new Event('hmdp-session-ended'))
    }
    throw new RequestError('请先登录', 401)
  }
  if (!response.ok) throw new RequestError(`请求失败（${response.status}）`, response.status)
  const result = parse(await response.text(), (_key, value) => {
    if (!isLosslessNumber(value)) return value
    const number = Number(value.value)
    return Number.isInteger(number) && !Number.isSafeInteger(number) ? value.value : number
  }) as Result<T>
  if (!result.success) throw new RequestError(result.errorMsg || '请求失败', response.status)
  return result.data as T
}

export function query(path: string, params: Record<string, string | number | undefined>) {
  const search = new URLSearchParams()
  Object.entries(params).forEach(([name, value]) => {
    if (value !== undefined && value !== '') search.set(name, String(value))
  })
  return search.size ? `${path}?${search.toString()}` : path
}

export function imageUrl(image?: string) {
  const src = image?.trim()
  if (!src) return undefined
  if (/^https?:\/\//i.test(src) || src.startsWith('/imgs/')) return src
  return '/imgs/' + src.replace(/^\/+/, '')
}

export function splitImages(images?: string) {
  return images?.split(',').flatMap((src) => {
    const url = imageUrl(src)
    return url ? [url] : []
  }) ?? []
}

export function formatBlogContent(content: string) {
  return content.replace(/<br\s*\/?\s*>/gi, '\n')
}

export function formatVoucherRules(rules: string) {
  // 旧券数据既有转义换行，也有只用反斜杠分隔的中文条款。
  return rules.replace(/(?:\\r\\n|\\[rn]|\\(?=\p{Script=Han}))+/gu, '\n')
}

export const errorText = (error: unknown) => error instanceof Error ? error.message : '操作失败，请重试'
export const money = (cents: number) => (cents / 100).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
export function dateTime(value?: string) {
  if (!value) return ''
  const date = new Date(value)
  return Number.isNaN(+date) ? value : date.toLocaleString('zh-CN', { hour12: false })
}
