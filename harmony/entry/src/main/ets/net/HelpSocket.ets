// 求助推送的 WebSocket（规划 §7.1）：入口 /ws?token=…&crs=WGS84，消息 {type, id, ts, payload}，按 id 去重；
// 每 25 秒发 PING；断线按 1、2、4、8… 秒退避重连，最长 30 秒。
import { webSocket } from '@kit.NetworkKit';
import { BusinessError } from '@kit.BasicServicesKit';

export interface PushPayload {
  helpId?: number;
  volunteerName?: string;
  distanceM?: number | null;
  from?: string;
  by?: string;
  message?: string;
  takenByOther?: boolean;
}

export interface PushMessage {
  type: string;
  id: string;
  payload: PushPayload;
}

interface PingMessage {
  type: string;
  id: string;
}

export type PushListener = (message: PushMessage) => void;

const PING_MS: number = 25000;
const MAX_BACKOFF_MS: number = 30000;
const SEEN_LIMIT: number = 100;

/** http://127.0.0.1:8080/api/v1 → ws://127.0.0.1:8080/ws */
export function wsUrl(baseUrl: string, token: string): string {
  const root: string = baseUrl.replace(/^http/, 'ws').replace(/\/api\/v1\/?$/, '');
  return `${root}/ws?crs=WGS84&token=${encodeURIComponent(token)}`;
}

export class HelpSocket {
  private ws: webSocket.WebSocket | undefined = undefined;
  private url: string = '';
  private listener: PushListener = () => {
  };
  private closedByUser: boolean = true;
  private backoffMs: number = 1000;
  private pingTimer: number = -1;
  private reconnectTimer: number = -1;
  private seen: string[] = [];

  /** 连接状态变化时回调。 */
  onState: (connected: boolean) => void = () => {
  };

  open(baseUrl: string, token: string, listener: PushListener): void {
    this.url = wsUrl(baseUrl, token);
    this.listener = listener;
    this.closedByUser = false;
    if (this.ws === undefined) {
      this.connect();
    }
  }

  close(): void {
    this.closedByUser = true;
    this.clearTimers();
    const ws: webSocket.WebSocket | undefined = this.ws;
    this.ws = undefined;
    if (ws !== undefined) {
      ws.close().catch(() => {
      });
    }
    this.onState(false);
  }

  private connect(): void {
    const ws: webSocket.WebSocket = webSocket.createWebSocket();
    this.ws = ws;
    ws.on('open', () => {
      this.backoffMs = 1000;
      this.onState(true);
      this.pingTimer = setInterval(() => {
        const ping: PingMessage = { type: 'PING', id: `ping-${Date.now()}` };
        ws.send(JSON.stringify(ping)).catch(() => {
        });
      }, PING_MS);
    });
    ws.on('message', (err: BusinessError, value: string | ArrayBuffer) => {
      if (typeof value !== 'string') {
        return;
      }
      let m: PushMessage;
      try {
        m = JSON.parse(value as string) as PushMessage;
      } catch (e) {
        return;
      }
      if (m.type === 'PONG' || this.seen.includes(m.id)) {
        return;
      }
      this.seen.push(m.id);
      if (this.seen.length > SEEN_LIMIT) {
        this.seen.shift();
      }
      this.listener(m);
    });
    ws.on('close', () => {
      this.onClosed(ws);
    });
    ws.on('error', () => {
      this.onClosed(ws);
    });
    ws.connect(this.url).catch(() => {
      this.onClosed(ws);
    });
  }

  private onClosed(ws: webSocket.WebSocket): void {
    if (this.ws !== ws) {
      return;
    }
    this.clearTimers();
    this.ws = undefined;
    this.onState(false);
    if (!this.closedByUser) {
      this.reconnectTimer = setTimeout(() => {
        this.connect();
      }, this.backoffMs);
      this.backoffMs = Math.min(MAX_BACKOFF_MS, this.backoffMs * 2);
    }
  }

  private clearTimers(): void {
    if (this.pingTimer >= 0) {
      clearInterval(this.pingTimer);
      this.pingTimer = -1;
    }
    if (this.reconnectTimer >= 0) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = -1;
    }
  }
}
