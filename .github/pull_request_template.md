## 关联 Issue 或需求编号

<!-- 填写 Closes #编号，以及关联的需求（FR-xxx）、任务卡（T-xxx）或用例（TC-xxx） -->
- 关联 Issue：`#`
- 关联需求 / 任务卡：`FR-` / `T-`

## 改动说明

<!-- 简述本次改动的目的、核心实现与影响范围 -->
- 

## 测试方式与结果

- [ ] 单元测试（附命令与结果）：
- [ ] 手工验证（简述验证步骤与结果）：
- [ ] 截图（界面或可视化改动请附于下方）：

## 检查清单

- [ ] 没有提交密钥或 `.env` 等敏感文件（新增配置项已同步 `deploy/.env.example`）
- [ ] 没有修改已执行的 Flyway 迁移脚本（如需变更已通过新增脚本完成）
- [ ] 遵守数据库 WGS-84（EPSG:4326）存储约定，坐标转换仅在 API 边界完成
- [ ] 相关文档、OpenAPI 契约或任务卡“执行记录”已同步
- [ ] 提交信息遵循 Conventional Commits，编译、测试与 lint 均已通过

## AI 参与声明

<!-- 有 AI 参与的提交需加尾注 `AI-Assisted: claude-code` 或 `AI-Assisted: antigravity` -->
- [ ] 无
- [ ] Claude Code（`AI-Assisted: claude-code`）
- [ ] Antigravity（`AI-Assisted: antigravity`）
