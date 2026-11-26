@AGENTS.md

# Claude Code 补充说明

- **规划基线**：`docs/00-软件开发计划.md`（约束 §0、范围 §1.7、周计划 §10）。排期或砍需求以它为准，改动后在文档首页的修订记录里登记。
- **AI 日志**：每周把 AI 参与情况记到 `docs/ai-log/2026-Wxx.md`（ISO 周），包括给 Antigravity 的派单记录（时间、任务卡、对话 ID、结果）。
- **派活给 Antigravity**：派不派由 Claude Code 在开发中自行判断，固定使用模型 `gemini-4-neon-xhigh`（Neon Extra High）。Antigravity 必须开着；它每次重启后连接信息都会变，调用前重新读取（令牌不要打印）：

  ```bash
  LS="$LOCALAPPDATA/Programs/antigravity/resources/bin/language_server.exe"
  PID=$(tasklist.exe //FI "IMAGENAME eq language_server.exe" //FO CSV //NH | head -1 | cut -d'"' -f4)
  F=$(grep -l "\"pid\": *$PID" ~/.gemini/antigravity/daemon/hub_*.json | head -1)
  export ANTIGRAVITY_LS_ADDRESS="127.0.0.1:$(sed -n -E 's/.*"httpPort"[[:space:]]*:[[:space:]]*([0-9]+).*/\1/p' "$F")"
  export ANTIGRAVITY_CSRF_TOKEN=$(sed -n -E 's/.*"csrfToken"[[:space:]]*:[[:space:]]*"([^"]+)".*/\1/p' "$F")
  # 把对话放进 Antigravity 中本仓库对应的项目（工作区 = 仓库根目录），否则每次读写都会请求用户批准
  # 按 folderUri 查找项目 ID，项目重建后也不用改
  P=$(grep -l -i -E '"folderUri": *"file:///d%3a/d/inchway/?"' ~/.gemini/config/projects/*.json | head -1)
  [ -n "$P" ] || { echo "Antigravity 里还没有本仓库的项目：请先在 Antigravity 中打开 D:\\d\\InchWay"; exit 1; }
  export ANTIGRAVITY_PROJECT_ID=$(basename "$P" .json)
  "$LS" agentapi new-conversation --model=gemini-4-neon-xhigh --title="T-xxx 标题" "消息：先读 AGENTS.md，再按任务卡执行（都写绝对路径）"
  ```

  注意：
  - 一定要带 `ANTIGRAVITY_PROJECT_ID`：带上后仓库内读写、运行命令都不会再请求批准；仓库外的文件访问仍按默认“询问”，不要放开。仓库 2026-11-25 迁到了 `D:\d\InchWay`（ADR-009）。旧项目 `3fdfe476…`（中文路径目录）和 `593e79a2…`（中间用过的 `D:\d\Unimpeded-Stride`）都已作废，不要再用。
  - 只能派任务、读不到回复：结果看任务卡的执行记录和文件改动。
  - 命令会自动执行，所以任务卡必须写清文件白名单和禁止事项，完成后评审改动再合并。
  - 派出后不要再改那张任务卡，避免和它同时写一个文件。
