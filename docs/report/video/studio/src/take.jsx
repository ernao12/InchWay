// 录屏场景：手机（H5）、浏览器（Web 管理端）、鸿蒙模拟器，以及两种分屏
import { AbsoluteFill, OffthreadVideo, staticFile } from 'remotion';
import { Overlay, ScreenSpot, RoleBadge } from './overlays.jsx';
import { C, FONT, SH_LG, appear, clamp, easeInOut, easeOut, lerp, prog } from './theme.js';

const PHONE_H = 820;
export const HANDOFF = 0.15; // 叠加层交接时前一层的淡出时长（秒）
export const GEO = {
  phone: { main: { x: 344, y: 108, h: PHONE_H }, panel: { x: 820, w: 800 } },
  hm: { main: { x: 344, y: 108, h: PHONE_H }, panel: { x: 820, w: 800 } },
  browser: { main: { x: 254, y: 134, w: 1412, chrome: 40 } },
  split: { left: { x: 104, y: 166, h: 700 }, right: { x: 540, y: 150, w: 1300, chrome: 40 } },
  hmsplit: { left: { x: 344, y: 150, h: 780 }, right: { x: 1197, y: 150, h: 780 }, panel: { x: 820, w: 800 } },
};

/** 屏幕在画布上的方框和缩放（页面坐标 → 画布像素） */
export function screenRect(kind, side, layout) {
  const g = GEO[kind][side];
  const vp = layout.viewport;
  if (g.w) { // 浏览器：按宽度
    const s = g.w / vp.width;
    return { x: g.x, y: g.y, w: g.w, h: vp.height * s, s, chrome: g.chrome, browser: true };
  }
  const s = g.h / vp.height;
  return { x: g.x, y: g.y, w: vp.width * s, h: g.h, s, browser: false };
}

// ---------- 镜头（只用于浏览器）：推近到方框 ----------
function camAt(cam, t, vp) {
  const full = { z: 1, cx: vp.width / 2, cy: vp.height / 2 };
  if (!cam || !cam.length) return full;
  const target = (k) => {
    if (k.box === 'full') return full;
    const pad = 40;
    const zw = vp.width / (k.box.w + pad * 2), zh = vp.height / (k.box.h + pad * 2);
    const z = clamp(Math.min(zw, zh), 1, k.zoom ?? 2.2);
    return { z, cx: k.box.x + k.box.w / 2, cy: k.box.y + k.box.h / 2 };
  };
  let cur = target(cam[0]);
  for (let i = 1; i < cam.length; i++) {
    const k = cam[i];
    if (t < k.at) break;
    const nxt = target(k);
    const p = prog(t, k.at, k.dur ?? 0.9, easeInOut);
    cur = { z: lerp(cur.z, nxt.z, p), cx: lerp(cur.cx, nxt.cx, p), cy: lerp(cur.cy, nxt.cy, p) };
  }
  return cur;
}

function camTransform(c, vp, s) {
  // 内容区宽 vp.width*s；把 (cx, cy) 放到中心，再夹到不露边
  const W = vp.width * s, H = vp.height * s, k = s * c.z;
  let tx = W / 2 - c.cx * k, ty = H / 2 - c.cy * k;
  tx = clamp(tx, W - vp.width * k, 0);
  ty = clamp(ty, H - vp.height * k, 0);
  return { tx, ty, k };
}

// ---------- 设备外框 ----------
export const PhoneFrame = ({ r, children, label }) => {
  const bz = 13;
  return (
    <div style={{ position: 'absolute', left: r.x - bz, top: r.y - bz, width: r.w + bz * 2, height: r.h + bz * 2, borderRadius: 58, background: 'linear-gradient(145deg,#2a3440,#0d1117 40%,#0d1117 70%,#222b35)', boxShadow: '0 28px 64px rgba(31,41,51,0.30), 0 0 0 2px rgba(255,255,255,0.08) inset' }}>
      <div style={{ position: 'absolute', left: bz, top: bz, width: r.w, height: r.h, borderRadius: 45, overflow: 'hidden', background: '#fff' }}>
        {children}
      </div>
      {label}
    </div>
  );
};

