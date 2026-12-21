// 录屏场景上的叠加层：角色铭牌、聚光框、放大镜、语音气泡、数字滚动、说明卡片等
import { Img, OffthreadVideo, staticFile } from 'remotion';
import { C, MONO, MOOD, SH, SH_LG, TONES, appear, clamp, deep, easeInOut, easeOut, lerp, prog, stepped } from './theme.js';

// ---------- 通用小部件 ----------
export const RoleBadge = ({ role, small }) => {
  const tone = TONES[role.tone] ?? TONES.public;
  const fs = small ? 15 : 22;
  return (
    <div style={{ display: 'flex', alignItems: 'center', borderRadius: 40, overflow: 'hidden', fontSize: fs, fontWeight: 600, whiteSpace: 'nowrap', boxShadow: small ? 'none' : SH }}>
      <div style={{ background: tone.bg, color: tone.fg, padding: small ? '3px 10px' : '7px 16px', fontWeight: 800 }}>{role.role}</div>
      <div style={{ background: '#fff', color: C.ink, padding: small ? '3px 12px' : '7px 18px', display: 'flex', gap: 10, alignItems: 'baseline' }}>
        <span>{role.name}</span>
        {role.note && <span style={{ fontSize: fs * 0.82, fontWeight: 500, color: C.gray }}>{role.note}</span>}
      </div>
    </div>
  );
};

export const Panel = ({ x, y, w = 760, v, children, title, icon, accent = C.yellow, pad = 26, style }) => {
  if (v <= 0.001) return null;
  return (
    <div style={{ position: 'absolute', left: x + (1 - v) * 40, top: y, width: w, opacity: v, padding: pad, borderRadius: 20, background: 'rgba(255,255,255,0.97)', border: `1px solid ${C.line}`, boxShadow: SH, color: C.ink, ...style }}>
      {title && (
        <div style={{ display: 'flex', alignItems: 'center', gap: 14, fontSize: 26, fontWeight: 800, marginBottom: 16, color: C.ink }}>
          {icon && <IconBadge name={icon} color={accent} />}
          <span>{title}</span>
        </div>
      )}
      {children}
    </div>
  );
};

