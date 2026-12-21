# 演示视频制作说明

> 期末提交物“系统演示视频”的口播稿、录音、录屏、合成和检查工具都在这里。录音、录屏和成片这些媒体文件放在不入库的 `build/demo-video/` 下（铁律 8）。

## 修订记录

| 版本 | 日期 | 说明 | 作者 |
|---|---|---|---|
| v1.0 | 2026-12-20 | 首版。成片 7 分 4 秒。写明制作流程、重做步骤和检查方法 | Claude Code |

## 成片

| 项 | 值 |
|---|---|
| 时长 | 424.4 秒（7 分 4 秒），其中口播 77 段共 355 秒 |
| 画面 | 1920×1080，60 帧，H.264（CRF 17）；色彩按 BT.709 有限范围（TV）编码并打标记 |
| 声音 | AAC 192 kbps，48 kHz 立体声；整片响度 −16 LUFS，真峰值不超过 −1 dBTP |
| 字幕 | 中文字幕烧录在画面里，另附 `subtitles.srt` |
| 文件 | `build/demo-video/out/` 下三个：`inchway-demo-1080p60.mp4`（成片，110 MB）；`inchway-demo-1080p30.mp4`（小体积版，30 帧，AAC 128 kbps，65 MB，方便上传网盘）；`subtitles.srt`（字幕） |

章节（画面顶部常驻章节条，标出当前在哪一章）：

| 章 | 开始 | 标题 | 覆盖 |
|---|---|---|---|
| 0 | 0:00 | 片头 | 痛点（队员实拍的盲道视频） |
| 1 | 0:26 | 系统总览 | 三端 · 三类用户 · 11 个模块 |
| 2 | 0:59 | 随手拍与 AI 识别 | M01 登录 · M02 随手拍 · M03 AI 识别与隐私打码 · M06 障碍地图 |
| 3 | 1:52 | 可信度融合 | M04 可信度融合 · M05 人工复核 · M06 事件详情 |
| 4 | 3:06 | 画像路线 | M07 画像路线 · 单独同意 |
| 5 | 3:48 | 时效衰减 | M04 衰减 · M01 演示时钟 · “还在吗”反馈 |
| 6 | 4:19 | 鸿蒙端辅助出行 | M11 鸿蒙出行预警 · M09 求助与志愿者（模拟器回放） |
| 7 | 5:29 | 治理闭环 | M08 整改工单 · M10 统计看板 · M09 志愿者审核 · M01 用户与角色 · M02 我的上报 |
| 8 | 6:15 | 工程与总结 | 测试 · 实验 · AI 协同开发 · 不足 |

## 流程

```mermaid
flowchart LR
  A["script-source.mjs<br/>口播稿唯一来源"] -->|build-script.mjs| B["口播稿.md<br/>segments.json"]
  B --> C["recorder/<br/>录音页 + 读错检查"]
  C -->|prepare-voice.mjs| D["voice/final/*.wav<br/>voice.json（逐字时间）"]
  E["capture/record.mjs<br/>Web、H5 录屏"] --> F["takes/*.mp4<br/>take.json（操作记录）"]
  G["capture/record-hm.mjs<br/>鸿蒙模拟器录屏"] --> F
  D --> H["film/build.mjs<br/>按 scenes.mjs 分镜"]
  F --> H
  H --> I["film/timeline.json、clips/、stills/<br/>out/subtitles.srt"]
  D --> J["film/mix.mjs<br/>口播 + 背景音乐"]
  I --> J
  J --> K["out/mix.wav"]
  I --> L["studio/render.mjs<br/>Remotion 合成"]
  K --> L
  L --> M["out/inchway-demo-1080p60.mp4"]
```

| 路径 | 作用 |
|---|---|
| `script-source.mjs` | 口播稿的唯一来源，存每段的口播、字幕和画面说明。数字都对照报告原文核对过 |
| `build-script.mjs` | 由上一项生成两份文件：`口播稿.md`（给负责人照着读）和 `segments.json`（给程序用） |
| `recorder/` | 录音页（预览配置 `video-recorder`，http://localhost:15196）。`check.py` 用两个中文识别模型，按拼音逐字和稿子比对，标出疑似读错、太小声和爆音的地方 |
| `prepare-voice.mjs` | 每段取最后一遍通过检查的录音，裁掉首尾空白，再去低频、轻压缩、对齐电平。输出到 `voice/final/`，逐字时间写进 `voice.json` |
| `capture/` | 录屏：`record.mjs` 用无头 Chrome 逐帧录 Web 和 H5，`record-hm.mjs` 录鸿蒙模拟器窗口。另有测试库快照的恢复、演示时钟和彩排脚本 |
| `film/scenes.mjs` | 分镜：每个场景用哪条录屏、录屏时间怎么对上口播、叠加哪些说明 |
| `film/build.mjs` | 计算时间轴，切出变速后的录屏片段，生成 `build/demo-video/film/` 和字幕文件 `out/subtitles.srt` |
| `film/mix.mjs` | 混音：口播加背景音乐，说话时音乐自动压低；整片调到 −16 LUFS，输出 `out/mix.wav` |
| `film/qa.mjs` | 成片自动检查：规格、响度、黑场和定格，并输出联系表和转场帧条 |
| `studio/` | Remotion 合成工程（React）。`src/` 是画面组件；`render.mjs` 渲染成片并混入声音；`check-frames.mjs` 按时刻抽帧检查 |

## 环境

