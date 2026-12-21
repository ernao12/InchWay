// 演示视频的分镜：每个场景用哪条录屏、录屏时间怎么对到口播、叠加哪些说明。
// build.mjs 读它，算出时间轴（timeline.json）并用 ffmpeg 切出变速后的片段；Remotion 工程（../studio）按时间轴合成。
//
// 时间引用（ref）的写法：
//   'S14'          S14 开始；'S14$' S14 结束
//   'S14@随手拍'    S14 里识别出的“随手拍”第一个字开始的时刻（按语音识别的字，同音字照识别结果写）
//   'S14@随手拍#2'  第 2 次出现；任何引用后面都能加 '+0.3' 或 '-0.3' 秒
//   'T12.5'        本场景录屏第 12.5 秒在成片里的时刻（只能用在叠加层，不能用在 map 里）
//   '^' / '$'      本场景开始 / 结束
// map：[成片时刻 ref, 录屏时刻] 的锚点，相邻锚点之间匀速；[ref, 录屏时刻 a, 'cut', 录屏时刻 b] 表示在这一刻从 a 跳到 b（交叉淡化）。
// 坐标：Web、H5 用页面的 CSS 像素（视口 1440×810、390×844），鸿蒙用屏幕原始像素（1320×2856）。

export const timing = {
  head: 1.0,          // 片头黑场淡入后第一段口播开始
  gap: 0.4,           // 同一章里段与段之间的停顿
  chapterPause: 0.5,  // 上一章最后一段结束到章节卡出现
  chapterLead: 1.8,   // 章节卡单独停留（第 1–8 章）
  tail: 5.5,          // 最后一段口播结束后结束卡停留
  // 个别段前多留的时间（画面上的操作比口播长）
  gaps: {
    S15: 0.3, S18: 0.3, S21: 0.4, S24: 0.5, S27: 0.6, S28: 0.2, S29: 0.3, S32: 0.2, S34: 0.2,
    S37: 0.3, S38: 0.6, S40: 0.4, S41: 0.6, S45: 0.3, S47: 0.3,
    S50: 0.3, S51: 0.6, S52: 0.3, S53: 0.4, S54: 0.4, S55: 0.4, S56: 0.4, S57: 0.6, S58: 0.6, S60: 0.4,
    S62: 0.6, S63: 1.0, S64: 1.0, S65: 0.6, S66: 0.4, S67: 0.8, S68: 0.9, S69: 0.3,
    S72: 0.3, S74: 0.3, S76: 0.3, S77: 0.5,
  },
};

const PUBLIC = 'public', ADMIN = 'admin', ASSISTED = 'assisted', VOLUNTEER = 'volunteer';