// 彩色底的小图标（面板标题前）
export const IconBadge = ({ name, color = C.yellow, size = 40 }) => (
  <div style={{ flex: '0 0 auto', width: size, height: size, borderRadius: size * 0.3, background: color, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
    <Icon name={name} color={color === C.yellow ? C.ink : C.white} size={size * 0.7} />
  </div>
);

export const Icon = ({ name, color = C.ink, size = 28 }) => {
  const p = { width: size, height: size, viewBox: '0 0 32 32', fill: 'none', stroke: color, strokeWidth: 2.4, strokeLinecap: 'round', strokeLinejoin: 'round' };
  switch (name) {
    case 'ai': return <svg {...p}><rect x="7" y="7" width="18" height="18" rx="3" /><path d="M12 3v4M20 3v4M12 25v4M20 25v4M3 12h4M3 20h4M25 12h4M25 20h4" /><text x="16" y="20.5" textAnchor="middle" fontSize="10" fontWeight="800" fill={color} stroke="none">AI</text></svg>;
    case 'shield': return <svg {...p}><path d="M16 3l11 4v8c0 7-5 12-11 14C10 27 5 22 5 15V7z" /><path d="M11 16l4 4 7-8" /></svg>;
    case 'wheelchair': return <svg {...p}><circle cx="13" cy="5" r="2.5" /><path d="M13 9v9h8l3 7" /><path d="M13 13h7" /><circle cx="13" cy="21" r="7" /></svg>;
    case 'clock': return <svg {...p}><circle cx="16" cy="16" r="12" /><path d="M16 9v7l5 3" /></svg>;
    case 'speaker': return <svg {...p}><path d="M5 12h5l7-6v20l-7-6H5z" /><path d="M21 11c2 1.5 2 8.5 0 10M24.5 7.5c4.5 4 4.5 13 0 17" /></svg>;
    case 'reader': return <svg {...p}><rect x="4" y="6" width="24" height="16" rx="2.5" /><path d="M9 26h14M16 22v4" /><path d="M9 12h9M9 16h6" /><path d="M22 11.5c1.2 1 1.2 4 0 5" /></svg>;
    case 'chip': return <svg {...p}><rect x="8" y="8" width="16" height="16" rx="2" /><path d="M12 4v4M16 4v4M20 4v4M12 24v4M16 24v4M20 24v4M4 12h4M4 16h4M4 20h4M24 12h4M24 16h4M24 20h4" /></svg>;
    case 'face': return <svg {...p}><circle cx="16" cy="16" r="11" /><circle cx="12" cy="14" r="1.2" fill={color} /><circle cx="20" cy="14" r="1.2" fill={color} /><path d="M11.5 20c2.5 2.5 6.5 2.5 9 0" /></svg>;
    case 'pin': return <svg {...p}><path d="M16 29s9-8.5 9-15a9 9 0 0 0-18 0c0 6.5 9 15 9 15z" /><circle cx="16" cy="14" r="3.2" /></svg>;
    case 'eye': return <svg {...p}><path d="M3 16s5-9 13-9 13 9 13 9-5 9-13 9S3 16 3 16z" /><circle cx="16" cy="16" r="4" /></svg>;
    case 'user': return <svg {...p}><circle cx="16" cy="10" r="5" /><path d="M6 28c0-6 4.5-10 10-10s10 4 10 10" /></svg>;
    case 'route': return <svg {...p}><circle cx="7" cy="25" r="3" /><circle cx="25" cy="7" r="3" /><path d="M10 25h8a5 5 0 0 0 0-10h-4a5 5 0 0 1 0-10h8" /></svg>;
    case 'vibrate': return <svg {...p}><rect x="11" y="5" width="10" height="22" rx="2" /><path d="M6 11v10M3 13v6M26 11v10M29 13v6" /></svg>;
    case 'map': return <svg {...p}><path d="M3 7l8-3 10 3 8-3v21l-8 3-10-3-8 3z" /><path d="M11 4v21M21 7v21" /></svg>;
    case 'check': return <svg {...p}><path d="M6 17l6 6 14-14" /></svg>;
    case 'cross': return <svg {...p}><path d="M8 8l16 16M24 8L8 24" /></svg>;
    case 'key': return <svg {...p}><circle cx="10" cy="16" r="6" /><path d="M16 16h13M24 16v5M28 16v4" /></svg>;
    case 'flag': return <svg {...p}><path d="M7 29V4M7 5h16l-3 5 3 5H7" /></svg>;
    default: return <svg {...p}><circle cx="16" cy="16" r="10" /></svg>;
  }
};

const Pill = ({ text, color = C.yellow, fg = C.ink, size = 20 }) => (
  <span style={{ display: 'inline-block', padding: '3px 12px', borderRadius: 14, background: color, color: fg, fontSize: size, fontWeight: 700, whiteSpace: 'nowrap' }}>{text}</span>
);

// ---------- 屏幕内的聚光框（随镜头缩放，标签保持原大） ----------
export const ScreenSpot = ({ ov, t, z, s, vp }) => {
  const v = appear(t, ov.at, ov.until, 0.3, 0.3);
  if (v <= 0) return null;
  const mood = MOOD[ov.tone ?? 'warn'];
  const k = 1 / (s * z); // 画布 1px 对应的页面单位
  const pad = 6 * k;
  const b = { x: ov.box.x - pad, y: ov.box.y - pad, w: ov.box.w + pad * 2, h: ov.box.h + pad * 2 };
  const pulse = 1 + 0.04 * Math.sin((t - ov.at) * 6) * (1 - prog(t, ov.at, 1.2));
  // 标签放框上方；上方放不下就放下方；下方也出画面就放在框内顶部
  const above = b.y > 60 * k, below = b.y + b.h + 60 * k < vp.height;
  const labelAbove = above && (b.y > vp.height * 0.18 || !below);
  const inside = !above && !below;
  return (
    <div style={{ position: 'absolute', left: 0, top: 0, width: vp.width, height: vp.height, opacity: v, pointerEvents: 'none' }}>
      <div style={{
        position: 'absolute', left: b.x, top: b.y, width: b.w, height: b.h, borderRadius: (ov.round ? b.w / 2 : 10 * k),
        border: `${3.5 * k}px solid ${mood.c}`, boxShadow: `0 0 0 ${4000 * k}px rgba(10,16,24,${0.38 * v}), 0 0 ${24 * k}px ${mood.c}`,
        transform: `scale(${pulse})`, transformOrigin: 'center',
      }} />
      {ov.label && (
        <div style={{ position: 'absolute', left: clamp(b.x + b.w / 2, 120 * k, vp.width - 120 * k), top: inside ? b.y + 14 * k : labelAbove ? b.y - 12 * k : b.y + b.h + 12 * k, transform: `translate(-50%, ${labelAbove && !inside ? '-100%' : '0'}) scale(${k})`, transformOrigin: labelAbove && !inside ? 'center bottom' : 'center top', whiteSpace: 'nowrap' }}>
          <div style={{ padding: '6px 16px', borderRadius: 10, background: mood.c, color: C.ink, fontSize: 24, fontWeight: 800, boxShadow: '0 6px 18px rgba(31,41,51,0.28)' }}>{ov.label}</div>
        </div>
      )}
    </div>
  );
};

// ---------- 分发 ----------
const SAFE_BOTTOM = 950; // 字幕在这条线以下
export const textW = (s, fs) => [...String(s ?? '')].reduce((w, c) => w + (/[\x20-\x7e]/.test(c) ? 0.56 : 1), 0) * fs;

export const Overlay = ({ ov, t, ctx }) => {
  const Comp = KINDS[ov.type];
  if (!Comp) return null;
  if (t < (ov.at ?? -1e9) - 0.6 || t > (ov.until ?? 1e9) + 0.8) return null;
  const el = <Comp ov={ov} t={t} ctx={ctx} />;
  if (!ov.fastOut || t < ov.until) return el;
  // 交接给下一层：0.15 秒内淡出（见 take.jsx 的 HANDOFF）
  const k = 1 - clamp((t - ov.until) / 0.15);
  return k > 0 ? <div style={{ position: 'absolute', inset: 0, opacity: k }}>{el}</div> : null;
};

const sideOf = (ov, ctx) => ov.side ?? (ctx.rects.main ? 'main' : 'left');
const devRect = (ctx, side, box) => {
  const r = ctx.rects[side];
  return { x: r.x + box.x * r.s, y: r.y + box.y * r.s, w: box.w * r.s, h: box.h * r.s };
};
const panelX = (ctx) => ctx.panel?.x ?? 820;

// 放大镜：屏幕上框出一块，侧栏里放大显示
const Loupe = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until, 0.4, 0.3);
  if (v <= 0) return null;
  const side = sideOf(ov, ctx);
  const lay = ctx.sc.layout[side];
  const vp = lay.viewport;
  const b = ov.box;
  const dr = devRect(ctx, side, b);
  const x = panelX(ctx) + 10, y = ov.y ?? 250;
  const head = 44;
  const maxW = ov.w ?? 760, maxH = ov.h ?? (SAFE_BOTTOM - y - head);
  const m = Math.min(ov.scale ?? 99, maxW / b.w, maxH / b.h);
  const w = b.w * m, h = b.h * m;
  const grow = easeOut(prog(t, ov.at, 0.5));
  return (
    <>
      <div style={{ position: 'absolute', left: dr.x - 4, top: dr.y - 4, width: dr.w + 8, height: dr.h + 8, borderRadius: 10, border: `3px solid ${C.yellow}`, boxShadow: `0 0 18px ${C.yellow}`, opacity: v }} />
      <svg width="1920" height="1080" style={{ position: 'absolute', left: 0, top: 0, opacity: v * 0.9, pointerEvents: 'none' }}>
        <path d={`M ${dr.x + dr.w + 4} ${dr.y + dr.h / 2} C ${dr.x + dr.w + 60} ${dr.y + dr.h / 2}, ${x - 60} ${y + head + h / 2}, ${x} ${y + head + h / 2}`} stroke={C.amber} strokeWidth="3" fill="none" strokeDasharray="7 6" />
        <circle cx={dr.x + dr.w + 4} cy={dr.y + dr.h / 2} r="5" fill={C.amber} />
      </svg>
      <div style={{ position: 'absolute', left: x + (1 - v) * 30, top: y, width: w, opacity: v, borderRadius: 16, overflow: 'hidden', boxShadow: SH_LG, border: `2px solid ${C.yellow}`, transform: `scale(${0.92 + 0.08 * grow})`, transformOrigin: 'left center' }}>
        <div style={{ height: head, background: C.yellow, color: C.ink, display: 'flex', alignItems: 'center', gap: 10, padding: '0 16px', fontSize: 23, fontWeight: 800, whiteSpace: 'nowrap', overflow: 'hidden' }}>
          <svg width="22" height="22" viewBox="0 0 22 22"><circle cx="9" cy="9" r="6.5" stroke={C.ink} strokeWidth="2.4" fill="none" /><path d="M14 14l6 6" stroke={C.ink} strokeWidth="2.6" strokeLinecap="round" /></svg>
          {ov.label}
        </div>
        <div style={{ position: 'relative', width: w, height: h, overflow: 'hidden', background: '#fff' }}>
          {ov.stillFile
            ? <Img src={staticFile(ov.stillFile)} style={{ position: 'absolute', left: -b.x * m, top: -b.y * m, width: vp.width * m, height: vp.height * m }} />
            : <OffthreadVideo src={staticFile(lay.clip)} muted style={{ position: 'absolute', left: -b.x * m, top: -b.y * m, width: vp.width * m, height: vp.height * m }} />}
        </div>
      </div>
    </>
  );
};

