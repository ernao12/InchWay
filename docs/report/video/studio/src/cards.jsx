// 片头、总览、章节卡、结尾数据卡片
import { AbsoluteFill, Img, OffthreadVideo, Sequence, staticFile, useVideoConfig } from 'remotion';
import { Icon } from './overlays.jsx';
import { BG, C, MONO, SH, SH_LG, TONES, appear, clamp, deep, easeInOut, easeOut, lerp, prog } from './theme.js';

const Abs = ({ x, y, w, h, style, children }) => (
  <div style={{ position: 'absolute', left: x, top: y, width: w, height: h, ...style }}>{children}</div>
);

// 实拍视频：慢推镜头 + 上下轻微压暗
const Field = ({ sc, t, src, a, b, zoom = [1.0, 1.08], tint = 0.3, origin = '50% 60%' }) => {
  const { fps } = useVideoConfig();
  const from = Math.round((a - sc.start) * fps), dur = Math.round((b - a) * fps);
  const k = clamp((t - a) / (b - a));
  return (
    <Sequence from={from} durationInFrames={dur} layout="none">
      <AbsoluteFill style={{ opacity: clamp((t - a) / 0.35), overflow: 'hidden' }}>
        <OffthreadVideo src={staticFile(src)} muted style={{ width: 1920, height: 1080, transform: `scale(${lerp(zoom[0], zoom[1], k)})`, transformOrigin: origin }} />
        <AbsoluteFill style={{ background: `linear-gradient(180deg, rgba(10,16,24,${tint}) 0%, rgba(10,16,24,${tint * 0.2}) 32%, rgba(10,16,24,${tint * 0.2}) 68%, rgba(10,16,24,${tint * 0.9}) 100%)` }} />
      </AbsoluteFill>
    </Sequence>
  );
};

const Cover = ({ t, at, children, bg = true }) => {
  const v = clamp((t - at) / 0.45);
  if (v <= 0) return null;
  return (
    <AbsoluteFill style={{ opacity: easeOut(v) }}>
      {bg && <AbsoluteFill style={{ background: BG }} />}
      {children}
    </AbsoluteFill>
  );
};

// ---------- 小图标（线条） ----------
const Glyph = ({ name, size = 96, color = C.ink }) => {
  const p = { width: size, height: size, viewBox: '0 0 64 64', fill: 'none', stroke: color, strokeWidth: 3.4, strokeLinecap: 'round', strokeLinejoin: 'round' };
  switch (name) {
    case 'cane': return <svg {...p}><circle cx="30" cy="10" r="5" /><path d="M30 17v20l-6 18M30 37l7 18M30 22l-9 9M30 22l8 6" /><path d="M38 28l10 30" stroke={C.amber} /></svg>;
    case 'wheelchair': return <svg {...p}><circle cx="26" cy="9" r="5" /><path d="M26 16v18h15l6 14" /><path d="M26 24h13" /><circle cx="26" cy="44" r="13" /></svg>;
    case 'elder': return <svg {...p}><circle cx="28" cy="10" r="5" /><path d="M28 17c-3 6-4 12-3 19l-5 20M25 36l8 20M28 24l9 6" /><path d="M37 30v26" stroke={C.amber} /><path d="M33 30h4" /></svg>;
    case 'stroller': return <svg {...p}><path d="M10 14h8l6 22h26c0-12-8-22-20-22" /><path d="M24 36l-2 6h28" /><circle cx="26" cy="52" r="5" /><circle cx="46" cy="52" r="5" /></svg>;
    case 'luggage': return <svg {...p}><rect x="16" y="18" width="32" height="34" rx="5" /><path d="M26 18v-8h12v8M26 26v18M38 26v18" /><circle cx="22" cy="56" r="3" /><circle cx="42" cy="56" r="3" /></svg>;
    case 'lift': return <svg {...p}><rect x="12" y="8" width="40" height="50" rx="3" /><path d="M32 8v50" /><path d="M20 20l4-5 4 5M36 15l4 5 4-5" /></svg>;
    case 'camera': return <svg {...p}><path d="M8 20h12l4-6h16l4 6h12v32H8z" /><circle cx="32" cy="35" r="10" /></svg>;
    case 'check': return <svg {...p}><path d="M32 6l22 8v16c0 14-10 24-22 28C20 54 10 44 10 30V14z" /><path d="M22 31l7 7 14-15" /></svg>;
    case 'route': return <svg {...p}><circle cx="14" cy="50" r="5" /><circle cx="50" cy="14" r="5" /><path d="M19 50h16a9 9 0 0 0 0-18h-6a9 9 0 0 1 0-18h16" /></svg>;
    case 'wrench': return <svg {...p}><path d="M40 8a12 12 0 0 0-11 16L9 44a6 6 0 0 0 9 9l20-20A12 12 0 0 0 54 22l-8 3-6-6 3-8a12 12 0 0 0-3-3z" /></svg>;
    default: return <Icon name={name} size={size} color={color} />;
  }
};

// ======================================================================
// 片头
// ======================================================================
export const Intro = ({ sc, t }) => {
  const m = sc.marks;
  const f = Object.fromEntries(sc.field.map((x) => [x.key, x.src]));
  return (
    <AbsoluteFill>
      <Field sc={sc} t={t} src={f.day1} a={0} b={5.5} />
      <Field sc={sc} t={t} src={f.day2} a={5.15} b={9.1} zoom={[1.02, 1.1]} />

      {/* ① 单车、电梯 */}
      <Polaroid t={t} at={m.bike - 0.15} until={m.s02 - 0.2} x={1130} y={150} rot={-3}
        img="stills/photo-bike.jpg" caption="单车横在盲道上" />
      <LiftCard t={t} at={m.lift - 0.15} until={m.s02 - 0.2} x={1520} y={190} />

      {/* ② 视障、轮椅 → 寸步难行 */}
      <Who t={t} at={m.s02 + 0.1} until={m.s03 - 0.1} items={[{ g: 'cane', label: '视障朋友' }, { g: 'wheelchair', label: '轮椅使用者' }]} y={170} />
      <BigWord t={t} at={m.hard - 0.1} until={m.s03 + 0.2} text="寸步难行" />

      {/* ③ 人群规模 */}
      <Cover t={t} at={m.s03}>
        <People t={t} m={m} />
      </Cover>
      {/* 夜间视频盖在人群卡片上（14.1 秒起） */}
      <Field sc={sc} t={t} src={f.night} a={14.1} b={19.05} zoom={[1.0, 1.06]} tint={0.2} />
      <NavCard t={t} at={m.s04 + 0.1} until={m.s05} few={m.few} />

      {/* ④ 片名 */}
      <Cover t={t} at={m.s05}>
        <TitleBlock t={t} m={m} />
      </Cover>
    </AbsoluteFill>
  );
};