export const BrowserFrame = ({ r, children, title, badge }) => (
  <div style={{ position: 'absolute', left: r.x, top: r.y - r.chrome, width: r.w, height: r.h + r.chrome, borderRadius: 14, overflow: 'hidden', background: '#fff', boxShadow: `${SH_LG}, 0 0 0 1px rgba(31,41,51,0.10)` }}>
    <div style={{ height: r.chrome, background: '#E9EDF2', display: 'flex', alignItems: 'center', padding: '0 16px', gap: 9, borderBottom: '1px solid #D5DBE2' }}>
      {['#EC6A5E', '#F4BF4F', '#61C554'].map((c) => <div key={c} style={{ width: 13, height: 13, borderRadius: 7, background: c }} />)}
      <div style={{ marginLeft: 18, height: 26, flex: '0 1 520px', borderRadius: 13, background: '#fff', display: 'flex', alignItems: 'center', padding: '0 14px', fontSize: 15, color: C.gray, gap: 8 }}>
        <svg width="12" height="14" viewBox="0 0 12 14"><rect x="1" y="6" width="10" height="7" rx="1.5" fill={C.light} /><path d="M3.5 6V4a2.5 2.5 0 0 1 5 0v2" stroke={C.light} strokeWidth="1.6" fill="none" /></svg>
        {title}
      </div>
      <div style={{ flex: 1 }} />
      {badge}
    </div>
    <div style={{ position: 'relative', width: r.w, height: r.h, overflow: 'hidden' }}>{children}</div>
  </div>
);

// ---------- 指针：浏览器画鼠标，手机画手指 ----------
const Cursor = ({ events, t, scale }) => {
  const moves = events.filter((e) => e.kind === 'move' || e.kind === 'click');
  if (!moves.length || t < moves[0].t - 0.3) return null;
  let p = moves[0];
  for (let i = 0; i < moves.length; i++) {
    if (moves[i].t > t) {
      const a = moves[i - 1] ?? moves[i], b = moves[i];
      const k = b.t > a.t ? clamp((t - a.t) / (b.t - a.t)) : 1;
      p = { x: lerp(a.x, b.x, k), y: lerp(a.y, b.y, k) };
      break;
    }
    p = moves[i];
  }
  const clicks = events.filter((e) => e.kind === 'click' && t >= e.t - 0.08 && t <= e.t + 0.6);
  const press = events.some((e) => e.kind === 'click' && t >= e.t - 0.1 && t <= e.t + 0.05);
  return (
    <>
      {clicks.map((c) => {
        const k = clamp((t - c.t + 0.08) / 0.6);
        return <div key={c.t} style={{ position: 'absolute', left: c.x - 28 / scale, top: c.y - 28 / scale, width: 56 / scale, height: 56 / scale, borderRadius: '50%', border: `${3 / scale}px solid ${C.yellow}`, transform: `scale(${0.3 + easeOut(k) * 1.2})`, opacity: 1 - k, background: 'rgba(242,183,5,0.18)' }} />;
      })}
      <svg width={30 / scale} height={36 / scale} viewBox="0 0 30 36" style={{ position: 'absolute', left: p.x - 3 / scale, top: p.y - 2 / scale, transform: press ? 'scale(0.9)' : 'none', transformOrigin: '0 0', filter: 'drop-shadow(0 2px 3px rgba(0,0,0,0.35))' }}>
        <path d="M3 2 L3 28 L10 21 L15 33 L20 31 L15 19.5 L25 19.5 Z" fill="#fff" stroke="#111" strokeWidth="2" strokeLinejoin="round" />
      </svg>
    </>
  );
};

