// 预警引擎（规划 §7.5，纯逻辑，单测覆盖）。每次定位调用一次 onFix，返回这次应该播出的预警（最多一条）。
//   0. 只播生效事件，以及严重度 ≥ 4 的疑似事件；疑似事件说“可能有……（待确认）”（规划 §6.2.4、SRS SAF-02）；
//   1. 只看“前方”：相对方位 |Δ| ≤ 45°（离得很近时不看方位），距离不超过 30 米（视障）或 50 米（轮椅）；
//   2. 分两级：FAR 播一次，进入 10 米再播一次 NEAR；同一事件同一级只播一次，播过 NEAR 就不再播 FAR；
//   3. 严重度 5 用“危险”文案和振动；
//   4. 排序：严重度降序 → 距离升序；全局最小间隔 5 秒；队列最多积压 2 条，过期（10 秒）或已不在前方的丢弃。
import { Alert, AlertStage, Fix, Hazard, TravelProfile } from '../common/Models';
import { angleDiff, bearingDeg, distanceM } from './Geo';
import { dangerText, farText, nearText, PATTERN_DANGER, PATTERN_FAR, PATTERN_NEAR } from './Phrases';

export const NEAR_M: number = 10;
export const FAR_M_VI: number = 30;
export const FAR_M_WC: number = 50;
export const AHEAD_HALF_ANGLE: number = 45;
/** 离得这么近时不再看方位（定位误差下方位不可靠，而且已经到跟前了）。 */
export const CLOSE_IGNORE_ANGLE_M: number = 4;
export const MIN_INTERVAL_MS: number = 5000;
export const MAX_QUEUE: number = 2;
export const STALE_MS: number = 10000;
/** 疑似（待确认）事件只在严重度达到这个值时播报。 */
export const PENDING_MIN_SEVERITY: number = 4;

/**
 * 这个事件要不要播报：生效的都播；疑似的只播严重度 ≥ 4 的，免得把没确认的小问题也念给用户听；
 * 其他状态（附近事件接口不会返回）一律不播。
 */
export function shouldAnnounce(h: Hazard): boolean {
  if (h.status === 'ACTIVE') {
    return true;
  }
  return h.status === 'PENDING' && h.severity >= PENDING_MIN_SEVERITY;
}

class Candidate {
  hazard: Hazard;
  stage: AlertStage;
  distanceM: number;
  relativeDeg: number;
  createdMs: number;

  constructor(hazard: Hazard, stage: AlertStage, distanceM: number, relativeDeg: number, createdMs: number) {
    this.hazard = hazard;
    this.stage = stage;
    this.distanceM = distanceM;
    this.relativeDeg = relativeDeg;
    this.createdMs = createdMs;
  }

  key(): string {
    return `${this.hazard.id}:${this.stage}`;
  }
}

export class AlertEngine {
  private profile: TravelProfile;
  private announced: Set<string> = new Set<string>();
  private queue: Candidate[] = [];
  private lastEmitMs: number = Number.NEGATIVE_INFINITY;

  constructor(profile: TravelProfile) {
    this.profile = profile;
  }

  farRange(): number {
    return this.profile === 'VI' ? FAR_M_VI : FAR_M_WC;
  }

  /** 重新开始一次出行：清掉“已播过”的记录。 */
  reset(): void {
    this.announced.clear();
    this.queue = [];
    this.lastEmitMs = Number.NEGATIVE_INFINITY;
  }

  onFix(fix: Fix, hazards: Hazard[]): Alert | null {
    const ahead: Map<number, Candidate> = new Map<number, Candidate>();
    for (const h of hazards) {
      const c: Candidate | null = this.evaluate(fix, h);
      if (c !== null) {
        ahead.set(h.id, c);
      }
    }
    // 队列里的旧候选：过期或已经不在前方的丢掉，还在的更新距离和级别
    const kept: Candidate[] = [];
    for (const q of this.queue) {
      const current: Candidate | undefined = ahead.get(q.hazard.id);
      if (current === undefined || fix.timeMs - q.createdMs > STALE_MS) {
        continue;
      }
      q.distanceM = current.distanceM;
      q.relativeDeg = current.relativeDeg;
      if (current.stage === 'NEAR') {
        q.stage = 'NEAR';
      }
      if (!this.announced.has(q.key())) {
        kept.push(q);
      }
    }
    this.queue = kept;
    ahead.forEach((c: Candidate) => {
      if (this.announced.has(c.key()) || this.queue.some((q: Candidate) => q.hazard.id === c.hazard.id)) {
        return;
      }
      this.queue.push(c);
    });
    this.queue.sort((a: Candidate, b: Candidate) =>
      b.hazard.severity !== a.hazard.severity ? b.hazard.severity - a.hazard.severity : a.distanceM - b.distanceM);
    if (this.queue.length > MAX_QUEUE) {
      this.queue = this.queue.slice(0, MAX_QUEUE);
    }
    if (this.queue.length === 0 || fix.timeMs - this.lastEmitMs < MIN_INTERVAL_MS) {
      return null;
    }
    const next: Candidate = this.queue.shift() as Candidate;
    this.lastEmitMs = fix.timeMs;
    this.announced.add(next.key());
    if (next.stage === 'NEAR') {
      this.announced.add(`${next.hazard.id}:FAR`);
    }
    return this.toAlert(next, fix.timeMs);
  }

  private evaluate(fix: Fix, h: Hazard): Candidate | null {
    if (!shouldAnnounce(h)) {
      return null;
    }
    const d: number = distanceM(fix.lng, fix.lat, h.lng, h.lat);
    if (d > this.farRange()) {
      return null;
    }
    const rel: number = angleDiff(bearingDeg(fix.lng, fix.lat, h.lng, h.lat), fix.headingDeg);
    if (d > CLOSE_IGNORE_ANGLE_M && Math.abs(rel) > AHEAD_HALF_ANGLE) {
      return null;
    }
    const stage: AlertStage = d <= NEAR_M ? 'NEAR' : 'FAR';
    return new Candidate(h, stage, d, rel, fix.timeMs);
  }

  private toAlert(c: Candidate, nowMs: number): Alert {
    const danger: boolean = c.hazard.severity >= 5;
    const pending: boolean = c.hazard.status === 'PENDING';
    let text: string;
    let pattern: number[];
    if (danger) {
      text = dangerText(c.hazard.typeName, c.distanceM, pending);
      pattern = PATTERN_DANGER;
    } else if (c.stage === 'NEAR') {
      text = nearText(c.hazard.typeName, c.distanceM, c.relativeDeg, pending);
      pattern = PATTERN_NEAR;
    } else {
      text = farText(c.hazard.typeName, c.distanceM, c.relativeDeg, pending);
      pattern = PATTERN_FAR;
    }
    const alert: Alert = {
      eventId: c.hazard.id,
      stage: c.stage,
      severity: c.hazard.severity,
      distanceM: c.distanceM,
      text: text,
      pattern: pattern,
      createdMs: nowMs
    };
    return alert;
  }
}