export const scenes = [
  // ───────── 第 0 章 片头 ─────────
  {
    id: 'intro', kind: 'intro', from: 'S01', start: 0,
    marks: {
      bike: 'S01@单车', lift: 'S01@电梯', s02: 'S02', hard: 'S02@寸步难行', s03: 'S03', num: 'S03@八千五百万',
      old: 'S03@老人', stroller: 'S03@婴儿车', luggage: 'S03@行李箱', s04: 'S04', few: 'S04@这几米', s05: 'S05',
      title: 'S05@寸步无碍', find: 'S05@找出来', verify: 'S05@核实', s06: 'S06', detour: 'S06@绕过去', fix: 'S06@修好',
    },
    field: [
      // 实拍视频（竖拍，合成时裁成横幅）：白天 S01、夜间 N01；from/to 是原视频的秒数
      { key: 'day1', src: 'S01.MOV', from: 543.0, to: 548.5, y: 0.55 },
      { key: 'day2', src: 'S01.MOV', from: 300.0, to: 305.0, y: 0.5 },
      { key: 'night', src: 'N01.mov', from: 284.0, to: 289.5, y: 0.5 },
    ],
  },

  // ───────── 第 1 章 系统总览 ─────────
  {
    id: 'overview', kind: 'overview', from: 'S07',
    marks: {
      web: 'S07@外部', uni: 'S07@有你', hm: 'S07@鸿蒙', s08: 'S08', backend: 'S08@后端', ai: 'S08@AI', db: 'S08@空间',
      s09: 'S09', admin: 'S09@管理端用户', s10: 'S10', public: 'S10@公众', assisted: 'S10@受助者',
      s11: 'S11', modules: 'S11@全部', loop: 'S11@感知', s12: 'S12', go: 'S12@完整',
    },
    stills: [
      { key: 'shot-web', take: 't7-dashboard', t: 3.0 },
      { key: 'shot-h5', take: 't2-h5', t: 1.0 },
      { key: 'shot-hm', take: 't6-home', t: 2.0 },
    ],
  },

  // ───────── 第 2 章 随手拍与 AI 识别 ─────────
  {
    id: 'c2-report', kind: 'phone', from: 'S13', take: 't2-h5',
    map: [
      ['S13', 0.0],
      ['S14@随手拍-0.5', 2.9],
      ['S14@随手拍', 3.21],
      ['S14@拍下', 5.14],
      ['S15@上传后', 5.6],
      ['S15@给出', 12.75, 'fast'],
      ['S15@识别结果', 12.9, 'cut', 22.95],
      ['S17@手动改', 23.4],
      ['S17@点击提交', 25.41],
      ['S18@百分之四十六', 26.6],
      ['S18$', 27.6],
      ['$', 30.0],
    ],
    role: { role: '公众', name: '小李', note: '新注册 · 信誉 0.6', tone: PUBLIC },
    overlays: [
      { type: 'photo', at: 'S13@单车-0.3', until: 'S14@随手拍', still: 'photo-bike', caption: '花庄站 A 口：单车倒在盲道上', y: 300 },
      { type: 'shutter', at: 'T5.36' },
      { type: 'chip', at: 'S15@上传后', until: 'S15@识别结果', text: 'AI 正在识别……', icon: 'ai', y: 300 },
      { type: 'loupe', at: 'S15@识别结果+0.2', until: 'S16$', box: { x: 22, y: 368, w: 346, h: 134 }, label: 'AI 识别结果', y: 260, scale: 2.0 },
      { type: 'privacy', at: 'S16', until: 'S16$+0.3', y: 610,
        marks: { face: 'S16@人脸', exif: 'S16@去掉', model: 'S16@模型' } },
      { type: 'spot', at: 'S17', until: 'S17@确认', box: { x: 12, y: 512, w: 366, h: 150 }, label: '不对可以手动改' },
      { type: 'loupe', at: 'S18', until: 'S18$+0.2', box: { x: 12, y: 452, w: 366, h: 116 }, label: '提交结果', y: 260, scale: 2.0 },
      { type: 'ticker', at: 'S18@可信度-0.2', until: '$', y: 640, label: '可信度', from: 0,
        steps: [{ at: 'S18@百分之四十六', value: 46, state: '待确认' }] },
      { type: 'calib', at: 'S19', until: '$', y: 170, marks: { high: 'S19@偏高', fix: 'S20@校准', one: 'S20@只有' } },
    ],
  },
  {
    id: 'c2-map', kind: 'split', from: 'S21',
    left: { take: 't2-h5', map: [['^', 30.0], ['$', 33.0]] },
    right: {
      take: 't2-web',
      map: [['^', 29.2], ['S21@出现了', 30.5], ['$', 34.5]],
      cam: [{ at: '^', box: 'full' }, { at: 'S21@A口', box: { x: 400, y: 330, w: 320, h: 200 } }],
    },
    roles: { left: { role: '公众', name: '小李', tone: PUBLIC }, right: { role: '管理端', name: '运营', tone: ADMIN } },
    overlays: [
      { type: 'spot', side: 'right', at: 'S21@半透明-0.2', until: '$', box: { x: 541, y: 421, w: 32, h: 32 }, label: '待确认：半透明虚线', round: true },
    ],
  },

  // ───────── 第 3 章 可信度融合 ─────────
  {
    id: 'c3-v2', kind: 'phone', from: 'S23', take: 't3-v2',
    map: [
      ['S23', 0.6],
      ['S23@一个', 1.9],
      ['S23@同一张', 2.61],
      ['S23@照片', 4.52],
      ['S23@连爆', 4.9],
      ['S23$', 5.2, 'cut', 24.3],
      ['S24@从', 24.68],
      ['S24@五十五', 26.4],
      ['$', 31.0],
    ],
    role: { role: '志愿者', name: '小赵', note: '低信誉 0.2', tone: VOLUNTEER },
    overlays: [
      { type: 'shutter', at: 'T4.74' },
      { type: 'stack3', at: 'S23@连爆-0.2', until: 'S24@四十六', y: 250, still: 'photo-bike' },
      { type: 'loupe', at: 'S24@四十六', until: 'S24$+0.3', box: { x: 12, y: 452, w: 366, h: 116 }, label: '提交结果', y: 250, scale: 2.0 },
      { type: 'ticker', at: 'S24', until: 'S25', y: 640, label: '可信度',
        steps: [{ at: '^', value: 46, state: '待确认' }, { at: 'S24@五十五', value: 55, state: '待确认' }] },
      { type: 'formula', at: 'S25', until: '$', y: 200, marks: { low: 'S25@只算', dup: 'S25@同一个人', decay: 'S25@层层' } },
    ],
  },
  {
    id: 'c3-p2', kind: 'phone', from: 'S26', take: 't3-p2-h5',
    map: [
      ['S26', 0.8],
      ['S26@王女士', 2.84],
      ['S26@拍下', 4.71],
      ['S26$', 5.3, 'cut', 23.4],
      ['S27@一下', 23.71],
      ['S27@九十三', 25.3],
      ['$', 29.0],
    ],
    role: { role: '公众', name: '王女士', note: '高信誉 0.9', tone: PUBLIC },
    overlays: [
      { type: 'shutter', at: 'T4.93' },
      { type: 'loupe', at: 'S27@九十三-0.2', until: '$', box: { x: 12, y: 452, w: 366, h: 116 }, label: '提交结果', y: 250, scale: 2.0 },
      { type: 'ticker', at: 'S27', until: '$', y: 640, label: '可信度',
        steps: [{ at: '^', value: 55, state: '待确认' }, { at: 'S27@九十三', value: 93, state: '生效' }],
        cross: 'S27@越过', stamp: 'S27@正式生效' },
    ],
  },
  {
    id: 'c3-map', kind: 'browser', from: 'S28', take: 't3-p2-web',
    map: [['^', 36.6], ['$', 40.5]],
    cam: [{ at: '^', box: { x: 330, y: 260, w: 560, h: 340 } }],
    role: { role: '管理端', name: '运营', tone: ADMIN },
    overlays: [
      { type: 'inset', at: 'S28@虚线', until: '$', still: 'marker-before', label: '之前：待确认（虚线）', x: 1380, y: 560 },
      { type: 'spot', at: 'S28@实心-0.3', until: '$', box: { x: 545, y: 425, w: 26, h: 26 }, label: '生效：实心', round: true },
    ],
    stills: [{ key: 'marker-before', take: 't2-web', t: 34.0, crop: { x: 470, y: 370, w: 180, h: 130 } }],
  },
  {
    id: 'c3-detail', kind: 'browser', from: 'S29', take: 't3-detail',
    map: [
      ['S29', 1.9],
      ['S29@打开', 2.49],
      ['S29@可信度', 5.77],
      ['S29@时间线', 6.3],
      ['S29@三条', 9.0],
      ['S29$', 11.0, 'cut', 16.0],
      ['S30@证据表', 16.67],
      ['S30@贡献', 18.05],
      ['S31@第二', 21.56],
      ['$', 25.4],
    ],
    role: { role: '管理端', name: '运营', tone: ADMIN },
    cam: [
      { at: '^', box: 'full' },
      { at: 'S29@打开-0.3', box: { x: 330, y: 180, w: 520, h: 330 } },
      { at: 'S29@时间线', box: 'full' },
      { at: 'S29@三条', box: { x: 280, y: 500, w: 1090, h: 120 } },
      { at: 'S30@证据表', box: 'full' },
      { at: 'S30@贡献', box: { x: 230, y: 520, w: 700, h: 280 } },
      { at: 'S31@第二', box: { x: 840, y: 520, w: 560, h: 280 } },
    ],
    overlays: [
      { type: 'lines3', at: 'S29@生效', until: 'S29$+0.3', x: 1490, y: 130,
        items: [{ at: 'S29@生效', text: '0.75 生效', tone: 'ok' }, { at: 'S29@转回', text: '0.60 转回待确认', tone: 'warn' }, { at: 'S29@失效', text: '0.40 失效', tone: 'bad' }] },
      { type: 'spot', at: 'S30@贡献', until: 'S30$+0.3', box: { x: 512, y: 541, w: 80, h: 238 }, label: 'Δℓ：每条证据的贡献' },
      { type: 'spot', at: 'S31@第二', until: '$', box: { x: 1255, y: 660, w: 70, h: 80 }, label: '权重 0.2、0.04' },
    ],
  },
  {
    id: 'c3-review', kind: 'browser', from: 'S32', take: 't3-review',
    map: [
      ['S32', 1.0],
      ['S32@上报', 2.6],
      ['S32@复合', 3.92],
      ['S32@审核员', 5.4],
      ['S32$', 15.0],
      ['S33@默认', 16.31],
      ['S33@按住', 17.81],
      ['S33@审计+0.5', 20.57],
      ['S34@点击通过', 24.87],
      ['S34@信誉', 25.6],
      ['$', 28.6],
    ],
    role: { role: '管理端', name: '审核员', tone: ADMIN },
    cam: [
      { at: '^', box: { x: 200, y: 280, w: 760, h: 330 } },
      { at: 'S32@复合+0.2', box: 'full' },
      { at: 'S32@AI结论', box: { x: 1000, y: 60, w: 430, h: 360 } },
      { at: 'S33', box: { x: 230, y: 60, w: 800, h: 520 } },
      { at: 'S34', box: 'full' },
      { at: 'S34@信誉', box: { x: 420, y: 0, w: 600, h: 120 } },
    ],
    overlays: [
      { type: 'spot', at: 'S32@上报', until: 'S32@复合', box: { x: 225, y: 391, w: 298, h: 83 }, label: '低信誉、拿不准的上报' },
      { type: 'spot', at: 'S32@AI结论', until: 'S32@信誉', box: { x: 1045, y: 73, w: 378, h: 205 }, label: 'AI 结论' },
      { type: 'spot', at: 'S32@信誉', until: 'S32$+0.2', box: { x: 1045, y: 278, w: 378, h: 125 }, label: '上报人的信誉和历史' },
      { type: 'keycap', at: 'S33@按住-0.3', until: 'S33@审计+0.7', key: 'V', down: 'T17.81', up: 'T20.57', note: '按住看原图 · 记一条审计', x: 1430, y: 700 },
      { type: 'spot', at: 'S33@默认', until: 'S33@按住', box: { x: 540, y: 76, w: 60, h: 28 }, label: '默认：打码版' },
      { type: 'spot', at: 'S33@按住', until: 'S33$', box: { x: 540, y: 76, w: 120, h: 28 }, label: '原图（已记审计）' },
    ],
  },

  // ───────── 第 4 章 画像路线 ─────────
  {
    id: 'c4-route', kind: 'phone', from: 'S36', take: 't4-route',
    map: [
      ['S36', 1.6],
      ['S36@视障', 2.50],
      ['S36@当前位置', 4.15],
      ['S36@化妆站', 7.53],
      ['S36$', 9.0],
      ['S37@敏感', 10.03],
      ['S37@第一次', 11.2],
      ['S37@撤回+0.4', 15.47],
      ['S38@普通', 16.8],
      ['S38$', 25.9],
      ['S39@多走', 26.9],
      ['S39@避开', 28.0],
      ['S39$+0.2', 31.5],
      ['S40@手动轮椅', 36.08],
      ['S40@西南', 37.68],
      ['S40@系统', 40.4],
      ['S40@能不能进', 46.8],
      ['S40$+0.3', 47.6],
      ['S41@A口', 54.4],
      ['S41@于是', 56.2],
      ['$', 61.0],
    ],
    role: { role: '公众', name: '小李', note: '选择出行方式', tone: PUBLIC },
    overlays: [
      { type: 'card', at: 'S37@敏感-0.2', until: 'S37$+0.3', y: 250, icon: 'shield', title: '单独同意', tone: 'teal',
        lines: ['残障画像属于敏感个人信息', '第一次使用前单独征得同意', '随时可以在“隐私与授权”里撤回'] },
      { type: 'routecmp', at: 'S38', until: 'S39$+0.3', y: 230, marks: { short: 'S38@普通', vi: 'S39@视障路线', more: 'S39@多走', avoid: 'S39@避开' } },
      { type: 'loupe', at: 'S39@多走', until: 'S39$+0.2', box: { x: 16, y: 520, w: 358, h: 206 }, label: '多走 45 米，已避开', y: 600, scale: 1.7 },
      { type: 'card', at: 'S40@手动轮椅-0.2', until: 'S40$+0.2', y: 250, icon: 'wheelchair', title: '换一个场景', tone: 'teal',
        lines: ['出行方式：手动轮椅', '起点：西南方向'] },
      { type: 'entrances', at: 'S41', until: '$', y: 230, marks: { a: 'S41@A口', b: 'S41@B口', c: 'S41@C口' } },
      { type: 'loupe', at: 'S41@于是', until: '$', box: { x: 16, y: 444, w: 358, h: 236 }, label: '推荐 C 口和理由', y: 620, scale: 1.55 },
    ],
  },

  // ───────── 第 5 章 时效衰减 ─────────
  {
    id: 'c5-decay', kind: 'browser', from: 'S43', take: 't5-decay',
    map: [
      ['S43', 0.8],
      ['S43@半衰期', 1.52],
      ['S43$', 4.6],
      ['S44@演示时钟', 5.52],
      ['S44@三千六百倍', 8.27],
      ['S44$', 10.6],
      ['S45', 11.0],
      ['S45@待确认', 11.7],
      ['S45@自动失效', 13.4],
      ['S45$', 14.2],
      ['S46@永久性', 16.66],
      ['S46@不会', 18.87],
      ['$', 22.0],
    ],
    role: { role: '管理端', name: '运营', tone: ADMIN },
    cam: [
      { at: '^', box: { x: 225, y: 120, w: 700, h: 300 } },
      { at: 'S44@演示时钟-0.4', box: { x: 860, y: 0, w: 560, h: 330 } },
      { at: 'S45', box: { x: 220, y: 140, w: 1210, h: 660 } },
      { at: 'S46@永久性', box: { x: 225, y: 140, w: 700, h: 300 } },
      { at: 'S46@不会', box: { x: 220, y: 300, w: 1210, h: 500 } },
    ],
    overlays: [
      { type: 'spot', at: 'S43@半衰期', until: 'S43$+0.2', box: { x: 243, y: 211, w: 273, h: 37 }, label: 'A01 盲道被车辆占压：半衰期 2 小时' },
      { type: 'chip', at: 'S44@三千六百倍', until: 'S45$+0.3', text: '演示时钟 ×3600：1 秒 = 1 小时', icon: 'clock', x: 1250, y: 250 },
      { type: 'spot', at: 'S45@待确认', until: 'S45@自动失效', box: { x: 243, y: 160, w: 64, h: 20 }, label: '转回待确认' },
      { type: 'spot', at: 'S45@自动失效', until: 'S45$+0.3', box: { x: 243, y: 160, w: 64, h: 20 }, label: '已失效', tone: 'bad' },
      { type: 'spot', at: 'S46@永久性', until: 'S46@不会', box: { x: 243, y: 211, w: 273, h: 37 }, label: '缺少缘石坡道：永久性障碍' },
      { type: 'spot', at: 'S46@不会', until: '$', box: { x: 224, y: 340, w: 1200, h: 414 }, label: '可信度一条平线，不衰减' },
    ],
  },
  {
    id: 'c5-still', kind: 'phone', from: 'S47', take: 't5-still',
    map: [
      ['^', 10.4],
      ['S47', 11.0],
      ['S47@还在', 15.70],
      ['S47@及时', 17.7],
      ['$', 19.6],
    ],
    role: { role: '公众', name: '王女士', note: '路过时顺手确认', tone: PUBLIC },
    overlays: [
      { type: 'loupe', at: 'S47', until: 'S47@及时', box: { x: 16, y: 520, w: 358, h: 250 }, label: '它还在吗？', y: 250, scale: 1.6 },
      { type: 'loupe', at: 'S47@及时', until: '$', box: { x: 12, y: 748, w: 366, h: 86 }, label: '可信度 46% → 83%，已生效', y: 250, scale: 2.0, still: 'still-thanks' },
    ],
    stills: [{ key: 'still-thanks', take: 't5-still', t: 19.0 }],
  },

  // ───────── 第 6 章 鸿蒙端辅助出行 ─────────
  {
    id: 'c6-home', kind: 'hm', from: 'S48', take: 't6-home',
    map: [['^', 0.0], ['$', 8.7]],
    role: { role: '受助者', name: '林阿姨', note: '视障 · 鸿蒙手机', tone: ASSISTED },
    overlays: [
      { type: 'a11y', at: 'S49@按钮', until: '$', y: 230,
        items: [
          { at: 'S49@按钮', box: { x: 53, y: 802, w: 1214, h: 392 }, text: '开始出行，按钮', desc: '前方有障碍时用语音和振动提醒' },
          { at: 'S49@控件', box: { x: 53, y: 1250, w: 1214, h: 364 }, text: '盲道引导，按钮', desc: '用相机认盲道，走偏时提醒' },
          { at: 'S49@朗读', box: { x: 53, y: 2062, w: 1214, h: 392 }, text: '呼叫志愿者，按钮', desc: '3 秒内可以取消；没人接单时可拨紧急联系人' },
        ] },
    ],
  },
  {
    id: 'c6-travel', kind: 'hm', from: 'S50', take: 't6-travel',
    map: [
      ['^', 1.4],
      ['S50@开始', 2.29],
      ['S50@持续', 6.52],
      ['S50@轨迹回放', 7.6],
      ['S50$', 9.6],
      ['S51', 12.87, 'fast'],
      ['S51@十米以内', 29.92, 'fast'],
      ['S51$', 30.6],
      ['S52$', 34.4],
      ['S53@危险', 34.92],
      ['S53$', 37.0],
      ['S54', 39.6],
      ['S54@漏掉', 42.45],
      ['S54@常驻通知', 49.5, 'fast'],
      ['$', 52.0],
    ],
    role: { role: '受助者', name: '林阿姨', note: '视障 · 轨迹回放', tone: ASSISTED },
    overlays: [
      { type: 'minimap', at: 'S50@轨迹回放', until: 'S52-0.2', y: 560, walk: { start: 6.68, speed: 1.2 } },
      { type: 'minimap', at: 'S53-0.3', until: 'S53$+0.3', y: 560, walk: { start: 6.68, speed: 1.2 }, marks: { cone: 'S53', behind: 'S53@只提醒' } },
      { type: 'bubble', at: 'T12.87', until: 'T29.92', text: '盲道被车辆占压，前方约 30 米，建议靠左', tone: 'warn', y: 250 },
      { type: 'bubble', at: 'T29.92', until: 'S52@模拟器-0.2', text: '注意，盲道被车辆占压，10 米，建议靠左', tone: 'warn', y: 250 },
      { type: 'wave', at: 'S52', until: 'S52$+0.3', y: 560, marks: { far: 'S52@语音', near: 'S52@振动', danger: 'S52@波形' } },
      { type: 'loupe', at: 'S52@模拟器', until: 'S52$+0.2', box: { x: 110, y: 994, w: 1120, h: 380 }, label: '振动用波形条表示', y: 230, scale: 1.0 },
      { type: 'bubble', at: 'T34.92', until: 'S54', text: '危险：前方施工围挡或临时封闭，26 米，请停下', tone: 'danger', y: 250 },
      { type: 'loupe', at: 'S54@常驻通知', until: '$', box: { x: 380, y: 2500, w: 660, h: 180 }, label: '锁屏常驻通知', y: 250, scale: 1.0, still: 'lock-hd' },
    ],
    stills: [{ key: 'lock-hd', file: 'takes/t6-travel/lock-hd.jpeg' }],
  },
  {
    id: 'c6-help', kind: 'hmsplit', from: 'S55',
    // 桌面上有一个别的工程留下的图标（label），用下方的壁纸盖掉（原始像素坐标）
    left: { take: 't6-help', patch: { until: 2.95, box: { x: 66, y: 232, w: 252, h: 292 }, dy: 340 } },
    right: { take: 't6-help-h5', offset: -0.74, enter: 'S56' },
    map: [
      ['^', 0.6],
      ['S55@一键', 2.63],
      ['S55@三秒', 3.70],
      ['S55$', 6.6],
      ['S56@收到', 7.3],
      ['S56@点击接单', 9.68],
      ['S56$', 10.6],
      ['S57@位置', 14.0],
      ['S57@越走越近', 20.4, 'fast'],
      ['S57@手机', 25.1, 'fast'],
      ['S57@距离', 30.6, 'fast'],
      ['$', 35.9, 'fast'],
    ],
    roles: { left: { role: '受助者', name: '林阿姨', tone: ASSISTED }, right: { role: '志愿者', name: '小周', tone: VOLUNTEER } },
    overlays: [
      { type: 'loupe', at: '^+0.3', until: 'S55@一键+0.2', box: { x: 724, y: 273, w: 503, h: 470 }, label: '桌面卡片：一键呼叫志愿者', y: 250, scale: 1.0, still: 'desktop-hd' },
      { type: 'bubble', at: 'T3.42', until: 'T6.42', text: '3 秒后发出求助，再按一次取消', tone: 'warn', y: 250 },
      { type: 'countdown', at: 'T3.42', until: 'T6.42', y: 470, ticks: ['T3.42', 'T4.42', 'T5.42'] },
      { type: 'gapbubble', at: 'T6.42+0.3', until: 'T9.77', text: '已通知附近 1 位志愿者，等待接单', tone: 'info' },
      { type: 'gapbubble', at: 'T9.77', until: 'T20.05', text: '志愿者小周已接单，距离约 251 米', tone: 'ok' },
      { type: 'gapbubble', at: 'T20.05', until: 'T24.82', text: '志愿者距离约 161 米', tone: 'ok' },
      { type: 'gapbubble', at: 'T24.82', until: 'T30.15', text: '志愿者距离约 75 米', tone: 'ok' },
      { type: 'gapbubble', at: 'T30.15', until: 'T34.80', text: '志愿者距离约 35 米', tone: 'ok' },
      { type: 'gapbubble', at: 'T34.80', until: '$', text: '志愿者小周已到达', tone: 'ok' },
      { type: 'link', at: 'S57@共享', until: '$', text: '双方共享位置' },
    ],
    stills: [{ key: 'desktop-hd', file: 'takes/t6-help/desktop-hd.jpeg', patch: { box: { x: 66, y: 232, w: 252, h: 292 }, dy: 340 } }],
  },
  {
    id: 'c6-tactile', kind: 'hm', from: 'S58', take: 't6-tactile',
    map: [
      ['^', 7.9],
      ['S58+0.3', 8.54],
      ['S58@忙到', 11.2],
      ['S58@忙到+0.1', 11.3, 'cut', 33.6],
      ['S58@马上', 34.73],
      ['S58$', 36.2],
      ['$', 40.6],
    ],
    role: { role: '受助者', name: '林阿姨', note: '盲道引导', tone: ASSISTED },
    overlays: [
      { type: 'bubble', at: 'T34.73', until: '$', text: '偏右了，向左一点', tone: 'warn', y: 250 },
      { type: 'loupe', at: 'S59', until: '$', box: { x: 296, y: 1194, w: 729, h: 1296 }, label: '队员实拍视频的回放', y: 390 },
      { type: 'chip', at: 'S58@本地', until: '$', text: '手机本地识别 · 画面不上传', icon: 'chip', y: 180 },
    ],
  },
  {
    id: 'c6-light', kind: 'hm', from: 'S60', take: 't6-light',
    map: [
      ['^', 7.8],
      ['S60@红绿灯', 8.44],
      ['S60@识别', 10.03],
      ['S60@提示', 15.65, 'fast'],
      ['S60@从不-0.3', 16.6, 'cut', 27.4],
      ['$', 31.0],
    ],
    role: { role: '受助者', name: '林阿姨', note: '红绿灯辅助', tone: ASSISTED },
    overlays: [
      { type: 'bubble', at: 'T10.03', until: 'T15.65', text: '检测到红灯（仅供参考）', tone: 'danger', y: 250 },
      { type: 'bubble', at: 'T15.65', until: 'S60@从不', text: '检测到绿灯（仅供参考），请注意来车', tone: 'ok', y: 250 },
      { type: 'loupe', at: 'S60@从不', until: '$', box: { x: 53, y: 2448, w: 1214, h: 248 }, label: '只提示，从不说“可以通行”', y: 250, scale: 1.0 },
    ],
  },

  // ───────── 第 7 章 治理闭环 ─────────
  {
    id: 'c7-dispatch', kind: 'browser', from: 'S62', take: 't7-dispatch',
    map: [
      ['S62-0.6', 1.0],
      ['S62@整改工单', 1.6],
      ['S62@运营', 4.63],
      ['S62@人员', 5.0, 'cut', 8.6],
      ['S62@派给', 9.09],
      ['S62@处置单位', 10.35],
      ['S62@单位+0.3', 11.56],
    ],
    role: { role: '管理端', name: '运营', tone: ADMIN },
    cam: [
      { at: '^', box: { x: 220, y: 250, w: 1200, h: 200 } },
      { at: 'S62@运营', box: 'full' },
      { at: 'S62@人员', box: { x: 220, y: 100, w: 700, h: 420 } },
      { at: '$-0.8', box: 'full' },
    ],
    overlays: [
      { type: 'spot', at: 'S62@自动', until: 'S62@运营', box: { x: 237, y: 322, w: 1175, h: 41 }, label: '事件生效后自动生成的整改工单' },
      { type: 'spot', at: 'S62@单位+0.6', until: '$', box: { x: 671, y: 13, w: 97, h: 39 }, label: '已派单' },
    ],
  },
  {
    id: 'c7-handle', kind: 'browser', from: 'S63-0.6', take: 't7-handle',
    map: [
      ['^', 3.4],
      ['S63', 4.27],
      ['S63@现场', 6.58],
      ['S63@处理+0.2', 7.3, 'cut', 14.5],
      ['S63@上传', 14.99],
      ['S63@照片', 16.6],
      ['$', 18.2],
    ],
    role: { role: '管理端', name: '处置单位', tone: ADMIN },
    cam: [
      { at: '^', box: { x: 220, y: 100, w: 760, h: 420 } },
      { at: 'S63@照片-0.3', box: { x: 220, y: 300, w: 760, h: 460 } },
    ],
    overlays: [
      { type: 'spot', at: 'S63@照片', until: '$', box: { x: 311, y: 538, w: 114, h: 151 }, label: '整改后的照片' },
    ],
  },
  {
    id: 'c7-verify', kind: 'browser', from: 'S64-0.9', take: 't7-verify',
    map: [
      ['^', 1.4],
      ['S64@验收', 5.6],
      ['S64@通过', 6.12],
      ['S64@办结', 8.35],
      ['S64@已处置+0.3', 9.6, 'cut', 14.4],
      ['S64@记录', 14.66],
      ['$', 16.6],
    ],
    role: { role: '管理端', name: '运营', tone: ADMIN },
    cam: [
      { at: '^', box: { x: 230, y: 380, w: 700, h: 360 } },
      { at: 'S64@验收-0.3', box: { x: 220, y: 90, w: 760, h: 300 } },
      { at: 'S64@已处置+0.3', box: 'full' },
    ],
    overlays: [
      { type: 'spot', at: '^+0.3', until: 'S64@验收', box: { x: 311, y: 539, w: 114, h: 151 }, label: '核对整改照片' },
      { type: 'spot', at: 'S64@办结', until: 'S64@已处置+0.3', box: { x: 224, y: 116, w: 1000, h: 189 }, label: '已办结 · 事件已处置' },
      { type: 'spot', at: 'S64@记录-0.3', until: '$', box: { x: 224, y: 79, w: 1000, h: 731 }, label: '流转记录：每一步都有记录' },
    ],
  },
  {
    id: 'c7-dashboard', kind: 'browser', from: 'S65', take: 't7-dashboard',
    map: [
      ['^', 1.0],
      ['S65', 1.6],
      ['S65@汇总', 2.6, 'cut', 13.0],
      ['S65@障碍类型', 15.9],
      ['S65@高发', 16.8, 'cut', 25.4],
      ['S65$', 26.6],
      ['S66@反复', 28.5],
      ['$', 31.9],
    ],
    role: { role: '管理端', name: '运营', tone: ADMIN },
    cam: [
      { at: '^', box: { x: 220, y: 100, w: 1210, h: 130 } },
      { at: 'S65@汇总', box: { x: 220, y: 230, w: 1210, h: 345 } },
      { at: 'S65@障碍类型', box: { x: 220, y: 500, w: 610, h: 220 } },
      { at: 'S65@高发', box: { x: 220, y: 230, w: 1210, h: 490 } },
      { at: 'S66@反复', box: { x: 826, y: 70, w: 604, h: 215 } },
    ],
    overlays: [
      { type: 'spot', at: 'S66@反复', until: '$', box: { x: 830, y: 79, w: 594, h: 197 }, label: '反复点位榜' },
    ],
  },
  {
    id: 'c7-volunteer', kind: 'browser', from: 'S67-0.9', take: 't7-volunteer',
    map: [['^', 0.8], ['S67@审核', 5.26], ['$', 6.8]],
    role: { role: '管理端', name: '运营', tone: ADMIN },
    cam: [{ at: '^', box: { x: 230, y: 100, w: 1190, h: 200 } }, { at: 'S67@审核+0.2', box: { x: 230, y: 0, w: 1190, h: 300 } }],
    overlays: [
      { type: 'spot', at: '^+0.2', until: 'S67@审核', box: { x: 237, y: 152, w: 1175, h: 86 }, label: '志愿者申请' },
      { type: 'spot', at: 'S67@审核+0.3', until: '$', box: { x: 600, y: 13, w: 241, h: 39 }, label: '通过：角色改为志愿者' },
    ],
  },
  {
    id: 'c7-users', kind: 'browser', from: 'S67@超级管理员-0.3',
    take: 't7-users',
    map: [['^', 1.6], ['S67@角色', 5.24], ['$', 8.4]],
    role: { role: '管理端', name: '超级管理员', tone: ADMIN },
    cam: [{ at: '^', box: 'full' }, { at: 'S67@角色+0.3', box: { x: 440, y: 80, w: 560, h: 280 } }],
    overlays: [
      { type: 'spot', at: '^+0.2', until: 'S67@角色', box: { x: 624, y: 121, w: 110, h: 445 }, label: '账号和角色' },
    ],
  },
  {
    id: 'c7-mine', kind: 'phone', from: 'S68', take: 't7-mine',
    map: [
      ['^', 1.0],
      ['S68@我的上报', 3.2],
      ['S68@能看到-0.1', 5.0, 'cut', 18.9],
      ['S68$+0.3', 21.2],
      ['S69-0.2', 21.3, 'cut', 5.3],
      ['$', 8.2],
    ],
    role: { role: '公众', name: '小李', note: '我的上报', tone: PUBLIC },
    overlays: [
      { type: 'loupe', at: 'S68@处理进度-0.2', until: 'S69-0.2', box: { x: 20, y: 40, w: 350, h: 560 }, label: '处理进度', y: 175 },
      { type: 'loupe', at: 'S69+0.2', until: '$', box: { x: 0, y: 40, w: 390, h: 200 }, label: '已帮人绕行的次数', y: 250 },
    ],
  },

  // ───────── 第 8 章 工程与总结 ─────────
  { id: 'c8-stats', kind: 'stats', from: 'S70',
    marks: { docs: 'S70@十二份', cases: 'S70@一百八十二', pass: 'S71@通过', auto: 'S71@两百八十六', all: 'S71@全部通过' } },
  { id: 'c8-exp2', kind: 'exp2', from: 'S72',
    marks: { sim: 'S72', mal: 'S72@两成', f1: 'S72@零点八一五', gap: 'S73@高出' } },
  { id: 'c8-ai', kind: 'aiflow', from: 'S74',
    marks: { two: 'S74@两个', card: 'S74@任务卡', log: 'S74@日志', review: 'S75@人审查', test: 'S75@测试', merge: 'S75@合并' } },
  { id: 'c8-limits', kind: 'limits', from: 'S76',
    marks: { gap: 'S76@准确率', data: 'S76@更多' } },
  { id: 'c8-end', kind: 'end', from: 'S77',
    marks: { slogan: 'S77@希望', thanks: 'S77@谢谢' } },
];

// 章节卡：第 1–8 章开头自动插入；through 表示章节卡一直留到这段口播结束（分镜里写着“章节卡”的段）
export const chapterCards = { 3: { through: 'S22' }, 4: { through: 'S35' }, 5: { through: 'S42' }, 7: { through: 'S61' } };
