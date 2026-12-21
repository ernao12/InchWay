import { AbsoluteFill, Sequence, useCurrentFrame, useVideoConfig } from 'remotion';
import { AIFlow, ChapterCard, EndCard, Exp2, Intro, Limits, Overview, Stats } from './cards.jsx';
import { TakeScene } from './take.jsx';
import { BG, C, FONT, SH, appear, clamp, easeOut, prog } from './theme.js';

const CARD_KINDS = { intro: Intro, overview: Overview, chapter: ChapterCard, stats: Stats, exp2: Exp2, aiflow: AIFlow, limits: Limits, end: EndCard };

export const Film = ({ tl }) => {
  const frame = useCurrentFrame();
  const { fps } = useVideoConfig();
  if (!tl) return null;
  const t = frame / fps;
  return (
    <AbsoluteFill style={{ background: '#FFF8EA', fontFamily: FONT, color: C.ink }}>
      <Backdrop t={t} />
      {tl.scenes.map((sc, i) => {
        const from = Math.round(sc.start * fps);
        const dur = Math.round((sc.end - sc.start + tl.xfade) * fps);
        return (
          <Sequence key={sc.id} from={from} durationInFrames={dur} layout="none" name={sc.id}>
            <SceneWrap sc={sc} tl={tl} first={i === 0} />
          </Sequence>
        );
      })}
      <ChapterBar tl={tl} t={t} />
      <SpeedBadge tl={tl} t={t} />
      <Subtitles tl={tl} t={t} />
      <AbsoluteFill style={{ background: '#000', opacity: 1 - clamp(t / 0.9) + clamp((t - (tl.duration - 1.2)) / 1.2), pointerEvents: 'none' }} />
    </AbsoluteFill>
  );
};

// 转场：后一场景连同自己的一层背景淡入，盖住前一场景（前一场景在交叠期间保持不动）。
// 背景和全局那层完全一样，所以叠化结束、前一场景撤下时画面不跳；没有这层背景的话，
// 前一场景的文字会一直透出来，和新场景的文字叠在一起，到交叠结束时突然消失。
const SceneWrap = ({ sc, tl, first }) => {
  const frame = useCurrentFrame();
  const { fps } = useVideoConfig();
  const t = sc.start + frame / fps;
  const tg = (Math.round(sc.start * fps) + frame) / fps; // 全片时刻，背景点阵和全局那层逐帧对齐
  const k = first ? 1 : easeOut(clamp((t - sc.start) / tl.xfade));
  const Comp = CARD_KINDS[sc.kind] ?? TakeScene;
  return (
    <AbsoluteFill style={{ opacity: k }}>
      <Backdrop t={tg} />
      <Comp sc={sc} tl={tl} t={t} />
    </AbsoluteFill>
  );
};

// 背景：清晨阳光——米白渐变到淡天蓝 + 右下角淡淡的盲道点阵
export const Backdrop = ({ t }) => {
  const dots = [];
  for (let r = 0; r < 7; r++) for (let c = 0; c < 12; c++) dots.push([c, r]);
  return (
    <AbsoluteFill style={{ background: BG }}>
      <svg width="1920" height="1080" style={{ position: 'absolute', inset: 0, opacity: 0.3 }}>
        {dots.map(([c, r]) => (
          <circle key={`${c}-${r}`} cx={1560 + c * 30 + ((t * 6) % 30)} cy={820 + r * 30} r={5} fill={C.yellow} />
        ))}
      </svg>
    </AbsoluteFill>
  );
};