const Touches = ({ events, t, scale }) => {
  const out = [];
  for (const e of events) {
    if (e.kind === 'click' || e.kind === 'tap') {
      if (t < e.t - 0.35 || t > e.t + 0.55) continue;
      const pre = clamp((t - (e.t - 0.35)) / 0.3);
      const post = clamp((t - e.t) / 0.55);
      const size = 74 / scale;
      out.push(
        <div key={`t${e.t}`} style={{ position: 'absolute', left: e.x - size / 2, top: e.y - size / 2, width: size, height: size }}>
          <div style={{ position: 'absolute', inset: 0, borderRadius: '50%', background: 'rgba(255,255,255,0.55)', border: `${3 / scale}px solid rgba(31,41,51,0.55)`, opacity: easeOut(pre) * (1 - post), transform: `scale(${t < e.t ? 1.1 - 0.2 * pre : 0.9})` }} />
          {t >= e.t && <div style={{ position: 'absolute', inset: 0, borderRadius: '50%', border: `${4 / scale}px solid ${C.yellow}`, opacity: 1 - post, transform: `scale(${1 + post * 1.3})` }} />}
        </div>,
      );
    }
    if (e.kind === 'swipe' && e.from && t >= e.t - 0.1 && t <= e.t + 0.7) {
      const k = easeInOut(clamp((t - e.t) / 0.45));
      const v = Math.min(clamp((t - e.t + 0.1) / 0.1), 1 - clamp((t - e.t - 0.45) / 0.25));
      const size = 64 / scale;
      const x = lerp(e.from.x, e.to.x, k), y = lerp(e.from.y, e.to.y, k);
      out.push(<div key={`s${e.t}`} style={{ position: 'absolute', left: x - size / 2, top: y - size / 2, width: size, height: size, borderRadius: '50%', background: 'rgba(255,255,255,0.5)', border: `${3 / scale}px solid rgba(31,41,51,0.5)`, opacity: v }} />);
    }
  }
  return <>{out}</>;
};

// ---------- 一块屏幕：视频 + 屏幕内的叠加层（随镜头缩放） ----------
const Screen = ({ r, lay, t, spots, pointer = true }) => {
  const vp = lay.viewport;
  const cam = r.browser ? camAt(lay.cam, t, vp) : { z: 1, cx: vp.width / 2, cy: vp.height / 2 };
  const { tx, ty, k } = camTransform(cam, vp, r.s);
  const z = k / r.s; // 相对基准缩放
  return (
    <div style={{ position: 'absolute', left: 0, top: 0, width: vp.width, height: vp.height, transformOrigin: '0 0', transform: `translate(${tx}px, ${ty}px) scale(${k})` }}>
      <OffthreadVideo src={staticFile(lay.clip)} muted style={{ position: 'absolute', left: 0, top: 0, width: vp.width, height: vp.height }} />
      {spots.map((ov, i) => <ScreenSpot key={i} ov={ov} t={t} z={z} s={r.s} vp={vp} />)}
      {pointer && (lay.page === 'web'
        ? <Cursor events={lay.events} t={t} scale={k} />
        : <Touches events={lay.events} t={t} scale={k} />)}
    </div>
  );
};

