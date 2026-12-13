# data：数据与数据集清单

**大文件不入库**（AGENTS.md 铁律第 8 条）：照片、视频、标注数据集放网盘或本机的 `data/raw/`、`data/videos/`（这两个目录已被 git 忽略），仓库里只保留清单和校验和。

## 计划中的内容

| 路径 | 内容 | 何时产生 | 是否入库 |
|---|---|---|---|
| `pilot-network/` | 试点区人行路网 GeoJSON（WGS-84） | W1 GIS 预研 | 入库（体积小） |
| `taxonomy/obstacle-types.json` | 障碍分类体系 v1（规划 §3.3），作为种子数据来源 | W1 | 入库 |
| `manifests/field-videos.csv` | 实地回传的盲道视频清单：文件、原文件名、拍摄时间、时长、分辨率、帧率、对应 GPX 及时间偏移（`gpx_offset_s` = 视频开始时间 − 轨迹第一个点的时间，单位秒）、SHA-256。编号 `N` 开头是夜间、`V` 开头是白天 | W1 起 | 入库（不含位置） |
| `manifests/field-drift-events.csv` | 实地视频里故意走偏的时间段（视频内时间，`start_s`/`end_s` 单位秒），作为盲道偏离提醒的测试基准 | W1 起 | 入库 |
| `manifests/eval-v1.csv` | 评测集清单：文件名、拍摄地点编号、类型、严重度、是否有效、SHA-256 | W2 标注 | 入库 |
| `manifests/tactile-v1.csv` | 盲道分割数据集清单与划分（按视频划分训练/验证/测试） | W4 | 入库 |
| `raw/` | 实地采集的原始照片、GPS 轨迹 | W1 起 | **不入库** |
| `videos/` | 盲道行走视频（模型训练 + 鸿蒙回放） | W1 起 | **不入库** |

## 采集与隐私

- 尽量避免拍到人脸和车牌；拍到了，进数据集前先打码。
- 原始数据不公开发布；OpenStreetMap 衍生数据需署名“© OpenStreetMap contributors”，并遵守 ODbL。