- Node 24，本机 Chrome（Remotion 直接用它渲染，不另外下载浏览器），ffmpeg（要带 `gfxcapture`，录鸿蒙时用；本机装的是 9.1 full 版）。
- 合成工程的依赖：`cd docs/report/video/studio && npm install`。装的是 Remotion 4.0.550，`node_modules` 不入库。
- 录音检查用的 Python 环境，只在检查录音时需要：

  ```bash
  cd build/demo-video && uv venv .venv --python 3.12 && uv pip install --python .venv/Scripts/python.exe sherpa-onnx pypinyin numpy soundfile
  ```

  模型从 sherpa-onnx 的发布页（`https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models`）下载，解压到 `build/demo-video/models/` 下：
  - `sherpa-onnx-paraformer-zh-int8-2025-10-07` 放进 `paraformer/`；
  - `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09` 放进 `sensevoice/`；
  - `silero_vad.onnx` 放进 `vad/`。
- 背景音乐：`build/demo-video/music/dl/Tech Talk.mp3`，作者 Kevin MacLeod，是 FreePD 发布的公有领域（CC0）音乐。FreePD.com 已经关站，文件取自 Internet Archive 上的 FreePD 镜像（条目 `freepd`，路径 `Page2/Tech Talk.mp3`）。片尾写了署名。

## 重做步骤

### 改稿和录音

1. 改 `script-source.mjs`，然后运行 `node docs/report/video/build-script.mjs`。
2. 启动预览配置 `video-recorder`（或者运行 `node docs/report/video/recorder/server.mjs`），用 Chrome 或 Edge 打开 http://localhost:15196，按空格开始、停止录音。
   - 录音存到 `build/demo-video/voice/raw/<编号>-<第几遍>.wav`。
   - 页面会显示检查结果，读错的段重录就行。
   - 用手机录的文件放进 `voice/inbox/`，程序会按内容切段，再对上编号。
3. 全部通过以后运行 `node docs/report/video/prepare-voice.mjs`。

### 录屏（只用测试库那一套）

- 开发库归负责人演示用，录屏只连测试库那一套：
  - 后端用预览配置 `backend-video`（测试库 + 真实千问 + 演示时钟，端口 18090）；
  - Web 用 `web-admin-test`（15183），H5 用 `uniapp-h5-test`（15184）。
  - 录制期间不要跑后端测试，因为测试会重建测试库。
- 每条录完都会把测试库存一份快照 `build/demo-video/db/<名字>.dump`，旁边的 `.json` 记着当时的演示时间。录制顺序和每条的名字见 `record.mjs` 开头。重录某一条：
  1. 停掉 `backend-video`；
  2. 运行 `bash docs/report/video/capture/restore-testdb.sh build/demo-video/db/<前一条>.dump`；
  3. 启动 `backend-video`，再运行 `bash docs/report/video/capture/after-restart.sh --snapshot build/demo-video/db/<前一条>.dump`，把演示时钟拨回快照时的时间；
  4. 运行 `node docs/report/video/capture/record.mjs <名字>`。
- 鸿蒙端（第 6 章）：
  1. 在 DevEco 的 Device Manager 里启动模拟器，装上最新的 hap。
  2. 运行 `hdc rport tcp:8080 tcp:18090`，让应用连测试库后端；在应用里登录 assisted1。
  3. 先运行 `node docs/report/video/capture/record-hm.mjs seed`，再录 `t6-home t6-travel t6-help t6-tactile t6-light`。
  4. **录完改回 `hdc rport tcp:8080 tcp:18080`。** 负责人用开发库演示前，要在应用的设置页重新登录。
- 页面上的精确经纬度在编码时就打了模糊（`take.json` 里的 redact 区间）。录屏不出现密码和令牌，脚本也不打印它们。

### 合成和渲染

```bash
node docs/report/video/film/build.mjs     # 时间轴、变速片段和字幕；--only 场景id,... 只重切这几个场景，--only none 只更新 timeline.json
node docs/report/video/film/mix.mjs       # 混音：口播或时间轴变了才需要重跑
cd docs/report/video/studio
npm run studio                            # Remotion Studio 预览，拖动时间轴可以看任意一帧
node check-frames.mjs ../../../../build/demo-video/check/<目录> 12.5 83 306   # 渲染这几个时刻，每 4 帧拼成一张检查图
node render.mjs                           # 渲染全片，本机约 50 分钟；--from 296 --to 306 只渲一段试看，--fps 30 出 30 帧
# 小体积版：由成片转 30 帧，声音直接用混音重新编码
ffmpeg -i ../../../../build/demo-video/out/inchway-demo-1080p60.mp4 -i ../../../../build/demo-video/out/mix.wav -map 0:v -map 1:a -vf fps=30 -c:v libx264 -preset slow -crf 21 -profile:v high -level 4.0 -pix_fmt yuv420p -colorspace bt709 -color_primaries bt709 -color_trc bt709 -color_range tv -c:a aac -b:a 128k -t 424.448 -movflags +faststart ../../../../build/demo-video/out/inchway-demo-1080p30.mp4
```

## 检查

```bash
node docs/report/video/film/qa.mjs                # 默认检查 build/demo-video/out/inchway-demo-1080p60.mp4；--out 目录名 改检查图的输出目录
```

- 脚本会自动判断这几项是否通过：分辨率 1920×1080、时长和时间轴一致、BT.709 有限范围、响度 −16 ±0.5 LUFS、真峰值不超过 −1 dBTP、没有黑场。
- 它会列出 2.5 秒以上的定格，并标出所在场景。定格大多是卡片和停顿，是有意的，要逐个对照时间轴确认。
- 检查图在 `build/demo-video/check/final/`，要逐张看：
  - `sheet-NN.jpeg`（每 2 秒一帧）：排版、文字溢出、字幕是否越过语音段，以及有没有敏感信息（密码、密钥、精确坐标、清晰人脸）；
  - `strip-NN.jpeg`（每个场景交界前后 0.3 秒）：转场是正常的叠化，不应该文字叠在一起，也不应该突然跳变。
