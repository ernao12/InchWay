# 寸步无碍（InchWay）

> 城市“微尺度”无障碍路网众包感知与协同出行平台：把城市“最后一米”的动态障碍变成**可感知、可信、可绕行、可治理**的数据。

## 三端

| 端 | 面向 | 核心功能 |
|---|---|---|
| Web 管理端 | 市政、物业、公益运营 | 障碍事件地图和风险蜂窝图、AI 初筛与人工复核、工单闭环、统计看板 |
| UniApp 小程序 | 公众、志愿者、轮椅和婴儿车用户 | 随手拍上报（多模态大模型识别）、画像化避障路线、志愿者接单 |
| 鸿蒙原生端 | 视障与行动障碍者 | 支持读屏、前方障碍语音与振动预警、服务卡片一键呼叫志愿者、端侧盲道偏离提醒和红绿灯辅助（只报灯色） |

核心算法：多模态大模型感知 → 置信度校准 → 对数几率可信度融合与类型自适应衰减 → 按出行画像和可信度规划路线（规划 §6）。

## 当前进度（截至 2026-12-14，项目 W3）

答辩提前到 2026-12-14 那周，按全量交付推进（规划 §0）。

- **功能**：46 条功能需求已实现 29、部分实现 6、未实现 11，P0 的 29 条全部已实现或部分实现（[需求规格说明书](docs/02-软件需求规格说明书.md)第 3、5 章）。试点路网分校园、花庄站两个片区，从 OSM 自动生成（[data/pilot/README.md](data/pilot/README.md)）。
- **测试**：182 个测试用例通过 167、部分 1、未执行 14；274 个自动化测试全部通过；融合引擎 `fusion-core` 行覆盖率 94.6%（[测试报告](docs/10-软件测试报告.md)）。
- **实验**：实验一（三家大模型识别评测与置信度校准）、实验二（融合方法对比，众包仿真）、实验三（画像路由）和端侧视觉评测（盲道分割、红绿灯）都已完成。实验一的六次补充实验（提示词 v2、豆包 2.1-lite、三家组合、深度思考、更大的模型、多次采样投票）都没有过事先定的标准，线上不变（[ml/README.md](ml/README.md)）。
- **文档**：期末报告工作稿 v1.14（[docs/report/](docs/report/)）；过程文档和部署运维手册都有完整版本。开发分支 12-13 通过 PR #1 合并进 `main`。
- **还要做**：封面、分工等要组长提供的材料，演示视频和答辩 PPT，Word 导出，见 [docs/report/README.md](docs/report/README.md) 第 3、4 节。

逐周的进度见规划 §10，全部提交见 [CHANGELOG.md](CHANGELOG.md)。

## 仓库结构

```text
├─ AGENTS.md / CLAUDE.md   # AI 智能体共用规则 / Claude Code 补充说明
├─ backend/                # Spring Boot 3（W2）
├─ ai-service/             # Python FastAPI（W2）
├─ web-admin/              # Vue 3 管理端（W2）
├─ uniapp/                 # uni-app 微信小程序 + H5（W2）
├─ harmony/                # 鸿蒙原生工程（W0，由 DevEco Studio 向导创建）
├─ ml/                     # 评测、仿真、训练与实验报告
├─ prompts/                # 识别提示词模板（线上 v1、实验 v2）
├─ data/                   # 试点路网、分类字典、数据集清单
├─ deploy/                 # docker-compose、初始化 SQL、环境变量示例
├─ docs/                   # 期末报告、过程文档（GB/T 8567-2006）、ADR、任务卡、AI 日志、周报
├─ CHANGELOG.md            # 变更日志（docs/report/tools/changelog.py 从 git 历史生成）
└─ .github/                # CI、Issue 与 PR 模板
```

## 快速开始

仓库必须放在纯英文路径下（目前在 `D:\d\InchWay`）：DevEco 的构建工具不接受含中文或特殊字符的路径，见 [ADR-009](docs/adr/ADR-009-仓库迁到纯英文路径.md)。

需要先安装 Docker Desktop（WSL2）。

```bash
cp deploy/.env.example deploy/.env      # 然后修改其中的密码
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d
```

验收方法、端口说明见 [deploy/README.md](deploy/README.md)；从零部署、演示准备和排错见[部署运维手册](docs/12-部署运维手册.md)，各模块的构建和测试命令见 [AGENTS.md](AGENTS.md)。

## 开发环境

| 工具 | 版本要求 | 说明 |
|---|---|---|
| Git | 2.x | — |
| Docker Desktop | 最新版 | 需要 WSL2；数据库、Redis、对象存储和 Python AI 服务都在容器里运行 |
| JDK | 17 或 21 | Spring Boot 3.5 要求 17 及以上 |
| Maven | 不用单独安装 | 后端自带 Maven Wrapper（`./mvnw`） |
| Node.js | 22 LTS 或 24 | Web 管理端和 UniApp 用 npm（`package-lock.json`） |
| Python | 3.12 | 本机不装独立的 Python：AI 服务在 Docker 里；评测、训练脚本用 conda 环境（见 [ml/README.md](ml/README.md)） |
| DevEco Studio | 6.x | 鸿蒙开发与模拟器 |
| 微信开发者工具 | 最新稳定版 | 小程序调试 |

## 文档

| 文档 | 位置 |
|---|---|
| 期末大作业报告（唯一提交的文档） | [docs/report/](docs/report/) |
| 软件开发计划（总规划） | [docs/00-软件开发计划.md](docs/00-软件开发计划.md) |
| 过程文档（GB/T 8567-2006）：可行性分析、需求规格说明书和评审纪要、概要设计、数据库设计、详细设计、接口设计、测试计划、测试说明、测试报告 | [docs/](docs/) |
| 部署运维手册（含交接手册） | [docs/12-部署运维手册.md](docs/12-部署运维手册.md) |
| 架构决策记录 | [docs/adr/](docs/adr/) |
| 任务卡 | [docs/tasks/](docs/tasks/) |
| AI 辅助开发日志 | [docs/ai-log/](docs/ai-log/) |
| 周报 | [docs/weekly/](docs/weekly/) |
| 技术预研 | [docs/spikes/](docs/spikes/) |
| 第三方许可清单 | [docs/第三方许可清单.md](docs/第三方许可清单.md) |
| 实验脚本和记录 | [ml/README.md](ml/README.md) |
| 变更日志 | [CHANGELOG.md](CHANGELOG.md) |

## 协作方式

5 人小组按业务模块分工（见报告表 1-15），Claude Code、Antigravity 两个 AI 智能体辅助，规则见 [AGENTS.md](AGENTS.md) 和规划 §2。

## 许可

开源许可暂未确定。地图数据 © OpenStreetMap contributors（ODbL）。