const Shutter = ({ ov, t, ctx }) => {
  const r = ctx.rects[sideOf(ov, ctx)];
  const k = (t - ov.at) / 0.35;
  if (k < 0 || k > 1) return null;
  return <div style={{ position: 'absolute', left: r.x, top: r.y, width: r.w, height: r.h, borderRadius: 45, background: '#fff', opacity: k < 0.25 ? k / 0.25 : 1 - (k - 0.25) / 0.75 }} />;
};

const Chip = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  const wEst = textW(ov.text, 27) + 110;
  const x = Math.min(ov.x ?? panelX(ctx) + 10, 1890 - wEst), y = ov.y ?? 300;
  const spin = ov.icon === 'ai';
  return (
    <div style={{ position: 'absolute', left: x + (1 - v) * 30, top: y, opacity: v, display: 'flex', alignItems: 'center', gap: 14, padding: '12px 24px', borderRadius: 40, background: 'rgba(255,255,255,0.97)', border: `2px solid ${C.yellow}`, color: C.ink, fontSize: 27, fontWeight: 700, whiteSpace: 'nowrap', boxShadow: SH }}>
      {spin
        ? <svg width="30" height="30" viewBox="0 0 30 30" style={{ transform: `rotate(${(t * 360) % 360}deg)` }}><circle cx="15" cy="15" r="11" stroke={C.track} strokeWidth="4" fill="none" /><path d="M15 4 A11 11 0 0 1 26 15" stroke={C.amber} strokeWidth="4" fill="none" strokeLinecap="round" /></svg>
        : <Icon name={ov.icon ?? 'chip'} color={C.gold} size={30} />}
      {ov.text}
    </div>
  );
};

const PhotoCard = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until, 0.5, 0.35);
  if (v <= 0) return null;
  const x = panelX(ctx) + 40, y = ov.y ?? 280;
  return (
    <div style={{ position: 'absolute', left: x, top: y, opacity: v, transform: `rotate(${-3 + 3 * (1 - v)}deg) translateY(${(1 - v) * 30}px)`, background: '#fff', padding: '14px 14px 18px', borderRadius: 8, boxShadow: SH_LG, border: '1px solid rgba(31,41,51,0.08)' }}>
      <Img src={staticFile(ov.stillFile ?? 'stills/photo-bike.jpg')} style={{ width: 330, height: 440, objectFit: 'cover', display: 'block' }} />
      <div style={{ marginTop: 12, color: C.ink, fontSize: 23, fontWeight: 700, textAlign: 'center', width: 330 }}>{ov.caption}</div>
    </div>
  );
};