const Polaroid = ({ t, at, until, x, y, rot, img, caption }) => {
  const v = appear(t, at, until, 0.45, 0.3);
  if (v <= 0) return null;
  const k = easeOut(prog(t, at, 0.6));
  return (
    <div style={{ position: 'absolute', left: x + (1 - k) * 260, top: y, opacity: v, transform: `rotate(${rot}deg)`, background: '#fff', padding: '12px 12px 16px', borderRadius: 6, boxShadow: '0 30px 70px rgba(0,0,0,0.55)' }}>
      <Img src={staticFile(img)} style={{ width: 300, height: 400, objectFit: 'cover', display: 'block' }} />
      <div style={{ marginTop: 12, fontSize: 28, fontWeight: 800, color: C.ink, textAlign: 'center' }}>{caption}</div>
      <div style={{ position: 'absolute', top: -14, right: -14, width: 44, height: 44, borderRadius: 22, background: C.red, display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#fff', fontSize: 30, fontWeight: 900 }}>!</div>
    </div>
  );
};

const LiftCard = ({ t, at, until, x, y }) => {
  const v = appear(t, at, until, 0.45, 0.3);
  if (v <= 0) return null;
  const k = easeOut(prog(t, at, 0.6));
  const blink = 0.75 + 0.25 * Math.sin(t * 7);
  return (
    <div style={{ position: 'absolute', left: x + (1 - k) * 260, top: y, opacity: v, transform: 'rotate(3deg)', width: 300, padding: 18, borderRadius: 10, background: '#fff', boxShadow: '0 30px 70px rgba(0,0,0,0.55)', color: C.ink }}>
      <div style={{ height: 300, borderRadius: 6, background: 'linear-gradient(180deg,#c9d1da,#9aa5b1)', position: 'relative', overflow: 'hidden' }}>
        <div style={{ position: 'absolute', left: 30, right: 30, top: 30, bottom: 0, background: 'linear-gradient(90deg,#aeb8c3,#d7dde3 48%,#8d98a4 50%,#d7dde3 52%,#aeb8c3)', borderRadius: '4px 4px 0 0' }} />
        <div style={{ position: 'absolute', left: 50, right: 50, top: 110, padding: '14px 0', background: C.yellow, border: `4px solid ${C.ink}`, borderRadius: 8, textAlign: 'center', fontSize: 34, fontWeight: 900, transform: 'rotate(-4deg)', opacity: blink }}>暂停使用</div>
      </div>
      <div style={{ marginTop: 12, fontSize: 28, fontWeight: 800, textAlign: 'center' }}>电梯暂停使用</div>
      <div style={{ position: 'absolute', top: -14, right: -14, width: 44, height: 44, borderRadius: 22, background: C.red, display: 'flex', alignItems: 'center', justifyContent: 'center', color: '#fff', fontSize: 30, fontWeight: 900 }}>!</div>
    </div>
  );
};

const Who = ({ t, at, until, items, y }) => {
  const v = appear(t, at, until, 0.4, 0.3);
  if (v <= 0) return null;
  return (
    <div style={{ position: 'absolute', left: 0, right: 0, top: y, display: 'flex', justifyContent: 'center', gap: 80, opacity: v }}>
      {items.map((it, i) => {
        const k = easeOut(prog(t, at + i * 0.25, 0.5));
        return (
          <div key={it.label} style={{ display: 'flex', alignItems: 'center', gap: 18, padding: '14px 30px 14px 20px', borderRadius: 60, background: 'rgba(255,255,255,0.95)', border: `1.5px solid ${C.line}`, boxShadow: SH, color: C.ink, opacity: k, transform: `translateY(${(1 - k) * -20}px)` }}>
            <Glyph name={it.g} size={64} />
            <span style={{ fontSize: 38, fontWeight: 700 }}>{it.label}</span>
          </div>
        );
      })}
    </div>
  );
};

const BigWord = ({ t, at, until, text }) => {
  const v = appear(t, at, until, 0.2, 0.3);
  if (v <= 0) return null;
  const chars = [...text];
  return (
    <AbsoluteFill style={{ alignItems: 'center', justifyContent: 'center', opacity: v }}>
      <div style={{ position: 'absolute', inset: 0, background: 'radial-gradient(700px 300px at 50% 52%, rgba(8,12,18,0.7), rgba(8,12,18,0))' }} />
      <div style={{ display: 'flex', gap: 10 }}>
        {chars.map((c, i) => {
          const k = easeOut(prog(t, at + i * 0.09, 0.45));
          return <span key={i} style={{ fontSize: 190, fontWeight: 900, color: '#fff', letterSpacing: 8, opacity: k, transform: `translateY(${(1 - k) * 40}px) scale(${1.25 - 0.25 * k})`, textShadow: '0 10px 40px rgba(0,0,0,0.6)', display: 'inline-block' }}>{c}</span>;
        })}
      </div>
    </AbsoluteFill>
  );
};

const People = ({ t, m }) => {
  const n = Math.round(8500 * easeInOut(prog(t, m.num - 0.2, 1.3, (x) => x)));
  const tiles = [
    { g: 'elder', label: '老人', note: '60 岁及以上 3.23 亿', at: m.old },
    { g: 'stroller', label: '推婴儿车', at: m.stroller },
    { g: 'luggage', label: '拉行李箱', at: m.luggage },
  ];
  return (
    <>
      <Abs x={170} y={330} w={820}>
        <div style={{ fontSize: 40, fontWeight: 600, color: C.gray }}>我国残疾人约</div>
        <div style={{ fontSize: 190, fontWeight: 900, color: C.gold, lineHeight: 1.05, fontVariantNumeric: 'tabular-nums', letterSpacing: 2 }}>
          {n}<span style={{ fontSize: 110, marginLeft: 10 }}>万</span>
        </div>
        <div style={{ display: 'flex', gap: 22, marginTop: 16, opacity: prog(t, m.num + 0.6, 0.5) }}>
          {[['cane', '视力残疾 1263 万'], ['wheelchair', '肢体残疾 2472 万']].map(([g, l]) => (
            <div key={l} style={{ display: 'flex', alignItems: 'center', gap: 10, padding: '8px 18px 8px 10px', borderRadius: 30, background: '#fff', border: `1px solid ${C.line}`, boxShadow: '0 4px 14px rgba(31,41,51,0.08)', fontSize: 26 }}><Glyph name={g} size={40} />{l}</div>
          ))}
        </div>
        <div style={{ marginTop: 26, fontSize: 21, color: C.muted }}>按第二次全国残疾人抽样调查比例推算（中国残联口径）</div>
      </Abs>
      <Abs x={1060} y={320} w={720}>
        <div style={{ fontSize: 36, fontWeight: 700, opacity: prog(t, m.old - 0.4, 0.5), marginBottom: 26 }}>还有更多出行不便的人</div>
        <div style={{ display: 'flex', gap: 26 }}>
          {tiles.map((x) => {
            const k = easeOut(prog(t, x.at - 0.1, 0.5));
            return (
              <div key={x.label} style={{ width: 220, height: 300, borderRadius: 22, background: 'rgba(255,255,255,0.92)', boxShadow: SH, border: `2px solid ${k > 0.5 ? C.yellow : C.line}`, display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: 16, opacity: 0.15 + 0.85 * k, transform: `translateY(${(1 - k) * 24}px)` }}>
                <Glyph name={x.g} size={110} />
                <div style={{ fontSize: 34, fontWeight: 800 }}>{x.label}</div>
                {x.note && <div style={{ fontSize: 19, color: C.gray, textAlign: 'center', padding: '0 8px', whiteSpace: 'nowrap' }}>{x.note}</div>}
              </div>
            );
          })}
        </div>
        <div style={{ marginTop: 18, fontSize: 19, color: C.muted, opacity: prog(t, m.old, 0.5) }}>老年人口：国家统计局，2025 年末</div>
      </Abs>
    </>
  );
};

const NavCard = ({ t, at, until, few }) => {
  const v = appear(t, at, until, 0.45, 0.3);
  if (v <= 0) return null;
  const k = easeOut(prog(t, at, 0.6));
  const q = prog(t, few - 0.2, 0.6);
  return (
    <>
      <div style={{ position: 'absolute', left: 120, top: 110 + (1 - k) * -30, opacity: v, width: 440, borderRadius: 24, background: 'rgba(255,255,255,0.97)', border: `1px solid ${C.line}`, boxShadow: SH_LG, color: C.ink, padding: '22px 26px' }}>
        <div style={{ fontSize: 22, color: C.gray, fontWeight: 600 }}>普通导航</div>
        <div style={{ display: 'flex', alignItems: 'center', gap: 22, marginTop: 10 }}>
          <svg width="74" height="74" viewBox="0 0 74 74"><path d="M37 6 L62 36 H46 V68 H28 V36 H12 Z" fill={C.teal} /></svg>
          <div>
            <div style={{ fontSize: 50, fontWeight: 800 }}>直行 300 米</div>
            <div style={{ fontSize: 24, color: C.gray }}>沿大路走，预计 4 分钟</div>
          </div>
        </div>
      </div>
      {q > 0 && (
        <>
          <svg width="1920" height="1080" style={{ position: 'absolute', inset: 0, opacity: q * v }}>
            <ellipse cx="960" cy="770" rx={420 + 30 * (1 - q)} ry="130" fill="rgba(242,183,5,0.10)" stroke={C.yellow} strokeWidth="5" strokeDasharray="18 12" />
          </svg>
          <div style={{ position: 'absolute', left: 0, right: 0, top: 560, display: 'flex', justifyContent: 'center', opacity: q * v }}>
            <div style={{ padding: '12px 30px', borderRadius: 40, background: C.yellow, color: C.ink, fontSize: 40, fontWeight: 900, transform: `scale(${0.9 + 0.1 * easeOut(q)})` }}>眼前这几米，能不能过？</div>
          </div>
        </>
      )}
    </>
  );
};

const TitleBlock = ({ t, m }) => {
  const k = easeOut(prog(t, m.title - 0.25, 0.8));
  const steps = [
    { at: m.find, g: 'camera', text: '找出来', sub: '感知' },
    { at: m.verify, g: 'check', text: '核实清楚', sub: '融合' },
    { at: m.detour, g: 'route', text: '绕过去', sub: '出行' },
    { at: m.fix, g: 'wrench', text: '修好', sub: '治理' },
  ];
  const bars = 14;
  return (
    <>
      <div style={{ position: 'absolute', left: 0, right: 0, top: 170, textAlign: 'center', opacity: k, transform: `scale(${1.08 - 0.08 * k})` }}>
        <div style={{ fontSize: 160, fontWeight: 900, letterSpacing: 18, textShadow: '0 10px 36px rgba(176,127,0,0.22)' }}>寸步无碍</div>
        <div style={{ fontSize: 46, fontWeight: 300, letterSpacing: 22, color: C.gray, marginTop: 4 }}>InchWay</div>
      </div>
      {/* 盲道条 */}
      <div style={{ position: 'absolute', left: 0, right: 0, top: 500, display: 'flex', justifyContent: 'center', gap: 14 }}>
        {Array.from({ length: bars }, (_, i) => {
          const kk = easeOut(prog(t, m.title + i * 0.04, 0.4));
          return <div key={i} style={{ width: 70, height: 22, borderRadius: 11, background: C.yellow, opacity: kk * 0.9, transform: `scaleX(${kk})` }} />;
        })}
      </div>
      <div style={{ position: 'absolute', left: 0, right: 0, top: 600, display: 'flex', justifyContent: 'center', alignItems: 'center', gap: 22 }}>
        {steps.map((s, i) => {
          const kk = easeOut(prog(t, s.at - 0.15, 0.5));
          return (
            <div key={s.text} style={{ display: 'flex', alignItems: 'center', gap: 22 }}>
              {i > 0 && <svg width="46" height="30" style={{ opacity: kk }}><path d="M2 15 H38 M28 5 L40 15 L28 25" stroke={C.amber} strokeWidth="4" fill="none" strokeLinecap="round" strokeLinejoin="round" /></svg>}
              <div style={{ display: 'flex', alignItems: 'center', gap: 16, padding: '16px 30px 16px 20px', borderRadius: 22, background: kk > 0.5 ? '#fff' : 'rgba(255,255,255,0.45)', boxShadow: kk > 0.5 ? SH : 'none', border: `2px solid ${kk > 0.5 ? C.yellow : C.line}`, opacity: 0.12 + 0.88 * kk, transform: `translateY(${(1 - kk) * 20}px)` }}>
                <Glyph name={s.g} size={58} color={kk > 0.5 ? C.gold : C.muted} />
                <div>
                  <div style={{ fontSize: 40, fontWeight: 800 }}>{s.text}</div>
                  <div style={{ fontSize: 21, color: C.gray, letterSpacing: 4 }}>{s.sub}</div>
                </div>
              </div>
            </div>
          );
        })}
      </div>
    </>
  );
};

// ======================================================================
// 系统总览：三端 → 后端 → 三类用户 → 11 个模块的闭环
// ======================================================================
const COLS = [420, 960, 1500];
const MODULES = [
  ['M01', '账号、权限与系统配置'], ['M02', '随手拍上报'], ['M03', 'AI 识别与隐私打码'], ['M04', '可信度融合'],
  ['M05', '人工复核'], ['M06', '障碍地图与详情'], ['M07', '画像路线'], ['M08', '整改工单'],
  ['M09', '志愿者与求助'], ['M10', '统计看板'], ['M11', '鸿蒙出行预警'],
];
const GROUPS = [
  { name: '感知', g: 'camera', ids: ['M02', 'M03'] },
  { name: '融合', g: 'check', ids: ['M04', 'M05', 'M06'] },
  { name: '出行', g: 'route', ids: ['M07', 'M09', 'M11'] },
  { name: '治理', g: 'wrench', ids: ['M08', 'M10'] },
];

export const Overview = ({ sc, t }) => {
  const m = sc.marks;
  const archOut = 1 - prog(t, m.s11 - 0.2, 0.5);
  const backOut = 1 - prog(t, m.s09 - 0.1, 0.5);
  return (
    <AbsoluteFill>
      {archOut > 0 && (
        <AbsoluteFill style={{ opacity: archOut }}>
          <Clients t={t} m={m} sc={sc} />
          {backOut > 0 && <Backend t={t} m={m} v={backOut} />}
          <Users t={t} m={m} />
        </AbsoluteFill>
      )}
      {t >= m.s11 - 0.3 && <Modules t={t} m={m} />}
    </AbsoluteFill>
  );
};

const Clients = ({ t, m, sc }) => {
  const items = [
    { at: m.web, title: 'Web 管理端', sub: 'Vue 3 · Element Plus · 高德地图', kind: 'web', img: sc.stills['shot-web'] },
    { at: m.uni, title: 'UniApp 小程序', sub: '微信小程序 / H5', kind: 'phone', img: sc.stills['shot-h5'], ratio: 976 / 2110 },
    { at: m.hm, title: '鸿蒙原生应用', sub: 'ArkTS · 按读屏使用设计', kind: 'phone', img: sc.stills['shot-hm'], ratio: 716 / 1544 },
  ];
  return items.map((it, i) => {
    const k = easeOut(prog(t, it.at - 0.2, 0.6));
    if (k <= 0) return null;
    const cx = COLS[i];
    return (
      <div key={it.title} style={{ position: 'absolute', left: cx - 260, top: 96 + (1 - k) * 40, width: 520, opacity: k, textAlign: 'center' }}>
        <div style={{ height: 318, display: 'flex', alignItems: 'flex-end', justifyContent: 'center' }}>
          {it.kind === 'web' ? (
            <div style={{ width: 500, borderRadius: 10, overflow: 'hidden', boxShadow: SH_LG, background: '#fff' }}>
              <div style={{ height: 22, background: '#E9EDF2', display: 'flex', alignItems: 'center', gap: 6, padding: '0 10px' }}>
                {['#EC6A5E', '#F4BF4F', '#61C554'].map((c) => <div key={c} style={{ width: 9, height: 9, borderRadius: 5, background: c }} />)}
              </div>
              <Img src={staticFile(it.img)} style={{ width: 500, height: 281, display: 'block' }} />
            </div>
          ) : (
            <div style={{ padding: 8, borderRadius: 30, background: '#0d1117', boxShadow: SH_LG }}>
              <Img src={staticFile(it.img)} style={{ height: 296, width: 296 * it.ratio, display: 'block', borderRadius: 22 }} />
            </div>
          )}
        </div>
        <div style={{ marginTop: 14, fontSize: 34, fontWeight: 800 }}>{it.title}</div>
        <div style={{ fontSize: 21, color: C.gray, marginTop: 2 }}>{it.sub}</div>
      </div>
    );
  });
};

const Flow = ({ d, t, v = 1, color = C.tealLight }) => (
  <>
    <path d={d} stroke={color} strokeWidth="3" fill="none" opacity={0.55 * v} />
    <path d={d} stroke={color} strokeWidth="5" fill="none" strokeDasharray="6 26" strokeDashoffset={-t * 60} strokeLinecap="round" opacity={v} />
  </>
);

const Backend = ({ t, m, v }) => {
  const boxes = [
    { at: m.db, cx: COLS[0], title: '空间数据库', sub: 'PostgreSQL · PostGIS · pgRouting', g: 'map', note: '路网、位置' },
    { at: m.backend, cx: COLS[1], title: '后端服务', sub: 'Spring Boot 3 · Java 17', g: 'chip', note: '' },
    { at: m.ai, cx: COLS[2], title: 'AI 服务', sub: 'FastAPI · 大模型识别 · 人脸打码', g: 'ai', note: '照片识别' },
  ];
  const kb = easeOut(prog(t, m.backend - 0.2, 0.6));
  const y = 640;
  return (
    <AbsoluteFill style={{ opacity: v }}>
      <svg width="1920" height="1080" style={{ position: 'absolute', inset: 0 }}>
        {kb > 0 && COLS.map((cx) => <Flow key={cx} t={t} v={kb} d={`M ${cx} 520 C ${cx} 580, ${COLS[1]} 570, ${COLS[1]} ${y - 6}`} />)}
        {prog(t, m.ai - 0.1) > 0 && <Flow t={t} v={prog(t, m.ai - 0.1)} color={C.amber} d={`M ${COLS[1] + 190} ${y + 60} L ${COLS[2] - 220} ${y + 60}`} />}
        {prog(t, m.db - 0.1) > 0 && <Flow t={t} v={prog(t, m.db - 0.1)} color={C.amber} d={`M ${COLS[1] - 190} ${y + 60} L ${COLS[0] + 220} ${y + 60}`} />}
      </svg>
      {boxes.map((b) => {
        const k = easeOut(prog(t, b.at - 0.2, 0.6));
        if (k <= 0) return null;
        const w = b.cx === COLS[1] ? 380 : 440;
        return (
          <div key={b.title} style={{ position: 'absolute', left: b.cx - w / 2, top: y + (1 - k) * 30, width: w, height: 120, opacity: k, borderRadius: 18, background: '#fff', border: `2px solid ${b.cx === COLS[1] ? C.tealLight : C.line}`, display: 'flex', alignItems: 'center', gap: 18, padding: '0 22px', boxShadow: SH }}>
            <Icon name={b.g} size={48} color={b.cx === COLS[1] ? C.teal : C.gold} />
            <div style={{ textAlign: 'left' }}>
              <div style={{ fontSize: 32, fontWeight: 800 }}>{b.title}</div>
              <div style={{ fontSize: 20, color: C.gray }}>{b.sub}</div>
            </div>
          </div>
        );
      })}
    </AbsoluteFill>
  );
};

const Users = ({ t, m }) => {
  const items = [
    { at: m.admin, tone: 'admin', lines: ['运营 · 审核员', '处置单位 · 超级管理员'] },
    { at: m.public, tone: 'public', lines: ['随手拍上报 · 画像路线', '热心的志愿者'] },
    { at: m.assisted, tone: 'assisted', lines: ['视障 · 行动不便', '出行预警 · 一键求助'] },
  ];
  return items.map((it, i) => {
    const k = easeOut(prog(t, it.at - 0.25, 0.6));
    if (k <= 0) return null;
    const tone = TONES[it.tone];
    const cx = COLS[i];
    const label = { admin: '管理端用户', public: '公众用户', assisted: '受助者' }[it.tone];
    return (
      <div key={it.tone} style={{ position: 'absolute', left: cx - 220, top: 600 + (1 - k) * 40, width: 440, opacity: k }}>
        <svg width="440" height="70" style={{ position: 'absolute', left: 0, top: -76 }}>
          <path d="M220 6 V64" stroke={tone.bg} strokeWidth="4" strokeDasharray="6 8" />
          <path d="M210 16 L220 4 L230 16" stroke={tone.bg} strokeWidth="4" fill="none" />
        </svg>
        <div style={{ borderRadius: 20, overflow: 'hidden', boxShadow: SH, border: `2px solid ${tone.bg}` }}>
          <div style={{ background: tone.bg, color: tone.fg, padding: '12px 22px', fontSize: 36, fontWeight: 900, display: 'flex', alignItems: 'center', gap: 14 }}>
            <Icon name="user" size={36} color={tone.fg} />{label}
          </div>
          <div style={{ background: '#fff', padding: '16px 24px' }}>
            {it.lines.map((l) => <div key={l} style={{ fontSize: 27, lineHeight: 1.6 }}>{l}</div>)}
          </div>
        </div>
      </div>
    );
  });
};

const Modules = ({ t, m }) => {
  const v = easeOut(prog(t, m.s11 - 0.1, 0.5));
  const L = easeInOut(prog(t, m.loop - 0.1, 1.1, (x) => x));
  const gx = (gi) => 130 + gi * 430, gw = 370, gy = 250;
  // 每个模块：网格位置 → 分组位置
  const pos = {};
  MODULES.forEach(([id], i) => {
    const row = Math.floor(i / 4), inRow = row < 2 ? 4 : 3, col = i % 4;
    pos[id] = { gx: 960 + (col - (inRow - 1) / 2) * 420 - 190, gy: 300 + row * 110 };
  });
  GROUPS.forEach((g, gi) => g.ids.forEach((id, j) => { pos[id].lx = gx(gi) + 20; pos[id].ly = gy + 92 + j * 72; }));
  pos.M01.lx = 130; pos.M01.ly = 720;
  const go = prog(t, m.go - 0.2, 0.5);
  return (
    <AbsoluteFill style={{ opacity: v }}>
      <div style={{ position: 'absolute', left: 0, right: 0, top: 110, textAlign: 'center', fontSize: 46, fontWeight: 800 }}>
        <span style={{ color: C.gold }}>11</span> 个业务模块
        <span style={{ opacity: L, marginLeft: 18 }}>· 串成一个闭环</span>
      </div>
      {/* 分组框与箭头 */}
      <svg width="1920" height="1080" style={{ position: 'absolute', inset: 0, opacity: L }}>
        {GROUPS.slice(0, 3).map((g, gi) => (
          <path key={g.name} d={`M ${gx(gi) + gw + 10} ${gy + 140} h 40 m -14 -12 l 14 12 l -14 12`} stroke={C.amber} strokeWidth="5" fill="none" strokeLinecap="round" strokeLinejoin="round" />
        ))}
        <path d={`M ${gx(3) + gw / 2} ${gy + 330} C ${gx(3) + gw / 2} ${gy + 420}, ${gx(0) + gw / 2} ${gy + 420}, ${gx(0) + gw / 2} ${gy + 336}`} stroke={C.amber} strokeWidth="4" fill="none" strokeDasharray="12 10" strokeDashoffset={-t * 40} />
        <path d={`M ${gx(0) + gw / 2 - 12} ${gy + 352} l 12 -16 l 12 16`} stroke={C.amber} strokeWidth="4" fill="none" />
      </svg>
      {GROUPS.map((g, gi) => {
        const hot = gi === 0 ? go : 0;
        return (
          <div key={g.name} style={{ position: 'absolute', left: gx(gi), top: gy, width: gw, height: g.ids.length * 72 + 104, opacity: L, borderRadius: 22, border: `2px solid ${hot > 0 ? C.yellow : 'rgba(31,41,51,0.14)'}`, background: hot > 0 ? `rgba(255,236,170,${0.45 + 0.3 * hot})` : 'rgba(255,255,255,0.45)', boxShadow: hot > 0 ? `0 0 ${40 * hot}px rgba(242,183,5,0.45)` : 'none' }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 12, padding: '18px 22px 0', fontSize: 36, fontWeight: 900, color: C.gold }}>
              <Glyph name={g.g} size={42} color={C.gold} />{g.name}
            </div>
          </div>
        );
      })}
      <div style={{ position: 'absolute', left: 0, right: 0, top: gy + 430, textAlign: 'center', fontSize: 24, color: C.gray, opacity: L }}>闭环：治理的结果再回到感知</div>
      {MODULES.map(([id, name], i) => {
        const k = easeOut(prog(t, m.modules + i * 0.1, 0.4));
        const p = pos[id];
        const lk = easeInOut(prog(t, m.loop - 0.1 + i * 0.04, 0.9, (x) => x));
        const x = lerp(p.gx, p.lx, lk), y = lerp(p.gy, p.ly, lk);
        const base = id === 'M01';
        return (
          <div key={id} style={{ position: 'absolute', left: x, top: y, width: base ? lerp(330, 1660, lk) : 330, height: 58, opacity: k, transform: `scale(${0.8 + 0.2 * k})`, borderRadius: 14, background: base ? '#E3F4F1' : '#fff', boxShadow: '0 4px 14px rgba(31,41,51,0.08)', border: `1.5px solid ${base ? C.tealLight : C.line}`, display: 'flex', alignItems: 'center', gap: 12, padding: '0 16px', fontSize: 25, fontWeight: 600, whiteSpace: 'nowrap' }}>
            <span style={{ fontFamily: MONO, fontWeight: 800, color: base ? C.teal : C.gold }}>{id}</span>{name}
            {base && lk > 0.5 && <span style={{ marginLeft: 'auto', fontSize: 21, color: C.gray, opacity: (lk - 0.5) * 2 }}>支撑全部模块</span>}
          </div>
        );
      })}
    </AbsoluteFill>
  );
};

// ======================================================================
// 章节卡
// ======================================================================
export const ChapterCard = ({ sc, t }) => {
  const k = easeOut(prog(t, sc.start, 0.7));
  const ill = ILLUS[sc.no];
  const chips = sc.covers.split(' · ');
  return (
    <AbsoluteFill>
      <div style={{ position: 'absolute', left: ill ? 170 : 0, right: ill ? 'auto' : 0, top: ill ? 300 : 330, width: ill ? 900 : 'auto', display: 'flex', flexDirection: 'column', alignItems: ill ? 'flex-start' : 'center', opacity: k, transform: `translateY(${(1 - k) * 30}px)` }}>
        <div style={{ display: 'flex', alignItems: 'baseline', gap: 28 }}>
          <span style={{ fontSize: 150, fontWeight: 900, color: C.gold, lineHeight: 1, fontVariantNumeric: 'tabular-nums' }}>{String(sc.no).padStart(2, '0')}</span>
          <span style={{ fontSize: 84, fontWeight: 900 }}>{sc.title}</span>
        </div>
        <div style={{ width: (ill ? 860 : 1100) * easeOut(prog(t, sc.start + 0.2, 0.7)), height: 6, borderRadius: 3, background: C.yellow, margin: '26px 0 28px' }} />
        <div style={{ display: 'flex', flexWrap: 'wrap', gap: 14, justifyContent: ill ? 'flex-start' : 'center', maxWidth: ill ? 900 : 1500 }}>
          {chips.map((c, i) => {
            const kk = easeOut(prog(t, sc.start + 0.35 + i * 0.12, 0.4));
            const mm = /^(M\d\d) (.*)$/.exec(c);
            return (
              <div key={c} style={{ padding: '10px 20px', borderRadius: 14, background: 'rgba(255,255,255,0.9)', border: `1.5px solid ${C.line}`, boxShadow: '0 4px 14px rgba(31,41,51,0.07)', fontSize: 28, fontWeight: 600, opacity: kk, transform: `translateY(${(1 - kk) * 12}px)` }}>
                {mm ? <><span style={{ fontFamily: MONO, color: C.gold, fontWeight: 800, marginRight: 10 }}>{mm[1]}</span>{mm[2]}</> : c}
              </div>
            );
          })}
        </div>
      </div>
      {ill && <div style={{ position: 'absolute', left: 1130, top: 250, width: 640, height: 520, opacity: easeOut(prog(t, sc.start + 0.4, 0.6)) }}>{ill(t - sc.start)}</div>}
    </AbsoluteFill>
  );
};

// 章节卡右侧的小动画（t 从章节卡开始算）
const ILLUS = {
  // 第 3 章：三条证据汇成一个可信度
  3: (t) => {
    const ev = [['AI 识别', C.tealLight], ['上报人信誉', C.amber], ['多人印证', C.greenLight]];
    const val = Math.round(46 + 47 * easeInOut(prog(t, 2.0, 2.0, (x) => x)));
    return (
      <svg width="640" height="520">
        {ev.map(([l, c], i) => {
          const k = prog(t, 0.6 + i * 0.4, 0.5);
          const y = 90 + i * 150;
          return (
            <g key={l} opacity={k}>
              <rect x="10" y={y - 34} width="220" height="68" rx="16" fill="#fff" stroke={c} strokeWidth="2.5" />
              <text x="120" y={y + 10} fill={C.ink} fontSize="27" fontWeight="700" textAnchor="middle">{l}</text>
              <path d={`M 236 ${y} C 320 ${y}, 330 260, 400 260`} stroke={c} strokeWidth="4" fill="none" strokeDasharray="8 12" strokeDashoffset={-t * 50} />
            </g>
          );
        })}
        <circle cx="510" cy="260" r="112" fill="#fff" stroke={C.track} strokeWidth="14" />
        <circle cx="510" cy="260" r="112" fill="none" stroke={val >= 75 ? C.greenLight : C.yellow} strokeWidth="14" strokeDasharray={`${(val / 100) * 703.7} 703.7`} transform="rotate(-90 510 260)" strokeLinecap="round" />
        <text x="510" y="268" fill={val >= 75 ? C.green : C.gold} fontSize="66" fontWeight="900" textAnchor="middle">{val}%</text>
        <text x="510" y="312" fill={C.gray} fontSize="24" textAnchor="middle">可信度</text>
      </svg>
    );
  },
  // 第 4 章：最短路穿过障碍，画像路线绕开
  4: (t) => {
    const k1 = prog(t, 0.5, 0.9), k2 = prog(t, 1.6, 1.2);
    const L1 = 520, L2 = 700;
    return (
      <svg width="640" height="520">
        <rect x="1" y="1" width="638" height="518" rx="24" fill="rgba(255,255,255,0.7)" stroke={C.line} strokeWidth="2" />
        {[100, 220, 340, 460].map((y) => <line key={y} x1="20" y1={y} x2="620" y2={y} stroke="rgba(31,41,51,0.05)" strokeWidth="18" />)}
        <path d="M 70 440 L 570 80" stroke="rgba(224,103,91,0.85)" strokeWidth="9" fill="none" strokeDasharray={`${L1 * k1} ${L1}`} strokeLinecap="round" />
        <path d="M 70 440 C 120 250, 230 160, 330 140 S 520 70, 570 80" stroke={C.greenLight} strokeWidth="10" fill="none" strokeDasharray={`${L2 * k2} ${L2}`} strokeLinecap="round" />
        <g transform="translate(320 260)" opacity={prog(t, 0.9, 0.4)}>
          <circle r="30" fill={C.red} />
          <path d="M -12 -12 L 12 12 M 12 -12 L -12 12" stroke="#fff" strokeWidth="6" strokeLinecap="round" />
        </g>
        <circle cx="70" cy="440" r="16" fill={C.tealLight} stroke="#fff" strokeWidth="4" />
        <g transform="translate(570 80)"><circle r="18" fill={C.yellow} stroke="#fff" strokeWidth="4" /></g>
        <text x="100" y="480" fill={C.ink} fontSize="24" fontWeight="700">出发</text>
        <text x="470" y="50" fill={C.ink} fontSize="24" fontWeight="700">花庄站</text>
        <text x="380" y="330" fill={C.red} fontSize="23" fontWeight="700" opacity={k1}>最短路：经过障碍</text>
        <text x="40" y="112" fill={C.green} fontSize="23" fontWeight="700" opacity={k2}>画像路线：绕开</text>
      </svg>
    );
  },
  // 第 5 章：临时障碍的可信度随时间衰减
  5: (t) => {
    const k = prog(t, 0.5, 2.6, (x) => x);
    const pts = [];
    for (let i = 0; i <= 60; i++) {
      const x = i / 60;
      if (x > k) break;
      const p = 0.93 * Math.pow(0.5, (x * 6) / 2);
      pts.push(`${60 + x * 540},${440 - p * 380}`);
    }
    const y = (p) => 440 - p * 380;
    return (
      <svg width="640" height="520">
        <line x1="60" y1="440" x2="610" y2="440" stroke="rgba(31,41,51,0.35)" strokeWidth="2" />
        <line x1="60" y1="40" x2="60" y2="440" stroke="rgba(31,41,51,0.35)" strokeWidth="2" />
        {[[0.75, '生效 0.75', C.greenLight], [0.6, '待确认 0.60', C.amber], [0.4, '失效 0.40', C.redLight]].map(([p, l, c]) => (
          <g key={l}><line x1="60" y1={y(p)} x2="610" y2={y(p)} stroke={c} strokeWidth="2" strokeDasharray="8 8" opacity="0.7" /><text x="604" y={y(p) - 8} fill={deep(c)} fontSize="20" fontWeight="700" textAnchor="end">{l}</text></g>
        ))}
        {pts.length > 1 && <polyline points={pts.join(' ')} fill="none" stroke={C.amber} strokeWidth="6" strokeLinejoin="round" strokeLinecap="round" />}
        <text x="70" y="480" fill={C.gray} fontSize="22">时间 →（半衰期 2 小时）</text>
        <text x="20" y="30" fill={C.gray} fontSize="22">可信度</text>
      </svg>
    );
  },
  // 第 7 章：派单 → 整改 → 验收 → 办结
  7: (t) => {
    const nodes = ['派单', '整改', '验收', '办结'];
    const cur = Math.floor(clamp((t - 0.6) / 0.8, 0, 3.99));
    const R = 170, cx = 320, cy = 260;
    return (
      <svg width="640" height="520">
        <circle cx={cx} cy={cy} r={R} fill="none" stroke={C.track} strokeWidth="6" />
        <circle cx={cx} cy={cy} r={R} fill="none" stroke={C.amber} strokeWidth="6" strokeDasharray={`${clamp((t - 0.6) / 3.2) * 2 * Math.PI * R} 2000`} transform={`rotate(-90 ${cx} ${cy})`} />
        {nodes.map((n, i) => {
          const a = -Math.PI / 2 + (i * Math.PI) / 2;
          const x = cx + R * Math.cos(a), y = cy + R * Math.sin(a);
          const on = t > 0.6 && i <= cur;
          return (
            <g key={n}>
              <circle cx={x} cy={y} r="56" fill={on ? C.yellow : '#fff'} stroke={on ? C.yellow : 'rgba(31,41,51,0.2)'} strokeWidth="3" />
              <text x={x} y={y + 10} fill={on ? C.ink : C.muted} fontSize="28" fontWeight="800" textAnchor="middle">{n}</text>
            </g>
          );
        })}
        <text x={cx} y={cy + 12} fill={C.ink} fontSize="30" fontWeight="700" textAnchor="middle">整改工单</text>
      </svg>
    );
  },
};

// ======================================================================
// 第 8 章：数据卡片
// ======================================================================
const CardTitle = ({ t, at, text, sub }) => {
  const k = easeOut(prog(t, at, 0.6));
  return (
    <div style={{ position: 'absolute', left: 160, top: 120, opacity: k, transform: `translateX(${(1 - k) * -20}px)` }}>
      <div style={{ fontSize: 56, fontWeight: 900 }}>{text}</div>
      {sub && <div style={{ fontSize: 26, color: C.gray, marginTop: 6 }}>{sub}</div>}
    </div>
  );
};

const Count = ({ t, at, to, dur = 1.0, decimals = 0 }) => {
  const v = to * easeOut(prog(t, at, dur, (x) => x));
  return <>{decimals ? v.toFixed(decimals) : Math.round(v)}</>;
};

export const Stats = ({ sc, t }) => {
  const m = sc.marks;
  const tiles = [
    { at: m.docs, n: 12, unit: '份', label: '过程文档', note: '按 GB/T 8567-2006' },
    { at: m.cases, n: 182, unit: '个', label: '测试用例', note: '' },
    { at: m.pass, n: 168, unit: '个', label: '用例通过', note: '' },
    { at: m.auto, n: 286, unit: '个', label: '自动化测试', note: '全部通过', ok: m.all },
  ];
  return (
    <AbsoluteFill>
      <CardTitle t={t} at={sc.start} text="工程与测试" sub="过程文档、系统测试、自动化测试" />
      <div style={{ position: 'absolute', left: 160, top: 330, display: 'flex', gap: 36 }}>
        {tiles.map((x) => {
          const k = easeOut(prog(t, x.at - 0.2, 0.5));
          const ok = x.ok && t >= x.ok - 0.1;
          return (
            <div key={x.label} style={{ width: 372, height: 330, borderRadius: 26, background: 'rgba(255,255,255,0.96)', boxShadow: SH, border: `2px solid ${ok ? C.greenLight : k > 0.5 ? C.yellow : C.line}`, padding: '34px 34px', opacity: 0.15 + 0.85 * k, transform: `translateY(${(1 - k) * 30}px)`, position: 'relative' }}>
              <div style={{ fontSize: 132, fontWeight: 900, color: C.gold, lineHeight: 1, fontVariantNumeric: 'tabular-nums' }}>
                <Count t={t} at={x.at - 0.2} to={x.n} /><span style={{ fontSize: 46, marginLeft: 8, color: C.ink }}>{x.unit}</span>
              </div>
              <div style={{ fontSize: 40, fontWeight: 800, marginTop: 26 }}>{x.label}</div>
              {x.note && !x.ok && <div style={{ fontSize: 24, color: C.gray, marginTop: 8 }}>{x.note}</div>}
              {x.ok && (
                <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginTop: 10, fontSize: 30, fontWeight: 800, color: C.green, opacity: prog(t, x.ok - 0.1, 0.4) }}>
                  <Icon name="check" size={34} color={C.green} />{x.note}
                </div>
              )}
            </div>
          );
        })}
      </div>
      <div style={{ position: 'absolute', left: 160, top: 720, fontSize: 27, color: C.gray, opacity: prog(t, m.all, 0.5) }}>
        融合引擎 fusion-core 行覆盖率 <b style={{ color: C.gold }}>94.6%</b>，低于 90% 时构建失败
      </div>
    </AbsoluteFill>
  );
};

