# T-001 仓库：GitHub Issue 模板与 PR 模板

- 执行：Antigravity（Neon Extra High）　派发：Claude Code（agentapi）　对话 ID：`8cf6ccac-6180-4236-8526-9568e0575f75`
- 预计：20 分钟　分支：不适用（仓库还没有任何提交，本任务不执行 git 命令）
- 项目根目录：`D:\d\城市“微尺度”无障碍路网众包感知与协同出行平台`（下文的相对路径都以此为根；开工前先读根目录的 `AGENTS.md`）
- 关联：`docs/00-软件开发计划.md` §2.5（看板与 Issue 模板）

## 目标

在 `.github/` 下建立 3 个 Issue 模板（需求、缺陷、任务卡）和 1 个 PR 模板，全部用中文。

## 背景

- 项目“寸步无碍”是课程 / 毕设项目：Web 管理端 + UniApp 小程序 + 鸿蒙原生端，后端为 Spring Boot + Python AI 服务。
- 编号格式：需求 `FR-U01`（UniApp）、`FR-H01`（鸿蒙）、`FR-W01`（Web）、`FR-S01`（系统级）；任务卡 `T-001`；测试用例 `TC-001`。
- 缺陷等级：致命 / 严重 / 一般 / 轻微。
- 提交信息遵循 Conventional Commits；AI 参与的提交加尾注 `AI-Assisted: claude-code` 或 `AI-Assisted: antigravity`。

## 允许修改的文件（白名单）

- `.github/ISSUE_TEMPLATE/feature.md`（新建）
- `.github/ISSUE_TEMPLATE/bug.md`（新建）
- `.github/ISSUE_TEMPLATE/task-card.md`（新建）
- `.github/pull_request_template.md`（新建）
- 本任务卡：只允许在“执行记录”一节下方追加内容

## 内容要求

1. 三个 Issue 模板使用 GitHub 的 Markdown 模板格式，文件开头是 YAML front matter，包含 `name`、`about`、`title`、`labels`。labels 分别为：feature.md 用 `需求`，bug.md 用 `缺陷`，task-card.md 用 `任务卡`。
2. **feature.md**：需求编号、用户故事（作为……我希望……以便……）、验收标准（Given-When-Then）、优先级（P0 / P1 / P2）、涉及端（勾选框：Web / UniApp / 鸿蒙 / 后端 / AI 服务）。
3. **bug.md**：缺陷等级、所在端、环境（设备或模拟器、系统版本、分支或提交）、复现步骤、期望结果、实际结果、截图或日志、关联需求编号。
4. **task-card.md**：与 `docs/00-软件开发计划.md` 附录 C 的任务卡结构一致：执行 / 派发 / 预计 / 分支、项目根目录、目标、背景、允许修改的文件、接口与数据约定、验收标准（勾选框）、禁止事项、执行记录。
5. **pull_request_template.md**：关联的 Issue 或需求编号、改动说明、测试方式与结果（勾选框：单元测试、手工验证、截图）、检查清单（没有提交密钥、没有修改已执行的 Flyway 脚本、遵守 WGS-84 存储约定、文档已同步）、AI 参与声明（无 / Claude Code / Antigravity）。
6. 文字简洁，每个模板不超过 60 行。

## 验收标准

- [ ] 上述 4 个文件都存在；三个 Issue 模板的 front matter 是合法 YAML（以 `---` 开始和结束）
- [ ] 内容为中文（front matter 的字段名 name、about、title、labels 保留英文）
- [ ] 没有创建、修改或删除白名单以外的任何文件

## 禁止

- 不执行任何 git 命令，不运行任何终端命令（仓库正在被 Claude Code 同时编辑）
- 不修改白名单以外的文件，不读取 `.env` 等可能含密钥的文件

## 执行记录（完成后由执行者在下方追加）

- **完成时间**：2026-11-25 21:04（UTC-07:00）
- **创建的文件**：
  - `.github/ISSUE_TEMPLATE/feature.md`
  - `.github/ISSUE_TEMPLATE/bug.md`
  - `.github/ISSUE_TEMPLATE/task-card.md`
  - `.github/pull_request_template.md`
- **偏差与说明**：无偏差。4 个模板均控制在 60 行以内，内容全部为中文（三个 Issue 模板的 YAML front matter 字段名 `name`、`about`、`title`、`labels` 保留英文，含方括号的 `title` 已用双引号包裹以保证合法 YAML）；严格遵守禁止事项，未执行任何 git 命令或终端命令，未修改白名单以外的任何文件。


## 评审（Claude Code，2026-11-25）

- **结论**：通过，一次通过。
- **核对**：4 个文件齐全，均不超过 60 行；三个 Issue 模板的 front matter 合法，带方括号的 `title` 已加引号；字段覆盖任务卡要求；白名单以外没有新增或改动的文件，未产生任何 git 操作。
- **过程问题**：派单时对话没有绑定工作区，每次读写都要人工批准，总耗时约 10 分钟。以后派单带 `ANTIGRAVITY_PROJECT_ID` 绑定本仓库项目（见 CLAUDE.md）。
- **后续**：GitHub 仓库建好后，先创建“需求”“缺陷”“任务卡”三个标签，模板里的 labels 才会生效。