const Stack3 = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until, 0.4, 0.3);
  if (v <= 0) return null;
  const x = panelX(ctx) + 10, y = ov.y ?? 250;
  const labels = ['第 1 次', '第 2 次', '第 3 次'];
  return (
    <Panel x={x} y={y} w={700} v={v} title="同一张照片，连报 3 次" icon="user" accent={C.orange}>
      <div style={{ display: 'flex', gap: 22 }}>
        {labels.map((l, i) => {
          const k = prog(t, ov.at + i * 0.22, 0.4);
          return (
            <div key={l} style={{ opacity: k, transform: `translateY(${(1 - k) * 20}px)`, textAlign: 'center' }}>
              <div style={{ background: '#EEF2F6', padding: 6, borderRadius: 6 }}>
                <Img src={staticFile(ov.stillFile ?? 'stills/photo-bike.jpg')} style={{ width: 150, height: 200, objectFit: 'cover', display: 'block', filter: i < 2 ? 'grayscale(0.3)' : 'none' }} />
              </div>
              <div style={{ marginTop: 10, fontSize: 22, fontWeight: 700, color: i === 2 ? C.orangeDeep : C.gray }}>{l}</div>
            </div>
          );
        })}
      </div>
    </Panel>
  );
};

const Ticker = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  const x = panelX(ctx) + 10, y = ov.y ?? 640;
  const steps = ov.from != null ? [{ at: -1, value: ov.from, state: ov.steps[0].state }, ...ov.steps] : ov.steps;
  // 数字提前 0.8 秒开始滚，念到这个数时正好停住
  const value = stepped(t, steps.map((x) => ({ ...x, at: x.at - 0.8 })), 1.0);
  let state = ov.steps[0].state;
  for (const s of ov.steps) if (t >= s.at + 0.6) state = s.state;
  const active = state === '生效';
  const W = 640, thr = 75;
  const crossK = ov.cross ? 1 - clamp(Math.abs(t - ov.cross - 0.2) / 0.5) : 0;
  const stampK = ov.stamp ? prog(t, ov.stamp, 0.35) : 0;
  return (
    <Panel x={x} y={y} w={W + 60} v={v} pad={28}>
      <div style={{ display: 'flex', alignItems: 'flex-end', justifyContent: 'space-between' }}>
        <div>
          <div style={{ fontSize: 24, color: C.gray, fontWeight: 600 }}>{ov.label ?? '可信度'}</div>
          <div style={{ fontSize: 96, fontWeight: 800, lineHeight: 1, fontVariantNumeric: 'tabular-nums', color: active ? C.green : C.gold }}>{Math.round(value)}<span style={{ fontSize: 56 }}>%</span></div>
        </div>
        <div style={{ marginBottom: 12, display: 'flex', alignItems: 'center', gap: 14 }}>
          <Pill text={state} color={active ? C.green : C.yellow} fg={active ? '#fff' : C.ink} size={26} />
          {stampK > 0 && (
            <div style={{ transform: `rotate(-8deg) scale(${2.2 - 1.2 * stampK})`, opacity: stampK, border: `4px solid ${C.green}`, color: C.green, padding: '4px 14px', borderRadius: 10, fontSize: 30, fontWeight: 900 }}>已生效</div>
          )}
        </div>
      </div>
      <div style={{ position: 'relative', marginTop: 22, height: 26, width: W, borderRadius: 13, background: C.track }}>
        <div style={{ position: 'absolute', left: 0, top: 0, bottom: 0, width: `${value}%`, borderRadius: 13, background: active ? `linear-gradient(90deg, ${C.green}, ${C.greenLight})` : `linear-gradient(90deg, #b88a00, ${C.yellow})` }} />
        <div style={{ position: 'absolute', left: `${thr}%`, top: -10, bottom: -10, width: 3, background: C.ink, boxShadow: `0 0 ${4 + crossK * 24}px rgba(242,183,5,${0.4 + crossK * 0.6})` }} />
      </div>
      <div style={{ position: 'relative', height: 30, width: W, marginTop: 8 }}>
        <div style={{ position: 'absolute', left: `${thr}%`, transform: 'translateX(-50%)', fontSize: 21, fontWeight: 700, whiteSpace: 'nowrap' }}>生效线 75%</div>
        <div style={{ position: 'absolute', left: '40%', transform: 'translateX(-50%)', fontSize: 18, color: C.muted }}>40% 失效</div>
      </div>
    </Panel>
  );
};

