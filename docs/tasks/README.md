# 任务卡

任务卡是 Claude Code 派给 Antigravity 的交接契约：一张卡一个短小、边界清楚的任务，执行者只改卡上白名单里的文件。

## 约定

- **命名**：`T-xxx-简短英文.md`，编号递增，不复用。
- **模板**：复制 [_template.md](_template.md)（与规划附录 C 一致）。
- **派单**：Claude Code 用 agentapi 派出，模型 Neon Extra High；对话 ID 记在当周的 `docs/ai-log/` 里。派出后不再改这张卡，避免和执行者同时写一个文件。
- **完成**：执行者在卡末尾的“执行记录”一节追加记录；Claude Code 评审改动后，在下表更新状态。
- **状态**：待派 → 执行中 → 待评审 → 已通过 / 已打回。

## 任务列表

| 编号 | 标题 | 执行者 | 状态 |
|---|---|---|---|
| [T-001](T-001-github-templates.md) | GitHub Issue 模板与 PR 模板 | Antigravity | 已通过 |
| [T-002](T-002-survey-v1.md) | 需求调研问卷 v1 | Antigravity | 已通过 |
| [T-003](T-003-taxonomy-json.md) | 障碍分类体系转为 JSON | Antigravity | 已通过 |
| [T-004](T-004-srs-ambiguity-review.md) | SRS v0.9.9 歧义评审（只评不改，结果见 `docs/reviews/`） | Antigravity | 已通过 |
| [T-005](T-005-exp1-prelabel.md) | 实验一评测集逐张预标注（只给负责人标注作参考） | Antigravity | 已通过 |
| [T-006](T-006-exp1-bigger-model-and-voting.md) | 实验一补充：换更大的模型、多次采样投票（大模型实验交接） | Antigravity | 已通过 |
| [T-007](T-007-sensitive-pii-consent-encryption.md) | 隐私：敏感个人信息的单独同意和加密存储（SEC-05、SEC-06） | Antigravity | 已通过 |
