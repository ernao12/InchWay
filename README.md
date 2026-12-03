# 寸步无碍（InchWay）

> 城市“微尺度”无障碍路网众包感知与协同出行平台：把城市“最后一米”的动态障碍变成**可感知、可信、可绕行、可治理**的数据。

## 三端

| 端 | 面向 | 核心功能 |
|---|---|---|
| Web 管理端 | 市政、物业、公益运营 | GIS 热力图、AI 初筛与人工复核、工单闭环、统计看板 |
| UniApp 小程序 | 公众、志愿者、轮椅和婴儿车用户 | 随手拍上报（多模态大模型识别）、画像化避障路线、志愿者接单 |
| 鸿蒙原生端 | 视障与行动障碍者 | 读屏全适配、前方障碍语音与振动预警、服务卡片一键呼叫志愿者、端侧盲道偏离提醒 |

核心算法：多模态大模型感知 → 置信度校准 → 对数几率可信度融合与类型自适应衰减（规划 §6）。

## 当前进度

**W0（2026-11-25 至 11-29）**：仓库骨架、本地基础设施编排、架构决策记录、鸿蒙能力验证。

**W2 主链路提前完成开发（截至 2026-11-27）**：后端（认证鉴权、对象存储、随手拍上报、AI 网关、可信度融合引擎）、Python AI 服务（识别、人脸打码、pHash）、Web 管理端（登录、障碍事件地图）、UniApp（登录、随手拍、我的上报）。M2 主链路已用模拟 AI 走通，真实大模型和真机拍照待验证。其余模块按周计划推进（规划 §10）。

**W3、W4 部分提前完成（截至 2026-11-28）**：人工复核工作台、可信度时间线、演示时钟；工单闭环（自动建单派单、整改验收、时限超时）；统计接口与看板；画像路由引擎（代价函数、事件惩罚、地铁站出入口推荐，在合成路网上验证）。看板折线图（ECharts）和属性测试（jqwik）已于 11-29 补上；试点路网入库、真实大模型等待负责人确认（试点范围、API Key），进度见规划 §10.3。

**W5 部分提前完成（截至 2026-11-30）**：鸿蒙主体（出行模式两级预警、语音与振动、轨迹回放、锁屏提示、后台定位、求助页、桌面卡片）；求助全链路（Redis GEO 匹配、WebSocket 推送、位置共享，鸿蒙模拟器 + H5 联调走通）；志愿者审核与用户管理（UniApp 申请 → Web 审核，通过后不用重新登录）。

**试点路网（2026-12-02）**：学校和最近的地铁站（花庄站）相距约 17 公里，试点分成校园、花庄站两个互不相连的片区，路网从 OSM 自动生成（`backend/network-import`，见 `data/pilot/README.md`）；花庄站出入口设施取公开信息，A 口直梯暂停使用时轮椅路线推荐 C 口。

## 仓库结构

```text
├─ AGENTS.md / CLAUDE.md   # AI 智能体共用规则 / Claude Code 补充说明
├─ backend/                # Spring Boot 3（W2）
├─ ai-service/             # Python FastAPI（W2）
├─ web-admin/              # Vue 3 管理端（W2）
├─ uniapp/                 # uni-app 微信小程序 + H5（W2）
├─ harmony/                # 鸿蒙原生工程（W0，由 DevEco Studio 向导创建）
├─ ml/                     # 评测、仿真、训练与实验报告
├─ data/                   # 试点路网、分类字典、数据集清单
├─ deploy/                 # docker-compose、初始化 SQL、环境变量示例
├─ docs/                   # 过程文档（GB/T 8567-2006）、ADR、任务卡、AI 日志、周报
└─ .github/                # CI、Issue 与 PR 模板
```

## 快速开始（W0）

仓库必须放在纯英文路径下（目前在 `D:\d\InchWay`）：DevEco 的构建工具不接受含中文或特殊字符的路径，见 [ADR-009](docs/adr/ADR-009-仓库迁到纯英文路径.md)。

需要先安装 Docker Desktop（WSL2）。

```bash
cp deploy/.env.example deploy/.env      # 然后修改其中的密码
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d
```

验收方法、端口说明见 [deploy/README.md](deploy/README.md)。

## 开发环境

| 工具 | 版本要求 | 说明 |
|---|---|---|
| Git | 2.x | — |
| Docker Desktop | 最新版 | 需要 WSL2 |
| JDK | 17 或 21 | Spring Boot 3.5 要求 17 及以上 |
| Maven | 不用单独安装 | 后端自带 Maven Wrapper（`./mvnw`） |
| Node.js | 22 LTS 或 24 | — |
| pnpm | 9 及以上 | `npm install -g pnpm` |
| Python | 3.12 | 用 uv 管理：`uv python install 3.12` |
| DevEco Studio | 6.x | 鸿蒙开发与模拟器 |
| 微信开发者工具 | 最新稳定版 | 小程序调试 |
| QGIS | 3.x LTR | 路网数字化 |

## 文档

| 文档 | 位置 |
|---|---|
| 软件开发计划（总规划） | [docs/00-软件开发计划.md](docs/00-软件开发计划.md) |
| 架构决策记录 | [docs/adr/](docs/adr/) |
| 任务卡 | [docs/tasks/](docs/tasks/) |
| AI 辅助开发日志 | [docs/ai-log/](docs/ai-log/) |
| 周报 | [docs/weekly/](docs/weekly/) |
| 技术预研 | [docs/spikes/](docs/spikes/) |
| 第三方许可清单 | [docs/第三方许可清单.md](docs/第三方许可清单.md) |

## 协作方式

一名开发者 + Claude Code + Antigravity，规则见 [AGENTS.md](AGENTS.md) 和规划 §2。

## 许可

开源许可暂未确定。地图数据 © OpenStreetMap contributors（ODbL）。