const Row = ({ k, icon, color = C.yellow, children }) => (
  <div style={{ display: 'flex', gap: 16, alignItems: 'flex-start', opacity: 0.25 + 0.75 * k, transform: `translateX(${(1 - k) * 16}px)`, marginTop: 16 }}>
    <div style={{ flex: '0 0 44px', height: 44, borderRadius: 22, background: k > 0.5 ? color : C.track, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
      <Icon name={icon} color={k > 0.5 ? C.ink : C.muted} size={26} />
    </div>
    <div style={{ flex: 1, fontSize: 26, lineHeight: 1.45 }}>{children}</div>
  </div>
);

const Privacy = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  const m = ov.marks;
  return (
    <Panel x={panelX(ctx) + 10} y={ov.y ?? 610} w={740} v={v} title="识别之前，先保护隐私" icon="shield" accent={C.tealLight}>
      <Row k={prog(t, m.face)} icon="face" color={C.tealLight}>给照片里的<b>人脸打码</b></Row>
      <Row k={prog(t, m.exif)} icon="pin" color={C.tealLight}>去掉照片自带的<b>位置信息</b>（EXIF）</Row>
      <Row k={prog(t, m.model)} icon="eye" color={C.tealLight}>大模型<b>只看打码后的图</b></Row>
    </Panel>
  );
};

const Calib = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  const m = ov.marks;
  const k1 = prog(t, m.high), k2 = prog(t, m.fix), k3 = prog(t, m.one);
  const bar = (label, val, color, k) => (
    <div style={{ display: 'flex', alignItems: 'center', gap: 12, marginTop: 8 }}>
      <div style={{ width: 150, fontSize: 21, color: C.gray }}>{label}</div>
      <div style={{ width: 360, height: 22, borderRadius: 11, background: C.track }}>
        <div style={{ width: `${val * k}%`, height: '100%', borderRadius: 11, background: color }} />
      </div>
      <div style={{ fontSize: 24, fontWeight: 800, color: deep(color), fontVariantNumeric: 'tabular-nums' }}>{Math.round(val * k)}%</div>
    </div>
  );
  return (
    <Panel x={panelX(ctx) + 10} y={ov.y ?? 170} w={760} v={v} title="为什么不直接生效？" icon="ai" accent={C.yellow}>
      <Row k={k1} icon="ai">大模型自报的把握往往偏高</Row>
      <div style={{ marginLeft: 60, opacity: k1 }}>
        {bar('模型说“有”', 95, C.redLight, k1)}
        {bar('实际真有', 44, C.greenLight, prog(t, m.high + 0.5, 0.8))}
        <div style={{ fontSize: 18, color: C.muted, marginTop: 6 }}>千问在评测集上说“有障碍”的 116 张图</div>
      </div>
      <Row k={k2} icon="check">按评测数据做保序回归校准：误差 ECE <b>0.403 → 0.080</b></Row>
      <Row k={k3} icon="user">只有 <b>1 个人</b>上报，证据还不够</Row>
    </Panel>
  );
};

const Formula = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  const m = ov.marks;
  const k2 = prog(t, m.dup);
  const ws = [1, 0.2, 0.04];
  return (
    <Panel x={panelX(ctx) + 10} y={ov.y ?? 200} w={760} v={v} title="刷单为什么没用？" icon="shield" accent={C.yellow}>
      <div style={{ fontFamily: MONO, fontSize: 25, color: C.ink, background: 'rgba(31,41,51,0.05)', borderRadius: 10, padding: '10px 16px' }}>
        ℓ = ln[P / (1 − P)]　每条证据的 Δℓ 相加
      </div>
      <Row k={prog(t, m.low)} icon="user">信誉不高于 0.5：只算<b>照片本身</b>（AI 项）</Row>
      <Row k={k2} icon="cross">同一个人第 k 次上报：权重 × <b>0.2</b><sup>k−1</sup></Row>
      <div style={{ display: 'flex', gap: 26, marginLeft: 60, marginTop: 12, alignItems: 'flex-end', height: 120, opacity: k2 }}>
        {ws.map((w, i) => {
          const kk = prog(t, m.dup + 0.3 + i * 0.25, 0.5);
          return (
            <div key={i} style={{ textAlign: 'center', width: 110 }}>
              <div style={{ fontSize: 22, fontWeight: 800, color: C.gold, marginBottom: 4 }}>{w}</div>
              <div style={{ height: 80 * w * kk + 2, background: C.yellow, borderRadius: 6 }} />
              <div style={{ fontSize: 19, color: C.gray, marginTop: 6 }}>第 {i + 1} 次</div>
            </div>
          );
        })}
      </div>
      <Row k={prog(t, m.decay)} icon="check">连报 3 次：46% → 55%，仍是<b>待确认</b></Row>
    </Panel>
  );
};

const Card = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  const accent = ov.tone === 'teal' ? C.tealLight : C.yellow;
  return (
    <Panel x={ov.x ?? panelX(ctx) + 10} y={ov.y ?? 250} w={ov.w ?? 700} v={v} title={ov.title} icon={ov.icon} accent={accent}>
      {ov.lines.map((l, i) => {
        const k = prog(t, ov.at + 0.25 + i * 0.35);
        return <div key={i} style={{ fontSize: 27, lineHeight: 1.55, opacity: k, transform: `translateX(${(1 - k) * 12}px)` }}>· {l}</div>;
      })}
    </Panel>
  );
};

const RouteCmp = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  const m = ov.marks;
  const row = (k, ok, title, detail) => (
    <div style={{ display: 'flex', gap: 16, alignItems: 'center', marginTop: 14, opacity: 0.2 + 0.8 * k, transform: `translateX(${(1 - k) * 16}px)`, padding: '14px 18px', borderRadius: 14, background: ok ? 'rgba(59,122,30,0.10)' : 'rgba(184,58,46,0.07)', border: `1.5px solid ${ok ? C.greenLight : 'rgba(224,103,91,0.6)'}` }}>
      <Icon name={ok ? 'check' : 'cross'} color={ok ? C.green : C.red} size={34} />
      <div>
        <div style={{ fontSize: 27, fontWeight: 800 }}>{title}</div>
        <div style={{ fontSize: 22, color: C.gray, marginTop: 2 }}>{detail}</div>
      </div>
    </div>
  );
  return (
    <Panel x={panelX(ctx) + 10} y={ov.y ?? 230} w={720} v={v} title="同一个终点，两条路线" icon="route" accent={C.yellow}>
      {row(prog(t, m.short), false, '普通最短路 · 从 A 口进站', '正好经过被占的那段盲道')}
      {row(prog(t, m.vi), true, '视障路线 · 改从 B 口进站', '多走 45 米，避开了这处障碍')}
    </Panel>
  );
};

