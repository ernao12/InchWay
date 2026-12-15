# T-006 实验一补充：换更大的模型、多次采样投票（大模型实验交接）

- 执行：Antigravity（Neon Extra High）　派发：Claude Code（agentapi）　对话 ID：见当周 ai-log
- 预计：90–150 分钟（大部分时间在等接口）　分支：docs/final-review（由 Claude Code 统一提交，本任务不执行 git 命令）
- 项目根目录：`D:\d\InchWay`（下文的相对路径都以此为根；开工前先读根目录的 `AGENTS.md`）
- 关联：实验一（多模型识别评测，规划 §6.1.5）；报告第 4.3.1 节；产品待办 BL-02。前置任务：无

## 1 目标

负责人决定把大模型识别的补充实验整块交给你。本卡做还没试过、也不需要新数据的两条路：

- **A 换更大的模型**：千问换成同平台更大一档的模型，和线上的 `qwen3.5-flash` 比；
- **B 多次采样投票**：`qwen3.5-flash` 对同一张图采样 5 次再投票，和线上的单次调用比。

两条都按第 4 节事先定好的标准判定，结果写成两份实验记录，由 Claude Code 写进报告。线上不动。

## 2 背景（开工前先读）

- `ml/eval/exp1/thinking.md`：上一次补充实验（深度思考）的完整记录。**记录的结构、做法和用词都照它来。**
- `ml/eval/exp1/prompt-v2.md`、`ml/eval/exp1/ensemble.md`：更早的两次补充实验，读第 1–3 节和开头的结论即可。
- 已有结论：线上的 v1 提示词下千问 Top-1 约 37%，主要错在“画面里有车就报”。改提示词、换豆包 2.1-lite、三家投票、深度思考，这四条都没过事先定的标准。三家模型的错高度重合。
- 评测集 243 张：校准集 95 张（无效 56、有效 39），测试集 148 张（无效 95、有效 53）。人工标签在 `ml/eval/exp1/labels.jsonl`，是负责人标的唯一真值，脚本会读它，你不要改它。
- 三个脚本：
  - `ml/eval/exp1_run.py`：调用模型，一张图一行写进 `<输出目录>/raw-<平台>.jsonl`。在 ai-service 镜像里跑。
  - `ml/eval/exp1_report.py`：算全部指标。用本机 Python 跑。
  - `ml/eval/exp1_compare.py`：两个目录逐张配对比较，给出精确 McNemar 检验、自助法置信区间和平衡准确率。用本机 Python 跑。
- 指标口径：
  - **漏报**：有效图被判成“没有障碍”。
  - **无效拒识**：无效图被判成“没有障碍”。
  - **有无判断的平衡准确率** =（1 − 漏报率 + 无效拒识率）/ 2。

## 3 允许修改的文件（白名单）

新建：

- `ml/eval/exp1/bigger-model.md`（A 的实验记录）、`ml/eval/exp1/self-consistency.md`（B 的实验记录）
- `ml/eval/exp1_vote.py`（B 的投票脚本）
- `ml/reports/exp1/bigger/`、`ml/reports/exp1/self-consistency/` 下的所有文件
- `build/t006/` 下的临时文件（试跑结果、自查脚本；`build/` 不入库）

修改：

- `ml/eval/s5_probe.py`：只许给 `call()` 加一个参数 `temperature: float = 0.1`，替换函数里写死的 `temperature = 0.1`，其他不动。
- `ml/eval/exp1_run.py`：只许加 `--temperature` 参数。默认 0.1，透传给 `call()`，并在每行结果里记下 `temperature`；文件开头的用法说明补一段 B 的命令。不加这个参数时，请求必须和以前完全一样。
- `ml/eval/exp1/prices.json`：加 A 选中的模型的单价，见第 5.1 节第 3 步。
- 本任务卡：只允许在“执行记录”一节下方追加。

## 4 判定标准（Claude Code 派单前写好并提交，不许改）

A 和 B 各自独立判定。判定只看 v1 提示词、测试集，对照是同一天重跑的 `qwen3.5-flash`（第 5.2 节的 A1）。下面三条同时满足才算有用：

1. 有无判断的平衡准确率比对照高，差值的 95% 置信区间下限大于 0；
2. 漏报不多于对照加 2 张；
3. Top-1 不比对照低（点估计）。

另报时延 P95 和每千张成本：P95 超过 8 秒，就只能放在提交以后做第二遍（NFR-03 要求用户等的那一步 P95 ≤ 8 秒）。不管结果如何，答辩前线上都不改：要上线得重拟合校准表、重算演示数字。