export const Exp2 = ({ sc, t }) => {
  const m = sc.marks;
  const bars = [
    { name: '本文方法', v: 0.815, c: C.yellow },
    { name: 'B2 多数投票', v: 0.309, c: '#8A96A3' },
    { name: 'B3 只看 AI', v: 0.288, c: '#A5B0BB' },
    { name: 'B1 计数阈值', v: 0.211, c: '#BEC7D0' },
  ];
  const X0 = 1010, W = 640;
  const gapK = prog(t, m.gap - 0.2, 0.6);
  const mal = prog(t, m.mal - 0.2, 0.6);
  return (
    <AbsoluteFill>
      <CardTitle t={t} at={sc.start} text="实验二：众包仿真" sub="20% 的用户恶意上报时，各方法的 F1（3 个随机种子的均值）" />
      {/* 左：50 个用户，其中 10 个恶意 */}
      <div style={{ position: 'absolute', left: 160, top: 330, width: 620 }}>
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(10, 52px)', gap: 10 }}>
          {Array.from({ length: 50 }, (_, i) => {
            const bad = [3, 8, 12, 19, 24, 27, 33, 38, 41, 46].includes(i);
            const k = prog(t, sc.start + 0.2 + i * 0.012, 0.3);
            return (
              <div key={i} style={{ opacity: k }}>
                <svg width="52" height="52" viewBox="0 0 32 32"><circle cx="16" cy="10" r="6" fill={bad && mal > 0 ? `rgba(224,103,91,${0.4 + 0.6 * mal})` : 'rgba(82,96,109,0.42)'} /><path d="M5 30c0-7 5-11 11-11s11 4 11 11z" fill={bad && mal > 0 ? `rgba(224,103,91,${0.4 + 0.6 * mal})` : 'rgba(82,96,109,0.42)'} /></svg>
              </div>
            );
          })}
        </div>
        <div style={{ marginTop: 26, fontSize: 32, fontWeight: 700, opacity: mal }}>
          <span style={{ color: C.redLight }}>■</span> 20% 恶意上报（伪造、刷单）
        </div>
      </div>
      {/* 右：F1 条形图 */}
      <div style={{ position: 'absolute', left: X0 - 210, top: 380 }}>
        {bars.map((b, i) => {
          const k = easeOut(prog(t, m.f1 - 0.3 + (i ? 0.5 + i * 0.15 : 0), 0.9));
          return (
            <div key={b.name} style={{ display: 'flex', alignItems: 'center', height: 92 }}>
              <div style={{ width: 200, fontSize: 27, fontWeight: i ? 500 : 800, textAlign: 'right', marginRight: 16, color: i ? C.gray : C.gold }}>{b.name}</div>
              <div style={{ width: W * b.v * k, height: 56, borderRadius: 10, background: b.c }} />
              <div style={{ marginLeft: 14, fontSize: i ? 30 : 40, fontWeight: 900, fontVariantNumeric: 'tabular-nums', opacity: k, color: i ? C.ink : C.gold }}>{(b.v * k).toFixed(3)}</div>
            </div>
          );
        })}
        {gapK > 0 && (() => {
          const x1 = 216 + W * 0.309, x2 = 216 + W * 0.815, top = -34;
          return (
            <>
              <svg width="1100" height="260" style={{ position: 'absolute', left: 0, top: -60, opacity: gapK, overflow: 'visible' }}>
                <path d={`M ${x1} ${92 + 18 + 60} V ${top + 60} M ${x2} ${18 + 60} V ${top + 60}`} stroke={C.amber} strokeWidth="3" strokeDasharray="7 6" />
                <path d={`M ${x1 + 4} ${top + 60} H ${x2 - 4} M ${x1 + 16} ${top + 50} L ${x1 + 4} ${top + 60} L ${x1 + 16} ${top + 70} M ${x2 - 16} ${top + 50} L ${x2 - 4} ${top + 60} L ${x2 - 16} ${top + 70}`} stroke={C.amber} strokeWidth="3.5" fill="none" />
              </svg>
              <div style={{ position: 'absolute', left: x1, width: x2 - x1, top: top - 58, textAlign: 'center', opacity: gapK, transform: `scale(${0.85 + 0.15 * gapK})` }}>
                <span style={{ padding: '6px 18px', borderRadius: 12, background: C.yellow, color: C.ink, fontSize: 30, fontWeight: 900, whiteSpace: 'nowrap' }}>高 50.5 个百分点</span>
              </div>
            </>
          );
        })()}
        <div style={{ marginTop: 22, marginLeft: 216, fontSize: 23, color: C.gray, opacity: gapK }}>
          误报生效：本文方法约 0 次/天，三个基线 46–136 次/天
        </div>
      </div>
    </AbsoluteFill>
  );
};