const Entrances = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  const m = ov.marks;
  const row = (k, name, text, ok) => (
    <div style={{ display: 'flex', alignItems: 'center', gap: 16, marginTop: 12, opacity: 0.2 + 0.8 * k, transform: `translateX(${(1 - k) * 16}px)` }}>
      <div style={{ width: 64, height: 64, borderRadius: 14, background: ok ? C.green : C.track, color: ok ? C.white : C.gray, display: 'flex', alignItems: 'center', justifyContent: 'center', fontSize: 30, fontWeight: 900 }}>{name}</div>
      <div style={{ flex: 1, fontSize: 26 }}>{text}</div>
      <Icon name={ok ? 'check' : 'cross'} color={ok ? C.green : C.red} size={34} />
    </div>
  );
  return (
    <Panel x={panelX(ctx) + 10} y={ov.y ?? 230} w={720} v={v} title="手动轮椅：先看出入口能不能进" icon="wheelchair" accent={C.yellow}>
      {row(prog(t, m.a), 'A', '直梯暂停使用', false)}
      {row(prog(t, m.b), 'B', '只有台阶和扶梯', false)}
      {row(prog(t, m.c), 'C', '有直梯 → 推荐，并写明理由', true)}
    </Panel>
  );
};

// 语音播报气泡
const Bubble = ({ ov, t, ctx, x, y, w = 740, title = '语音播报', icon = 'speaker' }) => {
  const v = appear(t, ov.at, ov.until, ov.chainIn ? 0.001 : 0.3, ov.chainOut ? 0.001 : 0.25);
  if (v <= 0) return null;
  const mood = MOOD[ov.tone ?? 'info'];
  const px = x ?? panelX(ctx) + 10, py = y ?? ov.y ?? 250;
  const pop = easeOut(prog(t, ov.at, 0.35));
  const s0 = ov.chainIn ? 0.975 : 0.94; // 衔接的气泡只轻轻一跳，表示内容更新
  return (
    <div style={{ position: 'absolute', left: px, top: py, width: w, opacity: v, transform: `scale(${s0 + (1 - s0) * pop})`, transformOrigin: 'left center', borderRadius: 20, background: 'rgba(255,255,255,0.97)', border: `2px solid ${mood.c}`, boxShadow: `${SH}, 0 0 30px ${mood.bg}`, color: C.ink, padding: '20px 26px' }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 12, color: mood.ink, fontSize: 22, fontWeight: 700 }}>
        <Icon name={icon} color={mood.ink} size={28} />
        <span>{title}</span>
        <Waves t={t - ov.at} color={mood.c} />
      </div>
      <div style={{ marginTop: 10, fontSize: 31, fontWeight: 700, lineHeight: 1.4 }}>“{ov.text}”</div>
    </div>
  );
};

const Waves = ({ t, color }) => (
  <div style={{ display: 'flex', gap: 4, alignItems: 'center', height: 24, marginLeft: 6 }}>
    {[0, 1, 2, 3, 4].map((i) => {
      const live = t < 2.5;
      const h = live ? 6 + 16 * Math.abs(Math.sin(t * 9 + i * 1.3)) : 6;
      return <div key={i} style={{ width: 4, height: h, borderRadius: 2, background: color, opacity: 0.9 }} />;
    })}
  </div>
);

const A11y = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  let cur = null;
  for (const it of ov.items) if (t >= it.at) cur = it;
  if (!cur) return null;
  const dr = devRect(ctx, 'main', cur.box);
  const k = prog(t, cur.at, 0.35);
  return (
    <>
      <div style={{ position: 'absolute', left: dr.x - 4, top: dr.y - 4, width: dr.w + 8, height: dr.h + 8, borderRadius: 14, border: `3.5px solid ${C.yellow}`, boxShadow: `0 0 22px ${C.yellow}`, opacity: v * k }} />
      <Bubble ov={{ ...ov, at: cur.at, until: ov.until, text: `${cur.text}。${cur.desc}`, tone: 'warn' }} t={t} ctx={ctx} y={ov.y ?? 230} title="读屏朗读" icon="reader" />
    </>
  );
};

// 振动节奏：模拟器上用波形条表示
const Wave = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  const m = ov.marks;
  const rows = [
    { k: m.far, label: '前方约 30 米', pat: [300], text: '短振 1 次', c: C.yellow },
    { k: m.near, label: '10 米以内', pat: [200, 100, 200, 100, 200], text: '短振 3 次', c: C.orange },
    { k: m.danger, label: '危险', pat: [600, 100, 600, 100, 600], text: '长振 3 次', c: C.redLight },
  ];
  return (
    <Panel x={panelX(ctx) + 10} y={ov.y ?? 560} w={740} v={v} title="振动节奏（模拟器上画成波形）" icon="vibrate" accent={C.yellow}>
      {rows.map((r) => {
        const k = prog(t, r.k);
        let x = 0;
        return (
          <div key={r.label} style={{ display: 'flex', alignItems: 'center', gap: 16, marginTop: 12, opacity: 0.25 + 0.75 * k }}>
            <div style={{ width: 170, fontSize: 24, fontWeight: 700 }}>{r.label}</div>
            <svg width="300" height="34">
              {r.pat.map((ms, i) => {
                const w = ms * 0.14;
                const el = i % 2 === 0 ? <rect key={i} x={x} y={4} width={w * k} height={26} rx={4} fill={r.c} /> : null;
                x += w;
                return el;
              })}
            </svg>
            <div style={{ fontSize: 22, color: C.gray }}>{r.text}</div>
          </div>
        );
      })}
    </Panel>
  );
};