次要分析只描述、不参与判定：A 用 v2 提示词的结果（A3）；B 的投票结果的校准误差（ECE）。

测试集之前已经比过四次，A、B 是第五、六次，每个判定只比一次。看到测试集结果以后，不许改标准、改投票规则、换模型，也不许重跑挑结果。

## 5 做法

命令都是单行，PowerShell 和 Git Bash 都能直接用（Git Bash 要在 docker 命令前加 `MSYS_NO_PATHCONV=1`）。本机 Python 是 `D:\Miniconda3\envs\test\python.exe`（下文简写为 `PY`），要在仓库根目录运行，参数加 `-I -X utf8`。

### 5.1 准备

1. 确认镜像在：运行 `docker image ls inchway-ai-service`，应能看到 `latest` 和 `test` 两个标签。没有就停下，在执行记录里写明；不要自己构建或下载。
2. 按下面的规则选 A 用的模型（规则事先定好）：
   - 先试 `qwen3.5-plus`，只跑 1 张，输出到 `build/t006/probe-plus`：
     `docker run --rm --user 0 --env-file deploy/.env -v D:/d/InchWay:/repo inchway-ai-service:latest python /repo/ml/eval/exp1_run.py --targets qwen=qwen3.5-plus --prompts /repo/prompts --prompt-version v1 --split calib --limit 1 --out /repo/build/t006/probe-plus`
   - 回复正常，就用 `qwen3.5-plus`。
   - 报“模型不存在”或“不支持图片”，就换 `qwen3-vl-plus`（S5 预研试过，账号里有），用同样的方法试 1 张。
   - 两个都不行就停下，写进执行记录。
   - 选了哪个、为什么，写进 A 的记录。
3. 查单价：打开阿里云百炼的官方价格页 <https://help.aliyun.com/zh/model-studio/model-pricing>，找到选中模型覆盖“单次输入几千 token”的那一档的输入、输出单价。
   - 按 `prices.json` 里 `qwen3.5-flash` 那条的格式加一条：`source` 写页面地址、地域和页面更新时间，`checked` 写当天的日期。
   - 打不开或找不到就不加，在执行记录里写明。**不许估价。**

### 5.2 运行（全部在同一天跑完）

A 先跑，跑 A 时不改任何脚本。

- **A1 对照（flash，v1）**：
  `docker run --rm --user 0 --env-file deploy/.env -v D:/d/InchWay:/repo inchway-ai-service:latest python /repo/ml/eval/exp1_run.py --targets qwen --prompts /repo/prompts --prompt-version v1 --workers 4 --out /repo/ml/reports/exp1/bigger/flash-v1`
- **A2（选中的模型，v1）**：同上，改成 `--targets qwen=<选中的模型> --out /repo/ml/reports/exp1/bigger/plus-v1`
- **A3（选中的模型，v2）**：同上，改成 `--targets qwen=<选中的模型> --prompt-version v2 --out /repo/ml/reports/exp1/bigger/plus-v2`
- **B**：
  1. 先按白名单改好 `s5_probe.py` 和 `exp1_run.py`。
  2. 跑 5 次，每次一个目录：
     `docker run --rm --user 0 --env-file deploy/.env -v D:/d/InchWay:/repo inchway-ai-service:latest python /repo/ml/eval/exp1_run.py --targets qwen --prompts /repo/prompts --prompt-version v1 --temperature 0.7 --workers 4 --out /repo/ml/reports/exp1/self-consistency/sample-1`
     sample-2 到 sample-5 同理，只改 `--out`。
  3. 用 `exp1_vote.py` 合成 `self-consistency/vote/raw-qwen.jsonl`，规则见第 5.3 节。

有失败的行（超时、限流）时：

- 用同样的命令再跑一次。脚本会跳过已经成功的图，只补失败的。
- 每个目录最后都要有 243 张成功的回复。

每个目录跑完以后算指标，例如：

`PY -I -X utf8 ml/eval/exp1_report.py --raw ml/reports/exp1/bigger/flash-v1 --out ml/reports/exp1/bigger/flash-v1`

每次算完都看一下 `exp1-results.json` 里的 `run_total_yuan`，把花费累计起来（第 7 节有上限）。

**比较**：先比校准集，只作描述；再比测试集，每个比较只跑一次。