export const AIFlow = ({ sc, t }) => {
  const m = sc.marks;
  const nodes = [
    { at: m.card, g: 'flag', title: '任务卡', lines: ['写清改哪些文件', '禁止做什么'] },
    { at: m.two, g: 'ai', title: '两个 AI 助手', lines: ['Claude Code', 'Antigravity'] },
    { at: m.review, g: 'eye', title: '人工审查', lines: ['逐行看改动'] },
    { at: m.test, g: 'check', title: '测试验证', lines: ['编译 · 测试 · lint'] },
    { at: m.merge, g: 'route', title: '合并', lines: ['进入主分支'] },
  ];
  const x0 = 120, w = 300, gap = 52;
  return (
    <AbsoluteFill>
      <CardTitle t={t} at={sc.start} text="AI 协同开发" sub="AI 写代码，人来把关" />
      {nodes.map((n, i) => {
        const k = easeOut(prog(t, n.at - 0.2, 0.5));
        const x = x0 + i * (w + gap);
        return (
          <div key={n.title}>
            {i > 0 && (
              <svg width={gap} height="40" style={{ position: 'absolute', left: x - gap, top: 410, opacity: Math.min(k, easeOut(prog(t, nodes[i - 1].at, 0.4))) }}>
                <path d={`M4 20 H${gap - 10} M${gap - 22} 8 L${gap - 8} 20 L${gap - 22} 32`} stroke={C.amber} strokeWidth="4" fill="none" strokeLinecap="round" strokeLinejoin="round" />
              </svg>
            )}
            <div style={{ position: 'absolute', left: x, top: 320 + (1 - k) * 30, width: w, height: 220, borderRadius: 24, background: i === 1 ? '#E6F5F2' : '#fff', boxShadow: k > 0.5 ? SH : 'none', border: `2px solid ${k > 0.5 ? (i === 1 ? C.tealLight : C.yellow) : C.line}`, padding: '24px 26px', opacity: 0.12 + 0.88 * k }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                <Icon name={n.g} size={40} color={i === 1 ? C.teal : C.gold} />
                <span style={{ fontSize: 34, fontWeight: 900 }}>{n.title}</span>
              </div>
              <div style={{ marginTop: 16 }}>
                {n.lines.map((l) => <div key={l} style={{ fontSize: 26, lineHeight: 1.55, color: C.gray, fontFamily: /^[A-Z]/.test(l) ? MONO : undefined }}>{l}</div>)}
              </div>
            </div>
          </div>
        );
      })}
      {(() => {
        const k = easeOut(prog(t, m.log - 0.2, 0.5));
        return (
          <div style={{ position: 'absolute', left: x0, top: 600 + (1 - k) * 20, width: 5 * w + 4 * gap, height: 96, borderRadius: 20, border: `2px dashed ${C.amber}`, background: 'rgba(255,244,210,0.85)', display: 'flex', alignItems: 'center', gap: 18, padding: '0 28px', opacity: k }}>
            <Icon name="clock" size={40} color={C.gold} />
            <span style={{ fontSize: 32, fontWeight: 800 }}>AI 日志</span>
            <span style={{ fontSize: 26, color: C.gray }}>每周记下派了什么活、谁做的、结果如何，全程留痕</span>
          </div>
        );
      })()}
    </AbsoluteFill>
  );
};

export const Limits = ({ sc, t }) => {
  const m = sc.marks;
  const k1 = easeOut(prog(t, m.gap - 0.3, 0.8));
  const k2 = easeOut(prog(t, m.data - 0.2, 0.5));
  const W = 900;
  return (
    <AbsoluteFill>
      <CardTitle t={t} at={sc.start} text="还没做好的地方" sub="如实说明" />
      <div style={{ position: 'absolute', left: 160, top: 330, opacity: 0.15 + 0.85 * k1 }}>
        <div style={{ fontSize: 36, fontWeight: 800 }}>大模型识别的 Top-1 准确率</div>
        <div style={{ position: 'relative', width: W, height: 70, marginTop: 30, borderRadius: 12, background: C.track }}>
          <div style={{ position: 'absolute', left: 0, top: 0, bottom: 0, width: W * 0.365 * k1, borderRadius: 12, background: C.redLight }} />
          <div style={{ position: 'absolute', left: W * 0.365, top: 0, bottom: 0, width: W * (0.426 - 0.365) * k1, background: 'rgba(224,103,91,0.55)' }} />
          <div style={{ position: 'absolute', left: W * 0.8, top: -18, bottom: -18, width: 4, background: C.ink }} />
          <div style={{ position: 'absolute', left: W * 0.8 + 12, top: -52, fontSize: 26, fontWeight: 800 }}>目标 80%</div>
        </div>
        <div style={{ marginTop: 18, fontSize: 32, fontWeight: 800, color: C.red }}>实测 36.5%–42.6%（三家大模型）</div>
        <div style={{ marginTop: 8, fontSize: 22, color: C.gray }}>测试集按标注规则人工确认；主要错在把不构成障碍的照片也判成障碍</div>
      </div>
      <div style={{ position: 'absolute', left: 160, top: 690, display: 'flex', alignItems: 'center', gap: 18, padding: '18px 28px', borderRadius: 18, background: '#E6F5F2', boxShadow: SH, border: `2px solid ${C.tealLight}`, opacity: k2, transform: `translateY(${(1 - k2) * 20}px)` }}>
        <Icon name="flag" size={42} color={C.teal} />
        <span style={{ fontSize: 32, fontWeight: 700 }}>下一步：收集更多真实数据来改进识别</span>
      </div>
    </AbsoluteFill>
  );
};

export const EndCard = ({ sc, t, tl }) => {
  const m = sc.marks;
  const k = easeOut(prog(t, sc.start + 0.1, 0.8));
  const ks = easeOut(prog(t, m.slogan - 0.2, 0.8));
  const kt = easeOut(prog(t, m.thanks - 0.2, 0.6));
  const qr = tl?.stills?.['qr-gitee'] ?? 'stills/qr-gitee.png';
  return (
    <AbsoluteFill>
      <div style={{ position: 'absolute', left: 0, right: 0, top: 150, textAlign: 'center', opacity: k }}>
        <div style={{ fontSize: 120, fontWeight: 900, letterSpacing: 14 }}>寸步无碍</div>
        <div style={{ fontSize: 40, fontWeight: 300, letterSpacing: 18, color: C.gray }}>InchWay</div>
      </div>
      <div style={{ position: 'absolute', left: 0, right: 0, top: 390, textAlign: 'center', fontSize: 48, fontWeight: 800, color: C.gold, opacity: ks, transform: `translateY(${(1 - ks) * 16}px)` }}>
        让每一个寸步难行的人，都能寸步无碍
      </div>
      <div style={{ position: 'absolute', left: 0, right: 0, top: 500, display: 'flex', justifyContent: 'center', alignItems: 'center', gap: 70, opacity: kt }}>
        <div style={{ fontSize: 76, fontWeight: 900 }}>谢谢观看</div>
        <div style={{ width: 3, height: 190, background: C.line }} />
        <div style={{ display: 'flex', alignItems: 'center', gap: 28 }}>
          <div style={{ background: '#fff', padding: 10, borderRadius: 12, boxShadow: SH, border: `1px solid ${C.line}` }}><Img src={staticFile(qr)} style={{ width: 170, height: 170, display: 'block' }} /></div>
          <div style={{ fontSize: 26, lineHeight: 1.7 }}>
            <div style={{ color: C.gray }}>源代码与文档</div>
            <div style={{ fontFamily: MONO, fontSize: 24 }}>gitee.com/two-cowards/InchWay</div>
            <div style={{ marginTop: 8 }}>指导教师：邵秀凤</div>
          </div>
        </div>
      </div>
      <div style={{ position: 'absolute', left: 120, right: 120, top: 790, textAlign: 'center', fontSize: 20, lineHeight: 1.7, color: C.muted, opacity: k }}>
        数据与地图：WOTR（Xia et al., 2023）· PTL（Yu et al., 2019）· © OpenStreetMap contributors · 高德地图<br />
        背景音乐：Tech Talk（Kevin MacLeod，FreePD，公有领域 CC0）· 界面画面为系统实际运行录屏，鸿蒙端为模拟器回放
      </div>
    </AbsoluteFill>
  );
};

export const _keep = { Abs, appear, interp: null };