// 小地图：轨迹回放的位置和三处障碍（一直向前走）
const takeTimeAt = (pieces, t) => {
  for (const p of pieces) if (t >= p.o0 && t <= p.o1) return p.t0 + ((t - p.o0) / (p.o1 - p.o0 || 1)) * (p.t1 - p.t0);
  return t < pieces[0].o0 ? pieces[0].t0 : pieces.at(-1).t1;
};
const MiniMap = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  const pieces = ctx.sc.layout.main.pieces;
  const walked = Math.max(0, (takeTimeAt(pieces, t) - ov.walk.start) * ov.walk.speed);
  const W = 740, H = 320, cy = 162, ppm = 7.2;
  const px = (m) => 46 + (m + 12) * ppm; // −12 m … 79 m
  const hz = [
    { m: -8, side: 0, name: '人行道被占', c: C.light, behind: true },
    { m: 36, side: 5, name: '盲道被占压（偏右 5 米）', c: C.yellow },
    { m: 60, side: 0, name: '施工围挡（危险）', c: C.redLight },
  ];
  const me = px(walked);
  const coneK = ov.marks?.cone ? prog(t, ov.marks.cone, 0.6) : 0;
  const behindK = ov.marks?.behind ? prog(t, ov.marks.behind + 0.6, 0.5) : 0;
  const R30 = 30 * ppm, R10 = 10 * ppm, c45 = Math.SQRT1_2;
  const sector = (R) => `M ${me} ${cy} L ${me + R * c45} ${cy - R * c45} A ${R} ${R} 0 0 1 ${me + R * c45} ${cy + R * c45} Z`;
  return (
    <Panel x={panelX(ctx) + 10} y={ov.y ?? 560} w={W} v={v} pad={0} style={{ overflow: 'hidden' }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 12, padding: '16px 22px 0', fontSize: 23, fontWeight: 800, color: C.ink }}>
        <Icon name="map" color={C.gold} size={28} />轨迹回放示意
        <span style={{ marginLeft: 'auto', fontSize: 20, fontWeight: 500, color: C.gray, fontVariantNumeric: 'tabular-nums' }}>已走 {Math.round(walked)} 米</span>
      </div>
      <svg width={W} height={H}>
        <rect x={16} y={cy - 20} width={W - 32} height={40} rx={8} fill="rgba(31,41,51,0.06)" />
        <line x1={16} y1={cy} x2={W - 16} y2={cy} stroke={C.yellow} strokeWidth="6" strokeDasharray="2 10" opacity="0.9" />
        <path d={sector(R30)} fill={`rgba(242,183,5,${0.08 + 0.12 * coneK})`} stroke={`rgba(242,183,5,${0.3 + 0.5 * coneK})`} strokeWidth="2" />
        <path d={sector(R10)} fill="rgba(242,183,5,0.12)" stroke="rgba(242,183,5,0.6)" strokeWidth="2" />
        <text x={me + R10 * c45 + 6} y={cy - R10 * c45 - 4} fill={C.gray} fontSize="17">10 米</text>
        <text x={me + R30 * c45 + 6} y={cy - R30 * c45 + 14} fill={C.gray} fontSize="17">30 米</text>
        {coneK > 0 && <text x={me + R30 * c45 + 6} y={cy + R30 * c45 - 6} fill={C.gold} fontSize="18" fontWeight="700" opacity={coneK}>只看前方 ±45°</text>}
        {hz.map((h) => {
          const x = px(h.m), y = cy + h.side * ppm, d = Math.round(h.m - walked);
          return (
            <g key={h.name} opacity={h.behind ? 0.55 + 0.45 * behindK : 1}>
              <rect x={x - 12} y={y - 12} width={24} height={24} rx={4} fill={h.c} transform={`rotate(45 ${x} ${y})`} />
              <text x={x} y={y + 44} fill={C.ink} fontSize="18" fontWeight="700" textAnchor="middle">{h.name}</text>
              {!h.behind && d > 0 && <text x={x} y={cy - 26} fill={deep(h.c)} fontSize="19" fontWeight="800" textAnchor="middle">{d} 米</text>}
              {h.behind && <text x={x} y={cy - 26} fill={C.muted} fontSize="18" fontWeight="700" textAnchor="middle">{behindK > 0 ? '身后，不提醒' : '身后'}</text>}
            </g>
          );
        })}
        <circle cx={me} cy={cy} r={14} fill={C.tealLight} stroke="#fff" strokeWidth="4" />
        <path d={`M ${me + 20} ${cy} l 14 0 m -6 -6 l 6 6 l -6 6`} stroke={C.teal} strokeWidth="3" fill="none" />
      </svg>
    </Panel>
  );
};

