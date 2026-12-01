import { WS_BASE } from '../api/config'
import { getToken } from './session'

/**
 * 求助推送的 WebSocket（规划 §7.1 WebSocket 协议）：消息 {type, id, ts, payload}，按 id 去重；
 * 每 25 秒发一次 PING；断线按 1、2、4、8… 秒退避重连，最长 30 秒。
 * 小程序切到后台后连接会断开，志愿者在线期间要保持小程序在前台（§7.4）。
 */
export interface PushMessage {
  type: string
  id: string
  ts: string
  payload: Record<string, unknown>
}

type Listener = (message: PushMessage) => void
type Timer = ReturnType<typeof setTimeout>

const PING_MS = 25_000
const MAX_BACKOFF_MS = 30_000
const SEEN_LIMIT = 200

export class HelpSocket {
  private task: UniApp.SocketTask | null = null
  private readonly listeners = new Set<Listener>()
  private readonly seen: string[] = []
  private pingTimer: Timer | null = null
  private reconnectTimer: Timer | null = null
  private backoffMs = 1000
  private closedByUser = true

  /** 连接状态变化时回调（界面上显示“推送已连接 / 正在重连”）。 */
  onStateChange: ((connected: boolean) => void) | null = null

  open(): void {
    this.closedByUser = false
    if (!this.task) {
      this.connect()
    }
  }

  close(): void {
    this.closedByUser = true
    this.clearTimers()
    this.task?.close({})
    this.task = null
    this.onStateChange?.(false)
  }

  subscribe(listener: Listener): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  private connect(): void {
    const token = getToken()
    if (!token) {
      return
    }
    const task = uni.connectSocket({
      url: `${WS_BASE}?crs=WGS84&token=${encodeURIComponent(token)}`,
      complete: () => {
        // 传入回调才会返回 SocketTask
      },
    })
    this.task = task
    task.onOpen(() => {
      this.backoffMs = 1000
      this.onStateChange?.(true)
      this.pingTimer = setInterval(() => {
        task.send({ data: JSON.stringify({ type: 'PING', id: `ping-${Date.now()}` }) })
      }, PING_MS)
    })
    task.onMessage((res) => {
      let message: PushMessage
      try {
        message = JSON.parse(String(res.data)) as PushMessage
      } catch {
        return
      }
      if (message.type === 'PONG' || this.seen.includes(message.id)) {
        return
      }
      this.seen.push(message.id)
      if (this.seen.length > SEEN_LIMIT) {
        this.seen.shift()
      }
      this.listeners.forEach((fn) => fn(message))
    })
    task.onClose(() => {
      this.clearTimers()
      this.task = null
      this.onStateChange?.(false)
      if (!this.closedByUser) {
        this.reconnectTimer = setTimeout(() => this.connect(), this.backoffMs)
        this.backoffMs = Math.min(MAX_BACKOFF_MS, this.backoffMs * 2)
      }
    })
    task.onError(() => {
      // 出错后会触发 onClose，在那里重连
    })
  }

  private clearTimers(): void {
    if (this.pingTimer) {
      clearInterval(this.pingTimer)
      this.pingTimer = null
    }
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer)
      this.reconnectTimer = null
    }
  }
}