- A2 对 A1：`PY -I -X utf8 ml/eval/exp1_compare.py --base ml/reports/exp1/bigger/flash-v1 --new ml/reports/exp1/bigger/plus-v1 --pair qwen3.5-flash=<选中的模型> --split calib --md ml/reports/exp1/bigger/compare-plus-v1-calib.md --json ml/reports/exp1/bigger/compare-plus-v1-calib.json`
  - 测试集：把 `calib` 换成 `test`，文件名里的 `calib` 也换成 `test`。
- A3 对 A1：同上，`--new` 换成 `plus-v2`，文件名用 `compare-plus-v2-*`。
- B 对 A1：`--base ml/reports/exp1/bigger/flash-v1 --new ml/reports/exp1/self-consistency/vote`
  - 两边模型名相同，不用 `--pair`。
  - 文件写到 `ml/reports/exp1/self-consistency/compare-vote-{calib,test}.{md,json}`。

### 5.3 B 的投票规则（写进 `exp1_vote.py`，事先定好）

`exp1_vote.py` 读 `sample-1` 到 `sample-5` 的 `raw-qwen.jsonl`。每张图只用能解析的回复，也就是有 `parsed` 字段的那些行；同一张图在一个目录里有几行时，取最后一行成功的。

- **有没有障碍**：说“有”的票多于说“没有”的票，就算有；票数相同也算有（宁可多报，不漏报）。
- **类型**：在说“有”的回复里，取出现最多的 `type_code`。并列时，取采样编号最小的那次的类型。
- **严重度**：取投给这个类型的回复的严重度中位数；个数是偶数时，取中间两个里较大的那个。
- **概率**：
  - 每次回复按 `exp1_report.predict` 的口径换成“有障碍的概率”：说有取 `confidence`，说没有取 `1 − confidence`。
  - 能解析的几次取平均，记作 p̄。
  - 输出行的 `parsed.confidence` 写 p̄（判有时）或 1 − p̄（判无时），这样 `exp1_report` 读出来的概率就是 p̄。
  - 另记 `vote_share`：说有的票数 ÷ 能解析的次数。
- **能解析的回复少于 3 次**：这张图记为失败，行里写 `error`，不投票。
- **输出**：`self-consistency/vote/raw-qwen.jsonl`，一张图一行。
  - 下列字段和 `exp1_run` 的行一致：`id`、`split`、`provider`、`model`、`prompt_version`、`prompt_sha`、`host`、`parsed`、`content`。其中 `model` 写 `qwen3.5-flash`，`content` 取第一次能解析的回复的原文。
  - 下列字段按 5 次合起来算：
    - `latency_s`：取 5 次里最长的（按同时发出 5 个请求算）。
    - `prompt_tokens`、`completion_tokens`：取 5 次之和（成本按 5 次算）。
    - `strict_problems`：取 5 次的并集，只要有一次不合规，这张就算不合规。
  - 另加 `temperature`（0.7）、`votes`（每次的 `has_obstacle` 和 `type_code`）、`vote_share`。

### 5.4 实验记录

`bigger-model.md` 和 `self-consistency.md` 都照 `thinking.md` 的结构写：

- 开头一段引用，写目的、这是离线实验，最后一行写结论；
- 第 1 节为什么做，第 2 节怎么做（模型、参数、运行日期、和本卡不一致的地方）；
- 第 3 节判定标准，原样抄第 4 节；
- 第 4 节结果：校准集表、测试集表、时延和成本和严格 JSON 表，然后按第 3 节逐条判定，再写分析和结论；
- 第 5 节局限。

数字一律从 `compare-*.md`、`exp1-summary.md`、`exp1-results.json` 里取，不凭印象写；不知道的写 〔待补〕。

## 6 验收标准

- [ ] 把下面的代码存成 `build/t006/check.py`，在仓库根目录运行 `PY -I -X utf8 build/t006/check.py`，输出贴进执行记录。期望：
  - `flash-v1`、`plus-v1`、`plus-v2`、`sample-1` 到 `sample-5`：每个都是 243；
  - `vote`：243 减去记为失败的张数；
  - v1 的行 `prompt_sha` 都是 `3eaff1f3d9d1`，v2 的都是 `a98286c50f18`；
  - `sample-*` 和 `vote` 的 `temperature` 是 0.7；A 的三个目录没有这个字段（显示 `None`）。

```python
import collections
import glob
import json
import os

files = sorted(glob.glob("ml/reports/exp1/bigger/*/raw-qwen.jsonl") + glob.glob("ml/reports/exp1/self-consistency/*/raw-qwen.jsonl"))
for f in files:
    rows = [json.loads(line) for line in open(f, encoding="utf-8") if line.strip()]
    ok = [r for r in rows if "error" not in r]
    print(os.path.dirname(f), len({r["id"] for r in ok}),
          dict(collections.Counter(r.get("prompt_sha") for r in ok)),
          dict(collections.Counter(r.get("temperature") for r in ok)),
          dict(collections.Counter(r.get("model") for r in ok)))
```