// 顶部章节条：第 1–8 章，当前章高亮并显示进度
const ChapterBar = ({ tl, t }) => {
  const chs = tl.chapters.filter((c) => c.no >= 1);
  const first = chs[0].start, endCard = tl.scenes.find((s) => s.kind === 'end');
  const vis = appear(t, first, endCard ? endCard.start + 0.6 : tl.duration, 0.6, 0.6);
  if (vis <= 0) return null;
  const W = 1760, gap = 10, w = (W - gap * (chs.length - 1)) / chs.length;
  return (
    <div style={{ position: 'absolute', left: 80, top: 24 - (1 - vis) * 30, width: W, height: 40, display: 'flex', gap, opacity: vis }}>
      {chs.map((c) => {
        const cur = t >= c.start && t < c.end;
        const past = t >= c.end;
        const k = cur ? clamp((t - c.start) / (c.end - c.start)) : past ? 1 : 0;
        return (
          <div key={c.no} style={{
            width: w, height: 40, borderRadius: 20, position: 'relative', overflow: 'hidden',
            background: cur ? 'rgba(255,241,200,0.96)' : past ? 'rgba(255,255,255,0.88)' : 'rgba(255,255,255,0.5)',
            border: `1.5px solid ${cur ? C.yellow : past ? 'rgba(31,41,51,0.16)' : 'rgba(31,41,51,0.09)'}`,
            boxShadow: cur ? '0 4px 14px rgba(242,183,5,0.35)' : 'none',
          }}>
            <div style={{ position: 'absolute', left: 0, top: 0, bottom: 0, width: `${k * 100}%`, background: cur ? 'rgba(242,183,5,0.42)' : 'rgba(31,41,51,0.03)' }} />
            <div style={{ position: 'relative', height: '100%', display: 'flex', alignItems: 'center', justifyContent: 'center', gap: 8, fontSize: 19, fontWeight: cur ? 700 : 500, color: cur ? C.ink : past ? C.gray : C.muted, whiteSpace: 'nowrap' }}>
              <span style={{ fontWeight: 800, color: cur ? C.orangeDeep : 'inherit', fontVariantNumeric: 'tabular-nums' }}>{String(c.no).padStart(2, '0')}</span>
              <span>{c.title}</span>
            </div>
          </div>
        );
      })}
    </div>
  );
};

// 录屏加速时的角标
const SpeedBadge = ({ tl, t }) => {
  for (const sc of tl.scenes) {
    for (const b of sc.speed ?? []) {
      const v = appear(t, b.start, b.end, 0.2, 0.25);
      if (v > 0) {
        return (
          <div style={{ position: 'absolute', right: 64, top: 96, opacity: v, transform: `translateY(${(1 - v) * -10}px)`, display: 'flex', alignItems: 'center', gap: 10, padding: '8px 18px', borderRadius: 24, background: 'rgba(255,255,255,0.96)', border: `2px solid ${C.yellow}`, boxShadow: SH, color: C.ink, fontSize: 24, fontWeight: 700 }}>
            <svg width="30" height="22" viewBox="0 0 30 22"><path d="M2 2 L14 11 L2 20 Z M15 2 L27 11 L15 20 Z" fill={C.orange} /></svg>
            <span>已加速 ×{b.speed}</span>
          </div>
        );
      }
    }
  }
  return null;
};

// 烧录字幕
const Subtitles = ({ tl, t }) => {
  const cue = tl.cues.find((c) => t >= c.start - 0.12 && t <= c.end + 0.12);
  if (!cue) return null;
  const v = Math.min(clamp((t - (cue.start - 0.12)) / 0.12), clamp((cue.end + 0.12 - t) / 0.12));
  return (
    <div style={{ position: 'absolute', left: 0, right: 0, bottom: 34, display: 'flex', justifyContent: 'center', opacity: v }}>
      <div style={{ maxWidth: 1640, padding: '10px 28px 12px', borderRadius: 12, background: 'rgba(255,255,255,0.94)', border: '1px solid rgba(31,41,51,0.06)', fontSize: 42, fontWeight: 600, lineHeight: 1.35, letterSpacing: 1, color: C.ink, textAlign: 'center', boxShadow: '0 6px 24px rgba(31,41,51,0.16)' }}>
        {cue.text}
      </div>
    </div>
  );
};

export const _prog = prog;