export const TakeScene = ({ sc, t }) => {
  const kind = sc.kind;
  const sides = Object.keys(sc.layout);
  const rects = Object.fromEntries(sides.map((s) => [s, screenRect(kind, s, sc.layout[s])]));
  const ctx = { sc, kind, rects, panel: GEO[kind].panel };
  const spotsFor = (side) => sc.overlays.filter((o) => o.type === 'spot' && (o.side ?? (sides.length === 1 ? sides[0] : 'right')) === side);
  // 同一位置前后衔接的语音气泡：卡片不动、直接换字，不做交叉淡入淡出（否则两段文字会叠在一起）
  const chained = sc.overlays.filter((o) => o.type !== 'spot').map((o, _, all) => {
    if (o.type !== 'bubble' && o.type !== 'gapbubble') return o;
    const same = (p) => p !== o && p.type === o.type && (p.y ?? null) === (o.y ?? null);
    const chainIn = all.some((p) => same(p) && p.until != null && Math.abs(p.until - o.at) < 0.06);
    const chainOut = o.until != null && all.some((p) => same(p) && Math.abs(p.at - o.until) < 0.06);
    return chainIn || chainOut ? { ...o, chainIn, chainOut } : o;
  });
  // 其他交接：前一层刚结束、后一层就出现时，前一层 0.15 秒内淡出，后一层等它淡出再出现
  const handoff = (a, b) => a !== b && !b.chainIn && !a.chainOut && a.until != null && b.at != null && b.at - a.until >= -0.05 && b.at - a.until <= 0.35;
  const others = chained.map((o) => {
    const before = chained.filter((a) => handoff(a, o));
    const fastOut = chained.some((b) => handoff(o, b));
    if (!before.length && !fastOut) return o;
    const at = before.length ? Math.max(o.at, ...before.map((a) => a.until + HANDOFF)) : o.at;
    return { ...o, at, fastOut };
  });

  const renderSide = (side) => {
    const lay = sc.layout[side];
    const r = rects[side];
    const enter = lay.enter;
    let dx = 0, op = 1;
    if (enter != null) { const p = prog(t, enter - 0.2, 0.7); dx = (1 - p) * 500; op = p; }
    if (op <= 0.001) return null;
    const role = sc.roles?.[side] ?? sc.role;
    const content = <Screen r={r} lay={lay} t={t} spots={spotsFor(side)} />;
    return (
      <div key={side} style={{ position: 'absolute', inset: 0, transform: `translateX(${dx}px)`, opacity: op }}>
        {r.browser
          ? <BrowserFrame r={r} title={'寸步无碍 · 管理端'} badge={role ? <RoleBadge role={role} small /> : null}>{content}</BrowserFrame>
          : <PhoneFrame r={r}>{content}</PhoneFrame>}
        {!r.browser && (kind === 'split' || kind === 'hmsplit') && role && (
          <div style={{ position: 'absolute', left: r.x + r.w / 2, top: r.y - 58, transform: 'translateX(-50%)', display: 'flex', gap: 12, alignItems: 'center' }}>
            <RoleBadge role={role} />
            {kind === 'hmsplit' && side === 'left' && <SimBadge />}
          </div>
        )}
      </div>
    );
  };

  const panel = GEO[kind].panel;
  const hmBadge = kind === 'hm' || kind === 'hmsplit';
  return (
    <AbsoluteFill style={{ fontFamily: FONT }}>
      {sides.map(renderSide)}
      {/* 侧栏顶部：角色铭牌（单手机布局） */}
      {(kind === 'phone' || kind === 'hm') && sc.role && (
        <div style={{ position: 'absolute', left: panel.x, top: 112, display: 'flex', gap: 14, alignItems: 'center', opacity: appear(t, sc.start + 0.1, null) }}>
          <RoleBadge role={sc.role} />
          {hmBadge && <SimBadge />}
        </div>
      )}
      {others.map((ov, i) => <Overlay key={i} ov={ov} t={t} ctx={ctx} />)}
    </AbsoluteFill>
  );
};

export const SimBadge = () => (
  <div style={{ display: 'flex', alignItems: 'center', gap: 8, padding: '6px 14px', borderRadius: 18, border: '1.5px solid rgba(31,41,51,0.18)', background: 'rgba(255,255,255,0.8)', fontSize: 20, color: C.gray, whiteSpace: 'nowrap' }}>
    <svg width="16" height="16" viewBox="0 0 16 16"><circle cx="8" cy="8" r="6.5" fill="none" stroke="currentColor" strokeWidth="1.6" /><path d="M6.3 5 L11 8 L6.3 11 Z" fill="currentColor" /></svg>
    模拟器 · 回放演示
  </div>
);

export const _unused = { lerp };
