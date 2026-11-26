# T-003 数据：障碍分类体系转为 JSON

- 执行：Antigravity（Neon Extra High）　派发：Claude Code（agentapi）　对话 ID：见当周 ai-log
- 预计：30 分钟　分支：docs/w1-research-kit（由 Claude Code 统一提交，本任务不执行 git 命令）
- 项目根目录：`D:\d\InchWay`（下文的相对路径都以此为根；开工前先读根目录的 `AGENTS.md`）
- 关联：规划 `docs/00-软件开发计划.md` §3.3（障碍分类体系 v1 表格）

## 目标

把规划 §3.3 的障碍分类表（20 个编码，A01～E99）原样转成一份机器可读的 JSON。后端种子数据、大模型提示词、路由惩罚参数以后都从这份文件读取。

## 允许修改的文件（白名单）

- `data/taxonomy/obstacle-types.json`（新建）
- `data/taxonomy/README.md`（新建，说明每个字段的含义和取值）
- 本任务卡：只允许在“执行记录”一节下方追加

## 数据格式（必须严格遵守）

```json
{
  "version": "1.0",
  "source": "docs/00-软件开发计划.md §3.3",
  "severityLevels": [
    { "level": 1, "name": "提示", "description": "……" }
  ],
  "profiles": [
    { "code": "WC_M", "name": "手动轮椅" }
  ],
  "categories": [
    { "code": "A", "name": "盲道类" }
  ],
  "types": [
    {
      "code": "A01",
      "category": "A",
      "name": "盲道被车辆占压",
      "example": "共享单车、电动车停在盲道上",
      "defaultSeverity": 3,
      "halfLifeHours": 2,
      "affectsRouting": true,
      "effects": { "WC_M": 1.5, "WC_E": 1.5, "STR": 1.3, "LUG": 1.2, "VI": 3, "ELD": 1.2 }
    }
  ]
}
```

换算规则：

1. `severityLevels`：1 提示、2 不便、3 阻碍、4 阻断、5 危险，`description` 照抄 §3.3 括号里的解释。
2. `profiles`：WC_M 手动轮椅、WC_E 电动轮椅、STR 婴儿车、LUG 拉杆箱/重物、VI 视障、ELD 老年/助行器，顺序不变。
3. `categories`：A 盲道类、B 坡道与高差类、C 通行空间类、D 设施状态类、E 其他。
4. `halfLifeHours`：“2 h”写 2，“3 d”这类按天换算成小时（7 d = 168，14 d = 336，30 d = 720）；“永久”写 `null`。
5. `effects`：每个类型都要有 6 个画像的值。表中 “×1.5” 写数字 `1.5`；“⛔” 写字符串 `"BLOCK"`；“—” 写 `1`；B02 手动轮椅一格“按坡度规则（附录 A）”写字符串 `"SLOPE_RULE"`。
6. D02 一行写的是“设施属性，不影响路由”：`affectsRouting` 设为 `false`，`effects` 六个值都写 `1`。其余类型 `affectsRouting` 都是 `true`。
7. 名称、示例文字与 §3.3 表格保持一致，不要改写。

## 验收标准

- [ ] JSON 合法，`types` 正好 20 个，`code` 不重复，顺序与 §3.3 表格一致
- [ ] 每个类型都有 8 个字段：code、category、name、example、defaultSeverity、halfLifeHours、affectsRouting、effects；`effects` 都包含 6 个画像
- [ ] 抽查：A01 半衰期 2、B01 的 WC_M 为 `"BLOCK"`、C02 六个画像都是 `"BLOCK"`、C03 默认严重度 5、D01 半衰期 24、A03 半衰期 `null`
- [ ] `README.md` 说明每个字段的含义、取值规则和来源
- [ ] 没有创建、修改或删除白名单以外的文件

## 禁止

- 不执行任何 git 命令，不运行任何终端命令（仓库正在被 Claude Code 同时编辑）
- 不修改白名单以外的文件，不读取 `.env` 等可能含密钥的文件

## 执行记录（完成后由执行者在下方追加）

- **完成时间**：2026-11-25 23:47（UTC-08:00）
- **创建的文件**：
  - `data/taxonomy/obstacle-types.json`
  - `data/taxonomy/README.md`
- **偏差与说明**：
  1. 派单提示词中的路径写作 `D:\d\InchWay\docs\tasks$card.md`（变量未展开）；已通过核对 `docs/tasks/README.md` 与 `docs/ai-log/2026-W48.md` 中记录的本对话 ID（`668b382f-b7a4-40ec-831d-36a513abb10e`），确认对应任务卡为 `docs/tasks/T-003-taxonomy-json.md` 后再执行。
  2. `severityLevels` 中，规划 `docs/00-软件开发计划.md` §3.3 仅对 3–5 级写了括号解释，1–2 级无括号说明；本文件 3–5 级原样照抄原文，1–2 级补充了简明说明以便大模型提示词与界面展示使用（已在 `data/taxonomy/README.md` 中注明）。
  3. 其余 20 个类型编码、顺序、名称、典型场景（含 `E99` 的 `"—"`）、半衰期换算、`affectsRouting` 及 6 画像 `effects` 均严格按规划 §3.3 与任务卡换算规则生成，并已逐行人工核对 JSON 语法和全部抽查项。
  4. 严格遵守禁止事项：未执行任何 git 命令或终端命令，未修改白名单以外的任何文件。


## 评审（Claude Code，2026-11-25）

- **结论**：通过，一次通过。
- **核对**：用脚本把 JSON 与规划 §3.3 原表逐格比对（20 行 × 名称、示例、默认等级、半衰期、6 个画像），0 处差异；任务卡列出的 8 个抽查项全部正确；字段说明 README 清楚完整。
- **执行者的两处说明均认可**：一是派单消息里的任务卡路径没展开，是 Claude Code 的错误，执行者通过 AI 日志里的对话 ID 找到了正确的卡；二是 1–2 级严重度在原表里没有括号解释，执行者补了简短说明，并在 README 中注明。
