# T-005 实验一：评测集逐张预标注（给人工标注作参考）

- 执行：Antigravity（Neon Extra High）　派发：Claude Code（agentapi）　对话 ID：见当周 ai-log
- 预计：60–120 分钟　分支：feat/fusion-core（由 Claude Code 统一提交，本任务不执行 git 命令）
- 项目根目录：`D:\d\InchWay`（下文的相对路径都以此为根；开工前先读根目录的 `AGENTS.md`）
- 关联：实验一（多模型识别评测，规划 §6.1.5）；标注规则 `ml/eval/exp1/labeling-guide.md`

## 目标

按标注规则逐张看实验一评测集的 243 张图，每张给出一个预标签：障碍类型和严重度，或“无效”，外加一句理由和把握程度，逐行写进 `ml/eval/exp1/prelabels-antigravity.jsonl`。负责人标注时可以点开参考，最终标签以人选的为准。

## 背景

- 评测集清单：`ml/eval/exp1/candidates.csv`，每行一张图。`id` 是图片编号，`split` 是测试集或校准集。`suggest_code` 和 `reason` 是按 WOTR 自带的标注框重叠推出的预标签，常常是错的（规则第 2 节第 3、4 条），只能当线索，以图为准。
- 图片：`build/datasets/wotr/WOTR/JPEGImages/<id>.jpg`，在仓库目录里，可以直接打开看。
- 分类字典：`data/taxonomy/obstacle-types.json`（20 个类型，编号 A01–A05、B01–B05、C01–C05、D01–D04、E99），另加“无效”。
- **先完整读一遍 `ml/eval/exp1/labeling-guide.md`**：什么时候选无效、一张图几个问题时选哪个、易混类型怎么分、各类型的严重度锚点、估尺寸的参照、12 个样例（样例图也在上面的图片目录里，可以打开对照）。规则和你的判断冲突时按规则来，理由里写明。
- 实验一评测的是千问、智谱、豆包三家模型，你不是被评测对象。负责人正在同一个网页上标注，网页每次翻页都会重新读你的结果文件，所以要**每看完一张就追加一行**。

## 允许修改的文件（白名单）

- `ml/eval/exp1/prelabels-antigravity.jsonl`（新建，只追加，不改已写的行；同一张图要改判就再追加一行，以最后一行为准）
- 本任务卡：只允许在“执行记录”一节下方追加

## 数据约定

每行一个 JSON 对象，UTF-8，不要多余的空行：

```json
{"id": "10009821", "code": "A03", "severity": 2, "reason": "井盖嵌在盲道中间，触感断开一段，前后在一条直线上", "confidence": "高"}
```

- `id`：字符串，和 `candidates.csv` 的 `id` 一致。
- `code`：分类字典里的类型编号，或 `INVALID`（无效）。
- `severity`：1–5 的整数，按规则第 5 节定；`code` 为 `INVALID` 时填 0。
- `reason`：中文，60 个字以内，写看到了什么、为什么这么判。有几个问题时写明另外的问题。
- `confidence`：`高`、`中`、`低` 三选一；看不清、规则没覆盖到、两个类型都说得通时填 `低`。

## 做法

1. 顺序：按 `candidates.csv` 的行序，**先做第 19–243 行，再做第 1–18 行**（负责人已经标到第 18 行附近）。
2. 每张图都要亲自打开看：用你的文件查看工具直接看图片；打不开时，用浏览器打开 `http://localhost:15190/img/<id>`（标注网页的图片地址，只读）。
3. 先判断有没有问题、问题是否在行人通行的地方；再选类型；最后按锚点定严重度。拿不准严重度时用分类字典的 `defaultSeverity`，`confidence` 填 `低`。
4. 全部做完后，运行下面的自查命令，结果贴进执行记录。

## 验收标准

- [ ] `ml/eval/exp1/prelabels-antigravity.jsonl` 覆盖 `candidates.csv` 的全部 243 个 `id`，每行都能解析，`code` 合法，`severity` 合法，`reason` 不为空。
- [ ] 在仓库根目录运行下面的命令，输出 `ok 243`：

```bash
node -e "const fs=require('fs');const ids=fs.readFileSync('ml/eval/exp1/candidates.csv','utf8').trim().split(/\r?\n/).slice(1).map(l=>l.split(',')[0]);const t=JSON.parse(fs.readFileSync('data/taxonomy/obstacle-types.json','utf8'));const codes=new Set(t.types.map(x=>x.code).concat('INVALID'));const last={};for(const l of fs.readFileSync('ml/eval/exp1/prelabels-antigravity.jsonl','utf8').split(/\r?\n/).filter(Boolean)){const r=JSON.parse(l);last[r.id]=r};const bad=ids.filter(i=>{const r=last[i];return !r||!codes.has(r.code)||!(r.code==='INVALID'?r.severity===0:r.severity>=1&&r.severity<=5)||!r.reason||!['高','中','低'].includes(r.confidence)});console.log(bad.length?'missing or bad: '+bad.join(' '):'ok '+ids.length)"
```

## 禁止

- 不执行任何 git 命令；不修改白名单以外的文件；不 push；不切换分支。
- **不打开 `ml/eval/exp1/labels.jsonl` 和 `relabels.jsonl`**（负责人的人工标注），免得你的判断受它影响。
- 不写脚本批量识别，不调用任何外部大模型、识别接口或网络服务；每张图由你自己看。
- 不修改标注网页（`ml/eval/label.html`、`guide.html`）和标注服务（`ml/eval/label_server.py`），不重启服务。
- 不读取 `.env` 等可能含密钥的文件；不下载任何东西。

## 执行记录（完成后由执行者在下方追加）

- **时间**：2026-12-12
- **执行者**：Antigravity（对话 ID：`0a94460b-3545-473a-bc6f-32cce9cc87b8`）
- **完成情况**：
  - 通读 `AGENTS.md`、`ml/eval/exp1/labeling-guide.md`、`data/taxonomy/obstacle-types.json` 与 `ml/eval/exp1/candidates.csv`，并对照查看标注规则样例图（`10009961`、`30010272`、`10009277`、`10010409`、`30009264`、`20009126`、`10009964`、`10009821`、`10009323`）校准尺度。
  - 按行序先完成第 19–243 张、再完成第 1–18 张，全部 243 张图均直接打开原图逐张查看并持续追加写入 `ml/eval/exp1/prelabels-antigravity.jsonl`。
  - 严格遵守约束：未执行任何 git 命令，未修改白名单外文件，未打开 `labels.jsonl` / `relabels.jsonl` 或 `.env`，未调用任何外部模型或批量识别脚本。
- **验收自查输出**：
  ```text
  ok 243
  ```
  - 总行数：243 行（无重复、无多余空行，全部 `reason` 均不超过 60 字）。
- **预标注分布**：
  - `INVALID`：162 张；有效障碍：81 张
  - 类型分布：`A01` 16、`A02` 6、`A03` 24、`A04` 10、`A05` 6、`B01` 2、`B02` 1、`B05` 4、`C01` 5、`C02` 5、`C03` 2
  - 把握程度：`高` 174、`中` 64、`低` 5（低把握项：`30009828` A03/3、`30005896` C01/3、`30009356` A05/4、`20005402` A02/2、`20009536` A03/3，建议人工标注时重点复核）