- [ ] ruff 检查通过：
  - `docker run --rm --entrypoint ruff -v D:/d/InchWay:/repo -w /repo inchway-ai-service:test check --config /repo/ai-service/pyproject.toml ml/eval/s5_probe.py ml/eval/exp1_run.py ml/eval/exp1_vote.py`
  - `docker run --rm --entrypoint ruff -v D:/d/InchWay:/repo -w /repo inchway-ai-service:test format --check --config /repo/ai-service/pyproject.toml ml/eval/exp1_vote.py`
- [ ] 6 组比较文件都在：`bigger/compare-plus-v1-*`、`bigger/compare-plus-v2-*`、`self-consistency/compare-vote-*`，每组有 calib 和 test。
- [ ] 两份实验记录都写完，判定逐条对照第 4 节。
- [ ] 执行记录写明以下几项：
  - 选了哪个模型、为什么，单价的来源；
  - 每个目录的花费（`run_total_yuan`）和合计；
  - 有没有补跑；
  - 和本卡不一致的地方。

## 7 禁止

- 不执行任何 git 命令；不 push；不切换分支。不修改白名单以外的文件，`ml/reports/exp1/` 下已有的目录和文件都只读。
- 不打开、不打印、不复制 `deploy/.env`，只通过 `docker run --env-file deploy/.env` 交给容器。不改 `deploy/`、`ai-service/`、`backend/`、`prompts/`、`docs/`（本卡的执行记录除外）。
- 不改提示词，不改人工标签，不改第 4 节的标准和第 5.3 节的投票规则。测试集每个比较只跑一次，不按测试集的结果调任何东西。
- 只调用千问（百炼）的接口，不调用智谱、豆包。不开通、不购买任何模型或服务，不登录任何控制台。
- 总花费不超过 10 元：快到 10 元就停下，在执行记录里写明跑到哪一步。
- 不下载任何东西（包括镜像和 Python 包），不新增依赖，不构建镜像。
- 实验记录里不写“逐张图的编号 + 你自己对这张图的判断”。模型的原始回复留在 raw 文件里就行。

## 执行记录（完成后由执行者在下方追加）

### 2026-12-14 执行记录（Antigravity）

1. **环境与模型选型、单价来源**
   - 镜像核对：`inchway-ai-service:latest` 与 `inchway-ai-service:test` 均在本地就绪，未构建或下载镜像。
   - 实验 A 模型选型：按第 5.1 节第 2 步规则，先用 1 张校准集图试跑 `qwen3.5-plus`（`build/t006/probe-plus`），百炼返回 `NotFoundError: Error code: 404 - Model not exist.`；随后按规则改试 `qwen3-vl-plus`（`build/t006/probe-vl-plus`），正常返回（3.81 秒，严格 JSON 合规），选定 `qwen3-vl-plus`。
   - 单价来源：2026-12-14 打开阿里云百炼官方价格页 `https://help.aliyun.com/zh/model-studio/model-pricing`（地域：`华北2（北京）`，页面更新时间：`2026-12-14 17:57:08`），核得 `qwen3-vl-plus` 在 `0 < Token ≤ 32K` 一档为输入 `1.0` 元/百万 token、输出 `10.0` 元/百万 token（非思考和思考模式同价），已按格式写入 `ml/eval/exp1/prices.json`。

2. **运行情况与补跑记录（全部于 2026-12-14 当天完成）**
   - 实验 A 先跑（未改动任何脚本）：
     - A1 `ml/reports/exp1/bigger/flash-v1`：243/243 一次成功，无补跑。
     - A2 `ml/reports/exp1/bigger/plus-v1`：首次 242/243 成功，1 张（`20005281`）报 `APIConnectionError`，同命令补跑 1 张成功（最终 243/243）。
     - A3 `ml/reports/exp1/bigger/plus-v2`：243/243 一次成功，无补跑。
   - 按白名单改造 `ml/eval/s5_probe.py`、`ml/eval/exp1_run.py`（增加 `--temperature`，默认 0.1）并新增 `ml/eval/exp1_vote.py` 后运行实验 B：
     - `sample-1`、`sample-3`、`sample-4`、`sample-5`：均 243/243 一次成功，无补跑。
     - `sample-2`：首次 237/243 成功，6 张失败（4 次 `APIConnectionError`、2 次 `APITimeoutError`），同命令补跑 6 张全部成功（最终 243/243）。
     - `vote`：`exp1_vote.py` 合成 243/243 有效投票，0 张失败。