const Countdown = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until, 0.2, 0.25);
  if (v <= 0) return null;
  let n = 3, since = ov.ticks[0];
  ov.ticks.forEach((tk, i) => { if (t >= tk) { n = 3 - i; since = tk; } });
  const k = prog(t, since, 0.35);
  const x = panelX(ctx) + 30, y = ov.y ?? 450;
  return (
    <div style={{ position: 'absolute', left: x, top: y, opacity: v, display: 'flex', alignItems: 'center', gap: 30 }}>
      <div style={{ width: 170, height: 170, borderRadius: 85, border: `8px solid ${C.yellow}`, background: 'rgba(255,255,255,0.92)', boxShadow: SH, display: 'flex', alignItems: 'center', justifyContent: 'center', fontSize: 110, fontWeight: 900, color: C.gold, transform: `scale(${1.25 - 0.25 * k})` }}>{n}</div>
      <div style={{ fontSize: 30, lineHeight: 1.5, maxWidth: 480 }}>3 秒倒计时，防止误触<br /><span style={{ color: C.gray, fontSize: 25 }}>倒计时内再按一次就取消</span></div>
    </div>
  );
};

const GapBubble = ({ ov, t, ctx }) => {
  const l = ctx.rects.left, r = ctx.rects.right;
  const gx = l.x + l.w + 40, gw = r.x - (l.x + l.w) - 80;
  return <Bubble ov={ov} t={t} ctx={ctx} x={gx} y={ov.y ?? 470} w={gw} />;
};

const Link = ({ ov, t, ctx }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  const l = ctx.rects.left, r = ctx.rects.right;
  const x1 = l.x + l.w + 20, x2 = r.x - 20, y = 300;
  const dots = [0, 0.33, 0.66].map((o) => ((t * 0.6 + o) % 1));
  return (
    <svg width="1920" height="1080" style={{ position: 'absolute', left: 0, top: 0, opacity: v }}>
      <path d={`M ${x1} ${y} Q ${(x1 + x2) / 2} ${y - 90} ${x2} ${y}`} stroke={C.tealLight} strokeWidth="3" fill="none" strokeDasharray="8 8" />
      {dots.map((d, i) => {
        const xx = lerp(x1, x2, d), yy = y - 90 * 4 * d * (1 - d) * 0.5 * 2 * 0.5;
        return <circle key={i} cx={xx} cy={yy} r="7" fill={C.tealLight} />;
      })}
      <text x={(x1 + x2) / 2} y={y - 70} fill={C.teal} fontSize="26" fontWeight="800" textAnchor="middle">{ov.text}</text>
    </svg>
  );
};

const Inset = ({ ov, t }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  return (
    <div style={{ position: 'absolute', left: ov.x, top: ov.y, opacity: v, transform: `translateY(${(1 - v) * 20}px)`, background: '#fff', borderRadius: 14, padding: 12, border: `1px solid ${C.line}`, boxShadow: SH, color: C.ink }}>
      <Img src={staticFile(ov.stillFile)} style={{ width: 300, display: 'block', borderRadius: 8 }} />
      <div style={{ fontSize: 21, marginTop: 8, textAlign: 'center', fontWeight: 600 }}>{ov.label}</div>
    </div>
  );
};

const Lines3 = ({ ov, t }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  return (
    <div style={{ position: 'absolute', left: ov.x, top: ov.y, opacity: v, display: 'flex', flexDirection: 'column', gap: 12 }}>
      {ov.items.map((it) => {
        const k = prog(t, it.at, 0.35);
        const mood = MOOD[it.tone];
        return <div key={it.text} style={{ opacity: k, transform: `translateX(${(1 - k) * 20}px)`, padding: '8px 18px', borderRadius: 12, background: 'rgba(255,255,255,0.97)', border: `2px solid ${mood.c}`, color: mood.ink, fontSize: 25, fontWeight: 800, whiteSpace: 'nowrap', boxShadow: SH }}>{it.text}</div>;
      })}
    </div>
  );
};

const Keycap = ({ ov, t }) => {
  const v = appear(t, ov.at, ov.until);
  if (v <= 0) return null;
  const down = t >= ov.down && t <= ov.up;
  return (
    <div style={{ position: 'absolute', left: ov.x, top: ov.y, opacity: v, display: 'flex', alignItems: 'center', gap: 18 }}>
      <div style={{ width: 96, height: 96, borderRadius: 16, background: down ? '#d9dee5' : '#fff', color: C.ink, fontSize: 52, fontWeight: 800, display: 'flex', alignItems: 'center', justifyContent: 'center', boxShadow: down ? '0 2px 0 #8a96a3, 0 4px 12px rgba(31,41,51,0.2)' : '0 9px 0 #8a96a3, 0 14px 24px rgba(31,41,51,0.22)', transform: `translateY(${down ? 7 : 0}px)` }}>{ov.key}</div>
      <div style={{ padding: '10px 18px', borderRadius: 12, background: '#fff', color: C.ink, fontSize: 25, fontWeight: 700, whiteSpace: 'nowrap', boxShadow: SH, border: `2px solid ${down ? C.yellow : C.line}` }}>{ov.note}</div>
    </div>
  );
};

const KINDS = {
  loupe: Loupe, shutter: Shutter, chip: Chip, photo: PhotoCard, stack3: Stack3, ticker: Ticker, privacy: Privacy, calib: Calib,
  formula: Formula, card: Card, routecmp: RouteCmp, entrances: Entrances, bubble: (p) => <Bubble {...p} />, a11y: A11y, wave: Wave,
  minimap: MiniMap, countdown: Countdown, gapbubble: GapBubble, link: Link, inset: Inset, lines3: Lines3, keycap: Keycap,
};

export const _keep = { easeInOut };