3. **各目录花费（`run_total_yuan`）与合计**
   - `bigger/flash-v1`：0.111 元（每千张 0.46 元）
   - `bigger/plus-v1`：0.548 元（每千张 2.25 元）
   - `bigger/plus-v2`：1.100 元（每千张 4.53 元）
   - `self-consistency/sample-1`：0.111 元（每千张 0.46 元）
   - `self-consistency/sample-2`：0.110 元（每千张 0.45 元）
   - `self-consistency/sample-3`：0.110 元（每千张 0.45 元）
   - `self-consistency/sample-4`：0.110 元（每千张 0.45 元）
   - `self-consistency/sample-5`：0.110 元（每千张 0.45 元）
   - `self-consistency/vote`：0.552 元（每千张 2.27 元；为 `sample-1`～`5` 合并统计，不产生额外接口花费）
   - **实际接口花费合计**（A1 + A2 + A3 + sample-1～5，按各目录 `run_total_yuan` 累加）：**2.310 元**（按 `A1 + A2 + A3 + vote` 计为 2.311 元，含 1 张 `qwen3-vl-plus` 试跑约 0.0014 元，远低于 10 元上限）。

4. **结论摘要**
   - 实验 A（`bigger-model.md`）：`qwen3-vl-plus` 在 v1 测试集上平衡准确率 59.8%（对照 65.5%，差 −5.7 个百分点，95% CI −11.5～+0.0）、漏报 3 张（对照 2 张）、Top-1 33.8%（对照 37.8%）；第 1、3 条不满足，**不采用**。P95 6.45 秒、每千张 2.25 元。
   - 实验 B（`self-consistency.md`）：5 次采样投票（温度 0.7）在 v1 测试集上平衡准确率 63.9%（对照 65.5%，差 −1.6 个百分点，95% CI −5.2～+2.0）、漏报 2 张（对照 2 张）、Top-1 35.8%（对照 37.8%）；第 1、3 条不满足，**不采用**。并发 P95 8.49 秒（超 8 秒）、每千张 2.27 元；校准后 ECE 0.114（对照 0.067），未改善。

5. **验收脚本输出**

   `PY -I -X utf8 build/t006/check.py`：
   ```text
   ml/reports/exp1/bigger\flash-v1 243 {'3eaff1f3d9d1': 243} {None: 243} {'qwen3.5-flash': 243}
   ml/reports/exp1/bigger\plus-v1 243 {'3eaff1f3d9d1': 243} {None: 243} {'qwen3-vl-plus': 243}
   ml/reports/exp1/bigger\plus-v2 243 {'a98286c50f18': 243} {None: 243} {'qwen3-vl-plus': 243}
   ml/reports/exp1/self-consistency\sample-1 243 {'3eaff1f3d9d1': 243} {0.7: 243} {'qwen3.5-flash': 243}
   ml/reports/exp1/self-consistency\sample-2 243 {'3eaff1f3d9d1': 243} {0.7: 243} {'qwen3.5-flash': 243}
   ml/reports/exp1/self-consistency\sample-3 243 {'3eaff1f3d9d1': 243} {0.7: 243} {'qwen3.5-flash': 243}
   ml/reports/exp1/self-consistency\sample-4 243 {'3eaff1f3d9d1': 243} {0.7: 243} {'qwen3.5-flash': 243}
   ml/reports/exp1/self-consistency\sample-5 243 {'3eaff1f3d9d1': 243} {0.7: 243} {'qwen3.5-flash': 243}
   ml/reports/exp1/self-consistency\vote 243 {'3eaff1f3d9d1': 243} {0.7: 243} {'qwen3.5-flash': 243}
   ```

   ruff 检查结果：
   - `ruff check`（`s5_probe.py`、`exp1_run.py`、`exp1_vote.py`）：`All checks passed!`
   - `ruff format --check`（`exp1_vote.py`）：`1 file already formatted`

   6 组比较文件确认均已生成：
   - `ml/reports/exp1/bigger/compare-plus-v1-{calib,test}.{md,json}`
   - `ml/reports/exp1/bigger/compare-plus-v2-{calib,test}.{md,json}`
   - `ml/reports/exp1/self-consistency/compare-vote-{calib,test}.{md,json}`

6. **和本卡不一致的地方**
   - 无。全部步骤严格按本卡白名单、判定标准、投票规则与禁令执行，未执行任何 git 命令。


